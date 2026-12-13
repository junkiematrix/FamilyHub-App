package com.familyhub.app.repository

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import com.familyhub.app.data.local.AppPreferences
import com.familyhub.app.data.model.LocationData
import com.familyhub.app.data.remote.RemoteLogger
import com.familyhub.app.domain.LocationLifecycle
import com.familyhub.app.util.Constants
import com.familyhub.app.util.reverseGeocode
import com.google.android.gms.location.*
import com.google.android.gms.tasks.CancellationTokenSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.tasks.await
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

@Singleton
class LocationRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: AppPreferences
) {
    private val fusedClient = LocationServices.getFusedLocationProviderClient(context)
    private val osExecutor = Executors.newSingleThreadExecutor()

    private val _locationFlow = MutableSharedFlow<LocationData>(replay = 1)
    val locationFlow: SharedFlow<LocationData> = _locationFlow.asSharedFlow()

    private var locationJob: Job? = null
    private var timerJob: Job? = null
    private var previousFix: LocationData? = null
    val lifecycle = LocationLifecycle()

    private val locationRequest = LocationRequest.Builder(
        Priority.PRIORITY_HIGH_ACCURACY,
        Constants.LOCATION_INTERVAL_MS
    ).apply {
        setMinUpdateIntervalMillis(Constants.LOCATION_FASTEST_MS)
        setWaitForAccurateLocation(false)
    }.build()

    fun hasLocationPermission(): Boolean {
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return hasFine || hasCoarse
    }

    fun isSystemLocationEnabled(): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return LocationManagerCompat.isLocationEnabled(lm)
    }

    /**
     * Start continuous location updates for [durationMs].
     * Automatically stops when timer expires.
     */
    @SuppressLint("MissingPermission")
    fun startLocationUpdates(durationMs: Long, scope: CoroutineScope) {
        stopLocationUpdates()
        if (durationMs <= 0L) return

        if (!hasLocationPermission()) {
            RemoteLogger.warn(tag = "LocationRepo", message = "Cannot start location updates: missing location permissions")
            return
        }

        lifecycle.approveFor(durationMs)

        // Emit an immediate best-effort fix right away so the watcher map doesn't wait indoors
        scope.launch {
            getCurrentAccurateLocation()?.let { immediateFix ->
                _locationFlow.emit(immediateFix)
            }
        }

        locationJob = scope.launch {
            var lastCallbackEmitAt = 0L
            val fallbackTicker = launch {
                while (isActive) {
                    delay(Constants.LOCATION_INTERVAL_MS)
                    val now = System.currentTimeMillis()
                    if (now - lastCallbackEmitAt >= Constants.LOCATION_INTERVAL_MS - 1_000L) {
                        getCurrentAccurateLocation()?.let { fix ->
                            lastCallbackEmitAt = System.currentTimeMillis()
                            _locationFlow.emit(fix)
                        }
                    }
                }
            }
            try {
                callbackFlow {
                    val callback = object : LocationCallback() {
                        override fun onLocationResult(result: LocationResult) {
                            result.lastLocation?.let { loc ->
                                trySend(loc)
                            }
                        }
                    }

                    try {
                        fusedClient.requestLocationUpdates(
                            locationRequest,
                            callback,
                            Looper.getMainLooper()
                        )
                    } catch (e: SecurityException) {
                        Log.e("LocationRepository", "SecurityException requesting location updates", e)
                    }

                    awaitClose {
                        try {
                            fusedClient.removeLocationUpdates(callback)
                        } catch (ignored: Throwable) {}
                    }
                }.collect { location ->
                    lastCallbackEmitAt = System.currentTimeMillis()
                    val data = buildLocationData(location)
                    _locationFlow.emit(data)
                    prefs.setLastKnownLocation(
                        location.latitude.toFloat(),
                        location.longitude.toFloat()
                    )
                }
            } finally {
                fallbackTicker.cancel()
            }
        }

        if (durationMs != Long.MAX_VALUE) {
            timerJob = scope.launch {
                while (isActive && lifecycle.isPolling) {
                    delay(1_000L)
                    lifecycle.onClock()
                }
                locationJob?.cancel()
                locationJob = null
            }
        }
    }

    private suspend fun buildLocationData(location: Location): LocationData {
        val address = reverseGeocode(context, location.latitude, location.longitude)
        val now = System.currentTimeMillis()
        var computedSpeed = if (location.hasSpeed()) location.speed else 0f
        val prev = previousFix
        if (computedSpeed <= 0.1f && prev != null) {
            val dtSec = ((now - prev.timestamp) / 1000.0).coerceAtLeast(1.0)
            if (dtSec <= 120.0) {
                val results = FloatArray(1)
                Location.distanceBetween(prev.latitude, prev.longitude, location.latitude, location.longitude, results)
                if (results[0] >= 3f) {
                    computedSpeed = (results[0] / dtSec).toFloat()
                }
            }
        }
        val safeAccuracy = location.accuracy.takeIf { it.isFinite() && it >= 0f } ?: 0f
        val safeAlt = location.altitude.takeIf { it.isFinite() } ?: 0.0
        val safeSpeed = computedSpeed.takeIf { it.isFinite() && it >= 0f } ?: 0f
        val data = LocationData(
            latitude  = location.latitude,
            longitude = location.longitude,
            accuracy  = safeAccuracy,
            altitude  = safeAlt,
            speed     = safeSpeed,
            timestamp = now,
            address   = address
        )
        previousFix = data
        return data
    }

    fun stopLocationUpdates() {
        locationJob?.cancel()
        timerJob?.cancel()
        locationJob = null
        timerJob = null
        lifecycle.stop()
    }

    fun isActive(): Boolean = locationJob?.isActive == true

    /**
     * Multi-tier fresh fix:
     * 1. Play Services Fused High Accuracy (3s)
     * 2. Play Services Fused Balanced Wi-Fi/Cell (3.5s)
     * 3. Native Android LocationManager (Fused / Network / GPS) (3.5s)
     * 4. Fused + OS last known location + DataStore cached fix
     */
    @SuppressLint("MissingPermission")
    suspend fun getCurrentAccurateLocation(): LocationData? {
        if (!hasLocationPermission()) {
            RemoteLogger.warn(tag = "LocationRepo", message = "Location read skipped: permission denied")
            return null
        }

        // 1. Play Services Fused High Accuracy
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (hasFine) {
            val cts1 = CancellationTokenSource()
            val highFix = try {
                withTimeoutOrNull(3_000L) {
                    fusedClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts1.token).await()
                }
            } catch (e: Exception) {
                null
            } finally {
                cts1.cancel()
            }
            if (highFix != null && (highFix.latitude != 0.0 || highFix.longitude != 0.0)) {
                val data = buildLocationData(highFix)
                prefs.setLastKnownLocation(highFix.latitude.toFloat(), highFix.longitude.toFloat())
                return data
            }
        }

        // 2. Play Services Fused Balanced (fast indoor Wi-Fi / cell fix)
        val cts2 = CancellationTokenSource()
        val balancedFix = try {
            withTimeoutOrNull(3_500L) {
                fusedClient.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts2.token).await()
            }
        } catch (e: Exception) {
            null
        } finally {
            cts2.cancel()
        }
        if (balancedFix != null && (balancedFix.latitude != 0.0 || balancedFix.longitude != 0.0)) {
            val data = buildLocationData(balancedFix)
            prefs.setLastKnownLocation(balancedFix.latitude.toFloat(), balancedFix.longitude.toFloat())
            return data
        }

        // 3. Native OS LocationManager single current fix (Network / Fused / GPS)
        val osFix = fetchNativeOsCurrentLocation()
        if (osFix != null && (osFix.latitude != 0.0 || osFix.longitude != 0.0)) {
            val data = buildLocationData(osFix)
            prefs.setLastKnownLocation(osFix.latitude.toFloat(), osFix.longitude.toFloat())
            return data
        }

        // 4. Last known fixes across Play Services, OS LocationManager, and DataStore cache
        return getLastKnownLocation()
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchNativeOsCurrentLocation(): Location? {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        if (!LocationManagerCompat.isLocationEnabled(lm)) {
            RemoteLogger.warn(tag = "LocationRepo", message = "System Location toggle is OFF on this device")
            return null
        }
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
        }.filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }

        for (provider in providers) {
            val signal = CancellationSignal()
            val loc = try {
                withTimeoutOrNull(3_500L) {
                    suspendCancellableCoroutine<Location?> { cont ->
                        LocationManagerCompat.getCurrentLocation(lm, provider, signal, osExecutor) { result ->
                            if (cont.isActive) cont.resume(result)
                        }
                    }
                }
            } catch (e: Exception) {
                null
            } finally {
                runCatching { signal.cancel() }
            }
            if (loc != null && (loc.latitude != 0.0 || loc.longitude != 0.0)) {
                return loc
            }
        }
        return null
    }

    /** One-shot: get the freshest last known location across Fused, OS providers, and DataStore. */
    @SuppressLint("MissingPermission")
    suspend fun getLastKnownLocation(): LocationData? {
        if (!hasLocationPermission()) return null

        val fusedLast = runCatching {
            withTimeoutOrNull(2_500L) { fusedClient.lastLocation.await() }
        }.getOrNull()
        if (fusedLast != null && (fusedLast.latitude != 0.0 || fusedLast.longitude != 0.0)) {
            return buildLocationData(fusedLast)
        }

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (lm != null) {
            val providers = listOfNotNull(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) LocationManager.FUSED_PROVIDER else null,
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
            val bestOs = providers.mapNotNull { provider ->
                runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
            }.filter { it.latitude != 0.0 || it.longitude != 0.0 }
                .maxByOrNull { it.time }

            if (bestOs != null) {
                prefs.setLastKnownLocation(bestOs.latitude.toFloat(), bestOs.longitude.toFloat())
                return buildLocationData(bestOs)
            }
        }

        val cached = runCatching { prefs.lastKnownLocation.first() }.getOrNull()
        if (cached != null && (cached.first != 0f || cached.second != 0f)) {
            val address = reverseGeocode(context, cached.first.toDouble(), cached.second.toDouble())
            return LocationData(
                latitude = cached.first.toDouble(),
                longitude = cached.second.toDouble(),
                accuracy = 50f,
                address = address
            )
        }
        return null
    }
}
