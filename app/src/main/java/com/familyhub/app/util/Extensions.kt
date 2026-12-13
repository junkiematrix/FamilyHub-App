package com.familyhub.app.util

import android.content.Context
import android.location.Geocoder
import android.os.Build
import com.familyhub.app.data.model.ActivityType
import com.familyhub.app.data.model.WeatherCondition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.sqrt

/** Reverse geocode a lat/lon into a human-readable address string without blocking Main thread. */
suspend fun reverseGeocode(context: Context, lat: Double, lng: Double): String = withContext(Dispatchers.IO) {
    if (lat == 0.0 && lng == 0.0) return@withContext ""
    try {
        val geocoder = Geocoder(context, Locale.getDefault())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            withTimeoutOrNull(3_000L) {
                suspendCancellableCoroutine { cont ->
                    geocoder.getFromLocation(lat, lng, 1) { addresses ->
                        val formatted = addresses.firstOrNull()?.let { addr ->
                            listOfNotNull(addr.subLocality, addr.thoroughfare, addr.locality, addr.adminArea)
                                .distinct()
                                .joinToString(", ")
                                .ifBlank { "${String.format(Locale.US, "%.4f", lat)}, ${String.format(Locale.US, "%.4f", lng)}" }
                        } ?: "${String.format(Locale.US, "%.4f", lat)}, ${String.format(Locale.US, "%.4f", lng)}"
                        if (cont.isActive) cont.resume(formatted)
                    }
                }
            } ?: "${String.format(Locale.US, "%.4f", lat)}, ${String.format(Locale.US, "%.4f", lng)}"
        } else {
            @Suppress("DEPRECATION")
            geocoder.getFromLocation(lat, lng, 1)?.firstOrNull()?.let { addr ->
                listOfNotNull(addr.subLocality, addr.thoroughfare, addr.locality, addr.adminArea)
                    .distinct()
                    .joinToString(", ")
                    .ifBlank { "${String.format(Locale.US, "%.4f", lat)}, ${String.format(Locale.US, "%.4f", lng)}" }
            } ?: "${String.format(Locale.US, "%.4f", lat)}, ${String.format(Locale.US, "%.4f", lng)}"
        }
    } catch (e: Exception) {
        "${String.format(Locale.US, "%.4f", lat)}, ${String.format(Locale.US, "%.4f", lng)}"
    }
}

/** Compute vector magnitude from raw accelerometer axes. */
fun accelerationMagnitude(x: Float, y: Float, z: Float): Float {
    return sqrt(x * x + y * y + z * z) / 9.81f // in g-force
}

/** Convert Open-Meteo WMO weather code to enum. */
fun wmoCodeToCondition(code: Int): WeatherCondition = when (code) {
    0            -> WeatherCondition.CLEAR
    1, 2         -> WeatherCondition.PARTLY_CLOUDY
    3            -> WeatherCondition.CLOUDY
    45, 48       -> WeatherCondition.FOGGY
    in 51..67    -> WeatherCondition.RAINY
    in 71..77    -> WeatherCondition.SNOWY
    in 80..82    -> WeatherCondition.RAINY
    in 85..86    -> WeatherCondition.SNOWY
    in 95..99    -> WeatherCondition.STORMY
    else         -> WeatherCondition.UNKNOWN
}

fun wmoCodeToDescription(code: Int): String = when (code) {
    0 -> "Clear sky"
    1 -> "Mainly clear"
    2 -> "Partly cloudy"
    3 -> "Overcast"
    45, 48 -> "Foggy"
    51, 53, 55 -> "Drizzle"
    61, 63, 65 -> "Rain"
    71, 73, 75 -> "Snow"
    80, 81, 82 -> "Rain showers"
    95 -> "Thunderstorm"
    96, 99 -> "Thunderstorm with hail"
    else -> "Unknown"
}

/** Convert ActivityType to display string. */
fun ActivityType.toDisplayString(): String = when (this) {
    ActivityType.STILL      -> "Idle"
    ActivityType.WALKING    -> "Walking"
    ActivityType.RUNNING    -> "Running"
    ActivityType.ON_BICYCLE -> "Cycling"
    ActivityType.IN_VEHICLE -> "Driving"
    ActivityType.TILTING    -> "Moving"
    ActivityType.UNKNOWN    -> "Unknown"
}

/** Convert speed in m/s to km/h string. */
fun Float.toKmhString(): String = "${(this * 3.6f).toInt()} km/h"

/** Format duration from milliseconds remaining to mm:ss. */
fun Long.toCountdownString(): String {
    val totalSeconds = this / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format("%d:%02d", minutes, seconds)
}

/** Relative time string. */
fun Long.toRelativeTimeString(): String {
    val diff = System.currentTimeMillis() - this
    return when {
        diff < 60_000      -> "Just now"
        diff < 3_600_000   -> "${diff / 60_000}m ago"
        diff < 86_400_000  -> "${diff / 3_600_000}h ago"
        else               -> "${diff / 86_400_000}d ago"
    }
}

/** Generate a random 6-digit pairing code. */
fun generatePairingCode(): String = (100000..999999).random().toString()
