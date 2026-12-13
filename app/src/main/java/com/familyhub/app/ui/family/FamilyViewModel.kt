package com.familyhub.app.ui.family

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.familyhub.app.data.local.AppPreferences
import com.familyhub.app.data.model.CloudUser
import com.familyhub.app.data.model.ContactFamilyMember
import com.familyhub.app.data.model.CustomMemberProfile
import com.familyhub.app.data.model.FamilyRequest
import com.familyhub.app.data.remote.FirestoreSessionManager
import com.familyhub.app.data.remote.RemoteLogger
import com.familyhub.app.service.ReceiverForegroundService
import com.familyhub.app.util.ContactsHelper
import com.familyhub.app.util.NotificationHelper
import com.familyhub.app.util.SimpleContact
import com.google.firebase.firestore.ListenerRegistration
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class FamilyUiState(
    val pairedMembers: List<ContactFamilyMember> = emptyList(),
    val incomingPairRequests: List<FamilyRequest> = emptyList(),
    val registeredContacts: List<ContactFamilyMember> = emptyList(),
    val pendingSentPhones: Set<String> = emptySet(),
    val isScanning: Boolean = false,
    val ownPhone: String = "",
    val ownName: String = "",
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

@HiltViewModel
class FamilyViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: AppPreferences,
    private val firestoreSync: FirestoreSessionManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(FamilyUiState())
    val uiState: StateFlow<FamilyUiState> = _uiState.asStateFlow()

    private var ownCloudUser: CloudUser? = null
    private var cachedContacts: List<SimpleContact> = emptyList()
    private var cachedRegisteredUsers: List<CloudUser> = emptyList()
    private var cachedIgnoredPhones: Set<String> = emptySet()
    private var cachedCustomProfiles: Map<String, CustomMemberProfile> = emptyMap()
    private val seenPairReqPhones = mutableSetOf<String>()
    private val pendingSentPhones = mutableSetOf<String>()
    private var reRegisterAttemptedForPhone = ""

    private var allUsersReg: ListenerRegistration? = null
    private var ownUserDocReg: ListenerRegistration? = null
    private var incomingPairReg: ListenerRegistration? = null

    init {
        viewModelScope.launch {
            prefs.customFamilyProfiles.collect { profiles ->
                cachedCustomProfiles = profiles
                recomputeMatchedContacts()
            }
        }

        viewModelScope.launch {
            prefs.userProfile
                .map { CloudUser.normalizePhone(it.phone) to it.name }
                .distinctUntilChanged()
                .collect { (normOwn, name) ->
                    _uiState.update { it.copy(ownPhone = normOwn, ownName = name) }
                    ownUserDocReg?.remove()
                    incomingPairReg?.remove()
                    if (normOwn.isNotBlank()) {
                        listenToOwnUserDoc(normOwn)
                        listenToIncomingPairRequests(normOwn)
                    }
                    recomputeMatchedContacts()
                }
        }

        viewModelScope.launch {
            prefs.ignoredContactPhones.collect { ignored ->
                cachedIgnoredPhones = ignored
                recomputeMatchedContacts()
            }
        }

        allUsersReg = firestoreSync.observeAllRegisteredUsers { users ->
            cachedRegisteredUsers = users
            recomputeMatchedContacts()
        }

        syncContactsAndFamily()
    }

    fun syncContactsAndFamily() {
        viewModelScope.launch {
            _uiState.update { it.copy(isScanning = true, errorMessage = null) }
            try {
                cachedContacts = withContext(Dispatchers.IO) {
                    ContactsHelper.getAllDeviceContacts(context)
                }
                recomputeMatchedContacts()
                RemoteLogger.action(_uiState.value.ownPhone, "Family", "ContactsSynced", mapOf("contactCount" to cachedContacts.size))
            } catch (e: Exception) {
                RemoteLogger.error(_uiState.value.ownPhone, "Family", "Contacts sync failed", e)
            } finally {
                _uiState.update { it.copy(isScanning = false) }
            }
        }
    }

    private fun listenToOwnUserDoc(ownPhone: String) {
        ownUserDocReg = firestoreSync.observeUserDoc(ownPhone) { user ->
            ownCloudUser = user
            if (user == null && reRegisterAttemptedForPhone != ownPhone) {
                reRegisterAttemptedForPhone = ownPhone
                viewModelScope.launch {
                    val profile = prefs.userProfile.first()
                    if (profile.phone.isNotBlank()) {
                        val installId = prefs.getOrCreateInstallId()
                        val token = prefs.ownFcmToken.first()
                        firestoreSync.registerOrUpdateUser(
                            phoneNumber = profile.phone,
                            name = profile.name,
                            installId = installId,
                            fcmToken = token,
                            shareDurationMinutes = profile.shareDurationMinutes
                        )
                    }
                }
            }
            recomputeMatchedContacts()
        }
    }

    private fun recomputeMatchedContacts() {
        val ownPhone = _uiState.value.ownPhone
        if (ownPhone.isBlank()) return

        viewModelScope.launch(Dispatchers.IO) {
            val pairedPhones = ownCloudUser?.familyMembers
                ?.map { CloudUser.normalizePhone(it) }
                ?.filter { it.isNotBlank() }
                ?.toSet()
                ?: emptySet()

            val registeredPhoneMap = cachedRegisteredUsers.associateBy { CloudUser.normalizePhone(it.phoneNumber) }

            val pairedList = mutableListOf<ContactFamilyMember>()
            val hubUsersInContacts = mutableListOf<ContactFamilyMember>()

            for (famPhone in pairedPhones) {
                if (famPhone == ownPhone) continue
                val user = registeredPhoneMap[famPhone]
                val contact = cachedContacts.firstOrNull { CloudUser.normalizePhone(it.phone) == famPhone }
                    ?: ContactsHelper.findContactByPhone(context, famPhone)
                val custom = cachedCustomProfiles[famPhone]
                val displayName = custom?.name?.ifBlank { null }
                    ?: contact?.name?.ifBlank { null }
                    ?: user?.name?.ifBlank { null }
                    ?: famPhone
                val displayPhoto = custom?.photoUri?.ifBlank { null } ?: contact?.photoUri

                pairedList.add(
                    ContactFamilyMember(
                        phone = contact?.phone ?: user?.rawPhone ?: famPhone,
                        normalizedPhone = famPhone,
                        name = displayName,
                        photoUri = displayPhoto,
                        isRegisteredOnHub = true,
                        isFamilyMember = true
                    )
                )
            }

            val seenDiscovered = mutableSetOf<String>()
            for (c in cachedContacts) {
                val norm = CloudUser.normalizePhone(c.phone)
                if (norm.isBlank() || norm == ownPhone || norm in pairedPhones || norm in cachedIgnoredPhones) continue
                if (!seenDiscovered.add(norm)) continue

                val user = registeredPhoneMap[norm] ?: continue
                hubUsersInContacts.add(
                    ContactFamilyMember(
                        phone = c.phone,
                        normalizedPhone = norm,
                        name = c.name.ifBlank { user.name.ifBlank { norm } },
                        photoUri = c.photoUri,
                        isRegisteredOnHub = true,
                        isFamilyMember = false,
                        hasPendingRequestSent = norm in pendingSentPhones
                    )
                )
            }

            pendingSentPhones.removeAll { it in pairedPhones }

            val currentIncoming = _uiState.value.incomingPairRequests.filter {
                CloudUser.normalizePhone(it.requesterPhone) !in pairedPhones
            }

            _uiState.update {
                it.copy(
                    pairedMembers = pairedList,
                    registeredContacts = hubUsersInContacts,
                    pendingSentPhones = pendingSentPhones.toSet(),
                    incomingPairRequests = currentIncoming
                )
            }
        }
    }

    private fun listenToIncomingPairRequests(ownPhone: String) {
        incomingPairReg = firestoreSync.observeIncomingPairRequests(ownPhone) { requests ->
            val paired = ownCloudUser?.familyMembers?.map { CloudUser.normalizePhone(it) }?.toSet() ?: emptySet()
            val valid = requests.filter {
                CloudUser.normalizePhone(it.requesterPhone) !in paired && it.status == "PENDING"
            }
            val newOnes = valid.filter { it.requesterPhone !in seenPairReqPhones }
            newOnes.forEach { req ->
                NotificationHelper.showFamilyRequest(context, req.requesterName.ifBlank { req.requesterPhone })
            }
            seenPairReqPhones.clear()
            seenPairReqPhones.addAll(valid.map { it.requesterPhone })
            _uiState.update { it.copy(incomingPairRequests = valid) }
        }
    }

    fun sendPairRequest(targetPhone: String, targetName: String = "") {
        val ownPhone = _uiState.value.ownPhone
        val ownName = _uiState.value.ownName.ifBlank { "Family Member" }
        if (ownPhone.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Please register your phone number in Settings first.") }
            return
        }
        val normTarget = CloudUser.normalizePhone(targetPhone)
        if (normTarget.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Please enter a valid phone number.") }
            return
        }
        if (normTarget == ownPhone) {
            _uiState.update { it.copy(errorMessage = "You cannot pair with your own phone number.") }
            return
        }

        viewModelScope.launch {
            val installId = prefs.getOrCreateInstallId()
            // Ensure own profile doc exists in Firestore before initiating request
            if (ownCloudUser == null) {
                val profile = prefs.userProfile.first()
                val token = prefs.ownFcmToken.first()
                firestoreSync.registerOrUpdateUser(
                    phoneNumber = profile.phone.ifBlank { ownPhone },
                    name = ownName,
                    installId = installId,
                    fcmToken = token,
                    shareDurationMinutes = profile.shareDurationMinutes
                )
            }
            val success = firestoreSync.sendPairRequest(ownPhone, ownName, installId, targetPhone)
            if (success) {
                ReceiverForegroundService.startMonitoring(context)
                pendingSentPhones.add(normTarget)
                recomputeMatchedContacts()
                _uiState.update {
                    it.copy(
                        pendingSentPhones = pendingSentPhones.toSet(),
                        statusMessage = "Pairing request sent to ${targetName.ifBlank { normTarget }}!"
                    )
                }
            } else {
                val err = firestoreSync.lastErrorMessage
                    ?: "Could not send pairing request. Check internet & Firebase connection."
                _uiState.update {
                    it.copy(errorMessage = err)
                }
            }
        }
    }

    fun acceptPairRequest(requesterPhone: String) {
        val ownPhone = _uiState.value.ownPhone
        if (ownPhone.isBlank() || requesterPhone.isBlank()) return

        viewModelScope.launch {
            val success = firestoreSync.acceptPairRequest(ownPhone, requesterPhone)
            if (success) {
                ReceiverForegroundService.startMonitoring(context)
            }
            _uiState.update {
                if (success) {
                    it.copy(statusMessage = "Paired! Live location & telemetry are now active.")
                } else {
                    it.copy(errorMessage = "Failed to complete pairing. Try again.")
                }
            }
        }
    }

    fun declinePairRequest(requesterPhone: String) {
        val ownPhone = _uiState.value.ownPhone
        if (ownPhone.isBlank() || requesterPhone.isBlank()) return
        viewModelScope.launch {
            firestoreSync.declinePairRequest(ownPhone, requesterPhone)
        }
    }

    fun ignoreContact(normalizedPhone: String) {
        viewModelScope.launch {
            prefs.ignoreContactPhone(normalizedPhone)
            RemoteLogger.action(_uiState.value.ownPhone, "Family", "IgnoredContact", mapOf("phone" to normalizedPhone))
            _uiState.update { it.copy(statusMessage = "Contact ignored") }
        }
    }

    fun unpairMember(targetPhone: String) {
        val ownPhone = _uiState.value.ownPhone
        if (ownPhone.isBlank() || targetPhone.isBlank()) return
        viewModelScope.launch {
            val ok = firestoreSync.unpairMember(ownPhone, targetPhone)
            _uiState.update {
                if (ok) {
                    it.copy(statusMessage = "Stopped sharing & watching with $targetPhone")
                } else {
                    it.copy(errorMessage = "Could not stop session. Try again.")
                }
            }
        }
    }

    fun updateMemberProfile(phone: String, name: String, photoUri: String?) {
        viewModelScope.launch {
            prefs.saveCustomMemberProfile(phone, name, photoUri)
            RemoteLogger.action(_uiState.value.ownPhone, "Family", "EditedMemberProfile", mapOf("target" to phone, "name" to name))
            _uiState.update { it.copy(statusMessage = "Updated profile for $name") }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        allUsersReg?.remove()
        ownUserDocReg?.remove()
        incomingPairReg?.remove()
    }
}
