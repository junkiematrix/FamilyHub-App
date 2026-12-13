package com.familyhub.app.fcm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat

/** Local broadcast helper to route fall events into the active UI without FCM round-trip. */
object FallEventBroadcaster {

    const val ACTION_FALL_EVENT = "com.familyhub.app.LOCAL_FALL_EVENT"
    const val EXTRA_PEAK_G      = "peak_g"

    fun broadcast(context: Context, peakG: Float) {
        val intent = Intent(ACTION_FALL_EVENT).apply {
            putExtra(EXTRA_PEAK_G, peakG)
            setPackage(context.packageName)
        }
        context.sendBroadcast(intent)
    }

    fun register(context: Context, receiver: BroadcastReceiver) {
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(ACTION_FALL_EVENT),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    fun unregister(context: Context, receiver: BroadcastReceiver) {
        try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
    }
}
