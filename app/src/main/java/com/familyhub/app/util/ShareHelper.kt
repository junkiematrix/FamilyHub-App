package com.familyhub.app.util

import android.content.Context
import android.content.Intent
import android.net.Uri

object ShareHelper {
    const val DEFAULT_GITHUB_URL = "https://github.com/junkiematrix/FamilyHub-App/releases/download/v1.0.2/FamilyHub-v1.0.2.apk"

    fun sendSmsInvite(
        context: Context,
        phoneNumber: String,
        requesterName: String,
        pairingCode: String,
        requesterToken: String = "",
        githubUrl: String = DEFAULT_GITHUB_URL
    ) {
        val targetUrl = githubUrl.ifBlank { DEFAULT_GITHUB_URL }
        val deepLink = "familyhub://pair?code=$pairingCode&name=${Uri.encode(requesterName)}&token=$requesterToken"
        val inviteMessage = "Hi! $requesterName wants to connect with you on FamilyHub for live family safety & location sharing.\n\n" +
                "1. If already installed, tap to connect instantly:\n$deepLink\n\n" +
                "2. Or download the latest app from:\n$targetUrl\n\n" +
                "3. Your secure FamilyHub pairing code is: $pairingCode"

        val smsIntent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("smsto:${Uri.encode(phoneNumber)}")
            putExtra("sms_body", inviteMessage)
            putExtra(Intent.EXTRA_TEXT, inviteMessage)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        try {
            context.startActivity(smsIntent)
        } catch (e: Exception) {
            // Fallback to system share sheet if default SMS handler is not available
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, inviteMessage)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(
                Intent.createChooser(shareIntent, "Share FamilyHub Invite via SMS").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }
}
