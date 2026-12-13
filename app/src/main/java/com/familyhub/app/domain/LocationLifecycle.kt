package com.familyhub.app.domain

/**
 * Timer policy for live location sharing.
 *
 * Polling runs only until [endsAtMillis]. A refresh restarts the same window
 * and never counts as a screen wake on the receiver.
 */
class LocationLifecycle(
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    var isPolling: Boolean = false
        private set

    var receiverScreenWakes: Int = 0
        private set

    var pollTicks: Int = 0
        private set

    var endsAtMillis: Long = 0L
        private set

    fun approve(durationMinutes: Int) {
        if (durationMinutes < 0) {
            isPolling = true
            endsAtMillis = Long.MAX_VALUE
        } else {
            approveFor(durationMinutes * 60_000L)
        }
    }

    fun approveFor(durationMs: Long) {
        isPolling = durationMs > 0L
        endsAtMillis = if (durationMs == Long.MAX_VALUE) {
            Long.MAX_VALUE
        } else if (isPolling) {
            clock() + durationMs
        } else {
            clock()
        }
    }

    /** Advance the clock. Stops polling once the approved window has elapsed. */
    fun onClock() {
        if (isPolling && endsAtMillis != Long.MAX_VALUE && clock() >= endsAtMillis) {
            isPolling = false
        }
    }

    /**
     * One location interval. Returns false when the window is over so the
     * caller stops requesting GPS fixes.
     */
    fun onPollTick(): Boolean {
        onClock()
        if (!isPolling) return false
        pollTicks += 1
        return true
    }

    /** Silent restart of the previously approved duration. Does not wake the screen. */
    fun refresh(durationMinutes: Int) {
        approve(durationMinutes)
    }

    fun stop() {
        isPolling = false
    }

    companion object {
        fun shouldStreamLiveLocation(
            pairedMembers: Set<String>,
            watchers: Map<String, Long>,
            now: Long,
            shareExpiresAt: Long,
            timeoutMs: Long = 75_000L
        ): Boolean {
            if (pairedMembers.isEmpty()) return false
            val withinLimit = shareExpiresAt == 0L || now < shareExpiresAt
            if (!withinLimit) return false
            return pairedMembers.any { watcher ->
                val hb = watchers[watcher] ?: 0L
                hb > 0L && (now - hb) < timeoutMs
            }
        }
    }
}
