package com.familyhub.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.familyhub.app.data.local.AppPreferences
import com.familyhub.app.data.remote.RemoteLogger
import com.familyhub.app.repository.FallDetectionRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    @Inject lateinit var prefs: AppPreferences

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val profile = prefs.userProfile.first()
                if (profile.phone.isNotBlank()) {
                    RemoteLogger.action(profile.phone, "BootReceiver", "BootSyncRestart")
                    ReceiverForegroundService.startMonitoring(context)
                }
            } catch (e: Exception) {
                Log.w("BootReceiver", "Restart skipped", e)
            } finally {
                pending.finish()
            }
        }
    }
}

/** ADB hook: adb shell am broadcast -a com.familyhub.app.MOCK_FALL -p com.familyhub.app --ef peakG 3.5 */
@AndroidEntryPoint
class MockFallReceiver : BroadcastReceiver() {

    @Inject lateinit var fallRepo: FallDetectionRepository

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION) {
            val peakG = intent.getFloatExtra("peakG", 3.5f)
            Log.w("MockFallReceiver", "Mock fall injected at ${peakG}g")
            fallRepo.injectMockFall(peakG)
        }
    }

    companion object {
        const val ACTION = "com.familyhub.app.MOCK_FALL"
    }
}
