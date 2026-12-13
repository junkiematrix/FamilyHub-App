package com.familyhub.app.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.familyhub.app.BuildConfig
import com.familyhub.app.data.remote.RemoteLogger
import com.familyhub.app.util.ShareHelper
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class RemoteReleaseInfo(
    val tagName: String,
    val downloadUrl: String,
    val assetName: String,
    val assetSizeBytes: Long,
    val releaseNotes: String = ""
)

sealed class AppUpdateState {
    data object Idle : AppUpdateState()
    data object Checking : AppUpdateState()
    data class UpToDate(val currentVersion: String) : AppUpdateState()
    data class Downloading(
        val versionTag: String,
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : AppUpdateState()
    data class ReadyToInstall(
        val versionTag: String,
        val apkPath: String,
        val sizeBytes: Long,
        val releaseNotes: String = ""
    ) : AppUpdateState()
    data class Error(val message: String) : AppUpdateState()
}

enum class InstallerLaunchResult {
    LAUNCHED,
    NEEDS_UNKNOWN_SOURCES_PERMISSION,
    FAILED
}

class AppUpdateRepository(
    private val context: Context
) {
    companion object {
        private const val TAG = "AppUpdater"
        private const val DEFAULT_OWNER = "junkiematrix"
        private const val DEFAULT_REPO = "FamilyHub-App"
        private const val UPDATES_DIR = "updates"

        internal fun parseGitHubRepo(githubUrl: String): Pair<String, String> {
            val regex = Regex("""https?://github\.com/([^/\s]+)/([^/\s#?]+)""", RegexOption.IGNORE_CASE)
            val match = regex.find(githubUrl.trim())
            if (match != null) {
                val owner = match.groupValues[1]
                val repo = match.groupValues[2].removeSuffix(".git")
                if (owner.isNotBlank() && repo.isNotBlank()) return owner to repo
            }
            return DEFAULT_OWNER to DEFAULT_REPO
        }

        internal fun parseSemanticVersion(raw: String): List<Int> {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V")
                .substringBefore("-")
                .substringBefore("+")
            if (cleaned.isBlank()) return listOf(0)
            return cleaned.split(".")
                .mapNotNull { segment -> segment.takeWhile { it.isDigit() }.toIntOrNull() }
                .ifEmpty { listOf(0) }
        }

        internal fun isRemoteVersionNewer(remoteVersion: String, currentVersion: String): Boolean {
            val remote = parseSemanticVersion(remoteVersion)
            val current = parseSemanticVersion(currentVersion)
            val maxLen = maxOf(remote.size, current.size)
            for (i in 0 until maxLen) {
                val r = remote.getOrElse(i) { 0 }
                val c = current.getOrElse(i) { 0 }
                if (r > c) return true
                if (r < c) return false
            }
            return false
        }

        internal fun parseReleaseJson(jsonText: String, owner: String, repo: String): RemoteReleaseInfo? {
            return runCatching {
                val obj = JsonParser.parseString(jsonText).asJsonObject
                val tag = if (obj.has("tag_name") && !obj.get("tag_name").isJsonNull) {
                    obj.get("tag_name").asString.trim()
                } else ""
                if (tag.isBlank()) return null
                val notes = if (obj.has("body") && !obj.get("body").isJsonNull) {
                    obj.get("body").asString.trim()
                } else ""
                val assets = if (obj.has("assets") && obj.get("assets").isJsonArray) {
                    obj.getAsJsonArray("assets")
                } else null

                var chosenUrl = ""
                var chosenName = ""
                var chosenSize = 0L

                if (assets != null) {
                    for (el in assets) {
                        if (!el.isJsonObject) continue
                        val asset = el.asJsonObject
                        val name = if (asset.has("name") && !asset.get("name").isJsonNull) asset.get("name").asString else ""
                        val url = if (asset.has("browser_download_url") && !asset.get("browser_download_url").isJsonNull) {
                            asset.get("browser_download_url").asString
                        } else ""
                        if (name.endsWith(".apk", ignoreCase = true) && url.isNotBlank()) {
                            chosenName = name
                            chosenUrl = url
                            chosenSize = if (asset.has("size") && !asset.get("size").isJsonNull) asset.get("size").asLong else 0L
                            if (name.startsWith("FamilyHub", ignoreCase = true)) break
                        }
                    }
                }

                if (chosenUrl.isBlank()) {
                    val normalizedTag = if (tag.startsWith("v", ignoreCase = true)) tag else "v$tag"
                    chosenName = "FamilyHub-$normalizedTag.apk"
                    chosenUrl = "https://github.com/$owner/$repo/releases/download/$tag/$chosenName"
                }

                RemoteReleaseInfo(
                    tagName = tag,
                    downloadUrl = chosenUrl,
                    assetName = chosenName,
                    assetSizeBytes = chosenSize,
                    releaseNotes = notes
                )
            }.getOrNull()
        }

        internal fun parseTagFromRedirectUrl(finalUrl: String): String? {
            val marker = "/releases/tag/"
            val idx = finalUrl.indexOf(marker)
            if (idx < 0) return null
            val tag = finalUrl.substring(idx + marker.length)
                .substringBefore("?")
                .substringBefore("#")
                .trim('/')
            return tag.ifBlank { null }
        }
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val checkInProgress = AtomicBoolean(false)
    private val startupCheckDone = AtomicBoolean(false)

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val _updateState = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val updateState: StateFlow<AppUpdateState> = _updateState.asStateFlow()

    fun checkOnStartupIfNeeded(githubUrl: String = ShareHelper.DEFAULT_GITHUB_URL) {
        if (startupCheckDone.compareAndSet(false, true)) {
            checkForUpdates(githubUrl = githubUrl, autoDownload = true, userInitiated = false)
        }
    }

    fun checkForUpdates(
        githubUrl: String = ShareHelper.DEFAULT_GITHUB_URL,
        autoDownload: Boolean = true,
        userInitiated: Boolean = true
    ) {
        if (!checkInProgress.compareAndSet(false, true)) return
        val currentState = _updateState.value
        if (!userInitiated && currentState is AppUpdateState.ReadyToInstall) {
            checkInProgress.set(false)
            return
        }

        scope.launch {
            try {
                _updateState.value = AppUpdateState.Checking
                val (owner, repo) = parseGitHubRepo(githubUrl.ifBlank { ShareHelper.DEFAULT_GITHUB_URL })
                RemoteLogger.info(tag = TAG, message = "Checking GitHub releases for $owner/$repo (current v${BuildConfig.VERSION_NAME})")

                val release = fetchLatestRelease(owner, repo)
                if (release == null) {
                    val msg = "Unable to check GitHub releases right now."
                    RemoteLogger.warn(tag = TAG, message = msg)
                    _updateState.value = if (userInitiated) AppUpdateState.Error(msg) else AppUpdateState.Idle
                    return@launch
                }

                if (!isRemoteVersionNewer(release.tagName, BuildConfig.VERSION_NAME)) {
                    RemoteLogger.info(tag = TAG, message = "App is up to date (current=v${BuildConfig.VERSION_NAME}, latest=${release.tagName})")
                    _updateState.value = AppUpdateState.UpToDate("v${BuildConfig.VERSION_NAME}")
                    return@launch
                }

                RemoteLogger.action(
                    tag = TAG,
                    actionName = "UpdateAvailable",
                    details = mapOf(
                        "current" to "v${BuildConfig.VERSION_NAME}",
                        "latest" to release.tagName,
                        "url" to release.downloadUrl
                    )
                )

                if (autoDownload) {
                    downloadLatestApk(release)
                } else {
                    _updateState.value = AppUpdateState.Idle
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = "Update check failed: ${e.message ?: "network error"}"
                RemoteLogger.warn(tag = TAG, message = msg)
                _updateState.value = if (userInitiated) AppUpdateState.Error(msg) else AppUpdateState.Idle
            } finally {
                checkInProgress.set(false)
            }
        }
    }

    private fun fetchLatestRelease(owner: String, repo: String): RemoteReleaseInfo? {
        // 1. Primary: GitHub Releases REST API
        val apiUrl = "https://api.github.com/repos/$owner/$repo/releases/latest"
        runCatching {
            val req = Request.Builder()
                .url(apiUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "FamilyHub-Android/${BuildConfig.VERSION_NAME}")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val parsed = parseReleaseJson(body, owner, repo)
                    if (parsed != null) return parsed
                }
            }
        }

        // 2. Fallback: Follow /releases/latest HTTP redirect (avoids unauthenticated API rate limits)
        return runCatching {
            val req = Request.Builder()
                .url("https://github.com/$owner/$repo/releases/latest")
                .header("User-Agent", "FamilyHub-Android/${BuildConfig.VERSION_NAME}")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val finalUrl = resp.request.url.toString()
                val tag = parseTagFromRedirectUrl(finalUrl) ?: return@runCatching null
                val normalizedTag = if (tag.startsWith("v", ignoreCase = true)) tag else "v$tag"
                val assetName = "FamilyHub-$normalizedTag.apk"
                RemoteReleaseInfo(
                    tagName = tag,
                    downloadUrl = "https://github.com/$owner/$repo/releases/download/$tag/$assetName",
                    assetName = assetName,
                    assetSizeBytes = 0L
                )
            }
        }.getOrNull()
    }

    private fun downloadLatestApk(release: RemoteReleaseInfo) {
        val updatesDir = File(context.filesDir, UPDATES_DIR).apply { if (!exists()) mkdirs() }
        val safeName = release.assetName.ifBlank { "FamilyHub-${release.tagName}.apk" }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val finalFile = File(updatesDir, safeName)
        val tempFile = File(updatesDir, "$safeName.part")

        // Remove older cached APKs for other versions
        updatesDir.listFiles()?.forEach { file ->
            if (file.name != finalFile.name && file.name != tempFile.name) {
                runCatching { file.delete() }
            }
        }

        if (finalFile.exists() && finalFile.length() > 100_000L &&
            (release.assetSizeBytes <= 0L || finalFile.length() == release.assetSizeBytes)
        ) {
            RemoteLogger.info(tag = TAG, message = "Reusing already downloaded APK ${finalFile.name}")
            _updateState.value = AppUpdateState.ReadyToInstall(
                versionTag = release.tagName,
                apkPath = finalFile.absolutePath,
                sizeBytes = finalFile.length(),
                releaseNotes = release.releaseNotes
            )
            return
        }

        _updateState.value = AppUpdateState.Downloading(
            versionTag = release.tagName,
            progress = 0f,
            downloadedBytes = 0L,
            totalBytes = release.assetSizeBytes
        )

        val req = Request.Builder()
            .url(release.downloadUrl)
            .header("User-Agent", "FamilyHub-Android/${BuildConfig.VERSION_NAME}")
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val msg = "APK download failed (HTTP ${resp.code})"
                RemoteLogger.warn(tag = TAG, message = msg)
                _updateState.value = AppUpdateState.Error(msg)
                return
            }
            val body = resp.body ?: run {
                _updateState.value = AppUpdateState.Error("Empty APK download response")
                return
            }
            val totalBytes = if (body.contentLength() > 0L) body.contentLength() else release.assetSizeBytes
            var downloaded = 0L
            var lastEmitTime = 0L

            body.byteStream().use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmitTime >= 150L) {
                            lastEmitTime = now
                            val progress = if (totalBytes > 0L) {
                                (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.99f)
                            } else 0f
                            _updateState.value = AppUpdateState.Downloading(
                                versionTag = release.tagName,
                                progress = progress,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes
                            )
                        }
                    }
                    output.flush()
                }
            }

            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }

            RemoteLogger.action(
                tag = TAG,
                actionName = "UpdateApkDownloaded",
                details = mapOf("version" to release.tagName, "bytes" to finalFile.length())
            )
            _updateState.value = AppUpdateState.ReadyToInstall(
                versionTag = release.tagName,
                apkPath = finalFile.absolutePath,
                sizeBytes = finalFile.length(),
                releaseNotes = release.releaseNotes
            )
        }
    }

    fun launchApkInstaller(apkPath: String): InstallerLaunchResult {
        val file = File(apkPath)
        if (!file.exists()) {
            _updateState.value = AppUpdateState.Error("Downloaded APK not found. Tap Check for Updates again.")
            return InstallerLaunchResult.FAILED
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            return runCatching {
                val settingsIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(settingsIntent)
                RemoteLogger.action(tag = TAG, actionName = "RequestedUnknownSourcesPermission")
                InstallerLaunchResult.NEEDS_UNKNOWN_SOURCES_PERMISSION
            }.getOrElse {
                RemoteLogger.error(tag = TAG, message = "Failed opening unknown app sources settings", throwable = it)
                InstallerLaunchResult.FAILED
            }
        }

        return runCatching {
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(installIntent)
            RemoteLogger.action(tag = TAG, actionName = "LaunchedApkInstaller", details = mapOf("file" to file.name))
            InstallerLaunchResult.LAUNCHED
        }.getOrElse {
            RemoteLogger.error(tag = TAG, message = "Failed launching APK installer", throwable = it)
            _updateState.value = AppUpdateState.Error("Could not launch installer: ${it.message}")
            InstallerLaunchResult.FAILED
        }
    }
}
