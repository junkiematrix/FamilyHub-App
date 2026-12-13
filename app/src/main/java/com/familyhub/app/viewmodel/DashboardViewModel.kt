package com.familyhub.app.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.familyhub.app.data.local.AppPreferences
import com.familyhub.app.data.model.*
import com.familyhub.app.data.remote.FirestoreSessionManager
import com.familyhub.app.data.remote.RemoteLogger
import com.familyhub.app.domain.TelemetryGate
import com.familyhub.app.repository.LocationRepository
import com.familyhub.app.repository.TelemetryRepository
import com.familyhub.app.repository.WeatherRepository
import com.familyhub.app.util.ContactsHelper
import com.google.firebase.firestore.ListenerRegistration
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject

data class DashboardUiState(
    val ownPhone: String                = "",
    val pairedMembers: List<PairedMemberLive> = emptyList(),
    val selectedMemberPhone: String     = "",
    val isBatteryLoading: Boolean       = false,
    val isWeatherLoading: Boolean       = false,
    val isSoundLoading: Boolean         = false,
    val isDeviceLoading: Boolean        = false,
    val isActivityLoading: Boolean      = false,
    val isMapRefreshing: Boolean        = false,
    val isFallAlertActive: Boolean      = false,
    val fallEvent: FallEvent?           = null,
    val fallbackWeather: WeatherData?   = null,
    val statusMessage: String?          = null,
    val errorMessage: String?           = null,
    val ownLocationIssue: String?       = null
) {
    val selectedMember: PairedMemberLive?
        get() = pairedMembers.firstOrNull { it.normalizedPhone == selectedMemberPhone }
            ?: pairedMembers.firstOrNull()
}

@HiltViewModel
class DashboardViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: AppPreferences,
    private val weatherRepo: WeatherRepository,
    private val locationRepo: LocationRepository,
    private val telemetryRepo: TelemetryRepository,
    private val firestoreSync: FirestoreSessionManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(DashboardUiState())
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    private val telemetryGate = TelemetryGate()

    private var userDocReg: ListenerRegistration? = null
    private val liveStatusRegs = mutableMapOf<String, ListenerRegistration>()
    private val liveStatusCache = mutableMapOf<String, LiveDeviceStatus?>()
    private val contactCache = mutableMapOf<String, Pair<String, String?>?>()
    private val birthdayCache = mutableMapOf<String, BirthdayInfo?>()
    private val lastUpdatedByPhone = mutableMapOf<String, Long>()

    private var customProfilesMap: Map<String, CustomMemberProfile> = emptyMap()
    private var pairedPhoneOrder: List<String> = emptyList()

    private var isWatcherActive = false
    private var activeHeartbeatTarget = ""
    private var heartbeatJob: Job? = null
    private var ownPublisherJob: Job? = null
    private var cachedOwnWeather: WeatherData? = null
    private var lastOwnWeatherAt: Long = 0L

    init {
        viewModelScope.launch {
            prefs.selectedMemberPhone.first().let { saved ->
                if (saved.isNotBlank()) {
                    _uiState.update { it.copy(selectedMemberPhone = saved) }
                }
            }
        }

        viewModelScope.launch {
            prefs.customFamilyProfiles.collect { map ->
                customProfilesMap = map
                rebuildPairedMembersList()
            }
        }

        viewModelScope.launch {
            prefs.userProfile
                .map { CloudUser.normalizePhone(it.phone) }
                .distinctUntilChanged()
                .collect { normOwn ->
                    _uiState.update { it.copy(ownPhone = normOwn) }
                    attachUserDocListener(normOwn)
                }
        }
    }

    private fun attachUserDocListener(normOwn: String) {
        userDocReg?.remove()
        userDocReg = null
        clearAllLiveListeners()

        if (normOwn.isBlank()) {
            pairedPhoneOrder = emptyList()
            rebuildPairedMembersList()
            return
        }

        userDocReg = firestoreSync.observeUserDoc(normOwn) { cloudUser ->
            val newPhones = cloudUser?.familyMembers
                ?.map { CloudUser.normalizePhone(it) }
                ?.filter { it.isNotBlank() && it != normOwn }
                ?.distinct()
                ?: emptyList()

            viewModelScope.launch {
                syncLiveStatusListeners(newPhones)
            }
        }
    }

    private suspend fun syncLiveStatusListeners(newPhones: List<String>) {
        pairedPhoneOrder = newPhones

        // Remove listeners for unpaired members
        val removed = liveStatusRegs.keys.filter { it !in newPhones }
        for (phone in removed) {
            liveStatusRegs.remove(phone)?.remove()
            liveStatusCache.remove(phone)
            lastUpdatedByPhone.remove(phone)
        }

        // Attach ONE persistent listener per newly paired member
        for (phone in newPhones) {
            if (!contactCache.containsKey(phone)) {
                withContext(Dispatchers.IO) {
                    val contact = ContactsHelper.findContactByPhone(context, phone)
                    contactCache[phone] = contact?.let { it.name to it.photoUri }
                    birthdayCache[phone] = ContactsHelper.getContactBirthday(context, phone)
                }
            }
            ensureLiveObserver(phone)
        }

        // Ensure selectedMemberPhone stays valid
        val currentSel = _uiState.value.selectedMemberPhone
        val nextSel = if (currentSel in newPhones) currentSel else newPhones.firstOrNull().orEmpty()
        if (nextSel != currentSel) {
            _uiState.update { it.copy(selectedMemberPhone = nextSel, fallbackWeather = null) }
            prefs.setSelectedMemberPhone(nextSel)
        }

        rebuildPairedMembersList()
        if (isWatcherActive) {
            restartHeartbeatForSelected()
        }
    }

    private fun ensureLiveObserver(phone: String) {
        if (liveStatusRegs.containsKey(phone)) return
        val reg = firestoreSync.observeLiveStatus(phone) { status ->
            liveStatusCache[phone] = status
            if (status != null) {
                lastUpdatedByPhone[phone] = status.updatedAt
                status.fallAlert?.let { fall ->
                    if (System.currentTimeMillis() - fall.timestamp < 5 * 60_000L &&
                        _uiState.value.selectedMember?.normalizedPhone == phone
                    ) {
                        _uiState.update { it.copy(fallEvent = fall, isFallAlertActive = true) }
                    }
                }
                if (_uiState.value.selectedMember?.normalizedPhone == phone &&
                    status.weather == null &&
                    status.location != null &&
                    (status.location.latitude != 0.0 || status.location.longitude != 0.0) &&
                    _uiState.value.fallbackWeather == null
                ) {
                    viewModelScope.launch {
                        weatherRepo.getWeather(status.location.latitude, status.location.longitude)?.let { w ->
                            _uiState.update { it.copy(fallbackWeather = w) }
                        }
                    }
                }
            }
            rebuildPairedMembersList()
        }
        if (reg != null) {
            liveStatusRegs[phone] = reg
        }
    }

    private fun rebuildPairedMembersList() {
        val list = pairedPhoneOrder.map { phone ->
            ensureLiveObserver(phone)
            val status = liveStatusCache[phone]
            val custom = customProfilesMap[phone]
            val contact = contactCache[phone]
            val bday = birthdayCache[phone]

            val name = custom?.name?.ifBlank { null }
                ?: contact?.first?.ifBlank { null }
                ?: status?.name?.ifBlank { null }
                ?: phone

            val photo = custom?.photoUri?.ifBlank { null }
                ?: contact?.second

            PairedMemberLive(
                normalizedPhone = phone,
                displayPhone = phone,
                displayName = name,
                photoUri = photo,
                birthday = bday,
                liveStatus = status
            )
        }

        val currentSel = _uiState.value.selectedMemberPhone
        val validSel = if (currentSel in pairedPhoneOrder) currentSel else pairedPhoneOrder.firstOrNull().orEmpty()
        _uiState.update {
            it.copy(
                pairedMembers = list,
                selectedMemberPhone = validSel
            )
        }
    }

    fun selectMember(phone: String) {
        val norm = CloudUser.normalizePhone(phone)
        if (norm.isBlank()) return
        val own = _uiState.value.ownPhone
        _uiState.update { it.copy(selectedMemberPhone = norm, fallbackWeather = null) }
        viewModelScope.launch {
            prefs.setSelectedMemberPhone(norm)
            RemoteLogger.action(own, "Dashboard", "SelectedPairedMember", mapOf("targetPhone" to norm))
            if (isWatcherActive) {
                restartHeartbeatForSelected()
            }
        }
    }

    fun refreshOwnLocationStatus() {
        val issue = when {
            !locationRepo.hasLocationPermission() ->
                "Location permission missing — tap to grant so your paired family sees your location & weather."
            !locationRepo.isSystemLocationEnabled() ->
                "Device Location (GPS) is OFF — tap to turn on Location for live tracking & weather."
            else -> null
        }
        _uiState.update { it.copy(ownLocationIssue = issue) }
    }

    fun setWatcherActive(active: Boolean) {
        val currentTarget = _uiState.value.selectedMember?.normalizedPhone.orEmpty()
        if (isWatcherActive == active &&
            active == (heartbeatJob?.isActive == true) &&
            (!active || activeHeartbeatTarget == currentTarget)
        ) return
        isWatcherActive = active
        val own = _uiState.value.ownPhone
        if (active) {
            refreshOwnLocationStatus()
            restartHeartbeatForSelected()
            startOwnForegroundPublisher()
            RemoteLogger.action(own, "Dashboard", "WatcherEnteredDashboard", mapOf("target" to _uiState.value.selectedMemberPhone))
        } else {
            heartbeatJob?.cancel()
            heartbeatJob = null
            ownPublisherJob?.cancel()
            ownPublisherJob = null
            val targetToClear = activeHeartbeatTarget
            activeHeartbeatTarget = ""
            if (targetToClear.isNotBlank() && own.isNotBlank()) {
                CoroutineScope(NonCancellable + Dispatchers.IO).launch {
                    firestoreSync.setWatcherHeartbeat(targetToClear, own, active = false)
                    RemoteLogger.action(own, "Dashboard", "WatcherLeftDashboard_PausedTarget", mapOf("target" to targetToClear))
                }
            }
        }
    }

    private fun startOwnForegroundPublisher() {
        ownPublisherJob?.cancel()
        val own = _uiState.value.ownPhone
        if (!isWatcherActive || own.isBlank() || pairedPhoneOrder.isEmpty()) return
        ownPublisherJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive && isWatcherActive) {
                publishOwnSnapshotFromForeground(own)
                delay(12_000L)
            }
        }
    }

    private suspend fun publishOwnSnapshotFromForeground(ownPhone: String) {
        refreshOwnLocationStatus()
        val profile = runCatching { prefs.userProfile.first() }.getOrNull()
        val installId = runCatching { prefs.getOrCreateInstallId() }.getOrDefault("")
        val loc = locationRepo.getCurrentAccurateLocation()
        val battery = runCatching { telemetryRepo.getBatteryStatus() }.getOrNull()
        val sound = runCatching { telemetryRepo.getSoundMode() }.getOrNull()
        val device = runCatching { telemetryRepo.getDeviceState() }.getOrNull()
        val activity = runCatching { telemetryRepo.getActivityStatus(loc) }.getOrNull()

        val now = System.currentTimeMillis()
        if (loc != null && (loc.latitude != 0.0 || loc.longitude != 0.0) &&
            (cachedOwnWeather == null || (now - lastOwnWeatherAt) > 10 * 60_000L)
        ) {
            weatherRepo.getWeather(loc.latitude, loc.longitude)?.let {
                cachedOwnWeather = it
                lastOwnWeatherAt = now
            }
        }

        val fields = mutableMapOf<String, Any?>(
            "name" to (profile?.name?.ifBlank { "Family Member" } ?: "Family Member"),
            "installId" to installId,
            "battery" to battery,
            "soundMode" to sound,
            "deviceState" to device,
            "activity" to activity
        )
        if (loc != null && (loc.latitude != 0.0 || loc.longitude != 0.0)) {
            fields["location"] = loc
        }
        cachedOwnWeather?.let { fields["weather"] = it }
        firestoreSync.publishLiveFields(ownPhone, fields)
    }

    private fun restartHeartbeatForSelected() {
        val own = _uiState.value.ownPhone
        val target = _uiState.value.selectedMember?.normalizedPhone.orEmpty()
        if (activeHeartbeatTarget.isNotBlank() && activeHeartbeatTarget != target && own.isNotBlank()) {
            val prev = activeHeartbeatTarget
            CoroutineScope(NonCancellable + Dispatchers.IO).launch {
                firestoreSync.setWatcherHeartbeat(prev, own, active = false)
            }
        }
        heartbeatJob?.cancel()
        if (!isWatcherActive || target.isBlank() || own.isBlank()) {
            activeHeartbeatTarget = ""
            return
        }
        activeHeartbeatTarget = target
        heartbeatJob = viewModelScope.launch {
            var first = true
            while (isActive) {
                firestoreSync.setWatcherHeartbeat(target, own, active = true, requestRefresh = first)
                first = false
                delay(15_000L)
            }
        }
        if (ownPublisherJob?.isActive != true) {
            startOwnForegroundPublisher()
        }
    }

    // ── Per-Module & Master Refresh Controls ──────────────────────────────────

    fun refreshLocation() = requestModuleRefresh("map")
    fun fetchAllTelemetry() = requestModuleRefresh("all")
    fun fetchBattery() = requestModuleRefresh("battery")
    fun fetchSoundMode() = requestModuleRefresh("sound")
    fun fetchDeviceState() = requestModuleRefresh("device")
    fun fetchActivity() = requestModuleRefresh("activity")
    fun fetchWeatherCard() = requestModuleRefresh("weather")

    private fun requestModuleRefresh(module: String) {
        val own = _uiState.value.ownPhone
        val target = _uiState.value.selectedMember?.normalizedPhone.orEmpty()
        if (target.isBlank()) return

        viewModelScope.launch {
            telemetryGate.recordOneShot(module)
            setModuleLoading(module, true)
            try {
                val reqTs = System.currentTimeMillis()
                firestoreSync.requestRefresh(target, own)

                // Wait cleanly up to 3.5s for the remote device to publish fresh data
                val deadline = reqTs + 3_500L
                while (System.currentTimeMillis() < deadline) {
                    val lastTs = lastUpdatedByPhone[target] ?: 0L
                    if (lastTs >= reqTs) break
                    delay(300L)
                }

                // Direct read fallback
                firestoreSync.getLiveStatus(target)?.let { fresh ->
                    liveStatusCache[target] = fresh
                    lastUpdatedByPhone[target] = fresh.updatedAt
                    rebuildPairedMembersList()
                }

                // Weather fallback from remote coordinates whenever weather field is missing or user tapped Weather
                val selectedStatus = liveStatusCache[target]
                if ((module == "weather" || module == "all" || module == "map") &&
                    (selectedStatus?.weather == null || module == "weather") &&
                    selectedStatus?.location != null
                ) {
                    val loc = selectedStatus.location
                    if (loc.latitude != 0.0 || loc.longitude != 0.0) {
                        weatherRepo.getWeather(loc.latitude, loc.longitude)?.let { w ->
                            _uiState.update { it.copy(fallbackWeather = w) }
                        }
                    }
                }
            } catch (e: Throwable) {
                RemoteLogger.error(own, "Dashboard", "Refresh error for $module on $target", e)
            } finally {
                setModuleLoading(module, false)
            }
        }
    }

    private fun setModuleLoading(module: String, loading: Boolean) {
        _uiState.update {
            when (module) {
                "map" -> it.copy(isMapRefreshing = loading)
                "battery" -> it.copy(isBatteryLoading = loading)
                "sound" -> it.copy(isSoundLoading = loading)
                "device" -> it.copy(isDeviceLoading = loading)
                "activity" -> it.copy(isActivityLoading = loading)
                "weather" -> it.copy(isWeatherLoading = loading)
                else -> it.copy(
                    isMapRefreshing = loading,
                    isBatteryLoading = loading,
                    isSoundLoading = loading,
                    isDeviceLoading = loading,
                    isActivityLoading = loading,
                    isWeatherLoading = loading
                )
            }
        }
    }

    fun updateMemberProfile(phone: String, newName: String, newPhotoUri: String?) {
        val own = _uiState.value.ownPhone
        viewModelScope.launch {
            prefs.saveCustomMemberProfile(phone, newName, newPhotoUri)
            RemoteLogger.action(own, "Dashboard", "MemberProfileEdited", mapOf("targetPhone" to phone, "newName" to newName))
            _uiState.update { it.copy(statusMessage = "Updated profile for $newName") }
        }
    }

    fun stopSessionWithSelected() {
        val own = _uiState.value.ownPhone
        val target = _uiState.value.selectedMember ?: return
        viewModelScope.launch {
            setWatcherActive(false)
            val ok = firestoreSync.unpairMember(own, target.normalizedPhone)
            _uiState.update {
                it.copy(
                    statusMessage = if (ok) {
                        "Stopped sharing & tracking with ${target.displayName}"
                    } else {
                        "Could not disconnect. Check internet connection."
                    }
                )
            }
        }
    }

    fun onFallDetected(event: FallEvent) {
        _uiState.update { it.copy(fallEvent = event, isFallAlertActive = true) }
    }

    fun dismissFallAlert() {
        _uiState.update { it.copy(isFallAlertActive = false) }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    private fun clearAllLiveListeners() {
        liveStatusRegs.values.forEach { it.remove() }
        liveStatusRegs.clear()
        liveStatusCache.clear()
        lastUpdatedByPhone.clear()
    }

    override fun onCleared() {
        super.onCleared()
        setWatcherActive(false)
        ownPublisherJob?.cancel()
        userDocReg?.remove()
        clearAllLiveListeners()
    }
}
