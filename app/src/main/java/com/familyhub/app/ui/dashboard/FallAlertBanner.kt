package com.familyhub.app.ui.dashboard

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.familyhub.app.data.model.FallEvent
import com.familyhub.app.ui.theme.fallAlertContainer
import com.familyhub.app.ui.theme.fallAlertOnContainer

@Composable
fun FallAlertBanner(
    event: FallEvent,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Infinite pulsing animation
    val infiniteTransition = rememberInfiniteTransition(label = "fall_pulse")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 0.7f,
        targetValue  = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, easing = EaseInOut),
            repeatMode = RepeatMode.Reverse
        ),
        label = "alpha"
    )

    // Shake offset
    val shake by infiniteTransition.animateFloat(
        initialValue = -4f,
        targetValue  = 4f,
        animationSpec = infiniteRepeatable(
            animation = tween(100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "shake"
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .offset(x = shake.dp),
        shape  = RoundedCornerShape(20.dp),
        color  = fallAlertContainer.copy(alpha = alpha),
        shadowElevation = 8.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = "Emergency",
                tint = fallAlertOnContainer,
                modifier = Modifier.size(32.dp)
            )

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text  = "⚠️ Fall Detected!",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = fallAlertOnContainer
                )
                Text(
                    text  = "Peak impact: ${String.format("%.1f", event.peakAcceleration)}g" +
                            if (event.isMockEvent) " (TEST)" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = fallAlertOnContainer.copy(alpha = 0.9f)
                )
            }

            IconButton(onClick = onDismiss) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Dismiss",
                    tint = fallAlertOnContainer
                )
            }
        }
    }
}
