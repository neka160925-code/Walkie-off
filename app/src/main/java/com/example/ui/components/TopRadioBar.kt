package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ConnectionStatus
import com.example.model.RadioChannel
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
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun TopRadioHeader(
    callsign: String,
    connectionStatus: ConnectionStatus,
    connectedPeersCount: Int,
    meshRelayedCount: Int,
    allPermissionsGranted: Boolean,
    engineNearbyActive: Boolean,
    engineLanNsdActive: Boolean,
    engineWifiAwareActive: Boolean,
    onEditCallsignClick: () -> Unit,
    onPeersClick: () -> Unit,
    onPermissionsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val statusColor by animateColorAsState(
        targetValue = when (connectionStatus) {
            ConnectionStatus.CONNECTED -> NeonEmerald
            ConnectionStatus.TRANSMITTING -> TacticalCrimson
            ConnectionStatus.RECEIVING -> CyberCyan
            ConnectionStatus.SCANNING -> TacticalAmber
            ConnectionStatus.PERMISSIONS_REQUIRED -> TacticalAmber
            ConnectionStatus.OFFLINE -> TextMuted
        },
        label = "statusColor"
    )

    val statusText = when (connectionStatus) {
        ConnectionStatus.CONNECTED -> stringResource(R.string.status_connected)
        ConnectionStatus.TRANSMITTING -> stringResource(R.string.status_transmitting)
        ConnectionStatus.RECEIVING -> stringResource(R.string.status_receiving)
        ConnectionStatus.SCANNING -> stringResource(R.string.status_scanning)
        ConnectionStatus.PERMISSIONS_REQUIRED -> stringResource(R.string.status_permissions_needed)
        ConnectionStatus.OFFLINE -> stringResource(R.string.status_offline)
    }

    val pulseTransition = rememberInfiniteTransition(label = "ledPulse")
    val ledAlpha by pulseTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ledAlpha"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .alpha(if (connectionStatus == ConnectionStatus.OFFLINE) 0.4f else ledAlpha)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineSmall,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (meshRelayedCount > 0) {
                        Surface(
                            color = CyberCyanContainer,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, CyberCyan.copy(alpha = 0.4f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Hub,
                                    contentDescription = null,
                                    tint = CyberCyan,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    text = "MESH $meshRelayedCount",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CyberCyan
                                )
                            }
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Surface(
                    onClick = onPeersClick,
                    color = if (connectedPeersCount > 0) NeonEmeraldContainer else PitchSurface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        1.dp,
                        if (connectedPeersCount > 0) NeonEmerald.copy(alpha = 0.55f) else PitchSurfaceBorder
                    ),
                    modifier = Modifier.testTag("connected_peers_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CellTower,
                            contentDescription = null,
                            tint = if (connectedPeersCount > 0) NeonEmerald else TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = connectedPeersCount.toString(),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (connectedPeersCount > 0) NeonEmerald else TextPrimary
                        )
                    }
                }

                IconButton(
                    onClick = onPermissionsClick,
                    modifier = Modifier.testTag("permissions_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = stringResource(R.string.cd_mesh_settings),
                        tint = if (allPermissionsGranted) TextSecondary else TacticalAmber,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Active offline transport engines badge (e.g., Mesh BT • Wi-Fi LAN • Wi-Fi Aware)
        val activeEngineLabels = buildList {
            if (engineNearbyActive) add("Mesh BT")
            if (engineLanNsdActive) add("Wi-Fi LAN")
            if (engineWifiAwareActive) add("Wi-Fi Aware")
        }
        if (activeEngineLabels.isNotEmpty()) {
            Surface(
                color = PitchSurface,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, NeonEmerald.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("active_engines_badge")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(NeonEmerald)
                    )
                    Text(
                        text = activeEngineLabels.joinToString(" • "),
                        style = MaterialTheme.typography.labelSmall,
                        color = NeonEmerald,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }

        // Editable operator callsign pill
        Surface(
            onClick = onEditCallsignClick,
            color = PitchSurface,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, PitchSurfaceBorder),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("edit_callsign_button")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.callsign_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                    Text(
                        text = callsign,
                        style = MaterialTheme.typography.titleMedium,
                        color = CyberCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = stringResource(R.string.cd_edit_callsign),
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
fun ChannelSelectorStrip(
    selectedChannel: Int,
    onChannelSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(RadioChannel.ALL, key = { it.number }) { channel ->
            val selected = channel.number == selectedChannel
            val containerColor by animateColorAsState(
                targetValue = if (selected) NeonEmeraldContainer else PitchSurface,
                label = "chContainer"
            )
            val borderColor by animateColorAsState(
                targetValue = if (selected) NeonEmerald else PitchSurfaceBorder,
                label = "chBorder"
            )
            Surface(
                onClick = { onChannelSelected(channel.number) },
                color = containerColor,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
                modifier = Modifier.testTag("channel_button_${channel.number}")
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.channel_prefix, channel.number),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) NeonEmerald else TextPrimary
                    )
                    Text(
                        text = "${channel.frequencyMhz} MHz",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) NeonEmerald.copy(alpha = 0.85f) else TextMuted
                    )
                }
            }
        }
    }
}

@Composable
fun EditCallsignDialog(
    currentCallsign: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var draft by remember(currentCallsign) { mutableStateOf(currentCallsign) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PitchSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = stringResource(R.string.edit_callsign_title),
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { if (it.length <= 22) draft = it },
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(R.string.edit_callsign_hint),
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
                    .testTag("callsign_text_field")
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    if (draft.isNotBlank()) {
                        onConfirm(draft.trim())
                    }
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = NeonEmerald,
                    contentColor = PitchBlack
                ),
                modifier = Modifier.testTag("save_callsign_button")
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
