package com.familyhub.app.data.remote

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import com.familyhub.app.BuildConfig
import com.familyhub.app.data.model.CloudUser
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * RemoteLogger records every user action, sync transition, and exception into a
 * device-specific local rolling log file (`filesDir/logs/familyhub_device.log`) so
 * routine logging uses ZERO Firebase Firestore write quota.
 *
 * When a Google Drive / Apps Script webhook is configured, unsent log batches are
 * streamed in near real-time (debounced 2s, immediate on WARN/ERROR) with a per-device
 * identifier, incremental upload sequence, and app version tag. Fatal uncaught crashes
 * remain mirrored to Firestore `crashes/`.
 */
object RemoteLogger {
    private const val TAG = "RemoteLogger"
    private const val PREFS_NAME = "familyhub_logger_meta"
    private const val KEY_DEVICE_ID = "logger_device_id"
    private const val KEY_LOG_SEQ = "logger_log_seq"
    private const val KEY_UPLOAD_SEQ = "logger_upload_seq"
    private const val KEY_EXPORT_SEQ = "logger_export_seq"

    private const val LOG_DIR = "logs"
    private const val LOG_FILE_NAME = "familyhub_device.log"
    private const val MAX_LOG_BYTES = 400_000L
    private const val TRIM_KEEP_BYTES = 200_000
    private const val MAX_WEBHOOK_BUFFER = 200
    private const val WEBHOOK_DEBOUNCE_MS = 2_000L
    private const val WEBHOOK_RETRY_INTERVAL_MS = 15_000L

    private val db by lazy { FirebaseFirestore.getInstance() }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val fileDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var defaultPhone: String = ""

    @Volatile
    private var webhookUrl: String = ""

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var metaPrefs: SharedPreferences? = null

    @Volatile
    private var deviceId: String = "UNINIT"

    private val logSeq = AtomicLong(0L)
    private val uploadSeq = AtomicLong(0L)
    private val exportSeq = AtomicLong(0L)

    private val fileLock = Any()
    private val webhookLock = Any()
    private val webhookBuffer = mutableListOf<Map<String, Any?>>()
    private var debounceFlushJob: Job? = null

    init {
        scope.launch {
            while (true) {
                delay(WEBHOOK_RETRY_INTERVAL_MS)
                flushWebhookIfConfigured()
            }
        }
    }

    fun init(context: Context) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        metaPrefs = prefs
        val storedDeviceId = prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().replace("-", "").take(8).uppercase().also {
                prefs.edit().putString(KEY_DEVICE_ID, it).apply()
            }
        deviceId = normalizeDeviceId(storedDeviceId)
        logSeq.set(prefs.getLong(KEY_LOG_SEQ, 0L))
        uploadSeq.set(prefs.getLong(KEY_UPLOAD_SEQ, 0L))
        exportSeq.set(prefs.getLong(KEY_EXPORT_SEQ, 0L))

        synchronized(fileLock) {
            val dir = File(appCtx.filesDir, LOG_DIR)
            if (!dir.exists()) dir.mkdirs()
            logFile = File(dir, LOG_FILE_NAME)
        }
    }

    fun setCurrentPhone(phone: String) {
        defaultPhone = CloudUser.normalizePhone(phone)
    }

    fun setDeviceId(installId: String) {
        val normalized = normalizeDeviceId(installId)
        if (normalized.isNotBlank() && normalized != deviceId) {
            deviceId = normalized
            metaPrefs?.edit()?.putString(KEY_DEVICE_ID, normalized)?.apply()
        }
    }

    fun setWebhookUrl(url: String) {
        val trimmed = url.trim()
        val changed = trimmed != webhookUrl
        webhookUrl = trimmed
        if (changed && trimmed.isNotBlank()) {
            scope.launch { flushWebhookIfConfigured() }
        }
    }

    fun getDeviceId(): String = deviceId

    fun getDeviceModelLabel(): String {
        val mfg = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        val combined = listOf(mfg, model).filter { it.isNotBlank() }.distinct().joinToString(" ")
        return combined.ifBlank { "Android Device" }
    }

    fun getVersionTag(): String = formatVersionTag(BuildConfig.VERSION_NAME)

    fun log(
        phone: String = defaultPhone,
        tag: String,
        message: String,
        level: String = "INFO",
        details: Map<String, Any?> = emptyMap(),
        throwable: Throwable? = null
    ) {
        val resolvedPhone = CloudUser.normalizePhone(phone.ifBlank { defaultPhone })
        val now = System.currentTimeMillis()
        val timeFormatted = synchronized(dateFormat) { dateFormat.format(Date(now)) }
        val upperLevel = level.uppercase()
        val seq = nextLogSequence()
        val versionTag = getVersionTag()
        val currentDeviceId = deviceId
        val modelLabel = getDeviceModelLabel()
        val shortDeviceTag = buildDeviceTag(modelLabel, currentDeviceId)

        when (upperLevel) {
            "WARN" -> Log.w("FamilyHub-$tag", "[$shortDeviceTag/$resolvedPhone] $message", throwable)
            "ERROR", "CRASH" -> Log.e("FamilyHub-$tag", "[$shortDeviceTag/$resolvedPhone] $message", throwable)
            else -> Log.d("FamilyHub-$tag", "[$shortDeviceTag/$resolvedPhone] $message")
        }

        val stackSuffix = if (throwable != null) {
            "\n  EXCEPTION: ${throwable.javaClass.name}: ${throwable.message}\n${Log.getStackTraceString(throwable).trimEnd()}"
        } else ""
        val line = buildLogLine(
            timeFormatted = timeFormatted,
            seq = seq,
            level = upperLevel,
            versionTag = versionTag,
            deviceTag = shortDeviceTag,
            tag = tag,
            phone = resolvedPhone,
            message = message,
            details = details,
            exceptionSuffix = stackSuffix
        )

        scope.launch {
            appendToLocalFile(line)
            if (webhookUrl.isNotBlank()) {
                val entry = mutableMapOf<String, Any?>(
                    "seq" to seq,
                    "versionTag" to versionTag,
                    "versionCode" to BuildConfig.VERSION_CODE,
                    "deviceId" to currentDeviceId,
                    "device" to "$modelLabel (SDK ${Build.VERSION.SDK_INT})",
                    "phone" to resolvedPhone,
                    "timestamp" to now,
                    "time" to timeFormatted,
                    "level" to upperLevel,
                    "tag" to tag,
                    "message" to message
                )
                if (details.isNotEmpty()) entry["details"] = JSONObject(details).toString()
                if (throwable != null) {
                    entry["exception"] = "${throwable.javaClass.name}: ${throwable.message}"
                }
                var immediate = false
                synchronized(webhookLock) {
                    if (webhookBuffer.size >= MAX_WEBHOOK_BUFFER) webhookBuffer.removeAt(0)
                    webhookBuffer.add(entry)
                    if (upperLevel == "ERROR" || upperLevel == "WARN" || upperLevel == "CRASH" || webhookBuffer.size >= 10) {
                        immediate = true
                    }
                }
                if (immediate) {
                    debounceFlushJob?.cancel()
                    flushWebhookIfConfigured()
                } else {
                    scheduleDebouncedFlush()
                }
            }
        }
    }

    private fun scheduleDebouncedFlush() {
        synchronized(webhookLock) {
            debounceFlushJob?.cancel()
            debounceFlushJob = scope.launch {
                delay(WEBHOOK_DEBOUNCE_MS)
                flushWebhookIfConfigured()
            }
        }
    }

    private fun nextLogSequence(): Long {
        val next = logSeq.incrementAndGet()
        if (next % 5L == 0L) {
            metaPrefs?.edit()?.putLong(KEY_LOG_SEQ, next)?.apply()
        }
        return next
    }

    private fun nextUploadSequence(): Long {
        val next = uploadSeq.incrementAndGet()
        metaPrefs?.edit()?.putLong(KEY_UPLOAD_SEQ, next)?.apply()
        return next
    }

    fun nextExportSequence(): Long {
        val next = exportSeq.incrementAndGet()
        metaPrefs?.edit()?.putLong(KEY_EXPORT_SEQ, next)?.apply()
        return next
    }

    fun nextDriveExportFilename(phone: String): String {
        val ts = synchronized(fileDateFormat) { fileDateFormat.format(Date()) }
        val seq = nextExportSequence()
        return buildExportFilename(
            versionTag = getVersionTag(),
            phone = phone,
            deviceId = deviceId,
            exportSeq = seq,
            timestampSuffix = ts
        )
    }

    private fun appendToLocalFile(text: String) {
        val file = logFile ?: return
        synchronized(fileLock) {
            try {
                file.appendText(text)
                if (file.length() > MAX_LOG_BYTES) {
                    val bytes = file.readBytes()
                    val start = (bytes.size - TRIM_KEEP_BYTES).coerceAtLeast(0)
                    val trimmed = String(bytes, start, bytes.size - start, Charsets.UTF_8)
                    val firstNewline = trimmed.indexOf('\n')
                    val clean = if (firstNewline >= 0) trimmed.substring(firstNewline + 1) else trimmed
                    file.writeText("--- Log rotated (${getVersionTag()} / $deviceId) at ${Date()} ---\n$clean")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed writing local log: ${e.message}")
            }
        }
    }

    private fun flushWebhookIfConfigured() {
        val targetUrl = webhookUrl
        if (targetUrl.isBlank()) return
        val batch = synchronized(webhookLock) {
            if (webhookBuffer.isEmpty()) return
            webhookBuffer.toList().also { webhookBuffer.clear() }
        }
        val currentUploadSeq = nextUploadSequence()
        try {
            val payload = JSONObject().apply {
                put("versionTag", getVersionTag())
                put("versionCode", BuildConfig.VERSION_CODE)
                put("uploadSeq", currentUploadSeq)
                put("deviceId", deviceId)
                put("device", "${getDeviceModelLabel()} (Android ${Build.VERSION.RELEASE})")
                put("phone", defaultPhone)
                put("entries", JSONArray(batch.map { JSONObject(it) }))
            }.toString()
            val req = Request.Builder()
                .url(targetUrl)
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code >= 400) {
                    Log.w(TAG, "Webhook upload #$currentUploadSeq HTTP ${resp.code}, re-queuing ${batch.size} entries")
                    requeueFailedBatch(batch)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Webhook upload #$currentUploadSeq failed: ${e.message}, re-queuing ${batch.size} entries")
            requeueFailedBatch(batch)
        }
    }

    private fun requeueFailedBatch(batch: List<Map<String, Any?>>) {
        synchronized(webhookLock) {
            val combined = (batch + webhookBuffer)
            webhookBuffer.clear()
            val trimmed = if (combined.size > MAX_WEBHOOK_BUFFER) combined.takeLast(MAX_WEBHOOK_BUFFER) else combined
            webhookBuffer.addAll(trimmed)
        }
    }

    suspend fun readRecentLogs(maxLines: Int = 200): String = withContext(Dispatchers.IO) {
        val file = logFile ?: return@withContext "No log file initialized."
        synchronized(fileLock) {
            if (!file.exists() || file.length() == 0L) return@withContext "No logs recorded yet."
            runCatching {
                val lines = file.readLines()
                if (lines.size <= maxLines) lines.joinToString("\n")
                else lines.takeLast(maxLines).joinToString("\n")
            }.getOrElse { "Unable to read logs: ${it.message}" }
        }
    }

    suspend fun getFullLogText(phone: String = defaultPhone): String = withContext(Dispatchers.IO) {
        val file = logFile ?: return@withContext ""
        val body = synchronized(fileLock) {
            if (!file.exists()) "" else runCatching { file.readText() }.getOrDefault("")
        }
        val header = buildExportHeader(
            versionTag = getVersionTag(),
            versionCode = BuildConfig.VERSION_CODE,
            deviceId = deviceId,
            deviceModel = getDeviceModelLabel(),
            phone = CloudUser.normalizePhone(phone.ifBlank { defaultPhone }),
            generatedAt = synchronized(dateFormat) { dateFormat.format(Date()) }
        )
        if (body.isBlank()) "$header\nNo log entries recorded yet.\n" else "$header\n$body"
    }

    suspend fun clearLogs() = withContext(Dispatchers.IO) {
        val file = logFile ?: return@withContext
        synchronized(fileLock) {
            runCatching { file.writeText("") }
        }
    }

    fun action(
        phone: String = defaultPhone,
        tag: String,
        actionName: String,
        details: Map<String, Any?> = emptyMap()
    ) {
        log(
            phone = phone,
            tag = tag,
            message = "ACTION: $actionName",
            level = "ACTION",
            details = details
        )
    }

    fun info(phone: String = defaultPhone, tag: String, message: String, details: Map<String, Any?> = emptyMap()) {
        log(phone, tag, message, "INFO", details)
    }

    fun warn(phone: String = defaultPhone, tag: String, message: String, details: Map<String, Any?> = emptyMap()) {
        log(phone, tag, message, "WARN", details)
    }

    fun error(
        phone: String = defaultPhone,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        details: Map<String, Any?> = emptyMap()
    ) {
        log(phone, tag, message, "ERROR", details, throwable)
    }

    fun logCrash(throwable: Throwable, phone: String? = null) {
        val now = System.currentTimeMillis()
        val timeFormatted = synchronized(dateFormat) { dateFormat.format(Date(now)) }
        val stack = Log.getStackTraceString(throwable)
        val logId = "crash_${now}_${UUID.randomUUID().toString().take(6)}"
        val resolvedPhone = CloudUser.normalizePhone(phone ?: defaultPhone)
        val versionTag = getVersionTag()
        val shortDeviceTag = buildDeviceTag(getDeviceModelLabel(), deviceId)
        val seq = nextLogSequence()

        appendToLocalFile(
            buildLogLine(
                timeFormatted = timeFormatted,
                seq = seq,
                level = "CRASH",
                versionTag = versionTag,
                deviceTag = shortDeviceTag,
                tag = "FatalCrash",
                phone = resolvedPhone,
                message = throwable.message ?: throwable.javaClass.simpleName,
                details = emptyMap(),
                exceptionSuffix = "\n$stack"
            )
        )

        val data = mapOf(
            "logId" to logId,
            "seq" to seq,
            "versionTag" to versionTag,
            "versionCode" to BuildConfig.VERSION_CODE,
            "deviceId" to deviceId,
            "timestamp" to now,
            "time" to timeFormatted,
            "level" to "CRASH",
            "tag" to "FatalCrash",
            "message" to (throwable.message ?: throwable.javaClass.simpleName),
            "stackTrace" to stack,
            "device" to "${getDeviceModelLabel()} (Android ${Build.VERSION.RELEASE})",
            "phone" to resolvedPhone
        )

        scope.launch {
            try {
                withTimeout(5_000L) {
                    db.collection("crashes").document(logId).set(data).await()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to upload crash log", e)
            }
        }
    }

    // ── Pure testable formatting helpers ────────────────────────────────────────

    internal fun normalizeDeviceId(rawId: String): String =
        rawId.replace("-", "").trim().take(8).uppercase().ifBlank { "UNINIT" }

    internal fun formatVersionTag(versionName: String): String {
        val clean = versionName.trim().removePrefix("v").removePrefix("V")
        return if (clean.isBlank()) "v1.0.0" else "v$clean"
    }

    internal fun buildDeviceTag(deviceModel: String, deviceId: String): String {
        val safeModel = deviceModel.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
            .ifBlank { "Device" }
        val safeId = normalizeDeviceId(deviceId)
        return "$safeModel-$safeId"
    }

    internal fun buildLogLine(
        timeFormatted: String,
        seq: Long,
        level: String,
        versionTag: String,
        deviceTag: String,
        tag: String,
        phone: String,
        message: String,
        details: Map<String, Any?> = emptyMap(),
        exceptionSuffix: String = ""
    ): String {
        val detailSuffix = if (details.isNotEmpty()) " | $details" else ""
        val phonePart = phone.ifBlank { "unregistered" }
        return "$timeFormatted #$seq [$level] [$versionTag] [$deviceTag] [$tag] ($phonePart) $message$detailSuffix$exceptionSuffix\n"
    }

    internal fun buildExportFilename(
        versionTag: String,
        phone: String,
        deviceId: String,
        exportSeq: Long,
        timestampSuffix: String
    ): String {
        val safeVersion = formatVersionTag(versionTag)
        val phoneDigits = phone.filter { it.isDigit() }.takeLast(10).ifBlank { "unreg" }
        val safeDevice = normalizeDeviceId(deviceId)
        val paddedSeq = exportSeq.coerceAtLeast(1L).toString().padStart(4, '0')
        return "familyhub_${safeVersion}_logs_${phoneDigits}_${safeDevice}_up${paddedSeq}_${timestampSuffix}.txt"
    }

    internal fun buildExportHeader(
        versionTag: String,
        versionCode: Int,
        deviceId: String,
        deviceModel: String,
        phone: String,
        generatedAt: String
    ): String = buildString {
        appendLine("=== FamilyHub Diagnostic Log Export ===")
        appendLine("Version: $versionTag (build $versionCode)")
        appendLine("Device ID: ${normalizeDeviceId(deviceId)}")
        appendLine("Device Model: $deviceModel")
        appendLine("Phone: ${phone.ifBlank { "unregistered" }}")
        appendLine("Generated At: $generatedAt")
        appendLine("=======================================")
    }
}
