package com.familyhub.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.familyhub.app.data.model.CloudUser
import com.familyhub.app.data.model.CustomMemberProfile
import com.familyhub.app.data.model.UserProfile
import com.familyhub.app.util.ShareHelper
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "family_hub_prefs")

@Singleton
class AppPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        val KEY_INSTALL_ID             = stringPreferencesKey("install_id")
        val KEY_USER_PROFILE           = stringPreferencesKey("user_profile")
        val KEY_OWN_FCM_TOKEN          = stringPreferencesKey("own_fcm_token")
        val KEY_LAST_LAT               = floatPreferencesKey("last_lat")
        val KEY_LAST_LNG               = floatPreferencesKey("last_lng")
        val KEY_IGNORED_CONTACT_PHONES = stringSetPreferencesKey("ignored_contact_phones")
        val KEY_CUSTOM_FAMILY_PROFILES = stringPreferencesKey("custom_family_profiles")
        val KEY_SHARE_DURATION_MIN     = intPreferencesKey("share_duration_minutes")
        val KEY_SHARE_EXPIRES_AT       = longPreferencesKey("share_expires_at")
        val KEY_SELECTED_MEMBER_PHONE  = stringPreferencesKey("selected_member_phone")
    }

    private val gson = Gson()

    suspend fun getOrCreateInstallId(): String {
        val existing = context.dataStore.data
            .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
            .first()[KEY_INSTALL_ID]
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        context.dataStore.edit { it[KEY_INSTALL_ID] = created }
        return created
    }

    val userProfile: Flow<UserProfile> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { prefs ->
            val json = prefs[KEY_USER_PROFILE]
            val parsed = if (!json.isNullOrBlank()) {
                runCatching { gson.fromJson(json, UserProfile::class.java) }.getOrNull() ?: UserProfile()
            } else {
                UserProfile()
            }
            val cleanUrl = if (
                parsed.githubUrl.isBlank() ||
                parsed.githubUrl == "https://github.com" ||
                parsed.githubUrl.startsWith("https://github.com/junkiematrix/FamilyHub-App/releases/download/")
            ) {
                ShareHelper.DEFAULT_GITHUB_URL
            } else {
                parsed.githubUrl
            }
            parsed.copy(githubUrl = cleanUrl)
        }

    suspend fun setUserProfile(profile: UserProfile) {
        context.dataStore.edit {
            it[KEY_USER_PROFILE] = gson.toJson(profile)
            it[KEY_SHARE_DURATION_MIN] = profile.shareDurationMinutes
        }
    }

    val ownFcmToken: Flow<String> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[KEY_OWN_FCM_TOKEN] ?: "" }

    suspend fun setOwnFcmToken(token: String) {
        context.dataStore.edit { it[KEY_OWN_FCM_TOKEN] = token }
    }

    val shareDurationMinutes: Flow<Int> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[KEY_SHARE_DURATION_MIN] ?: -1 }

    val shareExpiresAt: Flow<Long> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[KEY_SHARE_EXPIRES_AT] ?: 0L }

    suspend fun setShareDuration(minutes: Int, expiresAt: Long) {
        context.dataStore.edit { prefs ->
            prefs[KEY_SHARE_DURATION_MIN] = minutes
            prefs[KEY_SHARE_EXPIRES_AT] = expiresAt
            val current = prefs[KEY_USER_PROFILE]?.let { json ->
                runCatching { gson.fromJson(json, UserProfile::class.java) }.getOrNull()
            } ?: UserProfile()
            prefs[KEY_USER_PROFILE] = gson.toJson(current.copy(shareDurationMinutes = minutes))
        }
    }

    val selectedMemberPhone: Flow<String> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[KEY_SELECTED_MEMBER_PHONE] ?: "" }

    suspend fun setSelectedMemberPhone(phone: String) {
        context.dataStore.edit { it[KEY_SELECTED_MEMBER_PHONE] = CloudUser.normalizePhone(phone) }
    }

    suspend fun setLastKnownLocation(lat: Float, lng: Float) {
        context.dataStore.edit {
            it[KEY_LAST_LAT] = lat
            it[KEY_LAST_LNG] = lng
        }
    }

    val lastKnownLocation: Flow<Pair<Float, Float>> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { prefs -> Pair(prefs[KEY_LAST_LAT] ?: 0f, prefs[KEY_LAST_LNG] ?: 0f) }

    val ignoredContactPhones: Flow<Set<String>> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[KEY_IGNORED_CONTACT_PHONES] ?: emptySet() }

    suspend fun ignoreContactPhone(normalizedPhone: String) {
        val norm = CloudUser.normalizePhone(normalizedPhone)
        if (norm.isBlank()) return
        context.dataStore.edit { prefs ->
            val current = prefs[KEY_IGNORED_CONTACT_PHONES] ?: emptySet()
            prefs[KEY_IGNORED_CONTACT_PHONES] = current + norm
        }
    }

    suspend fun unignoreContactPhone(normalizedPhone: String) {
        val norm = CloudUser.normalizePhone(normalizedPhone)
        context.dataStore.edit { prefs ->
            val current = prefs[KEY_IGNORED_CONTACT_PHONES] ?: emptySet()
            prefs[KEY_IGNORED_CONTACT_PHONES] = current - norm
        }
    }

    val customFamilyProfiles: Flow<Map<String, CustomMemberProfile>> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { prefs ->
            val json = prefs[KEY_CUSTOM_FAMILY_PROFILES]
            if (!json.isNullOrBlank()) {
                runCatching {
                    val type = object : TypeToken<Map<String, CustomMemberProfile>>() {}.type
                    gson.fromJson<Map<String, CustomMemberProfile>>(json, type) ?: emptyMap()
                }.getOrDefault(emptyMap())
            } else {
                emptyMap()
            }
        }

    suspend fun saveCustomMemberProfile(phone: String, name: String, photoUri: String?) {
        val norm = CloudUser.normalizePhone(phone)
        if (norm.isBlank()) return
        context.dataStore.edit { prefs ->
            val currentJson = prefs[KEY_CUSTOM_FAMILY_PROFILES]
            val type = object : TypeToken<MutableMap<String, CustomMemberProfile>>() {}.type
            val map: MutableMap<String, CustomMemberProfile> = if (!currentJson.isNullOrBlank()) {
                runCatching { gson.fromJson<MutableMap<String, CustomMemberProfile>>(currentJson, type) }.getOrNull() ?: mutableMapOf()
            } else {
                mutableMapOf()
            }
            map[norm] = CustomMemberProfile(phone = norm, name = name, photoUri = photoUri)
            prefs[KEY_CUSTOM_FAMILY_PROFILES] = gson.toJson(map)
        }
    }
}
