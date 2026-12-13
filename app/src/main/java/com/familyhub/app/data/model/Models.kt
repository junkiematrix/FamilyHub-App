package com.familyhub.app.data.model

import com.familyhub.app.util.ShareHelper
import com.google.android.gms.maps.model.LatLng
import com.google.firebase.firestore.PropertyName

// ── Location ──────────────────────────────────────────────────────────────────
data class LocationData(
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val accuracy: Float = 0f,
    val altitude: Double = 0.0,
    val speed: Float = 0f,         // m/s
    val timestamp: Long = System.currentTimeMillis(),
    val address: String = ""
) {
    fun toLatLng() = LatLng(latitude, longitude)
}

// ── Weather ───────────────────────────────────────────────────────────────────
data class WeatherData(
    val temperature: Double = 0.0,
    val feelsLike: Double = 0.0,
    val humidity: Int = 0,
    val condition: WeatherCondition = WeatherCondition.UNKNOWN,
    val conditionDescription: String = "",
    val windSpeed: Double = 0.0,
    val localTime: String = "",
    val timezone: String = ""
)

enum class WeatherCondition {
    CLEAR, PARTLY_CLOUDY, CLOUDY, RAINY, STORMY, SNOWY, FOGGY, UNKNOWN
}

// ── Battery ───────────────────────────────────────────────────────────────────
data class BatteryData(
    val percentage: Int = 0,
    @get:PropertyName("isCharging")
    val isCharging: Boolean = false,
    val chargingType: ChargingType = ChargingType.NONE,
    val health: Int = 0,
    val temperature: Float = 0f
)

enum class ChargingType { NONE, USB, AC, WIRELESS }

// ── Sound Mode ────────────────────────────────────────────────────────────────
enum class SoundMode { RINGER, VIBRATE, SILENT }

data class SoundModeData(
    val mode: SoundMode = SoundMode.RINGER,
    val volume: Int = 0,
    val maxVolume: Int = 7,
    val doNotDisturb: Boolean = false
)

// ── Device State ──────────────────────────────────────────────────────────────
data class DeviceStateData(
    @get:PropertyName("isLocked")
    val isLocked: Boolean = false,
    val screenBrightness: Int = 128,
    @get:PropertyName("isScreenOn")
    val isScreenOn: Boolean = true,
    val wifiConnected: Boolean = false,
    val wifiSsid: String = ""
)

// ── Activity ──────────────────────────────────────────────────────────────────
enum class ActivityType {
    STILL, WALKING, RUNNING, ON_BICYCLE, IN_VEHICLE, TILTING, UNKNOWN
}

data class ActivityData(
    val type: ActivityType = ActivityType.UNKNOWN,
    val confidence: Int = 0,
    val speedKmh: Float = 0f,
    val stepCount: Int = 0
)

// ── Telemetry Bundle ──────────────────────────────────────────────────────────
data class TelemetryData(
    val battery: BatteryData? = null,
    val soundMode: SoundModeData? = null,
    val deviceState: DeviceStateData? = null,
    val activity: ActivityData? = null,
    val weather: WeatherData? = null,
    val lastUpdated: Long = 0L,
    val receiverFcmToken: String = ""
)

// ── Fall Event ────────────────────────────────────────────────────────────────
data class FallEvent(
    val timestamp: Long = System.currentTimeMillis(),
    val peakAcceleration: Float = 0f,
    val location: LocationData? = null,
    @get:PropertyName("isMockEvent")
    val isMockEvent: Boolean = false
)

// ── App Role & Legacy Navigation Support ──────────────────────────────────────
enum class AppRole { REQUESTER, RECEIVER, NONE }

enum class RequestStatus {
    PENDING,
    ACCEPTED,
    DECLINED,
    EXPIRED,
    ENDED
}

data class BirthdayInfo(
    val birthdayDate: String = "",
    val daysRemaining: Int = 0,
    val nextAge: Int? = null,
    val contactName: String = "",
    val isToday: Boolean = false
)

data class ContactDetails(
    val name: String = "",
    val phoneNumber: String = "",
    val photoUri: String? = null,
    val birthday: BirthdayInfo? = null
)

// ── User Profile & Customization ──────────────────────────────────────────────
enum class ThemeMode { SYSTEM, DARK, LIGHT }
enum class MapTypeChoice { NORMAL, SATELLITE, TERRAIN }

data class UserProfile(
    val name: String = "My Device",
    val phone: String = "",
    val emergencyContact: String = "",
    val deviceInviteCode: String = "",
    val installId: String = "",
    val shareDurationMinutes: Int = -1, // -1 = Until Stopped
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val mapType: MapTypeChoice = MapTypeChoice.NORMAL,
    val fallSensitivityG: Float = 2.5f,
    val soundAlertsEnabled: Boolean = true,
    val vibrationEnabled: Boolean = true,
    val silentRefreshNotifications: Boolean = false,
    val compactDashboard: Boolean = false,
    val githubUrl: String = ShareHelper.DEFAULT_GITHUB_URL,
    val logWebhookUrl: String = ""
)

// ── Timer Options ─────────────────────────────────────────────────────────────
enum class LocationDuration(val minutes: Int, val label: String) {
    FIVE(5, "5 min"),
    FIFTEEN(15, "15 min"),
    THIRTY(30, "30 min"),
    UNTIL_STOPPED(-1, "Until Stopped")
}

// ── Cloud User Profile in Firestore (`users/{phoneNumber}`) ──────────────────
data class CloudUser(
    val phoneNumber: String = "",
    val rawPhone: String = "",
    val name: String = "",
    val installId: String = "",
    val fcmToken: String = "",
    val familyMembers: List<String> = emptyList(), // Bidirectional paired phones
    val shareDurationMinutes: Int = -1,            // -1 = Until Stopped
    val shareExpiresAt: Long = 0L,                 // 0L when Until Stopped
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        fun normalizePhone(raw: String): String {
            val digits = raw.filter { it.isDigit() }
            return if (digits.length >= 10) digits.takeLast(10) else digits
        }
    }
}

// ── In-App Device Pairing Request (`users/{targetPhone}/family_requests/{from}`) ─
data class FamilyRequest(
    val requesterPhone: String = "",
    val requesterName: String = "",
    val requesterInstallId: String = "",
    val receiverPhone: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val status: String = "PENDING"
)

// ── Live Device Telemetry Document (`live_status/{phoneNumber}`) ──────────────
data class LiveDeviceStatus(
    val phoneNumber: String = "",
    val name: String = "",
    val installId: String = "",
    @get:PropertyName("isStreamingLocation")
    val isStreamingLocation: Boolean = false,
    val shareDurationMinutes: Int = -1,
    val shareExpiresAt: Long = 0L,
    val location: LocationData? = null,
    val battery: BatteryData? = null,
    val soundMode: SoundModeData? = null,
    val deviceState: DeviceStateData? = null,
    val activity: ActivityData? = null,
    val weather: WeatherData? = null,
    val fallAlert: FallEvent? = null,
    val updatedAt: Long = 0L
)

// ── Watcher Presence & Refresh Signal (`watch_signals/{targetPhone}`) ─────────
data class WatchSignal(
    val targetPhone: String = "",
    val watchers: Map<String, Long> = emptyMap(), // watcherPhone -> last heartbeat epoch ms
    val refreshRequestedAt: Long = 0L
)

// ── Combined Contact & Hub Status for Family / Pairing Tab ────────────────────
data class ContactFamilyMember(
    val phone: String = "",
    val normalizedPhone: String = "",
    val name: String = "",
    val photoUri: String? = null,
    val isRegisteredOnHub: Boolean = false,
    val isFamilyMember: Boolean = false,
    val hasPendingRequestSent: Boolean = false,
    val hasPendingRequestReceived: Boolean = false
)

// ── UI Display State for a Paired Family Member on Dashboard ──────────────────
data class PairedMemberLive(
    val normalizedPhone: String = "",
    val displayPhone: String = "",
    val displayName: String = "Family Member",
    val photoUri: String? = null,
    val birthday: BirthdayInfo? = null,
    val liveStatus: LiveDeviceStatus? = null
)

// ── Custom Editable Profile for a Family Member ──────────────────────────────
data class CustomMemberProfile(
    val phone: String = "",
    val name: String = "",
    val photoUri: String? = null
)

// ── Compatibility / Event Payloads ────────────────────────────────────────────
data class ApprovalRequest(
    val id: String = "",
    val requesterName: String = "",
    val requesterDeviceId: String = "",
    val requesterFcmToken: String = "",
    val pairingCode: String = "",
    val timestamp: Long = System.currentTimeMillis()
)

object FcmCommand {
    const val REQUEST_LOCATION     = "REQUEST_LOCATION"
    const val STOP_LOCATION        = "STOP_LOCATION"
    const val REQUEST_TELEMETRY    = "REQUEST_TELEMETRY"
    const val FALL_ALERT           = "FALL_ALERT"
    const val APPROVAL_REQUEST     = "APPROVAL_REQUEST"
    const val APPROVAL_RESPONSE    = "APPROVAL_RESPONSE"
    const val LOCATION_UPDATE      = "LOCATION_UPDATE"
    const val TELEMETRY_UPDATE     = "TELEMETRY_UPDATE"
    const val END_SESSION          = "END_SESSION"
    const val TIMER_UPDATE         = "TIMER_UPDATE"
}
