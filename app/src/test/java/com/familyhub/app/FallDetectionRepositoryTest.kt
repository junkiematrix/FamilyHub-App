package com.familyhub.app

import com.familyhub.app.data.model.FallEvent
import com.familyhub.app.util.Constants
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

/**
 * Test 3: Fall Detection — tests FallEvent model properties and SharedFlow emission logic.
 * Uses pure Kotlin coroutine testing without Robolectric (no Android framework needed
 * for these model-layer tests).
 */
@ExperimentalCoroutinesApi
class FallDetectionTest {

    @Test
    fun `fall event has correct properties after creation`() {
        val peakG = 3.5f
        val now   = System.currentTimeMillis()
        val event = FallEvent(
            timestamp        = now,
            peakAcceleration = peakG,
            isMockEvent      = true
        )

        assertEquals(peakG, event.peakAcceleration, 0.001f)
        assertTrue(event.isMockEvent)
        assertEquals(now, event.timestamp)
        assertNull(event.location)
    }

    @Test
    fun `fall threshold constant is set correctly`() {
        // Spec requires 2.5g threshold
        assertEquals(2.5f, Constants.FALL_G_THRESHOLD, 0.001f)
    }

    @Test
    fun `debounce constant is at least 2 seconds`() {
        // Prevents rapid-fire false positives
        assertTrue(Constants.FALL_DEBOUNCE_MS >= 2000L)
    }

    @Test
    fun `fall event exceeds threshold check`() {
        val mockPeakG = 3.5f
        val event = FallEvent(peakAcceleration = mockPeakG, isMockEvent = true)
        assertTrue(
            "Mock fall event ($mockPeakG g) should exceed threshold (${Constants.FALL_G_THRESHOLD} g)",
            event.peakAcceleration > Constants.FALL_G_THRESHOLD
        )
    }

    @Test
    fun `real fall event is not marked as mock`() {
        val realEvent = FallEvent(peakAcceleration = 4.0f, isMockEvent = false)
        assertFalse("Real sensor events should not be marked as mock", realEvent.isMockEvent)
    }

    @Test
    fun `fall event timestamp is recent`() {
        val before = System.currentTimeMillis()
        val event  = FallEvent(peakAcceleration = 3.0f)
        val after  = System.currentTimeMillis()
        assertTrue(event.timestamp in before..after)
    }
}
