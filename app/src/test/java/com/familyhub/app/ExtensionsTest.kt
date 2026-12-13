package com.familyhub.app

import com.familyhub.app.util.Constants
import com.familyhub.app.util.accelerationMagnitude
import com.familyhub.app.util.toCountdownString
import com.familyhub.app.util.wmoCodeToCondition
import com.familyhub.app.data.model.WeatherCondition
import com.familyhub.app.util.toRelativeTimeString
import org.junit.Assert.*
import org.junit.Test

/**
 * Test 1 / Test 3 / Test 4: Pure unit tests for utility functions.
 * These run on the JVM without Android framework — fast and reliable.
 */
class ExtensionsTest {

    // ── Test 1: Timer countdown formatting ───────────────────────────────────

    @Test
    fun `countdown 5 minutes formats correctly`() {
        val fiveMinMs = 5 * 60 * 1000L
        assertEquals("5:00", fiveMinMs.toCountdownString())
    }

    @Test
    fun `countdown 30 seconds formats correctly`() {
        assertEquals("0:30", 30_000L.toCountdownString())
    }

    @Test
    fun `countdown zero formats to 0_00`() {
        assertEquals("0:00", 0L.toCountdownString())
    }

    @Test
    fun `countdown 2 minutes formats correctly`() {
        assertEquals("2:00", (2 * 60 * 1000L).toCountdownString())
    }

    @Test
    fun `countdown 15 minutes formats correctly`() {
        assertEquals("15:00", (15 * 60 * 1000L).toCountdownString())
    }

    @Test
    fun `countdown 30 minutes formats correctly`() {
        assertEquals("30:00", (30 * 60 * 1000L).toCountdownString())
    }

    // ── Test 3: G-force threshold validation ──────────────────────────────────

    @Test
    fun `gravity at rest measures approximately 1g`() {
        // Device lying flat: only Z has gravity component (9.81 m/s^2)
        val gForce = accelerationMagnitude(0f, 0f, 9.81f)
        assertEquals(1.0f, gForce, 0.02f)
    }

    @Test
    fun `3g impact exceeds fall detection threshold`() {
        // 3g = 3 * 9.81 = 29.43 m/s^2 on one axis
        val gForce = accelerationMagnitude(0f, 0f, 29.43f)
        assertTrue(
            "Expected gForce > ${Constants.FALL_G_THRESHOLD}g, got $gForce",
            gForce > Constants.FALL_G_THRESHOLD
        )
    }

    @Test
    fun `normal walking acceleration is below fall threshold`() {
        // Typical walking peak: ~1.5g
        val walkingG = accelerationMagnitude(0f, 5f, 10f) // approx 1.3g
        // Should not trigger fall detection  
        assertTrue("Walking ($walkingG g) should be below 2.5g", walkingG < Constants.FALL_G_THRESHOLD)
    }

    @Test
    fun `combined 3-axis impact correctly computes vector magnitude`() {
        // Equal force across X,Y,Z — pythagoras: sqrt(3) * component / 9.81
        val component = 15f
        val expected = Math.sqrt((3 * component * component).toDouble()).toFloat() / 9.81f
        val actual = accelerationMagnitude(component, component, component)
        assertEquals(expected, actual, 0.01f)
    }

    // ── Weather code mapping ──────────────────────────────────────────────────

    @Test
    fun `WMO code 0 maps to CLEAR`() {
        assertEquals(WeatherCondition.CLEAR, wmoCodeToCondition(0))
    }

    @Test
    fun `WMO code 95 maps to STORMY`() {
        assertEquals(WeatherCondition.STORMY, wmoCodeToCondition(95))
    }

    @Test
    fun `WMO code 61 maps to RAINY`() {
        assertEquals(WeatherCondition.RAINY, wmoCodeToCondition(61))
    }

    @Test
    fun `WMO code 71 maps to SNOWY`() {
        assertEquals(WeatherCondition.SNOWY, wmoCodeToCondition(71))
    }

    @Test
    fun `WMO code 2 maps to PARTLY_CLOUDY`() {
        assertEquals(WeatherCondition.PARTLY_CLOUDY, wmoCodeToCondition(2))
    }

    @Test
    fun `WMO code 45 maps to FOGGY`() {
        assertEquals(WeatherCondition.FOGGY, wmoCodeToCondition(45))
    }

    // ── Test 4: Typography/Timer display sanity ───────────────────────────────

    @Test
    fun `all four timer durations produce valid countdown strings`() {
        val durations = listOf(2, 5, 15, 30)
        durations.forEach { mins ->
            val ms = mins * 60 * 1000L
            val str = ms.toCountdownString()
            assertTrue("Duration $mins min gave invalid string: $str",
                str.matches(Regex("\\d+:\\d{2}")))
        }
    }

    @Test
    fun `relative time just now for sub-minute timestamps`() {
        val ts = System.currentTimeMillis() - 30_000L  // 30s ago
        assertEquals("Just now", ts.toRelativeTimeString())
    }

    @Test
    fun `location lifecycle stops after fixed duration and stays active until stopped`() {
        var now = 1_000L
        val lifecycle = com.familyhub.app.domain.LocationLifecycle { now }

        lifecycle.approve(5)
        assertTrue(lifecycle.isPolling)
        now += 5 * 60_000L
        lifecycle.onClock()
        assertFalse(lifecycle.isPolling)

        lifecycle.approve(-1)
        assertTrue(lifecycle.isPolling)
        now += 24 * 60 * 60_000L
        lifecycle.onClock()
        assertTrue(lifecycle.isPolling)
    }
}
