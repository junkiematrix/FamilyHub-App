package com.familyhub.app.data.remote

import android.content.Context
import android.os.Build
import android.util.Log
import com.familyhub.app.data.model.CloudUser
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

/**
 * RemoteLogger records every user action, sync transition, and exception into a
 * local rolling log file (`filesDir/logs/familyhub_device.log`) so routine logging
 * uses ZERO Firebase Firestore write quota.
 *
 * Logs can be viewed in Settings, saved directly to Google Drive via Android's
 * system document saver, shared, or optionally mirrored to a free Google Apps Script
 * Drive/Sheet webhook. Fatal uncaught crashes are still mirrored to `crashes/`.
 */
object RemoteLogger {
    private const val TAG = "RemoteLogger"
    private const val LOG_DIR = "logs"
    private const val LOG_FILE_NAME = "familyhub_device.log"
    private const val MAX_LOG_BYTES = 400_000L
    private const val TRIM_KEEP_BYTES = 200_000
    private const val WEBHOOK_FLUSH_INTERVAL_MS = 20_000L

    private val db by lazy { FirebaseFirestore.getInstance() }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var defaultPhone: String = ""

    @Volatile
    private var webhookUrl: String = ""

    @Volatile
    private var logFile: File? = null

    private val fileLock = Any()
    private val webhookLock = Any()
    private val webhookBuffer = mutableListOf<Map<String, Any?>>()

    init {
        scope.launch {
            while (true) {
                delay(WEBHOOK_FLUSH_INTERVAL_MS)
                flushWebhookIfConfigured()
            }
        }
    }

    fun init(context: Context) {
        synchronized(fileLock) {
            val dir = File(context.applicationContext.filesDir, LOG_DIR)
            if (!dir.exists()) dir.mkdirs()
            logFile = File(dir, LOG_FILE_NAME)
        }
    }

    fun setCurrentPhone(phone: String) {
        defaultPhone = CloudUser.normalizePhone(phone)
    }

    fun setWebhookUrl(url: String) {
        webhookUrl = url.trim()
    }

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

        when (upperLevel) {
            "WARN" -> Log.w("FamilyHub-$tag", "[$resolvedPhone] $message", throwable)
            "ERROR", "CRASH" -> Log.e("FamilyHub-$tag", "[$resolvedPhone] $message", throwable)
            else -> Log.d("FamilyHub-$tag", "[$resolvedPhone] $message")
        }

        val detailSuffix = if (details.isNotEmpty()) " | $details" else ""
        val exSuffix = if (throwable != null) {
            "\n  EXCEPTION: ${throwable.javaClass.name}: ${throwable.message}\n${Log.getStackTraceString(throwable).trimEnd()}"
        } else ""
        val line = "$timeFormatted [$upperLevel] [$tag] ($resolvedPhone) $message$detailSuffix$exSuffix\n"

        scope.launch {
            appendToLocalFile(line)
            if (webhookUrl.isNotBlank()) {
                val entry = mutableMapOf<String, Any?>(
                    "phone" to resolvedPhone,
                    "timestamp" to now,
                    "time" to timeFormatted,
                    "level" to upperLevel,
                    "tag" to tag,
                    "message" to message,
                    "device" to "${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})"
                )
                if (details.isNotEmpty()) entry["details"] = details
                if (throwable != null) {
                    entry["exception"] = "${throwable.javaClass.name}: ${throwable.message}"
                }
                var flushNow = false
                synchronized(webhookLock) {
                    if (webhookBuffer.size >= 100) webhookBuffer.removeAt(0)
                    webhookBuffer.add(entry)
                    if (upperLevel == "ERROR" || webhookBuffer.size >= 15) flushNow = true
                }
                if (flushNow) flushWebhookIfConfigured()
            }
        }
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
                    file.writeText("--- Log rotated at ${Date()} ---\n$clean")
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
        try {
            val payload = JSONObject().apply {
                put("device", "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                put("phone", defaultPhone)
                put("entries", JSONArray(batch.map { JSONObject(it) }))
            }.toString()
            val req = Request.Builder()
                .url(targetUrl)
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Webhook log upload HTTP ${resp.code}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Webhook log upload failed: ${e.message}")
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

    suspend fun getFullLogText(): String = withContext(Dispatchers.IO) {
        val file = logFile ?: return@withContext ""
        synchronized(fileLock) {
            if (!file.exists()) "" else runCatching { file.readText() }.getOrDefault("")
        }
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

        appendToLocalFile("$timeFormatted [CRASH] [FatalCrash] ($resolvedPhone) ${throwable.message}\n$stack\n")

        val data = mapOf(
            "logId" to logId,
            "timestamp" to now,
            "time" to timeFormatted,
            "level" to "CRASH",
            "tag" to "FatalCrash",
            "message" to (throwable.message ?: throwable.javaClass.simpleName),
            "stackTrace" to stack,
            "device" to "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})",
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
}
