package com.familyhub.app.util

object Constants {
    // FCM topic/data keys
    const val FCM_KEY_CMD           = "cmd"
    const val FCM_KEY_DATA          = "data"
    const val FCM_KEY_PAIRING_CODE  = "pairingCode"
    const val FCM_KEY_DURATION      = "durationMinutes"
    const val FCM_KEY_REQUESTER_TOKEN = "requesterToken"
    const val FCM_KEY_RECEIVER_TOKEN  = "receiverToken"
    const val FCM_KEY_FIELDS          = "fields"

    // Fall detection thresholds
    const val FALL_G_THRESHOLD      = 2.5f   // g-force above which fall is triggered
    const val FALL_DEBOUNCE_MS      = 3000L  // cooldown between fall events

    // Location
    const val LOCATION_INTERVAL_MS = 15_000L // 15s polling interval
    const val LOCATION_FASTEST_MS  = 10_000L

    // Weather API
    const val OPEN_METEO_BASE_URL   = "https://api.open-meteo.com/"

    // Activity display strings
    const val SPEED_THRESHOLD_WALK  = 1.5f  // m/s
    const val SPEED_THRESHOLD_DRIVE = 8.0f  // m/s

    // Pairing
    const val PAIRING_CODE_LENGTH   = 6

    // SharedPrefs / DataStore
    const val PREFS_NAME            = "family_hub_prefs"
}
