package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apartment
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.EditLocationAlt
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.GpsNotFixed
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.location.BearingDistanceResult
import com.example.location.TacticalSensorLocationEngine
import com.example.model.ConnectedPeer
import com.example.model.GeoFix
import com.example.model.IncomingBeaconState
import com.example.model.ProximityBand
import com.example.model.RadarSubTab
import com.example.model.SharedMapPin
import com.example.ui.theme.CyberCyan
import com.example.ui.theme.CyberCyanContainer
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.NeonEmeraldContainer
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.PitchSurface
import com.example.ui.theme.PitchSurfaceBorder
import com.example.ui.theme.PitchSurfaceElevated
import com.example.ui.theme.TacticalAmber
import com.example.ui.theme.TacticalAmberContainer
import com.example.ui.theme.TacticalCrimson
import com.example.ui.theme.TacticalCrimsonContainer
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun RadarCompassPane(
    selectedChannel: Int,
    selectedRadarSubTab: RadarSubTab,
    localCallsign: String,
    zoneLabel: String,
    localGeoFix: GeoFix?,
    deviceAzimuthDegrees: Float,
    locationPermissionGranted: Boolean,
    connectedPeers: List<ConnectedPeer>,
    selectedPeer: ConnectedPeer?,
    sharedMapPins: List<SharedMapPin>,
    guidedMeetingPin: SharedMapPin?,
    mapFocusPinRequestId: Long,
    beaconFlashEnabled: Boolean,
    onSelectRadarSubTab: (RadarSubTab) -> Unit,
    onSelectPeer: (ConnectedPeer) -> Unit,
    onGuideToMeetingPin: (SharedMapPin) -> Unit,
    onClearGuidedMeetingPin: () -> Unit,
    onUpdateZoneLabel: (String) -> Unit,
    onToggleBeaconFlash: (Boolean) -> Unit,
    onSendBeaconClick: () -> Unit,
    onShareMapPin: (latitude: Double, longitude: Double, label: String) -> Unit,
    onRequestPermissions: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showZoneDialog by rememberSaveable { mutableStateOf(false) }
    val showOfflineMap = selectedRadarSubTab == RadarSubTab.OFFLINE_MAP

    val freshLocalFix = localGeoFix?.takeIf { it.isFresh() }
    val activeGuidedPin = guidedMeetingPin?.takeIf { it.channel == selectedChannel }

    val pinBearingDistance: BearingDistanceResult? = remember(
        freshLocalFix,
        activeGuidedPin?.latitude,
        activeGuidedPin?.longitude
    ) {
        if (freshLocalFix != null && activeGuidedPin != null) {
            TacticalSensorLocationEngine.calculateBearingAndDistance(
                fromLat = freshLocalFix.latitude,
                fromLon = freshLocalFix.longitude,
                toLat = activeGuidedPin.latitude,
                toLon = activeGuidedPin.longitude
            )
        } else {
            null
        }
    }

    val hasMutualGpsLock = freshLocalFix != null &&
        selectedPeer != null &&
        selectedPeer.hasValidGpsFix &&
        selectedPeer.latitude != null &&
        selectedPeer.longitude != null

    val bearingDistance: BearingDistanceResult? = remember(
        freshLocalFix,
        selectedPeer?.latitude,
        selectedPeer?.longitude
    ) {
        if (hasMutualGpsLock && freshLocalFix != null && selectedPeer != null) {
            TacticalSensorLocationEngine.calculateBearingAndDistance(
                fromLat = freshLocalFix.latitude,
                fromLon = freshLocalFix.longitude,
                toLat = selectedPeer.latitude!!,
                toLon = selectedPeer.longitude!!
            )
        } else {
            null
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Sub-switcher: 🧭 Brújula / Radar | 🗺️ Mapa Offline
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                onClick = { onSelectRadarSubTab(RadarSubTab.COMPASS_RADAR) },
                color = if (!showOfflineMap) NeonEmeraldContainer else PitchSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(
                    1.dp,
                    if (!showOfflineMap) NeonEmerald else PitchSurfaceBorder
                ),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("subtab_compass_radar")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Explore,
                        contentDescription = null,
                        tint = if (!showOfflineMap) NeonEmerald else TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.subtab_compass_radar),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (!showOfflineMap) NeonEmerald else TextSecondary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Surface(
                onClick = { onSelectRadarSubTab(RadarSubTab.OFFLINE_MAP) },
                color = if (showOfflineMap) CyberCyanContainer else PitchSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(
                    1.dp,
                    if (showOfflineMap) CyberCyan else PitchSurfaceBorder
                ),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("subtab_offline_map")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Map,
                        contentDescription = null,
                        tint = if (showOfflineMap) CyberCyan else TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.subtab_offline_map),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (showOfflineMap) CyberCyan else TextSecondary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (showOfflineMap) {
            OfflineStreetMapPane(
                selectedChannel = selectedChannel,
                localCallsign = localCallsign,
                localGeoFix = freshLocalFix,
                deviceAzimuthDegrees = deviceAzimuthDegrees,
                connectedPeers = connectedPeers,
                sharedMapPins = sharedMapPins,
                guidedMeetingPin = activeGuidedPin,
                mapFocusPinRequestId = mapFocusPinRequestId,
                onSelectPeer = onSelectPeer,
                onShareMapPin = onShareMapPin,
                onGuideToMeetingPin = onGuideToMeetingPin,
                onClearGuidedMeetingPin = onClearGuidedMeetingPin,
                onOpenFullCompass = { onSelectRadarSubTab(RadarSubTab.COMPASS_RADAR) },
                modifier = Modifier.weight(1f)
            )
        } else {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
        // My GPS satellite status & editable floor/zone tag
        LocalLocationAndZoneCard(
            zoneLabel = zoneLabel,
            localGeoFix = freshLocalFix,
            locationPermissionGranted = locationPermissionGranted,
            onEditZoneClick = { showZoneDialog = true },
            onRequestLocationPermission = onRequestPermissions
        )

        // Connected peers strip for radar targeting
        if (connectedPeers.isNotEmpty()) {
            RadarPeerSelectorStrip(
                peers = connectedPeers,
                selectedPeer = selectedPeer,
                onSelectPeer = onSelectPeer
            )
        }

        // Active Meeting Pin Guidance Banner in Compass mode
        if (activeGuidedPin != null) {
            Surface(
                color = TacticalCrimsonContainer,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.5.dp, TacticalCrimson),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("compass_guided_pin_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocationOn,
                            contentDescription = null,
                            tint = TacticalCrimson,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text(
                                text = stringResource(R.string.guidance_active_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = TacticalCrimson,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${activeGuidedPin.label} · por ${activeGuidedPin.senderName}",
                                style = MaterialTheme.typography.titleSmall,
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = onClearGuidedMeetingPin,
                        modifier = Modifier.testTag("compass_clear_pin_guidance_button")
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

        // Central Tactical Compass (Meeting Pin OR GPS Satellite Peer) OR Indoor Proximity Radar (Hot/Cold)
        Surface(
            color = PitchSurface,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(
                1.dp,
                when {
                    activeGuidedPin != null -> TacticalCrimson.copy(alpha = 0.75f)
                    bearingDistance != null -> NeonEmerald.copy(alpha = 0.65f)
                    selectedPeer != null -> CyberCyan.copy(alpha = 0.65f)
                    else -> PitchSurfaceBorder
                }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("radar_compass_dial_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val modeBadgeText = when {
                    activeGuidedPin != null -> stringResource(R.string.guidance_active_badge)
                    selectedPeer == null -> "BRÚJULA MAGNÉTICA LOCAL"
                    bearingDistance != null -> stringResource(R.string.proximity_mode_gps)
                    else -> stringResource(R.string.proximity_mode_indoor)
                }
                val modeBadgeColor = when {
                    activeGuidedPin != null -> TacticalCrimson
                    bearingDistance != null -> NeonEmerald
                    selectedPeer != null -> CyberCyan
                    else -> TextSecondary
                }

                Surface(
                    color = PitchBlack,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, modeBadgeColor.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = when {
                                activeGuidedPin != null -> Icons.Rounded.LocationOn
                                bearingDistance != null -> Icons.Rounded.GpsFixed
                                else -> Icons.Rounded.Radar
                            },
                            contentDescription = null,
                            tint = modeBadgeColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = modeBadgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = modeBadgeColor
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (activeGuidedPin != null) {
                    // MODE 0: Offline Directional Guidance toward exact Meeting Pin
                    MeetingPinCompassDial(
                        deviceAzimuthDegrees = deviceAzimuthDegrees,
                        bearingDistance = pinBearingDistance,
                        pin = activeGuidedPin
                    )
                } else if (selectedPeer != null && bearingDistance != null) {
                    // MODE 1: Offline Satellite GPS Directional Compass
                    GpsDirectionalCompassDial(
                        deviceAzimuthDegrees = deviceAzimuthDegrees,
                        bearingDistance = bearingDistance,
                        targetPeer = selectedPeer
                    )
                } else if (selectedPeer != null) {
                    // MODE 2: Indoor / Mall Proximity Radar (RSSI / Caliente-Frío)
                    IndoorProximityRadarDial(
                        peer = selectedPeer,
                        deviceAzimuthDegrees = deviceAzimuthDegrees
                    )
                } else {
                    // Standby local compass when no peers are connected yet
                    StandbyCompassDial(
                        deviceAzimuthDegrees = deviceAzimuthDegrees,
                        selectedChannel = selectedChannel,
                        localGeoFix = freshLocalFix
                    )
                }
            }
        }

        // Beacon Action Card: "🔔 Hacer Sonar Su Radio (Baliza)" (PING_LOCATE)
        BeaconControlCard(
            selectedPeer = selectedPeer,
            beaconFlashEnabled = beaconFlashEnabled,
            onToggleBeaconFlash = onToggleBeaconFlash,
            onSendBeaconClick = onSendBeaconClick
        )

        Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    if (showZoneDialog) {
        EditZoneLabelDialog(
            currentZone = zoneLabel,
            onDismiss = { showZoneDialog = false },
            onConfirm = {
                onUpdateZoneLabel(it)
                showZoneDialog = false
            }
        )
    }
}

@Composable
private fun LocalLocationAndZoneCard(
    zoneLabel: String,
    localGeoFix: GeoFix?,
    locationPermissionGranted: Boolean,
    onEditZoneClick: () -> Unit,
    onRequestLocationPermission: () -> Unit
) {
    Surface(
        color = PitchSurface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, PitchSurfaceBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    val gpsColor = when {
                        !locationPermissionGranted -> TacticalAmber
                        localGeoFix != null -> NeonEmerald
                        else -> CyberCyan
                    }
                    Icon(
                        imageVector = if (localGeoFix != null) Icons.Rounded.GpsFixed else Icons.Rounded.GpsNotFixed,
                        contentDescription = null,
                        tint = gpsColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = when {
                                !locationPermissionGranted -> stringResource(R.string.gps_status_no_perm)
                                localGeoFix != null -> stringResource(R.string.gps_status_locked)
                                else -> stringResource(R.string.gps_status_searching)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = gpsColor
                        )
                        if (localGeoFix != null) {
                            Text(
                                text = String.format(
                                    "%.5f, %.5f • ±%d m",
                                    localGeoFix.latitude,
                                    localGeoFix.longitude,
                                    localGeoFix.accuracyMeters.toInt()
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = TextMuted
                            )
                        }
                    }
                }
                if (!locationPermissionGranted) {
                    Surface(
                        onClick = onRequestLocationPermission,
                        color = TacticalAmberContainer,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, TacticalAmber)
                    ) {
                        Text(
                            text = "Activar",
                            style = MaterialTheme.typography.labelSmall,
                            color = TacticalAmber,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            Surface(
                onClick = onEditZoneClick,
                color = PitchSurfaceElevated,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, CyberCyan.copy(alpha = 0.4f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("edit_zone_button")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Apartment,
                            contentDescription = null,
                            tint = CyberCyan,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = stringResource(R.string.zone_label_title),
                                style = MaterialTheme.typography.labelSmall,
                                color = TextMuted
                            )
                            Text(
                                text = zoneLabel.ifBlank { stringResource(R.string.zone_label_empty) },
                                style = MaterialTheme.typography.titleSmall,
                                color = if (zoneLabel.isNotBlank()) TextPrimary else TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Rounded.EditLocationAlt,
                        contentDescription = "Editar piso o zona",
                        tint = CyberCyan,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun RadarPeerSelectorStrip(
    peers: List<ConnectedPeer>,
    selectedPeer: ConnectedPeer?,
    onSelectPeer: (ConnectedPeer) -> Unit
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(peers, key = { it.endpointId }) { peer ->
            val isSelected = selectedPeer?.nodeId == peer.nodeId
            Surface(
                onClick = { onSelectPeer(peer) },
                color = if (isSelected) NeonEmeraldContainer else PitchSurface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(
                    if (isSelected) 1.5.dp else 1.dp,
                    if (isSelected) NeonEmerald else PitchSurfaceBorder
                ),
                modifier = Modifier.testTag("radar_peer_chip_${peer.nodeId}")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SignalBarsMini(bars = peer.signalBars)
                    Column {
                        Text(
                            text = "${peer.signalQuality.emoji} ${peer.callsign}",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isSelected) NeonEmerald else TextPrimary
                        )
                        val locHint = when {
                            peer.zoneLabel.isNotBlank() -> " · ${peer.zoneLabel}"
                            peer.hasValidGpsFix -> " · GPS"
                            else -> ""
                        }
                        Text(
                            text = "${peer.signalQuality.label} · ${peer.linkEngine.label}$locHint",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected) NeonEmerald.copy(alpha = 0.85f) else TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GpsDirectionalCompassDial(
    deviceAzimuthDegrees: Float,
    bearingDistance: BearingDistanceResult,
    targetPeer: ConnectedPeer
) {
    // Relative arrow angle pointing physically to the teammate
    val relativeAngle = (bearingDistance.bearingDegrees - deviceAzimuthDegrees + 360f) % 360f

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier.size(236.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val radius = size.minDimension / 2f - 8.dp.toPx()

                // Outer metallic bezel
                drawCircle(
                    color = PitchBlack,
                    radius = radius,
                    center = center
                )
                drawCircle(
                    color = PitchSurfaceBorder,
                    radius = radius,
                    center = center,
                    style = Stroke(width = 2.dp.toPx())
                )
                drawCircle(
                    color = NeonEmerald.copy(alpha = 0.16f),
                    radius = radius * 0.68f,
                    center = center,
                    style = Stroke(width = 1.dp.toPx())
                )

                // Rotating North-referenced compass tick ring
                rotate(degrees = -deviceAzimuthDegrees, pivot = center) {
                    for (deg in 0 until 360 step 10) {
                        val isCardinal = deg % 90 == 0
                        val isMajor = deg % 30 == 0
                        val rad = (deg - 90) * (PI / 180.0)
                        val cosA = cos(rad).toFloat()
                        val sinA = sin(rad).toFloat()
                        val innerFactor = when {
                            isCardinal -> 0.80f
                            isMajor -> 0.86f
                            else -> 0.91f
                        }
                        val tickColor = when {
                            deg == 0 -> TacticalCrimson
                            isCardinal -> CyberCyan
                            else -> TextMuted.copy(alpha = 0.6f)
                        }
                        drawLine(
                            color = tickColor,
                            start = Offset(center.x + radius * innerFactor * cosA, center.y + radius * innerFactor * sinA),
                            end = Offset(center.x + radius * 0.96f * cosA, center.y + radius * 0.96f * sinA),
                            strokeWidth = if (isCardinal) 3.dp.toPx() else 1.2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                    // North triangle pip at 0°
                    val northPath = Path().apply {
                        moveTo(center.x, center.y - radius * 0.98f)
                        lineTo(center.x - 6.dp.toPx(), center.y - radius * 0.83f)
                        lineTo(center.x + 6.dp.toPx(), center.y - radius * 0.83f)
                        close()
                    }
                    drawPath(northPath, color = TacticalCrimson)
                }

                // Animated directional arrow pointing physically toward the selected peer
                rotate(degrees = relativeAngle, pivot = center) {
                    val arrowTipY = center.y - radius * 0.72f
                    val arrowTailY = center.y + radius * 0.34f
                    val arrowWingX = 20.dp.toPx()

                    // Glow halo under arrow tip
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(NeonEmerald.copy(alpha = 0.45f), Color.Transparent),
                            center = Offset(center.x, arrowTipY + 12.dp.toPx()),
                            radius = 38.dp.toPx()
                        ),
                        radius = 38.dp.toPx(),
                        center = Offset(center.x, arrowTipY + 12.dp.toPx())
                    )

                    val arrowPath = Path().apply {
                        moveTo(center.x, arrowTipY)
                        lineTo(center.x + arrowWingX, center.y + 12.dp.toPx())
                        lineTo(center.x, center.y - 4.dp.toPx())
                        lineTo(center.x - arrowWingX, center.y + 12.dp.toPx())
                        close()
                    }
                    drawPath(path = arrowPath, color = NeonEmerald)

                    // Shaft line
                    drawLine(
                        color = CyberCyan,
                        start = Offset(center.x, center.y - 2.dp.toPx()),
                        end = Offset(center.x, arrowTailY),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawCircle(
                        color = CyberCyan,
                        radius = 5.dp.toPx(),
                        center = center
                    )
                }
            }
        }

        // Distance & Cardinal Telemetry Readout
        Text(
            text = TacticalSensorLocationEngine.formatDistanceMeters(bearingDistance.distanceMeters),
            style = MaterialTheme.typography.displaySmall,
            color = NeonEmerald,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "${targetPeer.callsign} • Rumbo ${bearingDistance.cardinalLabel} (${bearingDistance.bearingDegrees.toInt()}°)",
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SignalBarsMini(bars = targetPeer.signalBars)
            Text(
                text = "${targetPeer.signalQuality.emoji} ${targetPeer.signalQuality.label} • ${targetPeer.linkEngine.label} • ${targetPeer.rttMs} ms",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary
            )
            if (targetPeer.zoneLabel.isNotBlank()) {
                Surface(
                    color = CyberCyanContainer,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, CyberCyan.copy(alpha = 0.55f))
                ) {
                    Text(
                        text = "📍 ${targetPeer.zoneLabel}",
                        style = MaterialTheme.typography.labelMedium,
                        color = CyberCyan,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MeetingPinCompassDial(
    deviceAzimuthDegrees: Float,
    bearingDistance: BearingDistanceResult?,
    pin: SharedMapPin
) {
    val relativeAngle = if (bearingDistance != null) {
        (bearingDistance.bearingDegrees - deviceAzimuthDegrees + 360f) % 360f
    } else {
        (-deviceAzimuthDegrees + 360f) % 360f
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier.size(236.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val radius = size.minDimension / 2f - 8.dp.toPx()

                drawCircle(color = PitchBlack, radius = radius, center = center)
                drawCircle(
                    color = TacticalCrimson.copy(alpha = 0.55f),
                    radius = radius,
                    center = center,
                    style = Stroke(width = 2.dp.toPx())
                )
                drawCircle(
                    color = NeonEmerald.copy(alpha = 0.16f),
                    radius = radius * 0.68f,
                    center = center,
                    style = Stroke(width = 1.dp.toPx())
                )

                // Rotating North-referenced compass tick ring
                rotate(degrees = -deviceAzimuthDegrees, pivot = center) {
                    for (deg in 0 until 360 step 10) {
                        val isCardinal = deg % 90 == 0
                        val isMajor = deg % 30 == 0
                        val rad = (deg - 90) * (PI / 180.0)
                        val cosA = cos(rad).toFloat()
                        val sinA = sin(rad).toFloat()
                        val innerFactor = when {
                            isCardinal -> 0.80f
                            isMajor -> 0.86f
                            else -> 0.91f
                        }
                        val tickColor = when {
                            deg == 0 -> TacticalCrimson
                            isCardinal -> CyberCyan
                            else -> TextMuted.copy(alpha = 0.6f)
                        }
                        drawLine(
                            color = tickColor,
                            start = Offset(center.x + radius * innerFactor * cosA, center.y + radius * innerFactor * sinA),
                            end = Offset(center.x + radius * 0.96f * cosA, center.y + radius * 0.96f * sinA),
                            strokeWidth = if (isCardinal) 3.dp.toPx() else 1.2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                    val northPath = Path().apply {
                        moveTo(center.x, center.y - radius * 0.98f)
                        lineTo(center.x - 6.dp.toPx(), center.y - radius * 0.83f)
                        lineTo(center.x + 6.dp.toPx(), center.y - radius * 0.83f)
                        close()
                    }
                    drawPath(northPath, color = TacticalCrimson)
                }

                // Directional arrow pointing physically toward the Meeting Pin
                rotate(degrees = relativeAngle, pivot = center) {
                    val arrowColor = if (bearingDistance != null) NeonEmerald else TacticalAmber
                    val arrowTipY = center.y - radius * 0.72f
                    val arrowTailY = center.y + radius * 0.34f
                    val arrowWingX = 20.dp.toPx()

                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(arrowColor.copy(alpha = 0.45f), Color.Transparent),
                            center = Offset(center.x, arrowTipY + 12.dp.toPx()),
                            radius = 38.dp.toPx()
                        ),
                        radius = 38.dp.toPx(),
                        center = Offset(center.x, arrowTipY + 12.dp.toPx())
                    )

                    val arrowPath = Path().apply {
                        moveTo(center.x, arrowTipY)
                        lineTo(center.x + arrowWingX, center.y + 12.dp.toPx())
                        lineTo(center.x, center.y - 4.dp.toPx())
                        lineTo(center.x - arrowWingX, center.y + 12.dp.toPx())
                        close()
                    }
                    drawPath(path = arrowPath, color = arrowColor)

                    drawLine(
                        color = CyberCyan,
                        start = Offset(center.x, center.y - 2.dp.toPx()),
                        end = Offset(center.x, arrowTailY),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawCircle(color = CyberCyan, radius = 5.dp.toPx(), center = center)
                }
            }
        }

        if (bearingDistance != null) {
            Text(
                text = TacticalSensorLocationEngine.formatDistanceMeters(bearingDistance.distanceMeters),
                style = MaterialTheme.typography.displaySmall,
                color = NeonEmerald,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "📍 ${pin.label} • Rumbo ${bearingDistance.cardinalLabel} (${bearingDistance.bearingDegrees.toInt()}°)",
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
                textAlign = TextAlign.Center
            )
        } else {
            Text(
                text = "Buscando señal GPS local…",
                style = MaterialTheme.typography.titleMedium,
                color = TacticalAmber,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "📍 ${pin.label} (${String.format("%.5f, %.5f", pin.latitude, pin.longitude)})",
                style = MaterialTheme.typography.bodyMedium,
                color = TextPrimary,
                textAlign = TextAlign.Center
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Marcado por ${pin.senderName}",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary
            )
            if (pin.zoneLabel.isNotBlank()) {
                Surface(
                    color = CyberCyanContainer,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, CyberCyan.copy(alpha = 0.55f))
                ) {
                    Text(
                        text = "📍 ${pin.zoneLabel}",
                        style = MaterialTheme.typography.labelMedium,
                        color = CyberCyan,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun IndoorProximityRadarDial(
    peer: ConnectedPeer,
    deviceAzimuthDegrees: Float
) {
    val band = peer.proximityBand
    val heatColor by animateColorAsState(
        targetValue = when (band) {
            ProximityBand.VERY_CLOSE -> NeonEmerald
            ProximityBand.CLOSE -> CyberCyan
            ProximityBand.FAR -> TacticalAmber
        },
        label = "heatColor"
    )
    val bandLabel = when (band) {
        ProximityBand.VERY_CLOSE -> stringResource(R.string.proximity_very_close)
        ProximityBand.CLOSE -> stringResource(R.string.proximity_close)
        ProximityBand.FAR -> stringResource(R.string.proximity_far)
    }
    val heatTag = when (band) {
        ProximityBand.VERY_CLOSE -> "SEÑAL CALIENTE"
        ProximityBand.CLOSE -> "SEÑAL TIBIA"
        ProximityBand.FAR -> "SEÑAL FRÍA"
    }

    val infiniteTransition = rememberInfiniteTransition(label = "indoorRadar")
    val sweepAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sweepAngle"
    )
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulseScale"
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier.size(228.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val maxR = size.minDimension / 2f - 6.dp.toPx()

                drawCircle(color = PitchBlack, radius = maxR, center = center)

                // Concentric distance range rings
                listOf(1f, 0.72f, 0.44f).forEach { factor ->
                    drawCircle(
                        color = heatColor.copy(alpha = 0.25f),
                        radius = maxR * factor,
                        center = center,
                        style = Stroke(width = 1.4.dp.toPx())
                    )
                }

                // Crosshairs
                drawLine(
                    color = PitchSurfaceBorder,
                    start = Offset(center.x - maxR, center.y),
                    end = Offset(center.x + maxR, center.y),
                    strokeWidth = 1.dp.toPx()
                )
                drawLine(
                    color = PitchSurfaceBorder,
                    start = Offset(center.x, center.y - maxR),
                    end = Offset(center.x, center.y + maxR),
                    strokeWidth = 1.dp.toPx()
                )

                // Expanding proximity pulse wave
                drawCircle(
                    color = heatColor.copy(alpha = (1f - pulseScale) * 0.55f),
                    radius = maxR * pulseScale,
                    center = center,
                    style = Stroke(width = 2.8.dp.toPx())
                )

                // Sweeping radar beam
                rotate(degrees = sweepAngle, pivot = center) {
                    drawArc(
                        brush = Brush.sweepGradient(
                            0.0f to Color.Transparent,
                            0.82f to Color.Transparent,
                            1.0f to heatColor.copy(alpha = 0.42f)
                        ),
                        startAngle = -60f,
                        sweepAngle = 60f,
                        useCenter = true,
                        topLeft = Offset(center.x - maxR, center.y - maxR),
                        size = androidx.compose.ui.geometry.Size(maxR * 2f, maxR * 2f)
                    )
                }

                // Target blip positioned by proximity band
                val blipRadiusFactor = when (band) {
                    ProximityBand.VERY_CLOSE -> 0.26f
                    ProximityBand.CLOSE -> 0.54f
                    ProximityBand.FAR -> 0.80f
                }
                val blipAngleRad = ((peer.nodeId.hashCode() % 360) - deviceAzimuthDegrees) * (PI / 180.0)
                val blipPos = Offset(
                    x = center.x + (maxR * blipRadiusFactor * cos(blipAngleRad)).toFloat(),
                    y = center.y + (maxR * blipRadiusFactor * sin(blipAngleRad)).toFloat()
                )
                drawCircle(
                    color = heatColor.copy(alpha = 0.35f),
                    radius = 16.dp.toPx(),
                    center = blipPos
                )
                drawCircle(
                    color = heatColor,
                    radius = 7.dp.toPx(),
                    center = blipPos
                )
            }

            // Center signal bars & heat tag
            Surface(
                color = PitchBlack.copy(alpha = 0.86f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, heatColor.copy(alpha = 0.6f))
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    SignalBarsMini(bars = peer.signalBars)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = heatTag,
                        style = MaterialTheme.typography.labelSmall,
                        color = heatColor,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Text(
            text = bandLabel,
            style = MaterialTheme.typography.headlineSmall,
            color = heatColor,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "${peer.callsign} • ${if (peer.isHighBandwidth) "Wi-Fi Direct" else "Bluetooth"} (${peer.rttMs} ms)",
            style = MaterialTheme.typography.bodyMedium,
            color = TextPrimary
        )

        Surface(
            color = if (peer.zoneLabel.isNotBlank()) CyberCyanContainer else PitchSurfaceElevated,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(
                1.dp,
                if (peer.zoneLabel.isNotBlank()) CyberCyan else PitchSurfaceBorder
            )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Apartment,
                    contentDescription = null,
                    tint = if (peer.zoneLabel.isNotBlank()) CyberCyan else TextMuted,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = if (peer.zoneLabel.isNotBlank()) {
                        "Zona reportada: ${peer.zoneLabel}"
                    } else {
                        "El compañero aún no definió piso/zona"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (peer.zoneLabel.isNotBlank()) CyberCyan else TextSecondary
                )
            }
        }
    }
}

@Composable
private fun StandbyCompassDial(
    deviceAzimuthDegrees: Float,
    selectedChannel: Int,
    localGeoFix: GeoFix?
) {
    val cardinal = TacticalSensorLocationEngine.degreesToCardinalEs(deviceAzimuthDegrees)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier.size(196.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val radius = size.minDimension / 2f - 6.dp.toPx()

                drawCircle(color = PitchBlack, radius = radius, center = center)
                drawCircle(
                    color = PitchSurfaceBorder,
                    radius = radius,
                    center = center,
                    style = Stroke(width = 2.dp.toPx())
                )

                rotate(degrees = -deviceAzimuthDegrees, pivot = center) {
                    for (deg in 0 until 360 step 15) {
                        val isCardinal = deg % 90 == 0
                        val rad = (deg - 90) * (PI / 180.0)
                        val cosA = cos(rad).toFloat()
                        val sinA = sin(rad).toFloat()
                        val inner = if (isCardinal) 0.78f else 0.88f
                        drawLine(
                            color = if (deg == 0) TacticalCrimson else TextMuted.copy(alpha = 0.65f),
                            start = Offset(center.x + radius * inner * cosA, center.y + radius * inner * sinA),
                            end = Offset(center.x + radius * 0.95f * cosA, center.y + radius * 0.95f * sinA),
                            strokeWidth = if (isCardinal) 3.dp.toPx() else 1.2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                    val northPip = Path().apply {
                        moveTo(center.x, center.y - radius * 0.96f)
                        lineTo(center.x - 6.dp.toPx(), center.y - radius * 0.80f)
                        lineTo(center.x + 6.dp.toPx(), center.y - radius * 0.80f)
                        close()
                    }
                    drawPath(northPip, color = TacticalCrimson)
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.Explore,
                    contentDescription = null,
                    tint = CyberCyan,
                    modifier = Modifier.size(28.dp)
                )
                Text(
                    text = "${deviceAzimuthDegrees.toInt()}° $cardinal",
                    style = MaterialTheme.typography.headlineSmall,
                    color = TextPrimary
                )
                Text(
                    text = if (localGeoFix != null) "GPS LISTO" else "SENSOR ACTIVO",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (localGeoFix != null) NeonEmerald else TextMuted
                )
            }
        }

        Text(
            text = stringResource(R.string.radar_no_peers_title),
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary,
            textAlign = TextAlign.Center
        )
        Text(
            text = stringResource(R.string.radar_no_peers_subtitle, selectedChannel),
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun BeaconControlCard(
    selectedPeer: ConnectedPeer?,
    beaconFlashEnabled: Boolean,
    onToggleBeaconFlash: (Boolean) -> Unit,
    onSendBeaconClick: () -> Unit
) {
    Surface(
        color = PitchSurface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(
            1.dp,
            if (selectedPeer != null) TacticalCrimson.copy(alpha = 0.55f) else PitchSurfaceBorder
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onSendBeaconClick,
                enabled = selectedPeer != null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = TacticalCrimson,
                    contentColor = TextPrimary,
                    disabledContainerColor = PitchSurfaceElevated,
                    disabledContentColor = TextMuted
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("send_beacon_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.NotificationsActive,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (selectedPeer != null) {
                        "🔔 Hacer Sonar a ${selectedPeer.callsign} (Baliza)"
                    } else {
                        stringResource(R.string.beacon_button_label)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FlashOn,
                        contentDescription = null,
                        tint = if (beaconFlashEnabled) TacticalAmber else TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.beacon_flash_toggle),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
                Switch(
                    checked = beaconFlashEnabled,
                    onCheckedChange = onToggleBeaconFlash,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = PitchBlack,
                        checkedTrackColor = TacticalAmber,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = PitchSurfaceElevated
                    ),
                    modifier = Modifier.testTag("beacon_flash_switch")
                )
            }
        }
    }
}

@Composable
fun IncomingBeaconAlertBanner(
    beacon: IncomingBeaconState,
    onStopBeacon: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = TacticalCrimsonContainer,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(2.dp, TacticalCrimson),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag("incoming_beacon_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(TacticalCrimson),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MyLocation,
                        contentDescription = null,
                        tint = TextPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column {
                    Text(
                        text = stringResource(R.string.beacon_incoming_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = TacticalCrimson,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.beacon_incoming_subtitle, beacon.senderName),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = onStopBeacon,
                colors = ButtonDefaults.buttonColors(
                    containerColor = TacticalCrimson,
                    contentColor = TextPrimary
                ),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier.testTag("stop_beacon_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.VolumeOff,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.beacon_stop_action),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun EditZoneLabelDialog(
    currentZone: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var draft by remember(currentZone) { mutableStateOf(currentZone) }
    val presets = listOf("Planta Baja", "Piso 1", "Piso 2", "Estacionamiento", "Entrada Principal")

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PitchSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = stringResource(R.string.edit_zone_title),
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.length <= 28) draft = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.edit_zone_hint),
                            color = TextMuted
                        )
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CyberCyan,
                        unfocusedBorderColor = PitchSurfaceBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = NeonEmerald,
                        focusedContainerColor = PitchBlack,
                        unfocusedContainerColor = PitchBlack
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("zone_label_input")
                )

                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(presets) { preset ->
                        Surface(
                            onClick = { draft = preset },
                            color = if (draft == preset) CyberCyanContainer else PitchSurfaceElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(
                                1.dp,
                                if (draft == preset) CyberCyan else PitchSurfaceBorder
                            )
                        ) {
                            Text(
                                text = preset,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (draft == preset) CyberCyan else TextSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(draft.trim()) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = NeonEmerald,
                    contentColor = PitchBlack
                ),
                modifier = Modifier.testTag("save_zone_button")
            ) {
                Text(
                    text = stringResource(R.string.save_action),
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
