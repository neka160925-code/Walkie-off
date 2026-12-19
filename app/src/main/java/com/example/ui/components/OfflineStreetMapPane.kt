package com.example.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddLocationAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.location.TacticalSensorLocationEngine
import com.example.model.ConnectedPeer
import com.example.model.GeoFix
import com.example.model.SharedMapPin
import com.example.permissions.PermissionHelper
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.delay
import com.example.ui.theme.CyberCyan
import com.example.ui.theme.CyberCyanContainer
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.NeonEmeraldContainer
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.PitchSurface
import com.example.ui.theme.PitchSurfaceBorder
import com.example.ui.theme.PitchSurfaceElevated
import com.example.ui.theme.TacticalAmber
import com.example.ui.theme.TacticalCrimson
import com.example.ui.theme.TacticalCrimsonContainer
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.cachemanager.CacheManager
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourcePolicy
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.TilesOverlay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun OfflineStreetMapPane(
    selectedChannel: Int,
    localCallsign: String,
    localGeoFix: GeoFix?,
    deviceAzimuthDegrees: Float = 0f,
    connectedPeers: List<ConnectedPeer>,
    sharedMapPins: List<SharedMapPin>,
    guidedMeetingPin: SharedMapPin? = null,
    mapFocusPinRequestId: Long = 0L,
    onSelectPeer: (ConnectedPeer) -> Unit,
    onShareMapPin: (latitude: Double, longitude: Double, label: String) -> Unit,
    onGuideToMeetingPin: (SharedMapPin) -> Unit = {},
    onClearGuidedMeetingPin: () -> Unit = {},
    onOpenFullCompass: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Configure OSMDroid cleanly in app-private cache (zero storage permissions needed)
    remember(context) {
        configureOsmDroid(context)
        true
    }

    var darkTilesEnabled by rememberSaveable { mutableStateOf(true) }
    var hasCenteredOnRealFix by rememberSaveable { mutableStateOf(false) }
    var pendingPinPoint by remember { mutableStateOf<GeoPoint?>(null) }

    // Immediate cached fix from LocationManager (GPS/Network/Passive) before first MapView frame
    var directLocalFix by remember(context) {
        mutableStateOf(readImmediateLocationManagerFix(context))
    }
    var pendingUserRecenter by remember { mutableStateOf(false) }
    var isSearchingLocation by remember { mutableStateOf(false) }
    var locationFeedbackMessage by remember { mutableStateOf<String?>(null) }

    val activeFusedCancelToken = remember { mutableStateOf<CancellationTokenSource?>(null) }
    val activeLegacyCancelSignals = remember { mutableListOf<CancellationSignal>() }

    val effectiveUserFix = remember(localGeoFix, directLocalFix) {
        selectFresherValidFix(localGeoFix, directLocalFix)
    }

    var isDownloadingCache by remember { mutableStateOf(false) }
    var cacheProgress by remember { mutableFloatStateOf(0f) }
    var cacheStatusMessage by remember { mutableStateOf<String?>(null) }

    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    val latestOnLongPress = rememberUpdatedState<(GeoPoint) -> Unit> { point ->
        pendingPinPoint = point
    }

    val channelPins = remember(sharedMapPins, selectedChannel) {
        sharedMapPins.filter { it.channel == selectedChannel }
    }

    val activeGuidedPin = guidedMeetingPin?.takeIf { it.channel == selectedChannel }
    val selfMarkerTitle = stringResource(R.string.map_self_marker_title)

    val selfIcon = remember(context) { createUserLocationBlueMarkerIcon(context) }
    val peerIcon = remember(context) { createTacticalMarkerIcon(context, NeonEmerald.toArgb(), 17) }
    val pinIcon = remember(context) { createTacticalMarkerIcon(context, TacticalCrimson.toArgb(), 19) }

    val latestLocalGeoFix by rememberUpdatedState(localGeoFix)
    val requestRealLocationNow: (Boolean) -> Unit = remember(context) {
        { triggeredByUserButton ->
            if (!PermissionHelper.isLocationGranted(context)) {
                isSearchingLocation = false
                if (triggeredByUserButton) {
                    locationFeedbackMessage = context.getString(R.string.map_location_permission_needed)
                }
            } else {
                val hadFixBefore = selectFresherValidFix(latestLocalGeoFix, directLocalFix) != null
                if (triggeredByUserButton && !hadFixBefore) {
                    pendingUserRecenter = true
                    isSearchingLocation = true
                    locationFeedbackMessage = if (PermissionHelper.isLocationServiceEnabled(context)) {
                        context.getString(R.string.map_searching_gps_notice)
                    } else {
                        context.getString(R.string.map_location_disabled_notice)
                    }
                } else if (triggeredByUserButton) {
                    isSearchingLocation = true
                }

                // 1. Scan all LocationManager providers immediately (GPS, NETWORK, PASSIVE)
                readImmediateLocationManagerFix(context)?.let { cachedFix ->
                    directLocalFix = selectFresherValidFix(directLocalFix, cachedFix)
                }

                // 2. Query FusedLocationProviderClient.lastLocation + fresh high-accuracy current location
                activeFusedCancelToken.value?.cancel()
                val tokenSource = CancellationTokenSource()
                activeFusedCancelToken.value = tokenSource

                activeLegacyCancelSignals.forEach { runCatching { it.cancel() } }
                activeLegacyCancelSignals.clear()

                fetchRealLocationInstant(
                    context = context,
                    fusedCancellationTokenSource = tokenSource,
                    legacySignalsCollector = activeLegacyCancelSignals,
                    onLocationResolved = { fix ->
                        directLocalFix = selectFresherValidFix(directLocalFix, fix)
                        isSearchingLocation = false
                        if (locationFeedbackMessage == context.getString(R.string.map_searching_gps_notice)) {
                            locationFeedbackMessage = null
                        }
                    },
                    onAllFinishedWithoutFix = {
                        isSearchingLocation = false
                        if (triggeredByUserButton && selectFresherValidFix(latestLocalGeoFix, directLocalFix) == null) {
                            locationFeedbackMessage = if (PermissionHelper.isLocationServiceEnabled(context)) {
                                context.getString(R.string.map_searching_gps_notice)
                            } else {
                                context.getString(R.string.map_location_disabled_notice)
                            }
                        }
                    }
                )
            }
        }
    }

    // Query FusedLocationProviderClient + LocationManager immediately when opening the map
    LaunchedEffect(Unit) {
        requestRealLocationNow(false)
    }

    // Auto-clear transient location notice after a few seconds once not actively searching
    LaunchedEffect(locationFeedbackMessage, isSearchingLocation) {
        if (locationFeedbackMessage != null && !isSearchingLocation) {
            delay(3_500L)
            locationFeedbackMessage = null
        }
    }

    // Auto-center camera smoothly as soon as the first real coordinate arrives (or user tapped 🎯)
    LaunchedEffect(
        effectiveUserFix?.latitude,
        effectiveUserFix?.longitude,
        pendingUserRecenter,
        mapViewRef
    ) {
        val mv = mapViewRef ?: return@LaunchedEffect
        val fix = effectiveUserFix ?: return@LaunchedEffect
        if (pendingUserRecenter || (!hasCenteredOnRealFix && activeGuidedPin == null)) {
            mv.controller.animateTo(
                GeoPoint(fix.latitude, fix.longitude),
                16.5,
                800L
            )
            hasCenteredOnRealFix = true
            pendingUserRecenter = false
            isSearchingLocation = false
            if (locationFeedbackMessage == context.getString(R.string.map_searching_gps_notice)) {
                locationFeedbackMessage = null
            }
        }
    }

    LaunchedEffect(activeGuidedPin?.pinId, mapFocusPinRequestId, mapViewRef) {
        val mv = mapViewRef ?: return@LaunchedEffect
        val targetPin = activeGuidedPin ?: return@LaunchedEffect
        hasCenteredOnRealFix = true
        pendingUserRecenter = false
        mv.controller.animateTo(
            GeoPoint(targetPin.latitude, targetPin.longitude),
            17.2,
            450L
        )
    }

    DisposableEffect(lifecycleOwner, mapViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    mapViewRef?.onResume()
                    requestRealLocationNow(false)
                }
                Lifecycle.Event.ON_PAUSE -> mapViewRef?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            activeFusedCancelToken.value?.cancel()
            activeLegacyCancelSignals.forEach { runCatching { it.cancel() } }
            activeLegacyCancelSignals.clear()
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapViewRef?.onPause()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (activeGuidedPin != null) {
            MeetingPinGuidanceHud(
                pin = activeGuidedPin,
                localGeoFix = effectiveUserFix,
                deviceAzimuthDegrees = deviceAzimuthDegrees,
                onOpenFullCompass = onOpenFullCompass,
                onClearGuidance = onClearGuidedMeetingPin
            )
        } else {
            // Subtle guidance bar
            Surface(
                color = PitchSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, PitchSurfaceBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.TouchApp,
                        contentDescription = null,
                        tint = CyberCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.map_long_press_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Interactive OSMDroid MapView container
        Surface(
            color = PitchBlack,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, PitchSurfaceBorder),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("osmdroid_map_container")
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        clearLegacyTileDatabase(ctx)
                        MapView(ctx).apply {
                            setTileSource(ARCGIS_WORLD_STREET_TILES)
                            overlayManager.tilesOverlay.setColorFilter(
                                if (darkTilesEnabled) TilesOverlay.INVERT_COLORS else null
                            )
                            tileProvider.clearTileCache()
                            setMultiTouchControls(true)
                            minZoomLevel = 1.0
                            maxZoomLevel = 19.0
                            when {
                                activeGuidedPin != null -> {
                                    controller.setZoom(17.2)
                                    controller.setCenter(
                                        GeoPoint(activeGuidedPin.latitude, activeGuidedPin.longitude)
                                    )
                                    hasCenteredOnRealFix = true
                                }
                                effectiveUserFix != null -> {
                                    controller.setZoom(16.5)
                                    controller.setCenter(
                                        GeoPoint(effectiveUserFix.latitude, effectiveUserFix.longitude)
                                    )
                                    hasCenteredOnRealFix = true
                                }
                                else -> {
                                    controller.setZoom(3.5)
                                    controller.setCenter(GeoPoint(20.0, 0.0))
                                }
                            }
                            invalidate()
                            mapViewRef = this
                        }
                    },
                    update = { mapView ->
                        mapViewRef = mapView
                        if (mapView.tileProvider.tileSource.name() != ARCGIS_WORLD_STREET_TILES.name()) {
                            mapView.setTileSource(ARCGIS_WORLD_STREET_TILES)
                        }
                        mapView.overlayManager.tilesOverlay.setColorFilter(
                            if (darkTilesEnabled) TilesOverlay.INVERT_COLORS else null
                        )

                        // Rebuild overlays cleanly to reflect live GPS, peer markers, and PIN_MAP pins
                        mapView.overlays.clear()

                        // Long-press receiver for placing shared 📍 Pin de Reunión
                        mapView.overlays.add(
                            MapEventsOverlay(
                                object : MapEventsReceiver {
                                    override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean = false
                                    override fun longPressHelper(p: GeoPoint?): Boolean {
                                        if (p != null) {
                                            latestOnLongPress.value(p)
                                            return true
                                        }
                                        return false
                                    }
                                }
                            )
                        )

                        // Local user blue location marker ("Tú (Mi ubicación)")
                        if (effectiveUserFix != null) {
                            val selfMarker = Marker(mapView).apply {
                                position = GeoPoint(effectiveUserFix.latitude, effectiveUserFix.longitude)
                                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                icon = selfIcon
                                title = selfMarkerTitle
                                snippet = "$localCallsign • ±${effectiveUserFix.accuracyMeters.toInt()} m"
                            }
                            mapView.overlays.add(selfMarker)
                        }

                        // Connected Mesh peers sharing GPS coordinates
                        connectedPeers.forEach { peer ->
                            val lat = peer.latitude
                            val lon = peer.longitude
                            if (lat != null && lon != null) {
                                val distSnippet = if (effectiveUserFix != null) {
                                    val bd = TacticalSensorLocationEngine.calculateBearingAndDistance(
                                        effectiveUserFix.latitude,
                                        effectiveUserFix.longitude,
                                        lat,
                                        lon
                                    )
                                    "${TacticalSensorLocationEngine.formatDistanceMeters(bd.distanceMeters)} (${bd.cardinalLabel})"
                                } else {
                                    "Enlace Mesh activo"
                                }
                                val agoSec = ((System.currentTimeMillis() - peer.gpsTimestampMs) / 1000L)
                                    .coerceAtLeast(0L)
                                val zonePart = if (peer.zoneLabel.isNotBlank()) " • ${peer.zoneLabel}" else ""

                                val peerMarker = Marker(mapView).apply {
                                    position = GeoPoint(lat, lon)
                                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                    icon = peerIcon
                                    title = peer.callsign
                                    snippet = "$distSnippet • Hace ${agoSec}s$zonePart"
                                    setOnMarkerClickListener { m, _ ->
                                        onSelectPeer(peer)
                                        m.showInfoWindow()
                                        true
                                    }
                                }
                                mapView.overlays.add(peerMarker)
                            }
                        }

                        // Shared Rally Point Pins (MEETING_PIN / PIN_MAP)
                        channelPins.forEach { pin ->
                            val distPart = if (effectiveUserFix != null) {
                                val bd = TacticalSensorLocationEngine.calculateBearingAndDistance(
                                    effectiveUserFix.latitude,
                                    effectiveUserFix.longitude,
                                    pin.latitude,
                                    pin.longitude
                                )
                                " • ${TacticalSensorLocationEngine.formatDistanceMeters(bd.distanceMeters)} (${bd.cardinalLabel})"
                            } else {
                                ""
                            }
                            val zonePart = if (pin.zoneLabel.isNotBlank()) " • ${pin.zoneLabel}" else ""
                            val pinMarker = Marker(mapView).apply {
                                position = GeoPoint(pin.latitude, pin.longitude)
                                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                icon = pinIcon
                                title = "📍 ${pin.label}"
                                snippet = "Por ${pin.senderName}$zonePart$distPart • ${formatPinTime(pin.timestamp)}"
                                setOnMarkerClickListener { m, _ ->
                                    onGuideToMeetingPin(pin)
                                    m.showInfoWindow()
                                    true
                                }
                            }
                            mapView.overlays.add(pinMarker)
                            if (activeGuidedPin?.pinId == pin.pinId) {
                                pinMarker.showInfoWindow()
                            }
                        }

                        mapView.invalidate()
                    }
                )

                // Floating GPS feedback banner ("Buscando señal GPS..." / status)
                locationFeedbackMessage?.let { feedback ->
                    Surface(
                        color = PitchSurface.copy(alpha = 0.94f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CyberCyan),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                            .testTag("map_location_feedback_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isSearchingLocation) {
                                CircularProgressIndicator(
                                    color = CyberCyan,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(14.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.MyLocation,
                                    contentDescription = null,
                                    tint = CyberCyan,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            Text(
                                text = feedback,
                                style = MaterialTheme.typography.labelMedium,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Floating map controls (Dark/Day style toggle + Re-center GPS 🎯)
                Column(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = PitchSurface.copy(alpha = 0.92f),
                        border = BorderStroke(1.dp, PitchSurfaceBorder),
                        modifier = Modifier.size(48.dp)
                    ) {
                        IconButton(
                            onClick = { darkTilesEnabled = !darkTilesEnabled },
                            modifier = Modifier.testTag("map_toggle_theme_button")
                        ) {
                            Icon(
                                imageVector = if (darkTilesEnabled) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                                contentDescription = stringResource(R.string.map_toggle_theme_cd),
                                tint = TacticalAmber,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = PitchSurface.copy(alpha = 0.92f),
                        border = BorderStroke(
                            1.5.dp,
                            if (effectiveUserFix != null) CyberCyan else TacticalAmber
                        ),
                        modifier = Modifier.size(48.dp)
                    ) {
                        IconButton(
                            onClick = {
                                val immediateFix = selectFresherValidFix(
                                    effectiveUserFix,
                                    readImmediateLocationManagerFix(context)
                                )
                                if (immediateFix != null) {
                                    directLocalFix = selectFresherValidFix(directLocalFix, immediateFix)
                                    hasCenteredOnRealFix = true
                                    pendingUserRecenter = false
                                    mapViewRef?.controller?.animateTo(
                                        GeoPoint(immediateFix.latitude, immediateFix.longitude),
                                        16.5,
                                        800L
                                    )
                                    // Refresh in foreground to keep coordinates accurate
                                    requestRealLocationNow(false)
                                } else {
                                    // Show "Buscando señal GPS..." and trigger immediate foreground fetch
                                    requestRealLocationNow(true)
                                }
                            },
                            modifier = Modifier.testTag("map_recenter_gps_button")
                        ) {
                            if (isSearchingLocation && effectiveUserFix == null) {
                                CircularProgressIndicator(
                                    color = CyberCyan,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.MyLocation,
                                    contentDescription = stringResource(R.string.map_recenter_cd),
                                    tint = if (effectiveUserFix != null) CyberCyan else TacticalAmber,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Shared rally pins quick strip
        if (channelPins.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(channelPins, key = { it.pinId }) { pin ->
                    val isGuided = activeGuidedPin?.pinId == pin.pinId
                    Surface(
                        onClick = {
                            onGuideToMeetingPin(pin)
                            mapViewRef?.controller?.animateTo(
                                GeoPoint(pin.latitude, pin.longitude),
                                17.2,
                                450L
                            )
                        },
                        color = if (isGuided) NeonEmeraldContainer else TacticalCrimsonContainer,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(
                            if (isGuided) 1.5.dp else 1.dp,
                            if (isGuided) NeonEmerald else TacticalCrimson.copy(alpha = 0.7f)
                        ),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("shared_pin_chip_${pin.pinId}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.LocationOn,
                                contentDescription = null,
                                tint = if (isGuided) NeonEmerald else TacticalCrimson,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "${pin.label} · ${pin.senderName}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isGuided) NeonEmerald else TextPrimary,
                                fontWeight = if (isGuided) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // CacheManager Offline Download Progress & Action Button (Zoom 13 to 17)
        if (isDownloadingCache) {
            Surface(
                color = CyberCyanContainer,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, CyberCyan),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.map_saving_progress, (cacheProgress * 100).toInt()),
                        style = MaterialTheme.typography.labelMedium,
                        color = CyberCyan
                    )
                    LinearProgressIndicator(
                        progress = { cacheProgress },
                        color = NeonEmerald,
                        trackColor = PitchBlack,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                }
            }
        } else {
            cacheStatusMessage?.let { statusMsg ->
                Text(
                    text = statusMsg,
                    style = MaterialTheme.typography.labelSmall,
                    color = NeonEmerald,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }

        // 1-Tap Action: Mark Meeting Point Here (uses live real fix or current map center)
        Button(
            onClick = {
                val point = if (effectiveUserFix != null) {
                    GeoPoint(effectiveUserFix.latitude, effectiveUserFix.longitude)
                } else {
                    val c = mapViewRef?.mapCenter
                    if (c != null) GeoPoint(c.latitude, c.longitude) else GeoPoint(0.0, 0.0)
                }
                pendingPinPoint = point
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = TacticalCrimson,
                contentColor = TextPrimary
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("mark_meeting_point_here_button")
        ) {
            Icon(
                imageVector = Icons.Rounded.AddLocationAlt,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.map_mark_meeting_here_button),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Button(
            onClick = {
                val mv = mapViewRef ?: return@Button
                if (isDownloadingCache) return@Button
                val center = if (effectiveUserFix != null) {
                    GeoPoint(effectiveUserFix.latitude, effectiveUserFix.longitude)
                } else {
                    GeoPoint(mv.mapCenter.latitude, mv.mapCenter.longitude)
                }
                val deltaDeg = 0.010 // ~1.1 km radius around current location for fast, crisp Z13-17 cache
                val boundingBox = BoundingBox(
                    center.latitude + deltaDeg,
                    center.longitude + deltaDeg,
                    center.latitude - deltaDeg,
                    center.longitude - deltaDeg
                )

                val activeTileSource = mv.tileProvider.tileSource
                if (activeTileSource is OnlineTileSourceBase &&
                    !activeTileSource.tileSourcePolicy.acceptsBulkDownload()
                ) {
                    mv.setTileSource(ARCGIS_WORLD_STREET_TILES)
                }

                isDownloadingCache = true
                cacheProgress = 0f
                cacheStatusMessage = null

                runCatching {
                    val cacheManager = CacheManager(mv)
                    val totalTiles = cacheManager.possibleTilesInArea(boundingBox, 13, 17).coerceAtLeast(1)
                    cacheManager.downloadAreaAsyncNoUI(
                        context,
                        boundingBox,
                        13,
                        17,
                        object : CacheManager.CacheManagerCallback {
                            override fun onTaskComplete() {
                                isDownloadingCache = false
                                cacheProgress = 1f
                                cacheStatusMessage = context.getString(R.string.map_saved_success)
                            }

                            override fun updateProgress(
                                progress: Int,
                                currentZoomLevel: Int,
                                zoomMin: Int,
                                zoomMax: Int
                            ) {
                                cacheProgress = (progress.toFloat() / totalTiles.toFloat()).coerceIn(0f, 1f)
                            }

                            override fun downloadStarted() {
                                isDownloadingCache = true
                            }

                            override fun setPossibleTilesInArea(total: Int) = Unit

                            override fun onTaskFailed(errors: Int) {
                                isDownloadingCache = false
                                cacheStatusMessage = context.getString(R.string.map_save_failed)
                            }
                        }
                    )
                }.onFailure {
                    isDownloadingCache = false
                    cacheStatusMessage = context.getString(R.string.map_save_failed)
                }
            },
            enabled = !isDownloadingCache,
            colors = ButtonDefaults.buttonColors(
                containerColor = NeonEmerald,
                contentColor = PitchBlack,
                disabledContainerColor = PitchSurfaceElevated,
                disabledContentColor = TextMuted
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("save_offline_map_button")
        ) {
            Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.map_save_offline_button),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    pendingPinPoint?.let { point ->
        PlaceRallyPinDialog(
            point = point,
            onDismiss = { pendingPinPoint = null },
            onConfirm = { label ->
                onShareMapPin(point.latitude, point.longitude, label)
                pendingPinPoint = null
            }
        )
    }
}

@Composable
private fun MeetingPinGuidanceHud(
    pin: SharedMapPin,
    localGeoFix: GeoFix?,
    deviceAzimuthDegrees: Float,
    onOpenFullCompass: () -> Unit,
    onClearGuidance: () -> Unit
) {
    val bearingDistance = remember(localGeoFix, pin.latitude, pin.longitude) {
        localGeoFix?.let { fix ->
            TacticalSensorLocationEngine.calculateBearingAndDistance(
                fromLat = fix.latitude,
                fromLon = fix.longitude,
                toLat = pin.latitude,
                toLon = pin.longitude
            )
        }
    }
    val relativeAngle = if (bearingDistance != null) {
        (bearingDistance.bearingDegrees - deviceAzimuthDegrees + 360f) % 360f
    } else {
        (-deviceAzimuthDegrees + 360f) % 360f
    }

    Surface(
        color = NeonEmeraldContainer,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.5.dp, NeonEmerald),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("map_guidance_hud")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Live offline directional arrow pointing toward the meeting pin
            Box(
                modifier = Modifier.size(44.dp),
                contentAlignment = Alignment.Center
            ) {
                ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = size.minDimension / 2f - 2.dp.toPx()
                    drawCircle(
                        color = PitchBlack,
                        radius = radius,
                        center = center
                    )
                    drawCircle(
                        color = NeonEmerald,
                        radius = radius,
                        center = center,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    rotate(degrees = relativeAngle, pivot = center) {
                        val arrowPath = Path().apply {
                            moveTo(center.x, center.y - radius * 0.72f)
                            lineTo(center.x + 8.dp.toPx(), center.y + 6.dp.toPx())
                            lineTo(center.x, center.y + 1.dp.toPx())
                            lineTo(center.x - 8.dp.toPx(), center.y + 6.dp.toPx())
                            close()
                        }
                        drawPath(arrowPath, color = NeonEmerald)
                        drawLine(
                            color = CyberCyan,
                            start = Offset(center.x, center.y + 2.dp.toPx()),
                            end = Offset(center.x, center.y + radius * 0.6f),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "📍 ${pin.label} · ${pin.senderName}",
                    style = MaterialTheme.typography.labelLarge,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val telemetryText = if (bearingDistance != null) {
                    "${TacticalSensorLocationEngine.formatDistanceMeters(bearingDistance.distanceMeters)} • Rumbo ${bearingDistance.cardinalLabel} (${bearingDistance.bearingDegrees.toInt()}°)"
                } else {
                    String.format(Locale.US, "GPS: %.5f, %.5f", pin.latitude, pin.longitude)
                }
                Text(
                    text = telemetryText,
                    style = MaterialTheme.typography.labelSmall,
                    color = NeonEmerald,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Surface(
                onClick = onOpenFullCompass,
                color = PitchBlack,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, CyberCyan),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("map_guidance_open_compass_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Explore,
                        contentDescription = null,
                        tint = CyberCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.guidance_open_compass),
                        style = MaterialTheme.typography.labelSmall,
                        color = CyberCyan,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            IconButton(
                onClick = onClearGuidance,
                modifier = Modifier.testTag("map_guidance_clear_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.guidance_clear_action),
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun PlaceRallyPinDialog(
    point: GeoPoint,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var draft by remember { mutableStateOf("Punto de Reunión") }
    val presets = listOf("Punto de Reunión", "Salida Principal", "Campamento", "Zona Segura")

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PitchSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = stringResource(R.string.map_pin_dialog_title),
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = String.format("GPS: %.5f, %.5f", point.latitude, point.longitude),
                    style = MaterialTheme.typography.labelMedium,
                    color = CyberCyan
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.length <= 32) draft = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.map_pin_label_hint),
                            color = TextMuted
                        )
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = TacticalCrimson,
                        unfocusedBorderColor = PitchSurfaceBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = NeonEmerald,
                        focusedContainerColor = PitchBlack,
                        unfocusedContainerColor = PitchBlack
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("map_pin_label_input")
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(presets) { preset ->
                        Surface(
                            onClick = { draft = preset },
                            color = if (draft == preset) TacticalCrimsonContainer else PitchSurfaceElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(
                                1.dp,
                                if (draft == preset) TacticalCrimson else PitchSurfaceBorder
                            )
                        ) {
                            Text(
                                text = preset,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (draft == preset) TacticalCrimson else TextSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(draft) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = TacticalCrimson,
                    contentColor = TextPrimary
                ),
                modifier = Modifier.testTag("confirm_send_pin_button")
            ) {
                Text(
                    text = stringResource(R.string.map_pin_send_action),
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.cancel_action),
                    color = TextSecondary
                )
            }
        }
    )
}

private const val TILE_SOURCE_ARCGIS_V3 = "ArcGISStreetV3"

private val ARCGIS_WORLD_STREET_TILES: OnlineTileSourceBase = object : OnlineTileSourceBase(
    TILE_SOURCE_ARCGIS_V3,
    1,
    19,
    256,
    "",
    arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/"),
    "© Esri — World Street Map",
    TileSourcePolicy(2, TileSourcePolicy.FLAG_NO_BULK.inv())
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        return "$baseUrl${MapTileIndex.getZoom(pMapTileIndex)}/${MapTileIndex.getY(pMapTileIndex)}/${MapTileIndex.getX(pMapTileIndex)}"
    }
}

private fun configureOsmDroid(context: Context) {
    val config = Configuration.getInstance()
    config.userAgentValue = context.packageName
    val previousTileCache = config.osmdroidTileCache
    val baseDir = File(context.cacheDir, "osmdroid").apply { if (!exists()) mkdirs() }
    val tileDir = File(baseDir, "tiles").apply { if (!exists()) mkdirs() }

    config.osmdroidBasePath = baseDir
    config.osmdroidTileCache = tileDir

    purgeSqliteCacheFiles(previousTileCache)
    purgeSqliteCacheFiles(tileDir)
}

private fun clearLegacyTileDatabase(context: Context) {
    val config = Configuration.getInstance()
    purgeSqliteCacheFiles(config.osmdroidTileCache)
    purgeSqliteCacheFiles(File(context.cacheDir, "osmdroid/tiles"))
}

private fun purgeSqliteCacheFiles(dir: File?) {
    if (dir == null || !dir.exists()) return
    dir.listFiles()?.forEach { entry ->
        val nameLower = entry.name.lowercase(Locale.US)
        when {
            entry.isFile && (
                nameLower.startsWith("cache.db") ||
                    nameLower.endsWith(".sqlite") ||
                    nameLower.contains(".sqlite-")
                ) -> {
                runCatching { entry.delete() }
            }
            entry.isDirectory && entry.name != TILE_SOURCE_ARCGIS_V3 -> {
                runCatching { entry.deleteRecursively() }
            }
        }
    }
}

private fun createTacticalMarkerIcon(context: Context, fillColor: Int, radiusDp: Int): BitmapDrawable {
    val density = context.resources.displayMetrics.density
    val sizePx = (radiusDp * 2 * density).toInt().coerceAtLeast(24)
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val cx = sizePx / 2f
    val cy = sizePx / 2f

    val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillColor
        alpha = 85
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, cx * 0.95f, glowPaint)

    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF0A0F14.toInt()
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, cx * 0.65f, borderPaint)

    val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillColor
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, cx * 0.50f, corePaint)

    return BitmapDrawable(context.resources, bitmap)
}

private fun createUserLocationBlueMarkerIcon(context: Context): BitmapDrawable {
    val density = context.resources.displayMetrics.density
    val sizePx = (20 * 2 * density).toInt().coerceAtLeast(32)
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val cx = sizePx / 2f
    val cy = sizePx / 2f

    // Translucent blue radar halo
    val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00B0FF.toInt()
        alpha = 72
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, cx * 0.96f, haloPaint)

    // Crisp white outer ring for instant map contrast
    val whiteRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, cx * 0.58f, whiteRingPaint)

    // Vivid blue core ("Tú (Mi ubicación)")
    val coreBluePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00B0FF.toInt()
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, cx * 0.43f, coreBluePaint)

    return BitmapDrawable(context.resources, bitmap)
}

@SuppressLint("MissingPermission")
private fun readImmediateLocationManagerFix(context: Context): GeoFix? {
    if (!PermissionHelper.isLocationGranted(context)) return null
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
    val bestLoc = TacticalSensorLocationEngine.getBestLastKnownLocation(lm) ?: return null
    return bestLoc.toValidGeoFix()
}

@SuppressLint("MissingPermission")
private fun fetchRealLocationInstant(
    context: Context,
    fusedCancellationTokenSource: CancellationTokenSource,
    legacySignalsCollector: MutableList<CancellationSignal>,
    onLocationResolved: (GeoFix) -> Unit,
    onAllFinishedWithoutFix: () -> Unit
) {
    if (!PermissionHelper.isLocationGranted(context)) {
        onAllFinishedWithoutFix()
        return
    }

    val fusedClient = LocationServices.getFusedLocationProviderClient(context)
    var resolvedAny = false
    var pendingRequests = 0

    fun markCompleted() {
        pendingRequests = (pendingRequests - 1).coerceAtLeast(0)
        if (pendingRequests == 0 && !resolvedAny) {
            onAllFinishedWithoutFix()
        }
    }

    fun deliverIfValid(location: Location?) {
        val fix = location?.toValidGeoFix() ?: return
        resolvedAny = true
        onLocationResolved(fix)
    }

    // 1. Immediate FusedLocationProviderClient.lastLocation
    pendingRequests += 1
    runCatching {
        fusedClient.lastLocation
            .addOnSuccessListener { loc -> deliverIfValid(loc) }
            .addOnCompleteListener { markCompleted() }
    }.onFailure { markCompleted() }

    // 2. Fresh foreground reading via FusedLocationProviderClient.getCurrentLocation(HIGH_ACCURACY)
    pendingRequests += 1
    runCatching {
        fusedClient.getCurrentLocation(
            Priority.PRIORITY_HIGH_ACCURACY,
            fusedCancellationTokenSource.token
        )
            .addOnSuccessListener { loc -> deliverIfValid(loc) }
            .addOnCompleteListener { markCompleted() }
    }.onFailure { markCompleted() }

    // 3. Direct LocationManager active providers (NETWORK_PROVIDER + GPS_PROVIDER) for indoor & strict offline resilience
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    if (lm != null) {
        val mainExecutor = ContextCompat.getMainExecutor(context)
        val activeProviders = listOf(
            LocationManager.NETWORK_PROVIDER,
            LocationManager.GPS_PROVIDER
        ).filter { provider ->
            runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)
        }
        activeProviders.forEach { provider ->
            pendingRequests += 1
            val signal = CancellationSignal()
            legacySignalsCollector.add(signal)
            runCatching {
                LocationManagerCompat.getCurrentLocation(
                    lm,
                    provider,
                    signal,
                    mainExecutor
                ) { loc ->
                    deliverIfValid(loc)
                    markCompleted()
                }
            }.onFailure { markCompleted() }
        }
    }
}

private fun Location.toValidGeoFix(): GeoFix? {
    if (!TacticalSensorLocationEngine.isValidCoordinate(latitude, longitude)) return null
    return GeoFix(
        latitude = latitude,
        longitude = longitude,
        accuracyMeters = if (hasAccuracy() && accuracy > 0f) accuracy else 25f,
        timestampMs = time.takeIf { it > 0L } ?: System.currentTimeMillis()
    )
}

private fun selectFresherValidFix(first: GeoFix?, second: GeoFix?): GeoFix? {
    val validFirst = first?.takeIf {
        TacticalSensorLocationEngine.isValidCoordinate(it.latitude, it.longitude)
    }
    val validSecond = second?.takeIf {
        TacticalSensorLocationEngine.isValidCoordinate(it.latitude, it.longitude)
    }
    return when {
        validFirst == null -> validSecond
        validSecond == null -> validFirst
        validSecond.timestampMs > validFirst.timestampMs -> validSecond
        validFirst.timestampMs > validSecond.timestampMs -> validFirst
        validSecond.accuracyMeters < validFirst.accuracyMeters -> validSecond
        else -> validFirst
    }
}

private fun formatPinTime(timestampMs: Long): String {
    val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
    return sdf.format(Date(timestampMs))
}
