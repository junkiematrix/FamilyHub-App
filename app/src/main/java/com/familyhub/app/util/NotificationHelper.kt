package com.familyhub.app.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.familyhub.app.MainActivity
import com.familyhub.app.R

object NotificationHelper {

    const val CHANNEL_FOREGROUND    = "familyhub_foreground"
    const val CHANNEL_ALERTS        = "familyhub_alerts"
    const val CHANNEL_REQUESTS      = "familyhub_requests"

    const val NOTIF_ID_FOREGROUND   = 1001
    const val NOTIF_ID_FALL_ALERT   = 1002
    const val NOTIF_ID_APPROVAL_REQ = 1003
    const val NOTIF_ID_FAMILY_REQ   = 1004

    fun createChannels(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_FOREGROUND,
                "Background Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps FamilyHub running in the background"
                setShowBadge(false)
            }
        )

        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERTS,
                "Emergency Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Fall detection and emergency notifications"
                enableVibration(true)
                enableLights(true)
            }
        )

        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_REQUESTS,
                "Access Requests",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Location sharing approval requests"
                enableVibration(true)
            }
        )
    }

    fun buildForegroundNotification(context: Context, sharingLocation: Boolean = false) =
        NotificationCompat.Builder(context, CHANNEL_FOREGROUND)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (sharingLocation) "FamilyHub • Streaming Live Location" else "FamilyHub • Safety Guard Standby")
            .setContentText(
                if (sharingLocation) "Watcher is viewing dashboard — live GPS active"
                else "GPS paused to save battery. Ready for requests & live telemetry."
            )
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(mainActivityIntent(context))
            .build()

    fun showFallAlert(context: Context, peakG: Float) {
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_fall_alert)
            .setContentTitle("⚠️ Emergency Alert: Fall Detected!")
            .setContentText("Peak impact: ${String.format("%.1f", peakG)}g — Tap to open FamilyHub")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setVibrate(longArrayOf(0, 300, 100, 300, 100, 600))
            .setContentIntent(mainActivityIntent(context))
            .build()

        try {
            NotificationManagerCompat.from(context).notify(NOTIF_ID_FALL_ALERT, notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS not granted
        }
    }

    fun showApprovalRequest(context: Context, requesterName: String) {
        val notification = NotificationCompat.Builder(context, CHANNEL_REQUESTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("FamilyHub: Location Request")
            .setContentText("$requesterName wants to view your live location. Tap to respond.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setVibrate(longArrayOf(0, 300, 150, 300))
            .setAutoCancel(true)
            .setContentIntent(mainActivityIntent(context))
            .build()

        try {
            NotificationManagerCompat.from(context).notify(NOTIF_ID_APPROVAL_REQ, notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS not granted
        }
    }

    fun showFamilyRequest(context: Context, requesterName: String) {
        val notification = NotificationCompat.Builder(context, CHANNEL_REQUESTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("FamilyHub: Pairing Request")
            .setContentText("$requesterName wants to pair devices with you. Tap to accept.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setVibrate(longArrayOf(0, 300, 150, 300))
            .setAutoCancel(true)
            .setContentIntent(mainActivityIntent(context, openTab = "FAMILY"))
            .build()

        try {
            NotificationManagerCompat.from(context).notify(NOTIF_ID_FAMILY_REQ, notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS not granted
        }
    }

    private fun mainActivityIntent(context: Context, openTab: String? = null): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (openTab != null) putExtra("open_tab", openTab)
        }
        val reqCode = if (openTab == "FAMILY") 101 else 0
        return PendingIntent.getActivity(
            context, reqCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
