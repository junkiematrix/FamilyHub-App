package com.familyhub.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.familyhub.app.data.local.AppPreferences
import com.familyhub.app.data.model.CloudUser
import com.familyhub.app.data.model.MapTypeChoice
import com.familyhub.app.data.model.ThemeMode
import com.familyhub.app.data.model.UserProfile
import com.familyhub.app.data.remote.FirestoreSessionManager
import com.familyhub.app.data.remote.RemoteLogger
import com.familyhub.app.repository.AppUpdateRepository
import com.familyhub.app.repository.AppUpdateState
import com.familyhub.app.repository.InstallerLaunchResult
import com.google.firebase.firestore.ListenerRegistration
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PairedSummary(
    val phone: String,
    val name: String
)

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val prefs: AppPreferences,
    private val firestoreSync: FirestoreSessionManager,
    private val appUpdater: AppUpdateRepository
) : ViewModel() {

    val updateState: StateFlow<AppUpdateState> = appUpdater.updateState

    private val _profile = MutableStateFlow(UserProfile())
    val profile: StateFlow<UserProfile> = _profile.asStateFlow()

    private val _pairedMembers = MutableStateFlow<List<PairedSummary>>(emptyList())
    val pairedMembers: StateFlow<List<PairedSummary>> = _pairedMembers.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private var userDocReg: ListenerRegistration? = null

    init {
        viewModelScope.launch {
            prefs.userProfile.collect { loaded ->
                _profile.value = loaded
            }
        }

        viewModelScope.launch {
            prefs.userProfile
                .map { CloudUser.normalizePhone(it.phone) }
                .distinctUntilChanged()
                .collect { normPhone ->
                    userDocReg?.remove()
                    if (normPhone.isNotBlank()) {
                        userDocReg = firestoreSync.observeUserDoc(normPhone) { user ->
                            viewModelScope.launch {
                                val custom = prefs.customFamilyProfiles.first()
                                val phones = user?.familyMembers
                                    ?.map { CloudUser.normalizePhone(it) }
                                    ?.filter { it.isNotBlank() }
                                    ?.distinct()
                                    ?: emptyList()
                                val list = phones.map { p ->
                                    val cName = custom[p]?.name?.ifBlank { null }
                                    PairedSummary(phone = p, name = cName ?: p)
                                }
                                _pairedMembers.value = list
                            }
                        }
                    } else {
                        _pairedMembers.value = emptyList()
                    }
                }
        }
    }

    fun updateNameAndPhone(name: String, phone: String) {
        val updated = _profile.value.copy(
            name = name.ifBlank { "My Device" },
            phone = phone.trim()
        )
        saveAndSyncCloud(updated, actionName = "UpdatedNameAndPhone")
    }

    fun setShareDuration(minutes: Int) {
        val updated = _profile.value.copy(shareDurationMinutes = minutes)
        _profile.value = updated
        viewModelScope.launch {
            val expiresAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L
            prefs.setShareDuration(minutes, expiresAt)
            val norm = CloudUser.normalizePhone(updated.phone)
            if (norm.isNotBlank()) {
                firestoreSync.updateShareDuration(norm, minutes, expiresAt)
            }
            RemoteLogger.action(norm, "Settings", "ChangedShareDuration", mapOf("minutes" to minutes))
            _statusMessage.value = if (minutes < 0) "Share limit set to Until Stopped" else "Share limit set to $minutes min"
        }
    }

    fun stopSessionWith(targetPhone: String) {
        val own = _profile.value.phone
        if (own.isBlank() || targetPhone.isBlank()) return
        viewModelScope.launch {
            val ok = firestoreSync.unpairMember(own, targetPhone)
            _statusMessage.value = if (ok) {
                "Stopped sharing & tracking with $targetPhone"
            } else {
                firestoreSync.lastErrorMessage ?: "Failed to stop session. Please retry."
            }
        }
    }

    fun stopAllSessions() {
        val own = _profile.value.phone
        val targets = _pairedMembers.value.map { it.phone }
        if (own.isBlank() || targets.isEmpty()) return
        viewModelScope.launch {
            val ok = firestoreSync.stopAllPairings(own, targets)
            _statusMessage.value = if (ok) {
                "Stopped all active tracking & sharing sessions"
            } else {
                firestoreSync.lastErrorMessage ?: "Failed to stop sessions. Please retry."
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        saveLocal(_profile.value.copy(themeMode = mode), "SetThemeMode_${mode.name}")
    }

    fun setMapType(type: MapTypeChoice) {
        saveLocal(_profile.value.copy(mapType = type), "SetMapType_${type.name}")
    }

    fun setFallSensitivity(sensitivityG: Float) {
        saveLocal(_profile.value.copy(fallSensitivityG = sensitivityG), "SetFallSensitivity_$sensitivityG")
    }

    fun toggleSoundAlerts(enabled: Boolean) {
        saveLocal(_profile.value.copy(soundAlertsEnabled = enabled), "ToggleSoundAlerts_$enabled")
    }

    fun toggleVibration(enabled: Boolean) {
        saveLocal(_profile.value.copy(vibrationEnabled = enabled), "ToggleVibration_$enabled")
    }

    fun toggleSilentRefreshNotifications(enabled: Boolean) {
        saveLocal(_profile.value.copy(silentRefreshNotifications = enabled), "ToggleSilentNotifs_$enabled")
    }

    fun toggleCompactDashboard(compact: Boolean) {
        saveLocal(_profile.value.copy(compactDashboard = compact), "ToggleCompactDashboard_$compact")
    }

    fun updateGithubUrl(url: String) {
        saveLocal(_profile.value.copy(githubUrl = url.trim()), "UpdatedGithubUrl")
    }

    fun updateLogWebhookUrl(url: String) {
        val clean = url.trim()
        RemoteLogger.setWebhookUrl(clean)
        saveLocal(_profile.value.copy(logWebhookUrl = clean), "UpdatedLogWebhookUrl")
        _statusMessage.value = if (clean.isBlank()) "Log webhook cleared" else "Google Drive / Script log webhook saved"
    }

    suspend fun readRecentLogs(): String = RemoteLogger.readRecentLogs(250)

    suspend fun getFullLogText(): String = RemoteLogger.getFullLogText(_profile.value.phone)

    fun nextDriveExportFilename(): String = RemoteLogger.nextDriveExportFilename(_profile.value.phone)

    fun loggerDeviceIdentitySummary(): String =
        "${RemoteLogger.getDeviceId()} (${RemoteLogger.getDeviceModelLabel()}) • ${RemoteLogger.getVersionTag()}"

    fun checkUpdatesOnStartup() {
        appUpdater.checkOnStartupIfNeeded(_profile.value.githubUrl)
    }

    fun checkForUpdatesNow() {
        appUpdater.checkForUpdates(
            githubUrl = _profile.value.githubUrl,
            autoDownload = true,
            userInitiated = true
        )
    }

    fun installDownloadedUpdate(apkPath: String) {
        when (appUpdater.launchApkInstaller(apkPath)) {
            InstallerLaunchResult.NEEDS_UNKNOWN_SOURCES_PERMISSION -> {
                _statusMessage.value = "Please allow 'Install unknown apps' for FamilyHub, then tap Install Update again."
            }
            InstallerLaunchResult.FAILED -> {
                _statusMessage.value = "Failed to open APK installer."
            }
            InstallerLaunchResult.LAUNCHED -> Unit
        }
    }

    fun clearLocalLogs() {
        viewModelScope.launch {
            RemoteLogger.clearLogs()
            _statusMessage.value = "Device logs cleared"
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    private fun saveLocal(profile: UserProfile, actionName: String) {
        _profile.value = profile
        viewModelScope.launch {
            prefs.setUserProfile(profile)
            RemoteLogger.action(profile.phone, "Settings", actionName)
        }
    }

    private fun saveAndSyncCloud(profile: UserProfile, actionName: String) {
        viewModelScope.launch {
            val installId = prefs.getOrCreateInstallId()
            val updated = profile.copy(installId = installId)
            _profile.value = updated
            prefs.setUserProfile(updated)
            val ownToken = prefs.ownFcmToken.first()
            if (updated.phone.isNotBlank()) {
                RemoteLogger.setCurrentPhone(updated.phone)
                val expiresAt = if (updated.shareDurationMinutes > 0) {
                    System.currentTimeMillis() + updated.shareDurationMinutes * 60_000L
                } else 0L
                val ok = firestoreSync.registerOrUpdateUser(
                    phoneNumber = updated.phone,
                    name = updated.name,
                    installId = installId,
                    fcmToken = ownToken,
                    shareDurationMinutes = updated.shareDurationMinutes,
                    shareExpiresAt = expiresAt
                )
                if (!ok) {
                    _statusMessage.value = firestoreSync.lastErrorMessage ?: "Could not sync profile to Firebase."
                } else {
                    _statusMessage.value = "Device profile synced!"
                }
            }
            RemoteLogger.action(updated.phone, "Settings", actionName)
        }
    }

    override fun onCleared() {
        super.onCleared()
        userDocReg?.remove()
    }
}
