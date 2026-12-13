package com.familyhub.app.ui.main

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.familyhub.app.ui.dashboard.DashboardScreen
import com.familyhub.app.ui.family.FamilyScreen
import com.familyhub.app.ui.family.FamilyViewModel
import com.familyhub.app.ui.profile.ProfileScreen
import com.familyhub.app.viewmodel.DashboardViewModel
import com.familyhub.app.viewmodel.ProfileViewModel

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

    LaunchedEffect(isActivelyViewingDashboard, dashboardState.selectedMemberPhone) {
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
        Crossfade(
            targetState = selectedTab,
            label = "tab_crossfade",
            modifier = Modifier.padding(innerPadding)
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
