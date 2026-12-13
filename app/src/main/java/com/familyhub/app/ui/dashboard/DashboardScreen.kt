package com.familyhub.app.ui.dashboard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.familyhub.app.data.model.FallEvent
import com.familyhub.app.fcm.FallEventBroadcaster
import com.familyhub.app.ui.components.EditMemberProfileDialog
import com.familyhub.app.ui.theme.fallAlertContainer
import com.familyhub.app.util.toCountdownString
import com.familyhub.app.util.toRelativeTimeString
import com.familyhub.app.viewmodel.DashboardViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel = hiltViewModel(),
    onOpenFamilyTab: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showStopSessionDialog by remember { mutableStateOf(false) }
    var showEditProfileDialog by remember { mutableStateOf(false) }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearStatusMessage()
        }
    }
    LaunchedEffect(state.errorMessage) {
        state.errorMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            viewModel.clearStatusMessage()
        }
    }

    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val peakG = intent?.getFloatExtra(FallEventBroadcaster.EXTRA_PEAK_G, 3.0f) ?: 3.0f
                viewModel.onFallDetected(FallEvent(peakAcceleration = peakG))
            }
        }
        FallEventBroadcaster.register(context, receiver)
        onDispose { FallEventBroadcaster.unregister(context, receiver) }
    }

    val selectedMember = state.selectedMember
    val live = selectedMember?.liveStatus
    val now = System.currentTimeMillis()
    val isUntilStopped = (live?.shareDurationMinutes ?: -1) < 0 || (live?.shareExpiresAt ?: 0L) == 0L
    val remainingMs = if (!isUntilStopped && (live?.shareExpiresAt ?: 0L) > now) {
        (live?.shareExpiresAt ?: 0L) - now
    } else 0L
    val isExpired = !isUntilStopped && (live?.shareExpiresAt ?: 0L) in 1..now
    val isStreaming = live?.isStreamingLocation == true && !isExpired

    val backgroundBrush = if (state.isFallAlertActive) {
        val pulseFraction by rememberInfiniteTransition(label = "fall_bg")
            .animateFloat(0f, 1f, infiniteRepeatable(tween(500), RepeatMode.Reverse), label = "f")
        Brush.verticalGradient(
            listOf(fallAlertContainer.copy(alpha = 0.35f * pulseFraction), MaterialTheme.colorScheme.background)
        )
    } else {
        Brush.verticalGradient(
            listOf(MaterialTheme.colorScheme.surfaceContainerLowest, MaterialTheme.colorScheme.surface)
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush)
    ) {
        if (selectedMember == null) {
            // Empty State: Guide user straight to 1-step Pairing
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(88.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.FamilyRestroom,
                            contentDescription = null,
                            modifier = Modifier.size(44.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    "No Paired Family Devices",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Pair with a family member once in the Family tab. As soon as they accept, both phones share live location, battery, sound mode, lock state, weather, and motion automatically.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(24.dp))
                Button(
                    onClick = onOpenFamilyTab,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.height(50.dp)
                ) {
                    Icon(Icons.Filled.PersonAdd, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Pair Family Device")
                }
            }
        } else {
            PullToRefreshBox(
                isRefreshing = state.isMapRefreshing,
                onRefresh = { viewModel.fetchAllTelemetry() },
                modifier = Modifier.fillMaxSize()
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 96.dp)
                ) {
                    // ── Top Bar ───────────────────────────────────────────────────────
                    item {
                        val statusText = when {
                            isExpired -> "Time Limit Expired • Adjust in Settings"
                            isStreaming && isUntilStopped -> "Streaming Live • Until Stopped"
                            isStreaming -> "Streaming Live • ${remainingMs.toCountdownString()}"
                            live != null -> "Synced • ${live.updatedAt.toRelativeTimeString()}"
                            else -> "Waiting for first sync • Tap Refresh"
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = selectedMember.displayName,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (isStreaming) Color(0xFF2E7D32) else Color(0xFFEF6C00))
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = statusText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            FilledTonalIconButton(
                                onClick = { viewModel.fetchAllTelemetry() },
                                shape = CircleShape,
                                modifier = Modifier.size(42.dp)
                            ) {
                                if (state.isMapRefreshing) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh All", modifier = Modifier.size(20.dp))
                                }
                            }

                            Spacer(Modifier.width(8.dp))

                            FilledTonalIconButton(
                                onClick = { showStopSessionDialog = true },
                                shape = CircleShape,
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                                ),
                                modifier = Modifier.size(42.dp)
                            ) {
                                Icon(Icons.Filled.LinkOff, contentDescription = "Stop Tracking & Sharing", modifier = Modifier.size(20.dp))
                            }
                        }
                    }

                    // ── Local Location/GPS Warning Banner ─────────────────────────────
                    state.ownLocationIssue?.let { issue ->
                        item {
                            Surface(
                                onClick = {
                                    val isSystemOff = issue.contains("GPS", ignoreCase = true)
                                    val intent = if (isSystemOff) {
                                        Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                                    } else {
                                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                            data = Uri.fromParts("package", context.packageName, null)
                                        }
                                    }.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                                    runCatching { context.startActivity(intent) }
                                },
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        Icons.Filled.LocationOff,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = issue,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }

                    // ── Emergency Fall Banner ─────────────────────────────────────────
                    if (state.isFallAlertActive && state.fallEvent != null) {
                        item {
                            FallAlertBanner(
                                event = state.fallEvent!!,
                                onDismiss = { viewModel.dismissFallAlert() },
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                    }

                    // ── Multi-Member Quick Switcher ───────────────────────────────────
                    if (state.pairedMembers.size > 1) {
                        item {
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(state.pairedMembers, key = { it.normalizedPhone }) { member ->
                                    val isSelected = selectedMember.normalizedPhone == member.normalizedPhone
                                    FilterChip(
                                        selected = isSelected,
                                        onClick = { viewModel.selectMember(member.normalizedPhone) },
                                        leadingIcon = {
                                            Surface(
                                                shape = CircleShape,
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                                modifier = Modifier.size(24.dp)
                                            ) {
                                                if (!member.photoUri.isNullOrBlank()) {
                                                    AsyncImage(
                                                        model = member.photoUri,
                                                        contentDescription = member.displayName,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier.fillMaxSize()
                                                    )
                                                } else {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Text(
                                                            member.displayName.take(1).uppercase().ifBlank { "F" },
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.Bold
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                        label = {
                                            Text(
                                                member.displayName,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                            )
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    )
                                }
                            }
                        }
                    }

                    // ── Pixel VIP Hero Profile Photo & Name ───────────────────────────
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.clickable { showEditProfileDialog = true }
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shadowElevation = 6.dp,
                                    border = BorderStroke(3.5.dp, MaterialTheme.colorScheme.primary),
                                    modifier = Modifier.size(84.dp)
                                ) {
                                    if (!selectedMember.photoUri.isNullOrBlank()) {
                                        AsyncImage(
                                            model = selectedMember.photoUri,
                                            contentDescription = selectedMember.displayName,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize().clip(CircleShape)
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(MaterialTheme.colorScheme.primaryContainer),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = selectedMember.displayName.take(1).uppercase().ifBlank { "F" },
                                                style = MaterialTheme.typography.headlineLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .align(Alignment.BottomEnd)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surface)
                                        .padding(3.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(CircleShape)
                                            .background(if (isStreaming) Color(0xFF2E7D32) else Color(0xFFFF9800))
                                    )
                                }
                            }

                            Spacer(Modifier.height(10.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = selectedMember.displayName,
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.width(6.dp))
                                IconButton(
                                    onClick = { showEditProfileDialog = true },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Edit,
                                        contentDescription = "Edit Profile",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }

                            Spacer(Modifier.height(4.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isStreaming) Color(0xFFE8F5E9) else MaterialTheme.colorScheme.surfaceContainerHigh
                                ) {
                                    Text(
                                        text = when {
                                            isExpired -> "Time Limit Expired"
                                            isStreaming && isUntilStopped -> "Live GPS • Until Stopped"
                                            isStreaming -> "Live GPS • ${remainingMs.toCountdownString()}"
                                            else -> "Paired • Telemetry Live"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isStreaming) Color(0xFF1B5E20) else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                                Text(
                                    text = selectedMember.displayPhone,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    // ── Hero Map Section ──────────────────────────────────────────────
                    item {
                        Card(
                            shape = RoundedCornerShape(28.dp),
                            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(290.dp)
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        ) {
                            MapSection(
                                location         = live?.location,
                                timerRemainingMs = remainingMs,
                                isTimerActive    = isStreaming && !isUntilStopped,
                                isUntilStopped   = isUntilStopped,
                                isStreaming      = isStreaming,
                                isRefreshing     = state.isMapRefreshing,
                                onRefresh        = { viewModel.refreshLocation() },
                                memberName       = selectedMember.displayName,
                                photoUri         = selectedMember.photoUri,
                                modifier         = Modifier.fillMaxSize()
                            )
                        }
                    }

                    // ── Geocoded Address Pill with Refresh ────────────────────────────
                    live?.location?.let { loc ->
                        item {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Filled.LocationOn,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            loc.address.ifBlank { "${loc.latitude}, ${loc.longitude}" },
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            "Accuracy: ±${loc.accuracy.toInt()}m • Updated ${loc.timestamp.toRelativeTimeString()}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        onClick = { viewModel.refreshLocation() },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        if (state.isMapRefreshing) {
                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        } else {
                                            Icon(
                                                Icons.Filled.Refresh,
                                                contentDescription = "Refresh Location",
                                                modifier = Modifier.size(18.dp),
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // ── Birthday Card ─────────────────────────────────────────────────
                    selectedMember.birthday?.let { bday ->
                        item {
                            val name = bday.contactName.ifBlank { selectedMember.displayName }
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                shape = RoundedCornerShape(20.dp),
                                color = if (bday.isToday) Color(0xFFFFF3E0) else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                                tonalElevation = 2.dp
                            ) {
                                Row(
                                    modifier = Modifier.padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(CircleShape)
                                            .background(if (bday.isToday) Color(0xFFFF9800) else MaterialTheme.colorScheme.secondary),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Filled.Cake, contentDescription = "Birthday", tint = Color.White, modifier = Modifier.size(24.dp))
                                    }
                                    Spacer(Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (bday.isToday) "🎉 Birthday Today!" else "🎂 Birthday Countdown",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = if (bday.isToday) Color(0xFFE65100) else MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                        Text(
                                            text = when {
                                                bday.isToday -> "Wish $name a wonderful Happy Birthday!"
                                                bday.daysRemaining == 1 -> "Tomorrow is $name's Birthday! (${bday.birthdayDate})"
                                                else -> "${bday.daysRemaining} days left until $name's Birthday (${bday.birthdayDate})"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (bday.isToday) Color(0xFFBF360C) else MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // ── Telemetry Header ──────────────────────────────────────────────
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "Device Telemetry",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            TextButton(onClick = { viewModel.fetchAllTelemetry() }) {
                                Icon(Icons.Filled.Refresh, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Refresh All", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    // ── Telemetry Row 1: Weather + Battery ────────────────────────────
                    item {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            WeatherCard(
                                weather   = live?.weather ?: state.fallbackWeather,
                                isLoading = state.isWeatherLoading,
                                onClick   = viewModel::fetchWeatherCard,
                                modifier  = Modifier.weight(1f)
                            )
                            BatteryCard(
                                battery   = live?.battery,
                                isLoading = state.isBatteryLoading,
                                onClick   = viewModel::fetchBattery,
                                modifier  = Modifier.weight(1f)
                            )
                        }
                    }

                    item { Spacer(Modifier.height(12.dp)) }

                    // ── Telemetry Row 2: Sound Mode + Device State ────────────────────
                    item {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            SoundModeCard(
                                soundMode = live?.soundMode,
                                isLoading = state.isSoundLoading,
                                onClick   = viewModel::fetchSoundMode,
                                modifier  = Modifier.weight(1f)
                            )
                            DeviceStateCard(
                                deviceState = live?.deviceState,
                                isLoading   = state.isDeviceLoading,
                                onClick     = viewModel::fetchDeviceState,
                                modifier    = Modifier.weight(1f)
                            )
                        }
                    }

                    item { Spacer(Modifier.height(12.dp)) }

                    // ── Telemetry Row 3: Motion & Activity ────────────────────────────
                    item {
                        ActivityCard(
                            activity  = live?.activity,
                            isLoading = state.isActivityLoading,
                            onClick   = viewModel::fetchActivity,
                            modifier  = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                }
            }
        }
    }

    if (showStopSessionDialog && selectedMember != null) {
        AlertDialog(
            onDismissRequest = { showStopSessionDialog = false },
            icon = { Icon(Icons.Filled.LinkOff, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Stop Tracking & Sharing?") },
            text = {
                Text("Since tracking and sharing are combined, stopping this session with ${selectedMember.displayName} will immediately stop both devices from sharing and viewing each other.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showStopSessionDialog = false
                        viewModel.stopSessionWithSelected()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Stop Both")
                }
            },
            dismissButton = {
                TextButton(onClick = { showStopSessionDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showEditProfileDialog && selectedMember != null) {
        EditMemberProfileDialog(
            initialName = selectedMember.displayName,
            initialPhotoUri = selectedMember.photoUri,
            phone = selectedMember.normalizedPhone,
            onDismiss = { showEditProfileDialog = false },
            onSave = { newName, newPhotoUri ->
                viewModel.updateMemberProfile(selectedMember.normalizedPhone, newName, newPhotoUri)
                showEditProfileDialog = false
            }
        )
    }
}
