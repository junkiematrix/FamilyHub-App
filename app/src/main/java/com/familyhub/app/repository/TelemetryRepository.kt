package com.familyhub.app.repository

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import com.familyhub.app.data.model.*
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TelemetryRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "TelemetryRepo"
        private const val RECENT_MOTION_WINDOW_MS = 12_000L

        fun evaluateSoundMode(
            ringerMode: Int,
            volume: Int,
            maxVolume: Int,
            isDnd: Boolean
        ): SoundModeData {
            val safeMax = maxVolume.coerceAtLeast(1)
            val mode = when {
                ringerMode == AudioManager.RINGER_MODE_SILENT -> SoundMode.SILENT
                ringerMode == AudioManager.RINGER_MODE_VIBRATE -> SoundMode.VIBRATE
                isDnd || volume <= 0 -> SoundMode.SILENT
                else -> SoundMode.RINGER
            }
            return SoundModeData(
                mode = mode,
                volume = volume.coerceAtLeast(0),
                maxVolume = safeMax,
                doNotDisturb = isDnd
            )
        }

        /**
         * Phone lock state from a user perspective ("locked and away" vs "actively using"):
         * - Screen off (`!isScreenOn`): Locked.
         * - Screen on with lockscreen/keyguard still showing (`isKeyguardLocked`): Locked.
         * - Screen on with keyguard dismissed (`!isKeyguardLocked`): Unlocked.
         * `isDeviceLocked` is intentionally ignored when the keyguard is already dismissed
         * because several OEM ROMs/Smart Lock states lag on `isDeviceLocked`.
         */
        fun evaluateDeviceLockState(
            isScreenOn: Boolean,
            isKeyguardLocked: Boolean,
            @Suppress("UNUSED_PARAMETER") isDeviceLocked: Boolean = false
        ): Boolean = !isScreenOn || isKeyguardLocked

        fun evaluateActivity(
            speedMs: Float,
            recentlyStepped: Boolean,
            recentlyMoved: Boolean,
            stepCount: Int
        ): ActivityData {
            val speedKmh = (speedMs * 3.6f).coerceAtLeast(0f)
            val type = when {
                speedKmh > 25f -> ActivityType.IN_VEHICLE
                speedKmh > 9f  -> ActivityType.ON_BICYCLE
                speedKmh > 5f  -> ActivityType.RUNNING
                speedKmh > 0.5f || recentlyStepped -> ActivityType.WALKING
                recentlyMoved -> ActivityType.TILTING
                else -> ActivityType.STILL
            }
            val confidence = when (type) {
                ActivityType.STILL -> 95
                ActivityType.WALKING -> if (recentlyStepped) 90 else 86
                ActivityType.TILTING -> 82
                ActivityType.IN_VEHICLE -> 92
                else -> 80
            }
            return ActivityData(
                type = type,
                confidence = confidence,
                speedKmh = speedKmh,
                stepCount = stepCount
            )
        }
    }

    @Volatile
    private var lastStepTimestampMs: Long = 0L

    @Volatile
    private var lastMotionTimestampMs: Long = 0L

    @Volatile
    private var sessionStepCount: Int = 0

    fun recordStepDetected() {
        val now = System.currentTimeMillis()
        lastStepTimestampMs = now
        lastMotionTimestampMs = now
        sessionStepCount += 1
    }

    fun recordMovementDetected(now: Long = System.currentTimeMillis()) {
        lastMotionTimestampMs = now
    }

    // ── Battery ───────────────────────────────────────────────────────────────
    fun getBatteryStatus(): BatteryData {
        return try {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            var pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            var isCharging = bm?.isCharging == true
            var chargingType = if (isCharging) ChargingType.AC else ChargingType.NONE
            var temp = 28.0f

            try {
                val batteryStatus = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                if (batteryStatus != null) {
                    val level = batteryStatus.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = batteryStatus.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    if (level >= 0 && scale > 0) {
                        pct = (level * 100) / scale
                    }
                    val status = batteryStatus.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    val plugged = batteryStatus.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
                    isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                        status == BatteryManager.BATTERY_STATUS_FULL ||
                        plugged > 0
                    chargingType = when (plugged) {
                        BatteryManager.BATTERY_PLUGGED_USB      -> ChargingType.USB
                        BatteryManager.BATTERY_PLUGGED_AC       -> ChargingType.AC
                        BatteryManager.BATTERY_PLUGGED_WIRELESS -> ChargingType.WIRELESS
                        else -> if (isCharging) ChargingType.AC else ChargingType.NONE
                    }
                    val rawTemp = batteryStatus.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
                    if (rawTemp > 0) temp = rawTemp / 10f
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Sticky battery receiver read warning: ${e.message}")
            }

            if (pct !in 0..100) pct = 0

            BatteryData(
                percentage   = pct,
                isCharging   = isCharging,
                chargingType = chargingType,
                temperature  = temp,
                health       = 100
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Error evaluating battery status", e)
            BatteryData(percentage = 0, isCharging = false, chargingType = ChargingType.NONE, temperature = 0f)
        }
    }

    // ── Sound Mode ────────────────────────────────────────────────────────────
    fun getSoundMode(): SoundModeData {
        return try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val ringerMode = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
            val volume = runCatching { audioManager?.getStreamVolume(AudioManager.STREAM_RING) ?: 0 }.getOrDefault(0)
            val maxVolume = runCatching { (audioManager?.getStreamMaxVolume(AudioManager.STREAM_RING) ?: 7).coerceAtLeast(1) }.getOrDefault(7)

            val notifManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val isDnd = runCatching {
                val filter = notifManager?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
                filter != NotificationManager.INTERRUPTION_FILTER_ALL
            }.getOrDefault(false)

            evaluateSoundMode(ringerMode = ringerMode, volume = volume, maxVolume = maxVolume, isDnd = isDnd)
        } catch (e: Throwable) {
            Log.e(TAG, "Error evaluating sound mode", e)
            SoundModeData(mode = SoundMode.RINGER, volume = 0, maxVolume = 7, doNotDisturb = false)
        }
    }

    // ── Device State (Screen, Lock/Unlock, Network) ───────────────────────────
    fun getDeviceState(): DeviceStateData {
        return try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val isScreenOn = powerManager?.isInteractive == true

            val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            val keyguardLocked = keyguardManager?.isKeyguardLocked ?: false
            val deviceLocked = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                keyguardManager?.isDeviceLocked ?: false
            } else {
                false
            }
            val isLocked = evaluateDeviceLockState(
                isScreenOn = isScreenOn,
                isKeyguardLocked = keyguardLocked,
                isDeviceLocked = deviceLocked
            )

            var isWifi = false
            var isCellular = false
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
                isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                isCellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
            } catch (e: Throwable) {
                Log.w(TAG, "Connectivity check warning: ${e.message}")
            }

            val ssid = when {
                isWifi -> {
                    runCatching {
                        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                        @Suppress("DEPRECATION")
                        val raw = wm?.connectionInfo?.ssid?.replace("\"", "") ?: ""
                        if (raw.isNotBlank() && raw != "<unknown ssid>") raw else "Wi-Fi Connected"
                    }.getOrDefault("Wi-Fi Connected")
                }
                isCellular -> "Mobile LTE/5G"
                else -> "Offline"
            }

            val brightness = runCatching {
                Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            }.getOrDefault(128)

            DeviceStateData(
                isLocked         = isLocked,
                isScreenOn       = isScreenOn,
                wifiConnected    = isWifi,
                wifiSsid         = ssid,
                screenBrightness = brightness
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Error evaluating device state", e)
            DeviceStateData(isLocked = false, isScreenOn = true, wifiConnected = false, wifiSsid = "Unknown", screenBrightness = 128)
        }
    }

    // ── Activity ──────────────────────────────────────────────────────────────
    fun getActivityStatus(lastLocation: LocationData?): ActivityData {
        return try {
            val now = System.currentTimeMillis()
            val speedMs = lastLocation?.speed ?: 0f
            val recentlyStepped = (now - lastStepTimestampMs) <= RECENT_MOTION_WINDOW_MS
            val recentlyMoved = (now - lastMotionTimestampMs) <= RECENT_MOTION_WINDOW_MS
            evaluateActivity(speedMs, recentlyStepped, recentlyMoved, sessionStepCount)
        } catch (e: Throwable) {
            Log.e(TAG, "Error evaluating activity status", e)
            ActivityData(type = ActivityType.STILL, confidence = 95, speedKmh = 0f, stepCount = sessionStepCount)
        }
    }
}
