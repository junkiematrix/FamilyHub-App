package com.familyhub.app.domain

enum class FetchMode { ONE_SHOT }

/**
 * Telemetry is fetched only when a card or the master refresh button is pressed.
 * There is no long-lived subscription: [openStreams] stays at zero.
 */
class TelemetryGate {
    val fetches: MutableList<String> = mutableListOf()

    val openStreams: Int = 0

    fun recordOneShot(card: String): FetchMode {
        fetches += card
        return FetchMode.ONE_SHOT
    }
}
