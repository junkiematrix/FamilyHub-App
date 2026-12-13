package com.familyhub.app.domain

/**
 * Material 3 Expressive tokens used by the Compose theme.
 * Kept as plain constants so the UI contract can be tested on the JVM.
 */
object ExpressiveSpec {
    const val CARD_CORNER_DP = 28
    const val BUTTON_CORNER_DP = 16
    const val MAP_CORNER_DP = 24
    const val CARD_ELEVATION_DP = 6
    const val DISPLAY_LARGE_SP = 57
    const val HEADLINE_LARGE_SP = 32
    const val TITLE_LARGE_SP = 22

    /** Material 3 light error container — the fall-alert wash. */
    const val ERROR_CONTAINER_ARGB = 0xFFF9DEDC.toInt()
    const val PRIMARY_ARGB = 0xFF4A3AFF.toInt()
}
