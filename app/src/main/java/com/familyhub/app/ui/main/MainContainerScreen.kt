package com.familyhub.app.ui.main

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.familyhub.app.repository.AppUpdateState
import com.familyhub.app.ui.dashboard.DashboardScreen
import com.familyhub.app.ui.family.FamilyScreen
import com.familyhub.app.ui.family.FamilyViewModel
import com.familyhub.app.ui.profile.ProfileScreen
import com.familyhub.app.viewmodel.DashboardViewModel
import com.familyhub.app.viewmodel.ProfileViewModel
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

enum class HubTab(
    val title: String,
    val icon: ImageVector
) {
    DASHBOARD("Dashboard", Icons.Default.Dashboard),
    FAMILY("Family", Icons.Default.Group),
    SETTINGS("Settings", Icons.Default.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainContainerScreen(
    initialTab: HubTab = HubTab.DASHBOARD,
    familyViewModel: FamilyViewModel = hiltViewModel(),
    dashboardViewModel: DashboardViewModel = hiltViewModel(),
    profileViewModel: ProfileViewModel = hiltViewModel()
) {
    var selectedTab by remember(initialTab) { mutableStateOf(initialTab) }
    var isAppForeground by remember { mutableStateOf(true) }
    val lifecycleOwner = LocalLifecycleOwner.current

    val familyState by familyViewModel.uiState.collectAsStateWithLifecycle()
    val dashboardState by dashboardViewModel.uiState.collectAsStateWithLifecycle()
    val updateState by profileViewModel.updateState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        profileViewModel.checkUpdatesOnStartup()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isAppForeground = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> isAppForeground = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            dashboardViewModel.setWatcherActive(false)
        }
    }

    // Battery saver: continuous GPS on the paired device runs ONLY while this user
    // has the app open in foreground AND is looking at the Dashboard tab with an active pair.
    val isActivelyViewingDashboard = isAppForeground &&
        selectedTab == HubTab.DASHBOARD &&
        dashboardState.selectedMember != null
    val activeMemberPhone = dashboardState.selectedMember?.normalizedPhone.orEmpty()

    LaunchedEffect(isActivelyViewingDashboard, activeMemberPhone) {
        dashboardViewModel.setWatcherActive(isActivelyViewingDashboard)
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                HubTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = {
                            if (tab == HubTab.FAMILY && familyState.incomingPairRequests.isNotEmpty()) {
                                BadgedBox(badge = { Badge { Text(familyState.incomingPairRequests.size.toString()) } }) {
                                    Icon(tab.icon, contentDescription = tab.title)
                                }
                            } else {
                                Icon(tab.icon, contentDescription = tab.title)
                            }
                        },
                        label = { Text(tab.title) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (val u = updateState) {
                is AppUpdateState.Downloading -> {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val pct = (u.progress * 100).toInt()
                            Text(
                                text = if (u.totalBytes > 0L) {
                                    "Downloading update ${u.versionTag}... $pct%"
                                } else {
                                    "Downloading update ${u.versionTag}..."
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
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
                }
                is AppUpdateState.ReadyToInstall -> {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.SystemUpdate,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "FamilyHub ${u.versionTag} ready to install",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            Button(onClick = { profileViewModel.installDownloadedUpdate(u.apkPath) }) {
                                Text("Install")
                            }
                        }
                    }
                }
                else -> Unit
            }

            Crossfade(
                targetState = selectedTab,
                label = "tab_crossfade",
                modifier = Modifier.weight(1f)
            ) { tab ->
                when (tab) {
                    HubTab.DASHBOARD -> DashboardScreen(
                        viewModel = dashboardViewModel,
                        onOpenFamilyTab = { selectedTab = HubTab.FAMILY }
                    )
                    HubTab.FAMILY -> FamilyScreen(
                        familyViewModel = familyViewModel,
                        onViewMemberDashboard = { phone ->
                            dashboardViewModel.selectMember(phone)
                            selectedTab = HubTab.DASHBOARD
                        }
                    )
                    HubTab.SETTINGS -> ProfileScreen(viewModel = profileViewModel)
                }
            }
        }
    }
}
