package com.familyhub.app.fcm

import android.util.Log
import com.familyhub.app.data.local.AppPreferences
import com.familyhub.app.data.remote.RemoteLogger
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class FamilyHubFcmService : FirebaseMessagingService() {

    @Inject lateinit var prefs: AppPreferences

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        serviceScope.launch {
            prefs.setOwnFcmToken(token)
            RemoteLogger.info(tag = TAG, message = "FCM token refreshed")
            Log.d(TAG, "FCM token refreshed")
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        RemoteLogger.info(tag = TAG, message = "FCM message received: ${message.data}")
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FamilyHubFcm"
    }
}
