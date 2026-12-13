package com.familyhub.app.ui.dashboard

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsBike
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.familyhub.app.data.model.*
import com.familyhub.app.util.toDisplayString

// ── Shared Card Shell (Strict Equal Dimensions with Expressive Shapes) ────────
@Composable
private fun TelemetryCard(
    title: String,
    icon: ImageVector,
    isLoading: Boolean,
    onClick: () -> Unit,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(24.dp),
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    ElevatedCard(
        onClick   = onClick,
        modifier  = modifier
            .fillMaxWidth()
            .height(142.dp),
        shape     = shape,
        colors    = CardDefaults.elevatedCardColors(containerColor = containerColor),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Header Row: Icon + Title + Refresh button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(contentColor.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        icon,
                        contentDescription = title,
                        tint = contentColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor.copy(alpha = 0.8f),
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onClick,
                    modifier = Modifier.size(28.dp)
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = contentColor
                        )
                    } else {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = "Refresh $title",
                            modifier = Modifier.size(16.dp),
                            tint = contentColor.copy(alpha = 0.7f)
                        )
                    }
                }
            }

            // Body content
            content()
        }
    }
}

// ── Weather Card (Equal Height) ──────────────────────────────────────────────
@Composable
fun WeatherCard(
    weather: WeatherData?,
    isLoading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    TelemetryCard(
        title          = "Weather",
        icon           = Icons.Filled.WbSunny,
        isLoading      = isLoading,
        onClick        = onClick,
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor   = MaterialTheme.colorScheme.onTertiaryContainer,
        shape          = RoundedCornerShape(topStart = 28.dp, topEnd = 14.dp, bottomEnd = 28.dp, bottomStart = 28.dp),
        modifier       = modifier
    ) {
        Column {
            if (weather != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${weather.temperature.toInt()}°",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        weather.conditionDescription.ifBlank { "Clear" },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    "Feels ${weather.feelsLike.toInt()}° • ${weather.localTime.ifBlank { "Live" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.7f),
                    maxLines = 1
                )
            } else {
                Text(
                    "Tap to fetch",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.6f)
                )
                Text(
                    "Open-Meteo feed",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.5f)
                )
            }
        }
    }
}

// ── Battery Card (Equal Height) ──────────────────────────────────────────────
@Composable
fun BatteryCard(
    battery: BatteryData?,
    isLoading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val batteryIcon = when {
        battery == null             -> Icons.Filled.Battery4Bar
        battery.isCharging          -> Icons.Filled.BatteryChargingFull
        battery.percentage > 80     -> Icons.Filled.BatteryFull
        battery.percentage > 60     -> Icons.Filled.Battery6Bar
        battery.percentage > 40     -> Icons.Filled.Battery4Bar
        battery.percentage > 20     -> Icons.Filled.Battery2Bar
        else                        -> Icons.Filled.Battery0Bar
    }

    val isCharging = battery?.isCharging == true
    val containerColor = when {
        battery == null          -> MaterialTheme.colorScheme.surfaceContainerHigh
        battery.percentage <= 20 -> MaterialTheme.colorScheme.errorContainer
        isCharging               -> MaterialTheme.colorScheme.primaryContainer
        else                     -> MaterialTheme.colorScheme.surfaceContainerHigh
    }

    TelemetryCard(
        title          = if (isCharging) "Battery ⚡" else "Battery",
        icon           = batteryIcon,
        isLoading      = isLoading,
        onClick        = onClick,
        containerColor = containerColor,
        shape          = RoundedCornerShape(topStart = 14.dp, topEnd = 28.dp, bottomEnd = 28.dp, bottomStart = 28.dp),
        modifier       = modifier
    ) {
        Column {
            if (battery != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${battery.percentage}%",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (isCharging) {
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                Icons.Filled.Bolt,
                                contentDescription = "Charging",
                                modifier = Modifier.size(22.dp),
                                tint = Color(0xFF2E7D32)
                            )
                        }
                    }

                    if (isCharging) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF2E7D32).copy(alpha = 0.18f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Filled.ElectricBolt,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = Color(0xFF1B5E20)
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    if (battery.chargingType != ChargingType.NONE) battery.chargingType.name else "Charging",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF1B5E20),
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { (battery.percentage.coerceIn(0, 100)) / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = when {
                        isCharging -> Color(0xFF2E7D32)
                        battery.percentage > 40 -> MaterialTheme.colorScheme.primary
                        battery.percentage > 20 -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.error
                    },
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = when {
                        isCharging -> "⚡ Charging (${battery.chargingType.name}) • ${if (battery.temperature > 0) "${battery.temperature.toInt()}°C" else "Live"}"
                        battery.percentage <= 20 -> "Low Battery • Please plug in"
                        battery.temperature > 0 -> "Discharging • ${battery.temperature.toInt()}°C • Healthy"
                        else -> "Discharging • Level ${battery.percentage}%"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isCharging) Color(0xFF1B5E20) else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            } else {
                Text(
                    "Tap to fetch",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
                Text(
                    "Battery level & state",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
            }
        }
    }
}

// ── Sound Mode Card (Equal Height) ───────────────────────────────────────────
@Composable
fun SoundModeCard(
    soundMode: SoundModeData?,
    isLoading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (icon, label, container) = when (soundMode?.mode) {
        SoundMode.RINGER  -> Triple(Icons.AutoMirrored.Filled.VolumeUp, "Ringer On", MaterialTheme.colorScheme.primaryContainer)
        SoundMode.VIBRATE -> Triple(Icons.Filled.Vibration, "Vibrate", MaterialTheme.colorScheme.secondaryContainer)
        SoundMode.SILENT  -> Triple(Icons.AutoMirrored.Filled.VolumeOff, if (soundMode.doNotDisturb) "Silent (DND)" else "Silent", MaterialTheme.colorScheme.surfaceContainerHighest)
        null              -> Triple(Icons.AutoMirrored.Filled.VolumeUp, "Sound", MaterialTheme.colorScheme.surfaceContainerHigh)
    }

    TelemetryCard(
        title          = "Sound Mode",
        icon           = icon,
        isLoading      = isLoading,
        onClick        = onClick,
        containerColor = container,
        shape          = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomEnd = 14.dp, bottomStart = 28.dp),
        modifier       = modifier
    ) {
        Column {
            if (soundMode != null) {
                Text(
                    label,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = when {
                        soundMode.doNotDisturb -> "Do Not Disturb On"
                        soundMode.mode == SoundMode.SILENT -> "Volume Muted (0/${soundMode.maxVolume.coerceAtLeast(1)})"
                        else -> "Volume ${soundMode.volume}/${soundMode.maxVolume.coerceAtLeast(1)} • Live"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (soundMode.doNotDisturb) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            } else {
                Text(
                    "Tap to fetch",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
                Text(
                    "Ringer, Vibrate, Silent",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
            }
        }
    }
}

// ── Device State Card (Equal Height) ─────────────────────────────────────────
@Composable
fun DeviceStateCard(
    deviceState: DeviceStateData?,
    isLoading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    TelemetryCard(
        title          = "Device State",
        icon           = if (deviceState?.isLocked == false) Icons.Filled.LockOpen else Icons.Filled.Lock,
        isLoading      = isLoading,
        onClick        = onClick,
        shape          = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomEnd = 28.dp, bottomStart = 14.dp),
        modifier       = modifier
    ) {
        Column {
            if (deviceState != null) {
                Text(
                    if (deviceState.isLocked) "Locked" else "Unlocked",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (deviceState.wifiConnected) "Wi-Fi: ${deviceState.wifiSsid.ifBlank { "Connected" }}" else "Mobile Data • Live",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            } else {
                Text(
                    "Tap to fetch",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
                Text(
                    "Lock & Network state",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
            }
        }
    }
}

// ── Activity & Motion Card (Full-Width Pill) ─────────────────────────────────
@Composable
fun ActivityCard(
    activity: ActivityData?,
    isLoading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val actIcon = when (activity?.type) {
        ActivityType.WALKING    -> Icons.AutoMirrored.Filled.DirectionsWalk
        ActivityType.RUNNING    -> Icons.AutoMirrored.Filled.DirectionsRun
        ActivityType.ON_BICYCLE -> Icons.AutoMirrored.Filled.DirectionsBike
        ActivityType.IN_VEHICLE -> Icons.Filled.DirectionsCar
        else                    -> Icons.Filled.Person
    }

    ElevatedCard(
        onClick  = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(88.dp),
        shape    = RoundedCornerShape(24.dp),
        colors   = CardDefaults.elevatedCardColors(
            containerColor = when (activity?.type) {
                ActivityType.IN_VEHICLE -> MaterialTheme.colorScheme.primaryContainer
                ActivityType.WALKING, ActivityType.RUNNING -> MaterialTheme.colorScheme.secondaryContainer
                else -> MaterialTheme.colorScheme.surfaceContainerHigh
            }
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        actIcon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        "Motion & Activity",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        activity?.type?.toDisplayString() ?: "Still / Idle",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Speed, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "${(activity?.speedKmh ?: 0f).toInt()} km/h • ${if ((activity?.speedKmh ?: 0f) > 0.5f || activity?.type == ActivityType.WALKING) "Moving" else "Stationary"}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                FilledTonalIconButton(
                    onClick = onClick,
                    modifier = Modifier.size(32.dp)
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh Motion & Activity", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}
