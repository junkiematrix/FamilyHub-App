package com.familyhub.app.domain

import com.familyhub.app.util.Constants
import com.familyhub.app.util.accelerationMagnitude

enum class DashboardHighlight { NONE, ERROR_CONTAINER }

data class FallDecision(
    val triggered: Boolean,
    val peakG: Float,
    val highlight: DashboardHighlight,
    val pushNotification: Boolean
)

/**
 * Decides whether a single accelerometer sample is a fall/crash.
 * Debounced so a sustained spike does not spam alerts.
 */
class FallEvaluator(
    private val thresholdG: Float = Constants.FALL_G_THRESHOLD,
    private val debounceMs: Long = Constants.FALL_DEBOUNCE_MS
) {
    private var lastTriggerAt: Long = Long.MIN_VALUE

    fun onSample(x: Float, y: Float, z: Float, nowMs: Long): FallDecision {
        val g = accelerationMagnitude(x, y, z)
        val triggered = g > thresholdG && nowMs - lastTriggerAt >= debounceMs
        if (triggered) lastTriggerAt = nowMs
        return FallDecision(
            triggered = triggered,
            peakG = g,
            highlight = if (triggered) DashboardHighlight.ERROR_CONTAINER else DashboardHighlight.NONE,
            pushNotification = triggered
        )
    }

    /** Test/ADB injection path. Same highlight and notification contract as a real sample. */
    fun onInjectedPeak(peakG: Float, nowMs: Long): FallDecision {
        val triggered = peakG > thresholdG && nowMs - lastTriggerAt >= debounceMs
        if (triggered) lastTriggerAt = nowMs
        return FallDecision(
            triggered = triggered,
            peakG = peakG,
            highlight = if (triggered) DashboardHighlight.ERROR_CONTAINER else DashboardHighlight.NONE,
            pushNotification = triggered
        )
    }
}
