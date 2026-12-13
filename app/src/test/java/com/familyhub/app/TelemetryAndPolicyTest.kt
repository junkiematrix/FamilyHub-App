package com.familyhub.app

import android.media.AudioManager
import com.familyhub.app.data.model.CloudUser
import com.familyhub.app.data.model.SoundMode
import com.familyhub.app.domain.LocationLifecycle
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
}
