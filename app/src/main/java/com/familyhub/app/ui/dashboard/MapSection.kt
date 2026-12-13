package com.familyhub.app.ui.dashboard

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.familyhub.app.data.model.LocationData
import com.familyhub.app.util.toCountdownString
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.MapsInitializer
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapSection(
    location: LocationData?,
    timerRemainingMs: Long,
    isTimerActive: Boolean,
    isUntilStopped: Boolean = false,
    isStreaming: Boolean = isTimerActive,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    memberName: String = "Family Member",
    photoUri: String? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        runCatching { MapsInitializer.initialize(context) }
    }
    val hasValidLocation = location != null && (location.latitude != 0.0 || location.longitude != 0.0)
    val mapLatLng = if (hasValidLocation) {
        location!!.toLatLng()
    } else {
        LatLng(20.5937, 78.9629)
    }

    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(mapLatLng, 15f)
    }
    val markerState = rememberMarkerState(position = mapLatLng)

    // Move marker and animate camera when location updates safely
    LaunchedEffect(hasValidLocation, mapLatLng.latitude, mapLatLng.longitude) {
        if (hasValidLocation) {
            markerState.position = mapLatLng
            runCatching {
                cameraPositionState.animate(
                    CameraUpdateFactory.newLatLngZoom(mapLatLng, 16f),
                    durationMs = 800
                )
            }
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(28.dp))
    ) {
        if (hasValidLocation) {
            // Map
            GoogleMap(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(28.dp)),
                cameraPositionState = cameraPositionState,
                properties = MapProperties(
                    isMyLocationEnabled = false,
                    mapType = MapType.NORMAL
                ),
                uiSettings = MapUiSettings(
                    zoomControlsEnabled = false,
                    myLocationButtonEnabled = false,
                    compassEnabled = true
                ),
                onMapClick = {
                    openGoogleMaps(context, location, memberName)
                }
            ) {
                // Accuracy circle
                Circle(
                    center      = mapLatLng,
                    radius      = location!!.accuracy.toDouble().coerceAtLeast(10.0),
                    fillColor   = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                    strokeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                    strokeWidth = 2f
                )

                // Circular profile picture marker
                MarkerComposable(
                    keys = arrayOf(mapLatLng.latitude, mapLatLng.longitude, memberName, photoUri ?: ""),
                    state = markerState,
                    title = memberName,
                    snippet = location.address.ifBlank { "${location.latitude}, ${location.longitude}" },
                    onClick = {
                        openGoogleMaps(context, location, memberName)
                        false
                    }
                ) {
                    Box(
                        modifier = Modifier.size(54.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surface,
                            shadowElevation = 0.dp,
                            border = BorderStroke(3.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier.size(46.dp)
                        ) {
                            if (!photoUri.isNullOrBlank()) {
                                AsyncImage(
                                    model = ImageRequest.Builder(LocalContext.current)
                                        .data(photoUri)
                                        .allowHardware(false)
                                        .crossfade(false)
                                        .build(),
                                    contentDescription = memberName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize().clip(CircleShape)
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(MaterialTheme.colorScheme.primaryContainer),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = memberName.take(1).uppercase().ifBlank { "F" },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // Honest waiting state (never show a wrong fallback city on the map!)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Filled.LocationSearching,
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        "Locating $memberName...",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "Ensure Location & permissions are enabled on $memberName's phone, then tap Refresh.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Overlay: Open in Google Maps button (top-right)
        if (hasValidLocation) {
            Surface(
                onClick = { openGoogleMaps(context, location, memberName) },
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                shadowElevation = 2.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Filled.Directions,
                        contentDescription = "Open Google Maps",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "Google Maps",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // Overlay: timer chip (top-left)
        if (isStreaming) {
            AssistChip(
                onClick = {},
                label = {
                    Text(
                        text  = if (isUntilStopped) "Live • Until Stopped" else timerRemainingMs.toCountdownString(),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                },
                leadingIcon = {
                    Icon(
                        if (isUntilStopped) Icons.Filled.GpsFixed else Icons.Filled.Timer,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                modifier = Modifier
                    .padding(12.dp)
                    .align(Alignment.TopStart),
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    labelColor     = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        } else if (!hasValidLocation) {
            // No overlay needed; waiting placeholder is already shown in the box center
        }

        // Refresh FAB (bottom-right)
        FloatingActionButton(
            onClick   = onRefresh,
            modifier  = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .size(48.dp),
            shape     = RoundedCornerShape(16.dp),
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor   = MaterialTheme.colorScheme.onPrimaryContainer
        ) {
            if (isRefreshing) {
                val angle by rememberInfiniteTransition(label = "spin")
                    .animateFloat(0f, 360f, infiniteRepeatable(tween(800)), label = "deg")
                Icon(Icons.Filled.Refresh, "Refreshing",
                    modifier = Modifier.size(22.dp))
            } else {
                Icon(Icons.Filled.Refresh, "Refresh location",
                    modifier = Modifier.size(22.dp))
            }
        }

        // Standby (Battery Saver) indicator when streaming is paused
        if (!isStreaming && hasValidLocation) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.95f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Filled.BatteryChargingFull,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text  = "Standby • Battery Saver (Tap 🔄 to stream)",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
        }
    }
}

/**
 * Launches Google Maps with destination set to the target location for directions/routing,
 * displaying the watcher's current location blue dot and routing path.
 */
fun openGoogleMaps(context: Context, location: LocationData?, label: String = "Family Member") {
    if (location != null && (location.latitude != 0.0 || location.longitude != 0.0)) {
        val lat = location.latitude
        val lng = location.longitude
        // Launch Google Maps navigation/directions intent from current location to target
        val uri = Uri.parse("geo:$lat,$lng?q=$lat,$lng(${Uri.encode(label)})")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            // Fallback: browser or generic map viewer with Google Maps directions API URL
            val fallbackUri = Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$lat,$lng")
            val fallbackIntent = Intent(Intent.ACTION_VIEW, fallbackUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(fallbackIntent)
            } catch (e2: Exception) {
                android.util.Log.e("MapSection", "Could not open Google Maps", e2)
            }
        }
    } else {
        // No remote location yet: open Google Maps centered on watcher's current location
        val uri = Uri.parse("geo:0,0?q=my+location")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (e2: Exception) {}
        }
    }
}
