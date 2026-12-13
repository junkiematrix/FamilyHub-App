package com.familyhub.app.service

import android.Manifest
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.familyhub.app.data.local.AppPreferences
import com.familyhub.app.data.model.ActivityData
import com.familyhub.app.data.model.BatteryData
import com.familyhub.app.data.model.CloudUser
import com.familyhub.app.data.model.DeviceStateData
import com.familyhub.app.data.model.LocationData
import com.familyhub.app.data.model.SoundModeData
import com.familyhub.app.data.model.WeatherData
import com.familyhub.app.data.remote.FirestoreSessionManager
import com.familyhub.app.data.remote.RemoteLogger
import com.familyhub.app.repository.FallDetectionRepository
import com.familyhub.app.repository.LocationRepository
import com.familyhub.app.repository.TelemetryRepository
import com.familyhub.app.repository.WeatherRepository
import com.familyhub.app.util.NotificationHelper
import com.google.firebase.firestore.ListenerRegistration
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Unified foreground service responsible for publishing this device's live
 * location & hardware telemetry to `live_status/{ownPhone}` whenever paired.
 *
 * Battery Saver Policy:
 * - Continuous GPS runs ONLY while at least one paired member has an active
 *   dashboard heartbeat in `watch_signals/{ownPhone}` and within the share duration.
 * - Hardware event receivers push instant transitions for Battery, Sound Mode,
 *   Device Lock/Screen State, and Network Connectivity as long as >= 1 pair exists.
 */
@AndroidEntryPoint
class ReceiverForegroundService : Service() {

    @Inject lateinit var locationRepo: LocationRepository
    @Inject lateinit var fallRepo: FallDetectionRepository
    @Inject lateinit var telemetryRepo: TelemetryRepository
    @Inject lateinit var weatherRepo: WeatherRepository
    @Inject lateinit var firestoreSync: FirestoreSessionManager
    @Inject lateinit var prefs: AppPreferences

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var profileJob: Job? = null
    private var forwardJob: Job? = null
    private var fallJob: Job? = null
    private var watchdogJob: Job? = null
    private var eventPushJob: Job? = null
    private var unlockFollowupJob: Job? = null
    private var watchedTelemetryJob: Job? = null

    private var userDocListener: ListenerRegistration? = null
    private var watchSignalListener: ListenerRegistration? = null
    private var pairReqListener: ListenerRegistration? = null

    @Volatile private var ownPhone: String = ""
    @Volatile private var ownName: String = "Family Member"
    @Volatile private var ownInstallId: String = ""
    @Volatile private var pairedMembers: Set<String> = emptySet()
    @Volatile private var shareDurationMinutes: Int = -1
    @Volatile private var shareExpiresAt: Long = 0L
    @Volatile private var activeWatchers: Map<String, Long> = emptyMap()
    @Volatile private var currentlyStreamingGps: Boolean = false

    private var lastHandledRefreshAt: Long = 0L
    private var lastWeatherFetchAt: Long = 0L
    private var lastLocationPushAt: Long = 0L
    private var lastMotionRecordAt: Long = 0L
    private var cachedWeather: WeatherData? = null
    private var initialSnapshotPushedForPairs = false

    private val notifiedPairRequests = mutableSetOf<String>()
    private var lastPushedBattery: BatteryData? = null
    private var lastPushedSound: SoundModeData? = null
    private var lastPushedDevice: DeviceStateData? = null
    private var lastPushedActivity: ActivityData? = null

    private var receiversRegistered = false
    private var networkCallbackRegistered = false
    private var stepSensorRegistered = false
    private var motionSensorRegistered = false

    private val hardwareReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (pairedMembers.isEmpty()) return
            val action = intent?.action ?: return
            when (action) {
                Intent.ACTION_SCREEN_ON -> {
                    scheduleHardwareTelemetryPush(delayMs = 300L, reason = action)
                    // Follow up after biometric/face/swipe unlock settles
                    unlockFollowupJob?.cancel()
                    unlockFollowupJob = serviceScope.launch {
                        delay(1_800L)
                        pushHardwareTelemetryNow(reason = "SCREEN_ON_FOLLOWUP")
                    }
                }
                Intent.ACTION_USER_PRESENT, Intent.ACTION_SCREEN_OFF -> {
                    unlockFollowupJob?.cancel()
                    scheduleHardwareTelemetryPush(delayMs = 150L, reason = action)
                }
                else -> {
                    val settleDelayMs = if (action in SETTLE_DELAY_ACTIONS) 300L else 550L
                    scheduleHardwareTelemetryPush(delayMs = settleDelayMs, reason = action)
                }
            }
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (pairedMembers.isNotEmpty()) scheduleHardwareTelemetryPush(500L, "NET_AVAILABLE")
        }

        override fun onLost(network: Network) {
            if (pairedMembers.isNotEmpty()) scheduleHardwareTelemetryPush(500L, "NET_LOST")
        }
    }

    private val stepListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            val sType = event?.sensor?.type ?: return
            when (sType) {
                Sensor.TYPE_STEP_DETECTOR -> {
                    telemetryRepo.recordStepDetected()
                    if (pairedMembers.isNotEmpty()) {
                        scheduleHardwareTelemetryPush(400L, "STEP_DETECTED")
                    }
                }
                Sensor.TYPE_LINEAR_ACCELERATION -> {
                    val vals = event.values ?: return
                    if (vals.size >= 3) {
                        val mag = kotlin.math.sqrt(vals[0] * vals[0] + vals[1] * vals[1] + vals[2] * vals[2])
                        val now = System.currentTimeMillis()
                        if (mag > 1.8f && (now - lastMotionRecordAt) > 2_500L) {
                            lastMotionRecordAt = now
                            telemetryRepo.recordMovementDetected(now)
                            if (pairedMembers.isNotEmpty()) {
                                scheduleHardwareTelemetryPush(600L, "MOTION_DETECTED")
                            }
                        }
                    }
                }
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createChannels(this)
        promoteToForeground(sharing = false)
        observeProfileChanges()
        ensureLocationForwarding()
        ensureFallListening()
        startWatchdogLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureFallListening()
        ensureLocationForwarding()
        when (intent?.action) {
            ACTION_STOP_SHARE -> {
                locationRepo.stopLocationUpdates()
                promoteToForeground(sharing = false)
            }
            else -> {
                serviceScope.launch {
                    evaluateStreamingPolicy()
                    if (pairedMembers.isNotEmpty()) {
                        val now = System.currentTimeMillis()
                        if (locationRepo.lastResolvedLocation == null || (now - lastLocationPushAt) > 30_000L) {
                            launch {
                                pushFullSnapshot(fetchFreshGps = true, fetchWeather = true, reason = "MonitorResumed")
                            }
                        } else {
                            pushHardwareTelemetryNow(reason = "MONITOR_RESUMED")
                        }
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun observeProfileChanges() {
        if (profileJob?.isActive == true) return
        profileJob = serviceScope.launch {
            ownInstallId = prefs.getOrCreateInstallId()
            prefs.userProfile
                .map { Triple(CloudUser.normalizePhone(it.phone), it.name, it.shareDurationMinutes) }
                .distinctUntilChanged()
                .collect { (normPhone, name, _) ->
                    ownPhone = normPhone
                    ownName = name.ifBlank { "Family Member" }
                    RemoteLogger.setCurrentPhone(normPhone)
                    detachCloudListeners()
                    if (normPhone.isNotBlank()) {
                        attachCloudListeners(normPhone)
                        RemoteLogger.info(normPhone, TAG, "Foreground sync attached for phone $normPhone")
                    } else {
                        pairedMembers = emptySet()
                        evaluateStreamingPolicy()
                    }
                }
        }
    }

    private fun attachCloudListeners(phone: String) {
        userDocListener = firestoreSync.observeUserDoc(phone) { cloudUser ->
            serviceScope.launch {
                val newPairs = cloudUser?.familyMembers?.map { CloudUser.normalizePhone(it) }?.filter { it.isNotBlank() }?.toSet()
                    ?: emptySet()
                val prevPairs = pairedMembers
                pairedMembers = newPairs
                shareDurationMinutes = cloudUser?.shareDurationMinutes ?: prefs.shareDurationMinutes.first()
                shareExpiresAt = cloudUser?.shareExpiresAt ?: 0L

                if (newPairs.isNotEmpty()) {
                    updateHardwareListeners(enabled = true)
                    evaluateStreamingPolicy()
                    if (!initialSnapshotPushedForPairs || prevPairs.isEmpty()) {
                        initialSnapshotPushedForPairs = true
                        serviceScope.launch {
                            pushFullSnapshot(fetchFreshGps = true, fetchWeather = true, reason = "PairedInitialSync")
                        }
                    }
                } else {
                    initialSnapshotPushedForPairs = false
                    updateHardwareListeners(enabled = false)
                    locationRepo.stopLocationUpdates()
                    firestoreSync.publishLiveFields(phone, mapOf("isStreamingLocation" to false))
                    if (prevPairs.isNotEmpty()) {
                        RemoteLogger.action(phone, TAG, "AllPairsStopped_SyncPaused")
                    }
                    evaluateStreamingPolicy()
                }
            }
        }

        watchSignalListener = firestoreSync.observeWatchSignal(phone) { signal ->
            if (signal == null) return@observeWatchSignal
            serviceScope.launch {
                activeWatchers = signal.watchers
                val reqAt = signal.refreshRequestedAt
                evaluateStreamingPolicy()
                if (pairedMembers.isNotEmpty() && reqAt > lastHandledRefreshAt) {
                    lastHandledRefreshAt = reqAt
                    RemoteLogger.action(phone, TAG, "RemoteRefreshTriggered", mapOf("refreshRequestedAt" to reqAt))
                    launch {
                        pushFullSnapshot(fetchFreshGps = true, fetchWeather = true, reason = "RemoteRefresh")
                    }
                }
            }
        }

        pairReqListener = firestoreSync.observeIncomingPairRequests(phone) { requests ->
            requests.forEach { req ->
                if (notifiedPairRequests.add(req.requesterPhone)) {
                    NotificationHelper.showFamilyRequest(
                        this@ReceiverForegroundService,
                        req.requesterName.ifBlank { req.requesterPhone }
                    )
                    RemoteLogger.action(phone, TAG, "IncomingPairNotified", mapOf("from" to req.requesterPhone))
                }
            }
        }
    }

    private fun detachCloudListeners() {
        userDocListener?.remove()
        userDocListener = null
        watchSignalListener?.remove()
        watchSignalListener = null
        pairReqListener?.remove()
        pairReqListener = null
    }

    private suspend fun evaluateStreamingPolicy() {
        val phone = ownPhone
        if (phone.isBlank() || pairedMembers.isEmpty()) {
            watchedTelemetryJob?.cancel()
            watchedTelemetryJob = null
            if (locationRepo.isActive()) locationRepo.stopLocationUpdates()
            if (currentlyStreamingGps) {
                currentlyStreamingGps = false
                promoteToForeground(sharing = false)
            }
            return
        }

        val now = System.currentTimeMillis()
        val shouldStream = com.familyhub.app.domain.LocationLifecycle.shouldStreamLiveLocation(
            pairedMembers = pairedMembers,
            watchers = activeWatchers,
            now = now,
            shareExpiresAt = shareExpiresAt,
            timeoutMs = WATCHER_ACTIVE_TIMEOUT_MS
        )

        if (shouldStream) {
            if (!locationRepo.isActive()) {
                locationRepo.startLocationUpdates(Long.MAX_VALUE, serviceScope)
                RemoteLogger.action(phone, TAG, "LiveGpsStarted", mapOf("reason" to "WatcherViewingDashboard"))
            }
            if (watchedTelemetryJob?.isActive != true) {
                watchedTelemetryJob = serviceScope.launch {
                    while (isActive) {
                        delay(10_000L)
                        pushHardwareTelemetryNow(reason = "WATCHER_LIVE_TICK", force = true)
                    }
                }
            }
            if (!currentlyStreamingGps) {
                currentlyStreamingGps = true
                promoteToForeground(sharing = true)
                firestoreSync.publishLiveFields(phone, mapOf("isStreamingLocation" to true))
            }
        } else {
            watchedTelemetryJob?.cancel()
            watchedTelemetryJob = null
            if (locationRepo.isActive()) {
                locationRepo.stopLocationUpdates()
                RemoteLogger.action(
                    phone,
                    TAG,
                    "LiveGpsPaused",
                    mapOf("shareExpiresAt" to shareExpiresAt, "watcherCount" to activeWatchers.size)
                )
            }
            if (currentlyStreamingGps) {
                currentlyStreamingGps = false
                promoteToForeground(sharing = false)
                firestoreSync.publishLiveFields(phone, mapOf("isStreamingLocation" to false))
            }
        }
    }

    private fun startWatchdogLoop() {
        if (watchdogJob?.isActive == true) return
        watchdogJob = serviceScope.launch {
            while (isActive) {
                delay(20_000L)
                if (pairedMembers.isNotEmpty()) {
                    evaluateStreamingPolicy()
                }
            }
        }
    }

    private fun ensureLocationForwarding() {
        if (forwardJob?.isActive == true) return
        forwardJob = serviceScope.launch {
            locationRepo.locationFlow.collect { location ->
                val phone = ownPhone
                if (phone.isBlank() || pairedMembers.isEmpty()) return@collect

                val now = System.currentTimeMillis()
                val battery = runCatching { telemetryRepo.getBatteryStatus() }.getOrNull()
                val sound = runCatching { telemetryRepo.getSoundMode() }.getOrNull()
                val device = runCatching { telemetryRepo.getDeviceState() }.getOrNull()
                val activity = runCatching { telemetryRepo.getActivityStatus(location) }.getOrNull()

                if (cachedWeather == null || (now - lastWeatherFetchAt) > WEATHER_REFRESH_INTERVAL_MS) {
                    val freshWeather = runCatching { weatherRepo.getWeather(location.latitude, location.longitude) }.getOrNull()
                    if (freshWeather != null) {
                        cachedWeather = freshWeather
                        lastWeatherFetchAt = now
                    }
                }

                lastPushedBattery = battery ?: lastPushedBattery
                lastPushedSound = sound ?: lastPushedSound
                lastPushedDevice = device ?: lastPushedDevice
                lastPushedActivity = activity ?: lastPushedActivity
                lastLocationPushAt = System.currentTimeMillis()

                firestoreSync.publishLiveFields(
                    phone,
                    mapOf(
                        "name" to ownName,
                        "installId" to ownInstallId,
                        "isStreamingLocation" to true,
                        "shareDurationMinutes" to shareDurationMinutes,
                        "shareExpiresAt" to shareExpiresAt,
                        "location" to location,
                        "battery" to battery,
                        "soundMode" to sound,
                        "deviceState" to device,
                        "activity" to activity,
                        "weather" to cachedWeather
                    )
                )
            }
        }
    }

    private suspend fun pushFullSnapshot(
        fetchFreshGps: Boolean,
        fetchWeather: Boolean,
        reason: String
    ) {
        val phone = ownPhone
        if (phone.isBlank()) return

        // Step 1: Publish core identity + instant hardware telemetry right away (zero blocking)
        val battery = runCatching { telemetryRepo.getBatteryStatus() }.getOrNull()
        val sound = runCatching { telemetryRepo.getSoundMode() }.getOrNull()
        val device = runCatching { telemetryRepo.getDeviceState() }.getOrNull()
        val initialActivity = runCatching { telemetryRepo.getActivityStatus(null) }.getOrNull()

        lastPushedBattery = battery ?: lastPushedBattery
        lastPushedSound = sound ?: lastPushedSound
        lastPushedDevice = device ?: lastPushedDevice

        val coreFields = mutableMapOf<String, Any?>(
            "name" to ownName,
            "installId" to ownInstallId,
            "isStreamingLocation" to currentlyStreamingGps,
            "shareDurationMinutes" to shareDurationMinutes,
            "shareExpiresAt" to shareExpiresAt,
            "battery" to battery,
            "soundMode" to sound,
            "deviceState" to device,
            "activity" to initialActivity
        )
        val coreOk = firestoreSync.publishLiveFields(phone, coreFields)

        // Step 2: Acquire accurate location across Play Services + native OS LocationManager
        val loc: LocationData? = if (fetchFreshGps) {
            locationRepo.getCurrentAccurateLocation()
        } else {
            locationRepo.getLastKnownLocation()
        }
        var locOk = false
        if (loc != null && (loc.latitude != 0.0 || loc.longitude != 0.0)) {
            val locActivity = runCatching { telemetryRepo.getActivityStatus(loc) }.getOrNull()
            lastPushedActivity = locActivity ?: lastPushedActivity
            locOk = firestoreSync.publishLiveFields(
                phone,
                mapOf(
                    "location" to loc,
                    "activity" to (locActivity ?: initialActivity)
                )
            )
            if (locOk) lastLocationPushAt = System.currentTimeMillis()
        } else {
            RemoteLogger.warn(
                phone,
                TAG,
                "Snapshot location unavailable ($reason)",
                mapOf(
                    "hasPerm" to locationRepo.hasLocationPermission(),
                    "sysLocOn" to locationRepo.isSystemLocationEnabled()
                )
            )
        }

        // Step 3: Fetch and publish local weather for those coordinates
        var weatherOk = false
        if (fetchWeather && loc != null && (loc.latitude != 0.0 || loc.longitude != 0.0)) {
            val freshWeather = runCatching { weatherRepo.getWeather(loc.latitude, loc.longitude) }.getOrNull()
            if (freshWeather != null) {
                cachedWeather = freshWeather
                lastWeatherFetchAt = System.currentTimeMillis()
                weatherOk = firestoreSync.publishLiveFields(phone, mapOf("weather" to freshWeather))
            }
        }

        RemoteLogger.info(
            phone,
            TAG,
            "Published snapshot ($reason)",
            mapOf(
                "coreOk" to coreOk,
                "hasLocation" to (loc != null),
                "locOk" to locOk,
                "weatherOk" to weatherOk,
                "sound" to sound?.mode?.name,
                "isLocked" to device?.isLocked,
                "battery" to battery?.percentage
            )
        )
    }

    private fun scheduleHardwareTelemetryPush(delayMs: Long, reason: String) {
        eventPushJob?.cancel()
        eventPushJob = serviceScope.launch {
            delay(delayMs)
            pushHardwareTelemetryNow(reason)
        }
    }

    private suspend fun pushHardwareTelemetryNow(reason: String, force: Boolean = false) {
        val phone = ownPhone
        if (phone.isBlank() || pairedMembers.isEmpty()) return

        val battery = runCatching { telemetryRepo.getBatteryStatus() }.getOrNull()
        val sound = runCatching { telemetryRepo.getSoundMode() }.getOrNull()
        val device = runCatching { telemetryRepo.getDeviceState() }.getOrNull()
        val lastLoc = locationRepo.lastResolvedLocation
        val activity = runCatching { telemetryRepo.getActivityStatus(lastLoc) }.getOrNull()

        val batteryChanged = battery?.percentage != lastPushedBattery?.percentage ||
            battery?.isCharging != lastPushedBattery?.isCharging ||
            battery?.chargingType != lastPushedBattery?.chargingType
        val changed = force ||
            batteryChanged ||
            sound != lastPushedSound ||
            device != lastPushedDevice ||
            activity?.type != lastPushedActivity?.type ||
            activity?.stepCount != lastPushedActivity?.stepCount

        if (!changed) return

        lastPushedBattery = battery
        lastPushedSound = sound
        lastPushedDevice = device
        lastPushedActivity = activity

        firestoreSync.publishLiveFields(
            phone,
            mapOf(
                "battery" to battery,
                "soundMode" to sound,
                "deviceState" to device,
                "activity" to activity
            )
        )
        if (!force) {
            RemoteLogger.action(
                phone,
                TAG,
                "HardwareStateChanged",
                mapOf(
                    "trigger" to reason,
                    "soundMode" to sound?.mode?.name,
                    "volume" to sound?.volume,
                    "dnd" to sound?.doNotDisturb,
                    "isLocked" to device?.isLocked,
                    "isScreenOn" to device?.isScreenOn,
                    "activity" to activity?.type?.name,
                    "steps" to activity?.stepCount,
                    "battery" to battery?.percentage,
                    "charging" to battery?.isCharging
                )
            )
        }
    }

    private fun ensureFallListening() {
        fallRepo.startListening()
        if (fallJob?.isActive == true) return
        fallJob = serviceScope.launch {
            fallRepo.fallEvents.collect { event ->
                val phone = ownPhone
                RemoteLogger.warn(phone, TAG, "Fall detected at ${event.peakAcceleration}g")
                if (phone.isNotBlank() && pairedMembers.isNotEmpty()) {
                    firestoreSync.publishLiveFields(phone, mapOf("fallAlert" to event))
                }
            }
        }
    }

    private fun updateHardwareListeners(enabled: Boolean) {
        if (enabled) registerHardwareReceivers() else unregisterHardwareReceivers()
    }

    private fun registerHardwareReceivers() {
        if (!receiversRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction("android.media.INTERNAL_RINGER_MODE_CHANGED_ACTION")
                addAction("android.media.VOLUME_CHANGED_ACTION")
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            ContextCompat.registerReceiver(
                this,
                hardwareReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            receiversRegistered = true
        }
        if (!networkCallbackRegistered) {
            runCatching {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.registerDefaultNetworkCallback(networkCallback)
                networkCallbackRegistered = true
            }
        }
        if (!stepSensorRegistered || !motionSensorRegistered) {
            runCatching {
                val sm = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
                if (!stepSensorRegistered) {
                    val stepSensor = sm?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
                    if (stepSensor != null) {
                        sm.registerListener(stepListener, stepSensor, SensorManager.SENSOR_DELAY_NORMAL)
                        stepSensorRegistered = true
                    }
                }
                if (!motionSensorRegistered) {
                    val linAccel = sm?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
                    if (linAccel != null) {
                        sm.registerListener(stepListener, linAccel, SensorManager.SENSOR_DELAY_NORMAL)
                        motionSensorRegistered = true
                    }
                }
            }
        }
    }

    private fun unregisterHardwareReceivers() {
        if (receiversRegistered) {
            runCatching { unregisterReceiver(hardwareReceiver) }
            receiversRegistered = false
        }
        if (networkCallbackRegistered) {
            runCatching {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(networkCallback)
            }
            networkCallbackRegistered = false
        }
        if (stepSensorRegistered || motionSensorRegistered) {
            runCatching {
                val sm = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
                sm?.unregisterListener(stepListener)
            }
            stepSensorRegistered = false
            motionSensorRegistered = false
        }
    }

    private fun promoteToForeground(sharing: Boolean) {
        val notification = NotificationHelper.buildForegroundNotification(this, sharing)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (!hasLocationPermission(this)) {
                    stopSelf()
                    return
                }
                ServiceCompat.startForeground(
                    this,
                    NotificationHelper.NOTIF_ID_FOREGROUND,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(NotificationHelper.NOTIF_ID_FOREGROUND, notification)
            }
        } catch (e: Exception) {
            RemoteLogger.error(ownPhone, TAG, "Unable to promote foreground service", e)
            stopSelf()
        }
    }

    override fun onDestroy() {
        unregisterHardwareReceivers()
        detachCloudListeners()
        locationRepo.stopLocationUpdates()
        fallRepo.stopListening()
        profileJob?.cancel()
        forwardJob?.cancel()
        fallJob?.cancel()
        watchdogJob?.cancel()
        eventPushJob?.cancel()
        unlockFollowupJob?.cancel()
        watchedTelemetryJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val TAG = "ReceiverFgService"
        const val ACTION_STOP_SHARE = "com.familyhub.app.STOP_SHARE"
        const val ACTION_MONITOR = "com.familyhub.app.MONITOR"

        private const val WATCHER_ACTIVE_TIMEOUT_MS = 75_000L
        private const val WEATHER_REFRESH_INTERVAL_MS = 10 * 60_000L

        private val SETTLE_DELAY_ACTIONS = setOf(
            Intent.ACTION_SCREEN_ON,
            Intent.ACTION_SCREEN_OFF,
            Intent.ACTION_USER_PRESENT,
            AudioManager.RINGER_MODE_CHANGED_ACTION,
            "android.media.INTERNAL_RINGER_MODE_CHANGED_ACTION",
            NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED
        )

        fun hasLocationPermission(context: Context): Boolean {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }

        fun startMonitoring(context: Context) {
            if (!hasLocationPermission(context)) return
            val intent = Intent(context, ReceiverForegroundService::class.java).apply {
                action = ACTION_MONITOR
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stopSharing(context: Context) {
            val intent = Intent(context, ReceiverForegroundService::class.java).apply {
                action = ACTION_STOP_SHARE
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }
    }
}
