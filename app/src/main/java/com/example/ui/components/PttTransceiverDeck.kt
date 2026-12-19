package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.VolumeDown
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ChatTarget
import com.example.model.ConnectedPeer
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun PttTransceiverDeck(
    selectedChannel: Int,
    connectedPeers: List<ConnectedPeer>,
    activeChatTarget: ChatTarget,
    isTransmitting: Boolean,
    recordingDurationMs: Long,
    activeReceiverName: String?,
    waveformSamples: List<Float>,
    useSpeakerphone: Boolean,
    volumeLevel: Float,
    audioPermissionGranted: Boolean,
    compactMode: Boolean,
    onPttPressed: () -> Boolean,
    onPttReleased: () -> Unit,
    onRequestPermissions: () -> Unit,
    onToggleSpeakerphone: () -> Unit,
    onVolumeChanged: (Float) -> Unit,
    onPeerSelectedForDm: (ConnectedPeer) -> Unit,
    onOpenPeersSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp),
        color = PitchSurface,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(
            1.dp,
            when {
                isTransmitting -> TacticalCrimson.copy(alpha = 0.7f)
                activeReceiverName != null -> CyberCyan.copy(alpha = 0.7f)
                else -> PitchSurfaceBorder
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = if (compactMode) 8.dp else 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Live connected peers quick strip (tap any peer to open 1-to-1 private DM)
            LivePeersMiniStrip(
                selectedChannel = selectedChannel,
                connectedPeers = connectedPeers,
                activeChatTarget = activeChatTarget,
                onPeerClick = onPeerSelectedForDm,
                onOpenPeersSheet = onOpenPeersSheet
            )

            Spacer(modifier = Modifier.height(if (compactMode) 6.dp else 10.dp))

            // Giant Circular Push-To-Talk Button with live radar/sonar bezel
            val outerSize = if (compactMode) 144.dp else 196.dp
            val coreSize = if (compactMode) 114.dp else 154.dp

            GiantPttButton(
                outerSize = outerSize,
                coreSize = coreSize,
                isTransmitting = isTransmitting,
                recordingDurationMs = recordingDurationMs,
                activeReceiverName = activeReceiverName,
                audioPermissionGranted = audioPermissionGranted,
                onPttPressed = onPttPressed,
                onPttReleased = onPttReleased,
                onRequestPermissions = onRequestPermissions
            )

            Spacer(modifier = Modifier.height(if (compactMode) 6.dp else 10.dp))

            // Live Audio Waveform Visualizer
            LiveWaveformBar(
                samples = waveformSamples,
                isTransmitting = isTransmitting,
                isReceiving = activeReceiverName != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (compactMode) 24.dp else 32.dp)
            )

            if (!compactMode) {
                Spacer(modifier = Modifier.height(10.dp))
                AudioOutputControlRow(
                    useSpeakerphone = useSpeakerphone,
                    volumeLevel = volumeLevel,
                    onToggleSpeakerphone = onToggleSpeakerphone,
                    onVolumeChanged = onVolumeChanged
                )
            }
        }
    }
}

@Composable
private fun LivePeersMiniStrip(
    selectedChannel: Int,
    connectedPeers: List<ConnectedPeer>,
    activeChatTarget: ChatTarget,
    onPeerClick: (ConnectedPeer) -> Unit,
    onOpenPeersSheet: () -> Unit
) {
    if (connectedPeers.isEmpty()) {
        Surface(
            onClick = onOpenPeersSheet,
            color = PitchSurfaceElevated,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, PitchSurfaceBorder),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("scanning_peers_banner")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Radio,
                    contentDescription = null,
                    tint = TacticalAmber,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Escaneando radios en CH-$selectedChannel (Bluetooth / Wi-Fi Direct)…",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    maxLines = 1
                )
            }
        }
    } else {
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(connectedPeers, key = { it.endpointId }) { peer ->
                val isSelectedDm = activeChatTarget is ChatTarget.PrivatePeer &&
                    activeChatTarget.nodeId == peer.nodeId
                Surface(
                    onClick = { onPeerClick(peer) },
                    color = if (isSelectedDm) CyberCyanContainer else PitchSurfaceElevated,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isSelectedDm) CyberCyan else NeonEmerald.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier.testTag("peer_chip_${peer.nodeId}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SignalBarsMini(bars = peer.signalBars)
                        Text(
                            text = peer.callsign,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isSelectedDm) CyberCyan else TextPrimary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GiantPttButton(
    outerSize: Dp,
    coreSize: Dp,
    isTransmitting: Boolean,
    recordingDurationMs: Long,
    activeReceiverName: String?,
    audioPermissionGranted: Boolean,
    onPttPressed: () -> Boolean,
    onPttReleased: () -> Unit,
    onRequestPermissions: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val isReceiving = activeReceiverName != null

    val accentColor by animateColorAsState(
        targetValue = when {
            !audioPermissionGranted -> TacticalAmber
            isTransmitting -> TacticalCrimson
            isReceiving -> CyberCyan
            else -> NeonEmerald
        },
        label = "pttAccent"
    )

    val coreScale by animateFloatAsState(
        targetValue = if (isTransmitting) 0.94f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "pttScale"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "sonarWaves")
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (isTransmitting || isReceiving) 950 else 2400,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "wavePhase"
    )

    val pttCd = stringResource(R.string.cd_ptt_button)

    Box(
        modifier = Modifier
            .size(outerSize)
            .semantics { contentDescription = pttCd },
        contentAlignment = Alignment.Center
    ) {
        // Tactical radar rings + hardware dial ticks
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxR = size.minDimension / 2f
            val baseR = maxR * 0.72f

            // Expanding sonar pulse rings
            val ringCount = if (isTransmitting || isReceiving) 2 else 1
            for (i in 0 until ringCount) {
                val p = (wavePhase + i * 0.5f) % 1f
                val radius = baseR + (maxR - baseR) * p
                val alpha = (1f - p) * (if (isTransmitting || isReceiving) 0.55f else 0.22f)
                drawCircle(
                    color = accentColor.copy(alpha = alpha),
                    radius = radius,
                    center = center,
                    style = Stroke(width = if (isTransmitting) 3.dp.toPx() else 1.8.dp.toPx())
                )
            }

            // Static precision degree ticks around bezel
            val tickOuter = maxR * 0.90f
            val tickInner = maxR * 0.84f
            for (deg in 0 until 360 step 15) {
                val rad = deg * (PI / 180.0)
                val cosA = cos(rad).toFloat()
                val sinA = sin(rad).toFloat()
                val isCardinal = deg % 90 == 0
                val inner = if (isCardinal) tickInner - 3.dp.toPx() else tickInner
                drawLine(
                    color = accentColor.copy(alpha = if (isCardinal) 0.7f else 0.25f),
                    start = Offset(center.x + inner * cosA, center.y + inner * sinA),
                    end = Offset(center.x + tickOuter * cosA, center.y + tickOuter * sinA),
                    strokeWidth = if (isCardinal) 2.2.dp.toPx() else 1.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        // Tactile circular PTT button core
        Box(
            modifier = Modifier
                .size(coreSize)
                .scale(coreScale)
                .clip(CircleShape)
                .background(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            when {
                                isTransmitting -> TacticalCrimson.copy(alpha = 0.35f)
                                isReceiving -> CyberCyan.copy(alpha = 0.28f)
                                else -> PitchSurfaceElevated
                            },
                            PitchBlack
                        )
                    )
                )
                .testTag("ptt_button")
                .pointerInput(audioPermissionGranted) {
                    detectTapGestures(
                        onPress = {
                            if (!audioPermissionGranted) {
                                onRequestPermissions()
                                return@detectTapGestures
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            val started = onPttPressed()
                            try {
                                tryAwaitRelease()
                            } finally {
                                if (started) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onPttReleased()
                                }
                            }
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            // Luminous metallic border ring
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(
                    color = accentColor,
                    radius = size.minDimension / 2f - 3.dp.toPx(),
                    style = Stroke(width = if (isTransmitting) 4.dp.toPx() else 2.5.dp.toPx())
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(12.dp)
            ) {
                Icon(
                    imageVector = when {
                        !audioPermissionGranted -> Icons.Rounded.MicOff
                        isReceiving -> Icons.Rounded.GraphicEq
                        else -> Icons.Rounded.Mic
                    },
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(if (coreSize < 130.dp) 30.dp else 40.dp)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = when {
                        !audioPermissionGranted -> stringResource(R.string.ptt_no_permission_label)
                        isTransmitting -> "TX • ${formatDuration(recordingDurationMs)}"
                        isReceiving -> "RX • ${activeReceiverName.orEmpty()}"
                        else -> stringResource(R.string.ptt_hold_to_talk)
                    },
                    style = if (coreSize < 130.dp) {
                        MaterialTheme.typography.labelSmall
                    } else {
                        MaterialTheme.typography.labelLarge
                    },
                    color = if (isTransmitting) TacticalCrimson else TextPrimary,
                    textAlign = TextAlign.Center,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
fun LiveWaveformBar(
    samples: List<Float>,
    isTransmitting: Boolean,
    isReceiving: Boolean,
    modifier: Modifier = Modifier
) {
    val activeColor = when {
        isTransmitting -> TacticalCrimson
        isReceiving -> CyberCyan
        else -> NeonEmerald.copy(alpha = 0.45f)
    }

    Canvas(modifier = modifier) {
        if (samples.isEmpty()) return@Canvas
        val barCount = samples.size
        val spacing = 3.dp.toPx()
        val totalSpacing = spacing * (barCount - 1)
        val barWidth = ((size.width - totalSpacing) / barCount).coerceAtLeast(2.dp.toPx())
        val centerY = size.height / 2f

        samples.forEachIndexed { index, amp ->
            val barHeight = (size.height * amp.coerceIn(0.10f, 1f)).coerceAtLeast(3.dp.toPx())
            val x = index * (barWidth + spacing)
            val topY = centerY - barHeight / 2f
            drawRoundRect(
                color = activeColor,
                topLeft = Offset(x, topY),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

@Composable
fun AudioOutputControlRow(
    useSpeakerphone: Boolean,
    volumeLevel: Float,
    onToggleSpeakerphone: () -> Unit,
    onVolumeChanged: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            onClick = onToggleSpeakerphone,
            color = if (useSpeakerphone) NeonEmeraldContainer else CyberCyanContainer,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(
                1.dp,
                if (useSpeakerphone) NeonEmerald.copy(alpha = 0.55f) else CyberCyan.copy(alpha = 0.55f)
            ),
            modifier = Modifier.testTag("speaker_toggle_button")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = if (useSpeakerphone) Icons.Rounded.VolumeUp else Icons.Rounded.Headphones,
                    contentDescription = stringResource(R.string.cd_toggle_speaker),
                    tint = if (useSpeakerphone) NeonEmerald else CyberCyan,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = if (useSpeakerphone) {
                        stringResource(R.string.audio_speaker)
                    } else {
                        stringResource(R.string.audio_earpiece)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (useSpeakerphone) NeonEmerald else CyberCyan
                )
            }
        }

        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.VolumeDown,
                contentDescription = null,
                tint = TextMuted,
                modifier = Modifier.size(18.dp)
            )
            Slider(
                value = volumeLevel,
                onValueChange = onVolumeChanged,
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(
                    thumbColor = NeonEmerald,
                    activeTrackColor = NeonEmerald,
                    inactiveTrackColor = PitchSurfaceElevated
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("volume_slider")
            )
            Text(
                text = "${(volumeLevel * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                modifier = Modifier.width(34.dp),
                textAlign = TextAlign.End
            )
        }
    }
}

@Composable
fun SignalBarsMini(
    bars: Int,
    modifier: Modifier = Modifier
) {
    val activeColor = when {
        bars >= 3 -> NeonEmerald
        bars == 2 -> TacticalAmber
        else -> TacticalCrimson
    }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        for (i in 1..4) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height((4 + i * 3).dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(if (i <= bars) activeColor else PitchSurfaceBorder)
            )
        }
    }
}

fun formatDuration(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format("%02d:%02d", min, sec)
}
