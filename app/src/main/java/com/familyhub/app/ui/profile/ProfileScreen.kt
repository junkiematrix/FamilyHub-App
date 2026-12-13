package com.familyhub.app.ui.profile

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.familyhub.app.BuildConfig
import com.familyhub.app.data.model.LocationDuration
import com.familyhub.app.data.model.MapTypeChoice
import com.familyhub.app.data.model.ThemeMode
import com.familyhub.app.repository.AppUpdateState
import com.familyhub.app.util.ShareHelper
import com.familyhub.app.viewmodel.ProfileViewModel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
    viewModel: ProfileViewModel = hiltViewModel(),
    modifier: Modifier = Modifier
) {
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val pairedMembers by viewModel.pairedMembers.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showEditNameDialog by remember { mutableStateOf(false) }
    var showEditGithubDialog by remember { mutableStateOf(false) }
    var showLogsDialog by remember { mutableStateOf(false) }
    var showWebhookDialog by remember { mutableStateOf(false) }
    var logsPreviewText by remember { mutableStateOf("") }
    var showStopAllDialog by remember { mutableStateOf(false) }
    var stopSinglePhone by remember { mutableStateOf<Pair<String, String>?>(null) }

    var tempName by remember(profile.name) { mutableStateOf(profile.name) }
    var tempPhone by remember(profile.phone) { mutableStateOf(profile.phone) }
    var tempGithubUrl by remember(profile.githubUrl) { mutableStateOf(profile.githubUrl) }
    var tempWebhookUrl by remember(profile.logWebhookUrl) { mutableStateOf(profile.logWebhookUrl) }

    val saveLogsToDriveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val logs = viewModel.getFullLogText().ifBlank { "No logs recorded yet." }
                val ok = runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(logs.toByteArray(Charsets.UTF_8))
                    }
                    true
                }.getOrDefault(false)
                Toast.makeText(
                    context,
                    if (ok) "Logs saved successfully!" else "Failed to export logs.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    LaunchedEffect(statusMessage) {
        statusMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearStatusMessage()
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // ── Profile Header ──────────────────────────────────────────────────
        item {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = profile.name.take(1).uppercase().ifEmpty { "F" },
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Spacer(Modifier.width(16.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = profile.name.ifBlank { "My Device" },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = profile.phone.ifBlank { "No phone registered" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                        )
                    }

                    IconButton(onClick = { showEditNameDialog = true }) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Edit Profile",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }

        // ── Section: Combined Tracking & Sharing Sessions ───────────────────
        item {
            SectionTitle("Live Sharing & Tracking Control")
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Location Sharing Time Limit",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "GPS streams only when a paired user has the Dashboard open. Choose how long sharing stays allowed:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LocationDuration.entries.forEach { dur ->
                            FilterChip(
                                selected = profile.shareDurationMinutes == dur.minutes,
                                onClick = { viewModel.setShareDuration(dur.minutes) },
                                label = { Text(dur.label) }
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                    Text(
                        "Active Paired Sessions (${pairedMembers.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    if (pairedMembers.isEmpty()) {
                        Text(
                            "No active paired sessions.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            "Sharing and watching are combined. Stopping any session automatically stops both tracking and being tracked for that pair.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        pairedMembers.forEach { member ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(member.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                                    Text(member.phone, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                OutlinedButton(
                                    onClick = { stopSinglePhone = member.phone to member.name },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Stop")
                                }
                            }
                        }

                        Button(
                            onClick = { showStopAllDialog = true },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.StopCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Stop All Sharing & Tracking")
                        }
                    }
                }
            }
        }

        // ── Section: Layout & Appearance ────────────────────────────────────
        item {
            SectionTitle("Layout & Appearance")
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Theme Mode", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeOptionChip("System", profile.themeMode == ThemeMode.SYSTEM, { viewModel.setThemeMode(ThemeMode.SYSTEM) }, Modifier.weight(1f))
                        ThemeOptionChip("Light", profile.themeMode == ThemeMode.LIGHT, { viewModel.setThemeMode(ThemeMode.LIGHT) }, Modifier.weight(1f))
                        ThemeOptionChip("Dark", profile.themeMode == ThemeMode.DARK, { viewModel.setThemeMode(ThemeMode.DARK) }, Modifier.weight(1f))
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                    Text("Map View Type", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeOptionChip("Normal", profile.mapType == MapTypeChoice.NORMAL, { viewModel.setMapType(MapTypeChoice.NORMAL) }, Modifier.weight(1f))
                        ThemeOptionChip("Satellite", profile.mapType == MapTypeChoice.SATELLITE, { viewModel.setMapType(MapTypeChoice.SATELLITE) }, Modifier.weight(1f))
                        ThemeOptionChip("Terrain", profile.mapType == MapTypeChoice.TERRAIN, { viewModel.setMapType(MapTypeChoice.TERRAIN) }, Modifier.weight(1f))
                    }
                }
            }
        }

        // ── Section: Notifications & Safety ───────────────────────────────────
        item {
            SectionTitle("Notifications & Safety")
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    SettingToggleRow(
                        icon = Icons.AutoMirrored.Filled.VolumeUp,
                        title = "Emergency Fall Sound",
                        subtitle = "High-priority sound alarm on impact",
                        checked = profile.soundAlertsEnabled,
                        onCheckedChange = { viewModel.toggleSoundAlerts(it) }
                    )
                    HorizontalDivider()
                    SettingToggleRow(
                        icon = Icons.Default.Vibration,
                        title = "Haptic Vibration",
                        subtitle = "Vibration alert for pairing requests & falls",
                        checked = profile.vibrationEnabled,
                        onCheckedChange = { viewModel.toggleVibration(it) }
                    )
                    HorizontalDivider()
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Fall Sensitivity Threshold", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("${String.format("%.1f", profile.fallSensitivityG)}g", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = profile.fallSensitivityG,
                        onValueChange = { viewModel.setFallSensitivity(it) },
                        valueRange = 2.0f..3.5f,
                        steps = 5
                    )
                }
            }
        }

        // ── Section: App Download & GitHub ──────────────────────────────────
        item {
            SectionTitle("App Download & GitHub")
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Code, contentDescription = "GitHub", tint = MaterialTheme.colorScheme.primary)
                            Column {
                                Text("FamilyHub APK & Updates", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Installed: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    profile.githubUrl.ifBlank { ShareHelper.DEFAULT_GITHUB_URL },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(onClick = {
                            tempGithubUrl = profile.githubUrl
                            showEditGithubDialog = true
                        }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit URL", tint = MaterialTheme.colorScheme.primary)
                        }
                    }

                    when (val u = updateState) {
                        is AppUpdateState.Checking -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text(
                                    "Checking GitHub for newer version...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        is AppUpdateState.Downloading -> {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                val pct = (u.progress * 100).toInt()
                                Text(
                                    if (u.totalBytes > 0L) "Auto-downloading ${u.versionTag}... $pct%" else "Auto-downloading ${u.versionTag}...",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (u.totalBytes > 0L) {
                                    LinearProgressIndicator(
                                        progress = { u.progress.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                        is AppUpdateState.ReadyToInstall -> {
                            val mb = String.format(Locale.US, "%.1f MB", u.sizeBytes / (1024f * 1024f))
                            Text(
                                "New update ${u.versionTag} downloaded ($mb) — ready to install!",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        is AppUpdateState.UpToDate -> {
                            Text(
                                "You are on the latest version (${u.currentVersion}).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        is AppUpdateState.Error -> {
                            Text(
                                u.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        AppUpdateState.Idle -> Unit
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val readyState = updateState as? AppUpdateState.ReadyToInstall
                        if (readyState != null) {
                            Button(
                                onClick = { viewModel.installDownloadedUpdate(readyState.apkPath) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Install ${readyState.versionTag}")
                            }
                        } else {
                            Button(
                                onClick = { viewModel.checkForUpdatesNow() },
                                enabled = updateState !is AppUpdateState.Checking && updateState !is AppUpdateState.Downloading,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Check Updates")
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                val url = profile.githubUrl.ifBlank { ShareHelper.DEFAULT_GITHUB_URL }
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    })
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Browser")
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val url = profile.githubUrl.ifBlank { ShareHelper.DEFAULT_GITHUB_URL }
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, "Download FamilyHub APK: $url")
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Share APK Link"))
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share APK Link")
                        }
                    }
                }
            }
        }

        // ── Section: Device Logs & Google Drive Export ────────────────────────
        item {
            SectionTitle("Device Logs & Google Drive Backup")
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Logs are written locally in real time (zero Firebase quota) and stamped per device. When a Drive Webhook is set, logs upload automatically every ~2s (immediate on WARN/ERROR).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Device: ${viewModel.loggerDeviceIdentitySummary()}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    logsPreviewText = viewModel.readRecentLogs()
                                    showLogsDialog = true
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("View Logs")
                        }
                        Button(
                            onClick = {
                                saveLogsToDriveLauncher.launch(viewModel.nextDriveExportFilename())
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Save to Drive")
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val text = viewModel.readRecentLogs().ifBlank { "No logs yet." }
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, "FamilyHub Device Logs (${profile.phone})")
                                        putExtra(Intent.EXTRA_TEXT, text)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, "Share Device Logs"))
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share Logs")
                        }
                        OutlinedButton(
                            onClick = {
                                tempWebhookUrl = profile.logWebhookUrl
                                showWebhookDialog = true
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Drive Webhook")
                        }
                    }
                }
            }
        }
    }

    if (stopSinglePhone != null) {
        val (phone, name) = stopSinglePhone!!
        AlertDialog(
            onDismissRequest = { stopSinglePhone = null },
            icon = { Icon(Icons.Default.LinkOff, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Stop Session with $name?") },
            text = { Text("Stopping this session stops both sharing your details and viewing $name's details on both phones.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.stopSessionWith(phone)
                        stopSinglePhone = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Stop Both") }
            },
            dismissButton = { TextButton(onClick = { stopSinglePhone = null }) { Text("Cancel") } }
        )
    }

    if (showStopAllDialog) {
        AlertDialog(
            onDismissRequest = { showStopAllDialog = false },
            icon = { Icon(Icons.Default.StopCircle, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Stop All Sharing & Tracking?") },
            text = { Text("This immediately stops sharing your location/telemetry and removes all paired dashboards for both you and your paired family members.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.stopAllSessions()
                        showStopAllDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Stop Everything") }
            },
            dismissButton = { TextButton(onClick = { showStopAllDialog = false }) { Text("Cancel") } }
        )
    }

    if (showEditNameDialog) {
        AlertDialog(
            onDismissRequest = { showEditNameDialog = false },
            title = { Text("Edit Device Profile") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = tempName,
                        onValueChange = { tempName = it },
                        label = { Text("Your Name / Label") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = tempPhone,
                        onValueChange = { tempPhone = it },
                        label = { Text("Phone Number") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.updateNameAndPhone(tempName, tempPhone)
                    showEditNameDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showEditNameDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showEditGithubDialog) {
        AlertDialog(
            onDismissRequest = { showEditGithubDialog = false },
            title = { Text("Edit APK Download URL") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = tempGithubUrl,
                        onValueChange = { tempGithubUrl = it },
                        label = { Text("GitHub APK URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.updateGithubUrl(tempGithubUrl)
                    showEditGithubDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showEditGithubDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showLogsDialog) {
        AlertDialog(
            onDismissRequest = { showLogsDialog = false },
            title = { Text("Recent Device Logs") },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = logsPreviewText.ifBlank { "No logs recorded yet." },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showLogsDialog = false }) { Text("Close") }
            },
            dismissButton = {
                TextButton(onClick = {
                    viewModel.clearLocalLogs()
                    logsPreviewText = "Logs cleared."
                }) { Text("Clear", color = MaterialTheme.colorScheme.error) }
            }
        )
    }

    if (showWebhookDialog) {
        AlertDialog(
            onDismissRequest = { showWebhookDialog = false },
            title = { Text("Google Drive / Apps Script Webhook") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Optional: deploy a free Google Apps Script Web App connected to your Google Drive/Sheet and paste its URL below to mirror logs automatically with zero Firebase usage.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = tempWebhookUrl,
                        onValueChange = { tempWebhookUrl = it },
                        label = { Text("Webhook URL (optional)") },
                        placeholder = { Text("https://script.google.com/macros/s/.../exec") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.updateLogWebhookUrl(tempWebhookUrl)
                    showWebhookDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showWebhookDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun ThemeOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
        modifier = modifier
    )
}

@Composable
private fun SettingToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
