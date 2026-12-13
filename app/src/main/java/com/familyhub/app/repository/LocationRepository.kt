package com.familyhub.app.repository

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.familyhub.app.data.local.AppPreferences
import com.familyhub.app.data.model.LocationData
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
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocationRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: AppPreferences
) {
    private val fusedClient = LocationServices.getFusedLocationProviderClient(context)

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

    /**
     * Start continuous location updates for [durationMinutes].
     * Automatically stops when timer expires.
     */
    @SuppressLint("MissingPermission")
    fun startLocationUpdates(durationMs: Long, scope: CoroutineScope) {
        stopLocationUpdates()
        if (durationMs <= 0L) return

        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            Log.w("LocationRepository", "Cannot start location updates: missing location permissions")
            return
        }

        lifecycle.approveFor(durationMs)

        // Emit an immediate best-effort fix right away so the watcher map doesn't stay empty indoors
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
        val data = LocationData(
            latitude  = location.latitude,
            longitude = location.longitude,
            accuracy  = location.accuracy,
            altitude  = location.altitude,
            speed     = computedSpeed,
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

    /** One-shot fresh fix: tries High Accuracy GPS, falls back to fast Wi-Fi/Cell Balanced fix, then lastLocation. */
    @SuppressLint("MissingPermission")
    suspend fun getCurrentAccurateLocation(): LocationData? {
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return null

        val priority = if (hasFine) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY
        val cts1 = CancellationTokenSource()
        val highFix = try {
            withTimeoutOrNull(3_500L) {
                fusedClient.getCurrentLocation(priority, cts1.token).await()
            }
        } catch (e: Exception) {
            null
        } finally {
            cts1.cancel()
        }
        if (highFix != null) {
            val data = buildLocationData(highFix)
            prefs.setLastKnownLocation(highFix.latitude.toFloat(), highFix.longitude.toFloat())
            return data
        }

        // Fast indoor Wi-Fi / cell-tower fallback when GPS satellite fix times out indoors
        val cts2 = CancellationTokenSource()
        val balancedFix = try {
            withTimeoutOrNull(4_000L) {
                fusedClient.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts2.token).await()
            }
        } catch (e: Exception) {
            null
        } finally {
            cts2.cancel()
        }
        if (balancedFix != null) {
            val data = buildLocationData(balancedFix)
            prefs.setLastKnownLocation(balancedFix.latitude.toFloat(), balancedFix.longitude.toFloat())
            return data
        }

        return getLastKnownLocation()
    }

    /** One-shot: get the last known location. */
    @SuppressLint("MissingPermission")
    suspend fun getLastKnownLocation(): LocationData? {
        return try {
            val loc = fusedClient.lastLocation.await()
            if (loc != null) {
                buildLocationData(loc)
            } else {
                val cached = prefs.lastKnownLocation.first()
                if (cached.first != 0f || cached.second != 0f) {
                    val address = reverseGeocode(context, cached.first.toDouble(), cached.second.toDouble())
                    LocationData(
                        latitude = cached.first.toDouble(),
                        longitude = cached.second.toDouble(),
                        accuracy = 25f,
                        address = address
                    )
                } else null
            }
        } catch (e: Exception) {
            val cached = prefs.lastKnownLocation.first()
            if (cached.first != 0f || cached.second != 0f) {
                LocationData(
                    latitude = cached.first.toDouble(),
                    longitude = cached.second.toDouble(),
                    accuracy = 25f
                )
            } else null
        }
    }
}
