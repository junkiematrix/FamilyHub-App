package com.familyhub.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.rememberNavController
import com.familyhub.app.data.local.AppPreferences
import com.familyhub.app.data.model.ThemeMode
import com.familyhub.app.data.model.UserProfile
import com.familyhub.app.data.remote.FirestoreSessionManager
import com.familyhub.app.data.remote.RemoteLogger
import com.familyhub.app.navigation.FamilyHubNavGraph
import com.familyhub.app.navigation.Screen
import com.familyhub.app.service.ReceiverForegroundService
import com.familyhub.app.ui.main.HubTab
import com.familyhub.app.ui.theme.FamilyHubTheme
import com.google.firebase.messaging.FirebaseMessaging
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var prefs: AppPreferences
    @Inject lateinit var firestoreSync: FirestoreSessionManager

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        lifecycleScope.launch {
            val profile = prefs.userProfile.first()
            RemoteLogger.action(
                profile.phone,
                "Permissions",
                "PermissionsResult",
                results.mapValues { it.value.toString() }
            )
        }
        ensureBackgroundGuardRunning()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        requestRequiredPermissions()
        syncDeviceTokenAndProfile()
        ensureBackgroundGuardRunning()

        val startInFamily = intent?.getStringExtra("open_tab") == "FAMILY"

        setContent {
            val loadedProfile by prefs.userProfile.map<UserProfile, UserProfile?> { it }
                .collectAsStateWithLifecycle(initialValue = null)
            val userProfile = loadedProfile ?: UserProfile()

            LaunchedEffect(userProfile.phone, userProfile.installId, userProfile.logWebhookUrl) {
                RemoteLogger.setCurrentPhone(userProfile.phone)
                if (userProfile.installId.isNotBlank()) {
                    RemoteLogger.setDeviceId(userProfile.installId)
                }
                RemoteLogger.setWebhookUrl(userProfile.logWebhookUrl)
            }

            val darkTheme = when (userProfile.themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            var showProfileSetupDialog by remember { mutableStateOf(false) }
            LaunchedEffect(loadedProfile) {
                if (loadedProfile != null && loadedProfile!!.phone.isBlank()) {
                    showProfileSetupDialog = true
                } else if (loadedProfile != null && loadedProfile!!.phone.isNotBlank()) {
                    showProfileSetupDialog = false
                }
            }

            FamilyHubTheme(darkTheme = darkTheme) {
                val navController = rememberNavController()
                FamilyHubNavGraph(
                    navController = navController,
                    startDestination = Screen.Main.route,
                    initialTab = if (startInFamily) HubTab.FAMILY else HubTab.DASHBOARD,
                    modifier = Modifier.fillMaxSize()
                )

                if (showProfileSetupDialog) {
                    var tempName by remember { mutableStateOf(userProfile.name.ifBlank { "My Device" }) }
                    var tempPhone by remember { mutableStateOf("") }

                    AlertDialog(
                        onDismissRequest = { showProfileSetupDialog = false },
                        title = { Text("Setup Family Profile") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    "Enter your name and mobile number to pair this device with family members in real time.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedTextField(
                                    value = tempName,
                                    onValueChange = { tempName = it },
                                    label = { Text("Your Name (e.g. Dad, Mom, Siva)") },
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
                            Button(
                                onClick = {
                                    val cleanPhone = tempPhone.trim()
                                    if (cleanPhone.isNotBlank()) {
                                        val cleanName = tempName.ifBlank { "My Device" }
                                        showProfileSetupDialog = false
                                        lifecycleScope.launch {
                                            val installId = prefs.getOrCreateInstallId()
                                            val updated = userProfile.copy(
                                                name = cleanName,
                                                phone = cleanPhone,
                                                installId = installId
                                            )
                                            prefs.setUserProfile(updated)
                                            RemoteLogger.setDeviceId(installId)
                                            RemoteLogger.setCurrentPhone(updated.phone)
                                            RemoteLogger.action(updated.phone, "MainActivity", "InitialProfileRegistered", mapOf("name" to updated.name))
                                            val ownToken = prefs.ownFcmToken.first()
                                            val ok = firestoreSync.registerOrUpdateUser(
                                                phoneNumber = updated.phone,
                                                name = updated.name,
                                                installId = installId,
                                                fcmToken = ownToken,
                                                shareDurationMinutes = updated.shareDurationMinutes
                                            )
                                            if (!ok) {
                                                val msg = firestoreSync.lastErrorMessage ?: "Could not sync to Firebase right now."
                                                android.widget.Toast.makeText(this@MainActivity, msg, android.widget.Toast.LENGTH_LONG).show()
                                            }
                                            ensureBackgroundGuardRunning()
                                        }
                                    }
                                },
                                enabled = tempPhone.isNotBlank()
                            ) {
                                Text("Register Device")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showProfileSetupDialog = false }) {
                                Text("Later")
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        syncDeviceTokenAndProfile()
        ensureBackgroundGuardRunning()
    }

    private fun ensureBackgroundGuardRunning() {
        lifecycleScope.launch {
            val profile = prefs.userProfile.first()
            if (profile.phone.isNotBlank() && ReceiverForegroundService.hasLocationPermission(this@MainActivity)) {
                ReceiverForegroundService.startMonitoring(this@MainActivity)
            }
        }
    }

    private fun syncDeviceTokenAndProfile() {
        lifecycleScope.launch {
            try {
                val installId = prefs.getOrCreateInstallId()
                val token = runCatching {
                    withTimeoutOrNull(4_000L) { FirebaseMessaging.getInstance().token.await() }
                }.getOrNull().orEmpty()
                if (token.isNotBlank()) {
                    prefs.setOwnFcmToken(token)
                }
                val profile = prefs.userProfile.first()
                if (profile.phone.isNotBlank()) {
                    RemoteLogger.setDeviceId(installId)
                    RemoteLogger.setCurrentPhone(profile.phone)
                    RemoteLogger.action(profile.phone, "MainActivity", "AppOpened", mapOf("installId" to installId))
                    val ok = firestoreSync.registerOrUpdateUser(
                        phoneNumber = profile.phone,
                        name = profile.name,
                        installId = installId,
                        fcmToken = token.ifBlank { prefs.ownFcmToken.first() },
                        shareDurationMinutes = profile.shareDurationMinutes
                    )
                    if (!ok && firestoreSync.lastErrorMessage?.contains("quota", ignoreCase = true) == true) {
                        android.widget.Toast.makeText(
                            this@MainActivity,
                            firestoreSync.lastErrorMessage,
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (e: Exception) {
                RemoteLogger.error(tag = "MainActivity", message = "Token/profile sync failed", throwable = e)
            }
        }
    }

    private fun requestRequiredPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACTIVITY_RECOGNITION,
            Manifest.permission.READ_CONTACTS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val needed = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            permissionsLauncher.launch(needed.toTypedArray())
        }
    }
}
