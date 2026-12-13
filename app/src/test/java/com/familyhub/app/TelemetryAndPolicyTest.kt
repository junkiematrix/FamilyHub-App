package com.familyhub.app

import android.media.AudioManager
import com.familyhub.app.data.model.CloudUser
import com.familyhub.app.data.model.SoundMode
import com.familyhub.app.data.remote.RemoteLogger
import com.familyhub.app.domain.LocationLifecycle
import com.familyhub.app.repository.AppUpdateRepository
import com.familyhub.app.repository.TelemetryRepository
import org.junit.Assert.*
import org.junit.Test

class TelemetryAndPolicyTest {

    @Test
    fun `sound mode treats RINGER_MODE_SILENT as SILENT even if cached volume is nonzero`() {
        val data = TelemetryRepository.evaluateSoundMode(
            ringerMode = AudioManager.RINGER_MODE_SILENT,
            volume = 5,
            maxVolume = 7,
            isDnd = false
        )
        assertEquals(SoundMode.SILENT, data.mode)
    }

    @Test
    fun `sound mode treats volume 0 in normal mode as SILENT`() {
        val data = TelemetryRepository.evaluateSoundMode(
            ringerMode = AudioManager.RINGER_MODE_NORMAL,
            volume = 0,
            maxVolume = 7,
            isDnd = false
        )
        assertEquals(SoundMode.SILENT, data.mode)
    }

    @Test
    fun `sound mode treats active DND as SILENT`() {
        val data = TelemetryRepository.evaluateSoundMode(
            ringerMode = AudioManager.RINGER_MODE_NORMAL,
            volume = 6,
            maxVolume = 7,
            isDnd = true
        )
        assertEquals(SoundMode.SILENT, data.mode)
        assertTrue(data.doNotDisturb)
    }

    @Test
    fun `sound mode reports VIBRATE accurately`() {
        val data = TelemetryRepository.evaluateSoundMode(
            ringerMode = AudioManager.RINGER_MODE_VIBRATE,
            volume = 0,
            maxVolume = 7,
            isDnd = false
        )
        assertEquals(SoundMode.VIBRATE, data.mode)
    }

    @Test
    fun `sound mode reports RINGER when audible and not in DND`() {
        val data = TelemetryRepository.evaluateSoundMode(
            ringerMode = AudioManager.RINGER_MODE_NORMAL,
            volume = 4,
            maxVolume = 7,
            isDnd = false
        )
        assertEquals(SoundMode.RINGER, data.mode)
        assertEquals(4, data.volume)
        assertEquals(7, data.maxVolume)
    }

    @Test
    fun `device lock state is unlocked only when screen on and no keyguard or device lock`() {
        assertFalse(TelemetryRepository.evaluateDeviceLockState(isScreenOn = true, isKeyguardLocked = false, isDeviceLocked = false))
        assertTrue(TelemetryRepository.evaluateDeviceLockState(isScreenOn = false, isKeyguardLocked = false, isDeviceLocked = false))
        assertTrue(TelemetryRepository.evaluateDeviceLockState(isScreenOn = true, isKeyguardLocked = true, isDeviceLocked = false))
        assertTrue(TelemetryRepository.evaluateDeviceLockState(isScreenOn = true, isKeyguardLocked = false, isDeviceLocked = true))
    }

    @Test
    fun `streaming policy pauses GPS when watcher leaves or heartbeat expires`() {
        val paired = setOf("8111854510")
        val now = 100_000L

        // Active heartbeat + Until Stopped (expiresAt == 0L)
        assertTrue(
            LocationLifecycle.shouldStreamLiveLocation(
                pairedMembers = paired,
                watchers = mapOf("8111854510" to now - 10_000L),
                now = now,
                shareExpiresAt = 0L
            )
        )

        // Watcher left dashboard (heartbeat cleared to 0L) -> GPS pauses
        assertFalse(
            LocationLifecycle.shouldStreamLiveLocation(
                pairedMembers = paired,
                watchers = mapOf("8111854510" to 0L),
                now = now,
                shareExpiresAt = 0L
            )
        )

        // Heartbeat stale (> 75s) -> GPS pauses
        assertFalse(
            LocationLifecycle.shouldStreamLiveLocation(
                pairedMembers = paired,
                watchers = mapOf("8111854510" to now - 80_000L),
                now = now,
                shareExpiresAt = 0L
            )
        )

        // Fixed time limit expired -> GPS pauses even if watcher is viewing
        assertFalse(
            LocationLifecycle.shouldStreamLiveLocation(
                pairedMembers = paired,
                watchers = mapOf("8111854510" to now - 5_000L),
                now = now,
                shareExpiresAt = now - 1_000L
            )
        )

        // Unpaired (stopped in Settings) -> GPS stops immediately
        assertFalse(
            LocationLifecycle.shouldStreamLiveLocation(
                pairedMembers = emptySet(),
                watchers = mapOf("8111854510" to now - 5_000L),
                now = now,
                shareExpiresAt = 0L
            )
        )
    }

    @Test
    fun `phone normalization strips formatting and keeps last 10 digits`() {
        assertEquals("8547871929", CloudUser.normalizePhone("+91 85478-71929"))
        assertEquals("8111854510", CloudUser.normalizePhone("8111854510"))
    }

    @Test
    fun `logger formats device-specific versioned lines and incremental export filenames`() {
        val deviceTag = RemoteLogger.buildDeviceTag("Google Pixel 8", "a3f91c02-9999-4444")
        assertEquals("Google_Pixel_8-A3F91C02", deviceTag)

        val line = RemoteLogger.buildLogLine(
            timeFormatted = "2026-12-13 08:10:00.000",
            seq = 7L,
            level = "ACTION",
            versionTag = "v1.0.1",
            deviceTag = deviceTag,
            tag = "Sync",
            phone = "8547871929",
            message = "ACTION: PairCompleted"
        )
        assertTrue(line.contains("#7 [ACTION] [v1.0.1] [Google_Pixel_8-A3F91C02] [Sync] (8547871929)"))

        val f1 = RemoteLogger.buildExportFilename("1.0.1", "+91 85478-71929", "a3f91c02", 1L, "20261213_081000")
        val f2 = RemoteLogger.buildExportFilename("v1.0.1", "+91 85478-71929", "a3f91c02", 2L, "20261213_081005")
        assertEquals("familyhub_v1.0.1_logs_8547871929_A3F91C02_up0001_20261213_081000.txt", f1)
        assertEquals("familyhub_v1.0.1_logs_8547871929_A3F91C02_up0002_20261213_081005.txt", f2)
    }

    @Test
    fun `updater compares semantic versions and parses GitHub release APK metadata`() {
        assertTrue(AppUpdateRepository.isRemoteVersionNewer("v1.0.3", "1.0.2"))
        assertTrue(AppUpdateRepository.isRemoteVersionNewer("1.1.0", "v1.0.9"))
        assertTrue(AppUpdateRepository.isRemoteVersionNewer("v2.0.0", "1.9.9"))
        assertFalse(AppUpdateRepository.isRemoteVersionNewer("v1.0.2", "1.0.2"))
        assertFalse(AppUpdateRepository.isRemoteVersionNewer("v1.0.1", "1.0.2"))

        assertEquals(
            "junkiematrix" to "FamilyHub-App",
            AppUpdateRepository.parseGitHubRepo("https://github.com/junkiematrix/FamilyHub-App/releases/download/v1.0.2/FamilyHub-v1.0.2.apk")
        )
        assertEquals(
            "v1.0.3",
            AppUpdateRepository.parseTagFromRedirectUrl("https://github.com/junkiematrix/FamilyHub-App/releases/tag/v1.0.3")
        )

        val json = """
            {
              "tag_name": "v1.0.3",
              "body": "Bug fixes",
              "assets": [
                {"name": "checksums.txt", "browser_download_url": "https://example.com/checksums.txt", "size": 128},
                {"name": "FamilyHub-v1.0.3.apk", "browser_download_url": "https://github.com/junkiematrix/FamilyHub-App/releases/download/v1.0.3/FamilyHub-v1.0.3.apk", "size": 24000000}
              ]
            }
        """.trimIndent()
        val parsed = AppUpdateRepository.parseReleaseJson(json, "junkiematrix", "FamilyHub-App")
        assertNotNull(parsed)
        assertEquals("v1.0.3", parsed!!.tagName)
        assertEquals("FamilyHub-v1.0.3.apk", parsed.assetName)
        assertEquals(24_000_000L, parsed.assetSizeBytes)
        assertEquals("https://github.com/junkiematrix/FamilyHub-App/releases/download/v1.0.3/FamilyHub-v1.0.3.apk", parsed.downloadUrl)
    }
}
