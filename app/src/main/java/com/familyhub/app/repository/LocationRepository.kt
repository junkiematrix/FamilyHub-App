package com.familyhub.app.repository

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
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
    private val osExecutor = Executors.newCachedThreadPool()

    private val _locationFlow = MutableSharedFlow<LocationData>(replay = 1)
    val locationFlow: SharedFlow<LocationData> = _locationFlow.asSharedFlow()

    @Volatile
    var lastResolvedLocation: LocationData? = null
        private set

    private var locationJob: Job? = null
    private var timerJob: Job? = null
    private var previousFix: LocationData? = null
    val lifecycle = LocationLifecycle()

    fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasLocationPermission(): Boolean {
        val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return hasFineLocationPermission() || hasCoarse
    }

    fun isSystemLocationEnabled(): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return LocationManagerCompat.isLocationEnabled(lm)
    }

    private fun buildLocationRequest(): LocationRequest {
        val priority = if (hasFineLocationPermission()) {
            Priority.PRIORITY_HIGH_ACCURACY
        } else {
            Priority.PRIORITY_BALANCED_POWER_ACCURACY
        }
        return LocationRequest.Builder(priority, Constants.LOCATION_INTERVAL_MS).apply {
            setMinUpdateIntervalMillis(Constants.LOCATION_FASTEST_MS)
            setWaitForAccurateLocation(false)
        }.build()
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

        // Emit an immediate best-effort fix right away so the watcher map updates within 1-3s indoors
        scope.launch {
            getCurrentAccurateLocation()?.let { immediateFix ->
                _locationFlow.emit(immediateFix)
            }
        }

        val request = buildLocationRequest()

        locationJob = scope.launch {
            var lastCallbackEmitAt = 0L
            val fallbackTicker = launch {
                while (isActive) {
                    delay(10_000L)
                    val now = System.currentTimeMillis()
                    if (now - lastCallbackEmitAt >= 9_500L) {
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
                            request,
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
        lastResolvedLocation = data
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
     * Fast parallel fresh fix (~4.5s max total):
     * Races Fused High Accuracy, Fused Balanced (Wi-Fi/Cell), and Native LocationManager
     * providers concurrently and returns the first valid non-zero fix, falling back to
     * freshest lastKnownLocation or cached coordinates.
     */
    @SuppressLint("MissingPermission")
    suspend fun getCurrentAccurateLocation(): LocationData? = coroutineScope {
        if (!hasLocationPermission()) {
            RemoteLogger.warn(tag = "LocationRepo", message = "Location read skipped: permission denied")
            return@coroutineScope null
        }

        val winner = CompletableDeferred<Location?>()
        val hasFine = hasFineLocationPermission()

        val raceJobs = mutableListOf<Job>()

        if (hasFine) {
            raceJobs += launch(Dispatchers.IO) {
                val cts = CancellationTokenSource()
                try {
                    val loc = withTimeoutOrNull(4_200L) {
                        fusedClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token).await()
                    }
                    if (loc != null && (loc.latitude != 0.0 || loc.longitude != 0.0)) {
                        winner.complete(loc)
                    }
                } catch (_: Exception) {
                } finally {
                    cts.cancel()
                }
            }
        }

        raceJobs += launch(Dispatchers.IO) {
            val cts = CancellationTokenSource()
            try {
                val loc = withTimeoutOrNull(4_200L) {
                    fusedClient.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token).await()
                }
                if (loc != null && (loc.latitude != 0.0 || loc.longitude != 0.0)) {
                    winner.complete(loc)
                }
            } catch (_: Exception) {
            } finally {
                cts.cancel()
            }
        }

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (lm != null && LocationManagerCompat.isLocationEnabled(lm)) {
            val osProviders = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
                if (hasFine) add(LocationManager.GPS_PROVIDER)
            }.filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }

            for (provider in osProviders) {
                raceJobs += launch(Dispatchers.IO) {
                    val loc = requestSingleOsLocation(lm, provider, 4_200L)
                    if (loc != null && (loc.latitude != 0.0 || loc.longitude != 0.0)) {
                        winner.complete(loc)
                    }
                }
            }
        } else if (lm != null && !LocationManagerCompat.isLocationEnabled(lm)) {
            RemoteLogger.warn(tag = "LocationRepo", message = "System Location toggle is OFF on this device")
        }

        // Wait for all racing jobs to either complete winner or finish
        raceJobs += launch(Dispatchers.IO) {
            delay(4_500L)
            winner.complete(null)
        }
        val racedLoc = winner.await()
        raceJobs.forEach { it.cancel() }

        if (racedLoc != null && (racedLoc.latitude != 0.0 || racedLoc.longitude != 0.0)) {
            val data = buildLocationData(racedLoc)
            prefs.setLastKnownLocation(racedLoc.latitude.toFloat(), racedLoc.longitude.toFloat())
            return@coroutineScope data
        }

        return@coroutineScope getLastKnownLocation()
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingleOsLocation(
        lm: LocationManager,
        provider: String,
        timeoutMs: Long
    ): Location? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val signal = CancellationSignal()
            return try {
                withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine { cont ->
                        lm.getCurrentLocation(provider, signal, osExecutor) { result ->
                            if (cont.isActive) cont.resume(result)
                        }
                        cont.invokeOnCancellation { runCatching { signal.cancel() } }
                    }
                }
            } catch (_: Exception) {
                null
            } finally {
                runCatching { signal.cancel() }
            }
        } else {
            return try {
                withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine { cont ->
                        val listener = object : LocationListener {
                            override fun onLocationChanged(location: Location) {
                                runCatching { lm.removeUpdates(this) }
                                if (cont.isActive) cont.resume(location)
                            }
                            @Deprecated("Deprecated in Java")
                            override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
                            override fun onProviderEnabled(p: String) {}
                            override fun onProviderDisabled(p: String) {}
                        }
                        try {
                            @Suppress("DEPRECATION")
                            lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                            cont.invokeOnCancellation { runCatching { lm.removeUpdates(listener) } }
                        } catch (_: Exception) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    /** One-shot: get the freshest last known location across Fused, OS providers, and DataStore. */
    @SuppressLint("MissingPermission")
    suspend fun getLastKnownLocation(): LocationData? {
        if (!hasLocationPermission()) return null

        val fusedLast = runCatching {
            withTimeoutOrNull(2_000L) { fusedClient.lastLocation.await() }
        }.getOrNull()

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val osCandidates = if (lm != null) {
            listOfNotNull(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) LocationManager.FUSED_PROVIDER else null,
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            ).mapNotNull { provider ->
                runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
            }
        } else emptyList()

        val freshest = (listOfNotNull(fusedLast) + osCandidates)
            .filter { it.latitude != 0.0 || it.longitude != 0.0 }
            .maxByOrNull { it.time }

        if (freshest != null) {
            prefs.setLastKnownLocation(freshest.latitude.toFloat(), freshest.longitude.toFloat())
            return buildLocationData(freshest)
        }

        val cached = runCatching { prefs.lastKnownLocation.first() }.getOrNull()
        if (cached != null && (cached.first != 0f || cached.second != 0f)) {
            val address = reverseGeocode(context, cached.first.toDouble(), cached.second.toDouble())
            val data = LocationData(
                latitude = cached.first.toDouble(),
                longitude = cached.second.toDouble(),
                accuracy = 50f,
                address = address
            )
            lastResolvedLocation = data
            return data
        }
        return null
    }
}
