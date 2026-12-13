package com.familyhub.app.navigation

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import com.familyhub.app.ui.main.HubTab
import com.familyhub.app.ui.main.MainContainerScreen

sealed class Screen(val route: String) {
    object Main : Screen("main")
}

@Composable
fun FamilyHubNavGraph(
    navController: NavHostController,
    startDestination: String = Screen.Main.route,
    initialTab: HubTab = HubTab.DASHBOARD,
    modifier: Modifier = Modifier
) {
    NavHost(
        navController    = navController,
        startDestination = startDestination,
        modifier         = modifier
    ) {
        composable(Screen.Main.route) {
            MainContainerScreen(initialTab = initialTab)
        }
    }
}
