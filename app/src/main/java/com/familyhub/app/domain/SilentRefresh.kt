package com.familyhub.app.domain

import com.familyhub.app.data.model.FcmCommand
import com.familyhub.app.util.Constants

/** Data-only payload. No notification block, and the screen stays off. */
fun silentLocationRefresh(
    requesterToken: String,
    durationMinutes: Int
): Map<String, String> = mapOf(
    Constants.FCM_KEY_CMD to FcmCommand.REQUEST_LOCATION,
    Constants.FCM_KEY_DURATION to durationMinutes.toString(),
    Constants.FCM_KEY_REQUESTER_TOKEN to requesterToken,
    "wakeScreen" to "false"
)
