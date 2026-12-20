package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.model.ChatTarget
import com.example.model.ConnectedPeer
import com.example.model.FrequentPeer
import com.example.model.WifiDirectPeerInfo
import com.example.update.ReleaseInfo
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

@Composable
fun MissingPermissionsBanner(
    onGrantOneTap: () -> Unit,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onGrantOneTap,
        color = TacticalAmberContainer,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, TacticalAmber.copy(alpha = 0.7f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .testTag("permissions_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = TacticalAmber,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = stringResource(R.string.permissions_wizard_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = TacticalAmber
                    )
                    Text(
                        text = "Toca para activar Bluetooth, Wi-Fi cercano y micrófono en 1 toque.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                onClick = onOpenDetails,
                color = TacticalAmber,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.testTag("permissions_banner_cta")
            ) {
                Text(
                    text = "Activar",
                    style = MaterialTheme.typography.labelMedium,
                    color = PitchBlack,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectedPeersBottomSheet(
    selectedChannel: Int,
    peers: List<ConnectedPeer>,
    activeChatTarget: ChatTarget,
    localIpAddress: String?,
    isConnectingManualIp: Boolean,
    turboWifiDirectEnabled: Boolean,
    turboWifiDirectConnected: Boolean,
    turboWifiDirectStatus: String?,
    isAutoTurboScanning: Boolean,
    autoTurboSecondsRemaining: Int,
    autoTurboStatusText: String?,
    wifiDirectPeers: List<WifiDirectPeerInfo>,
    frequentPeers: List<FrequentPeer> = emptyList(),
    onDismiss: () -> Unit,
    onSelectChannelBroadcast: () -> Unit,
    onSelectPeerForPrivateChat: (ConnectedPeer) -> Unit,
    onReconnectClick: () -> Unit,
    onConnectByIp: (String) -> Unit,
    onSaveFavoriteStaticIp: (alias: String, rawIp: String, existingDeviceId: String?) -> Unit = { _, _, _ -> },
    onRemoveFrequentPeer: (String) -> Unit = {},
    onSearchLongRangeNow: () -> Unit,
    onConnectWifiDirectPeer: (String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showConnectByIpDialog by remember { mutableStateOf(false) }
    var showFavoriteIpDialog by remember { mutableStateOf(false) }
    var editingFrequentPeer by remember { mutableStateOf<FrequentPeer?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = PitchSurface,
        contentColor = TextPrimary
    ) {
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 8.dp)
        ) {
            item(key = "peers_sheet_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.peers_sheet_title, selectedChannel),
                            style = MaterialTheme.typography.headlineSmall,
                            color = TextPrimary
                        )
                        Text(
                            text = stringResource(R.string.mesh_relay_active),
                            style = MaterialTheme.typography.labelMedium,
                            color = NeonEmerald
                        )
                    }
                    OutlinedButton(
                        onClick = onReconnectClick,
                        border = BorderStroke(1.dp, CyberCyan.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("reconnect_radio_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = CyberCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Reescanear",
                            color = CyberCyan,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }

            // 100% Automatic Staggered Auto-Turbo (P2P Star + Wi-Fi Direct 150m) + Immediate 20s Manual Sweep Button
            item(key = "turbo_wifi_direct_card") {
                val isTurboActiveNow = isAutoTurboScanning || turboWifiDirectConnected || turboWifiDirectEnabled
                val statusSubtitle = autoTurboStatusText
                    ?: turboWifiDirectStatus
                    ?: stringResource(R.string.turbo_wifi_direct_subtitle_off)

                Surface(
                    color = when {
                        turboWifiDirectConnected -> NeonEmeraldContainer.copy(alpha = 0.72f)
                        isAutoTurboScanning -> CyberCyanContainer.copy(alpha = 0.65f)
                        else -> PitchBlack
                    },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        1.dp,
                        when {
                            turboWifiDirectConnected -> NeonEmerald
                            isAutoTurboScanning -> CyberCyan
                            else -> PitchSurfaceBorder
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("turbo_wifi_direct_card")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.WifiTethering,
                                    contentDescription = null,
                                    tint = when {
                                        turboWifiDirectConnected -> NeonEmerald
                                        isAutoTurboScanning -> CyberCyan
                                        else -> NeonEmerald.copy(alpha = 0.8f)
                                    },
                                    modifier = Modifier.size(22.dp)
                                )
                                Column {
                                    Text(
                                        text = stringResource(R.string.turbo_wifi_direct_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (isAutoTurboScanning) CyberCyan else NeonEmerald,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = statusSubtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (turboWifiDirectConnected) NeonEmerald else TextSecondary
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                color = when {
                                    turboWifiDirectConnected -> NeonEmeraldContainer
                                    isAutoTurboScanning -> CyberCyanContainer
                                    else -> PitchSurfaceElevated
                                },
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(
                                    1.dp,
                                    when {
                                        turboWifiDirectConnected -> NeonEmerald
                                        isAutoTurboScanning -> CyberCyan
                                        else -> NeonEmerald.copy(alpha = 0.6f)
                                    }
                                )
                            ) {
                                Text(
                                    text = when {
                                        isAutoTurboScanning -> stringResource(
                                            R.string.auto_turbo_badge_active,
                                            autoTurboSecondsRemaining.coerceAtLeast(1)
                                        )
                                        turboWifiDirectConnected -> stringResource(R.string.turbo_wifi_direct_connected_badge)
                                        else -> stringResource(R.string.auto_turbo_badge_auto)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = when {
                                        isAutoTurboScanning -> CyberCyan
                                        else -> NeonEmerald
                                    },
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                )
                            }
                        }

                        // Manual immediate 20-second long-range sweep trigger button
                        Button(
                            onClick = onSearchLongRangeNow,
                            enabled = !isAutoTurboScanning,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CyberCyan,
                                contentColor = PitchBlack,
                                disabledContainerColor = PitchSurfaceElevated,
                                disabledContentColor = CyberCyan
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("search_long_range_now_button")
                        ) {
                            if (isAutoTurboScanning) {
                                CircularProgressIndicator(
                                    color = CyberCyan,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(
                                        R.string.auto_turbo_searching_button,
                                        autoTurboSecondsRemaining.coerceAtLeast(1)
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            } else {
                                Text(
                                    text = stringResource(R.string.auto_turbo_search_now_button),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        if (isTurboActiveNow && wifiDirectPeers.isNotEmpty()) {
                            HorizontalDivider(color = PitchSurfaceBorder.copy(alpha = 0.7f))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                wifiDirectPeers.forEach { directPeer ->
                                    Surface(
                                        color = PitchSurfaceElevated,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(
                                            1.dp,
                                            if (directPeer.isConnected) NeonEmerald else PitchSurfaceBorder
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = directPeer.deviceName,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = TextPrimary
                                                )
                                                Text(
                                                    text = directPeer.deviceAddress,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = TextMuted
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            when {
                                                directPeer.isConnected -> {
                                                    Surface(
                                                        color = NeonEmeraldContainer,
                                                        shape = RoundedCornerShape(8.dp),
                                                        border = BorderStroke(1.dp, NeonEmerald)
                                                    ) {
                                                        Text(
                                                            text = stringResource(R.string.turbo_wifi_direct_connected_badge),
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = NeonEmerald,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                                        )
                                                    }
                                                }
                                                directPeer.isInvited -> {
                                                    Text(
                                                        text = stringResource(R.string.turbo_wifi_direct_invited_badge),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = TacticalAmber,
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                }
                                                else -> {
                                                    Button(
                                                        onClick = { onConnectWifiDirectPeer(directPeer.deviceAddress) },
                                                        colors = ButtonDefaults.buttonColors(
                                                            containerColor = CyberCyan,
                                                            contentColor = PitchBlack
                                                        ),
                                                        shape = RoundedCornerShape(8.dp),
                                                        modifier = Modifier
                                                            .height(48.dp)
                                                            .testTag("wifi_direct_connect_${directPeer.deviceAddress}")
                                                    ) {
                                                        Text(
                                                            text = stringResource(R.string.turbo_wifi_direct_connect_action),
                                                            style = MaterialTheme.typography.labelMedium,
                                                            fontWeight = FontWeight.Bold
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Local IP Display + Direct Manual TCP 45455 Connection + Frequent Peers Saved IPs Card
            item(key = "local_ip_card") {
                val connectedNodeIds = remember(peers) { peers.map { it.nodeId }.toSet() }
                Surface(
                    color = PitchBlack,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, CyberCyan.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("local_ip_connection_card")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Router,
                                    contentDescription = null,
                                    tint = CyberCyan,
                                    modifier = Modifier.size(22.dp)
                                )
                                Column {
                                    Text(
                                        text = stringResource(R.string.local_ip_card_label),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextSecondary
                                    )
                                    Text(
                                        text = localIpAddress ?: stringResource(R.string.local_ip_unavailable),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = if (localIpAddress != null) NeonEmerald else TextMuted,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.testTag("local_ip_value_text")
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Button(
                                onClick = { showConnectByIpDialog = true },
                                enabled = !isConnectingManualIp,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = CyberCyan,
                                    contentColor = PitchBlack,
                                    disabledContainerColor = PitchSurfaceElevated,
                                    disabledContentColor = TextMuted
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("connect_by_ip_button")
                            ) {
                                if (isConnectingManualIp) {
                                    CircularProgressIndicator(
                                        color = CyberCyan,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Text(
                                    text = stringResource(R.string.connect_by_ip_button),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        HorizontalDivider(color = PitchSurfaceBorder.copy(alpha = 0.7f))

                        // Frequent Peers (DataStore) Header + Pin Static IP Button
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.frequent_peers_section_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = NeonEmerald,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = stringResource(R.string.frequent_peers_section_subtitle),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = {
                                    editingFrequentPeer = null
                                    showFavoriteIpDialog = true
                                },
                                border = BorderStroke(1.dp, TacticalAmber.copy(alpha = 0.75f)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("pin_favorite_ip_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.frequent_peers_pin_static_button),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = TacticalAmber,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        if (frequentPeers.isEmpty()) {
                            Text(
                                text = stringResource(R.string.frequent_peers_empty_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                frequentPeers.forEach { savedPeer ->
                                    val isOnlineNow = savedPeer.deviceId in connectedNodeIds
                                    val ipTarget = if (savedPeer.port != 45455) {
                                        "${savedPeer.ipAddress}:${savedPeer.port}"
                                    } else {
                                        savedPeer.ipAddress
                                    }
                                    Surface(
                                        onClick = { onConnectByIp(ipTarget) },
                                        color = PitchSurfaceElevated,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(
                                            1.dp,
                                            when {
                                                isOnlineNow -> NeonEmerald.copy(alpha = 0.75f)
                                                savedPeer.isStaticFavorite -> TacticalAmber.copy(alpha = 0.55f)
                                                else -> PitchSurfaceBorder
                                            }
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("frequent_peer_item_${savedPeer.deviceId}")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        text = savedPeer.alias,
                                                        style = MaterialTheme.typography.titleSmall,
                                                        color = TextPrimary,
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                    Text(
                                                        text = if (savedPeer.isStaticFavorite) {
                                                            stringResource(R.string.frequent_peers_badge_static)
                                                        } else {
                                                            stringResource(R.string.frequent_peers_badge_auto)
                                                        },
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = if (savedPeer.isStaticFavorite) TacticalAmber else CyberCyan,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    if (isOnlineNow) {
                                                        Text(
                                                            text = stringResource(R.string.frequent_peers_badge_online),
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = NeonEmerald,
                                                            fontWeight = FontWeight.Bold
                                                        )
                                                    }
                                                }
                                                Text(
                                                    text = ipTarget,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = CyberCyan
                                                )
                                            }
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                IconButton(
                                                    onClick = {
                                                        editingFrequentPeer = savedPeer
                                                        showFavoriteIpDialog = true
                                                    },
                                                    modifier = Modifier.testTag("edit_frequent_peer_${savedPeer.deviceId}")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Edit,
                                                        contentDescription = stringResource(R.string.cd_edit_frequent_peer),
                                                        tint = TacticalAmber,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                                IconButton(
                                                    onClick = { onRemoveFrequentPeer(savedPeer.deviceId) },
                                                    modifier = Modifier.testTag("delete_frequent_peer_${savedPeer.deviceId}")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.DeleteOutline,
                                                        contentDescription = stringResource(R.string.cd_remove_frequent_peer),
                                                        tint = TextSecondary,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Option to send to entire channel
            item(key = "channel_broadcast_option") {
                val isChannelSelected = activeChatTarget is ChatTarget.ChannelBroadcast
                Surface(
                    onClick = {
                        onSelectChannelBroadcast()
                        onDismiss()
                    },
                    color = if (isChannelSelected) NeonEmeraldContainer else PitchSurfaceElevated,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isChannelSelected) NeonEmerald else PitchSurfaceBorder
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("select_channel_broadcast_item")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Campaign,
                                contentDescription = null,
                                tint = NeonEmerald,
                                modifier = Modifier.size(22.dp)
                            )
                            Column {
                                Text(
                                    text = "Todo el canal CH-$selectedChannel",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "Difusión grupal + retransmisión Mesh automática",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                        }
                        if (isChannelSelected) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = NeonEmerald,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            if (peers.isEmpty()) {
                item(key = "peers_empty_state") {
                    Surface(
                        color = PitchBlack,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, PitchSurfaceBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Radar,
                                contentDescription = null,
                                tint = TacticalAmber,
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = stringResource(R.string.peers_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.peers_empty_subtitle, selectedChannel),
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    }
                }
            } else {
                items(peers, key = { it.endpointId }) { peer ->
                    val isDmActive = activeChatTarget is ChatTarget.PrivatePeer &&
                        activeChatTarget.nodeId == peer.nodeId
                    val quality = peer.signalQuality
                    val qualityColor = when (peer.signalBars) {
                        4 -> NeonEmerald
                        3 -> TacticalAmber
                        else -> TacticalCrimson
                    }
                    Surface(
                        onClick = {
                            onSelectPeerForPrivateChat(peer)
                            onDismiss()
                        },
                        color = if (isDmActive) CyberCyanContainer else PitchSurfaceElevated,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isDmActive) CyberCyan else PitchSurfaceBorder
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("peer_sheet_item_${peer.nodeId}")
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
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                SignalBarsMini(bars = peer.signalBars)
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = peer.callsign,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = TextPrimary
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = "${quality.emoji} ${quality.label}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = qualityColor,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "• ${peer.linkEngine.label} • ${peer.rttMs} ms",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TextSecondary
                                        )
                                    }
                                }
                            }
                            Surface(
                                color = CyberCyanContainer,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, CyberCyan.copy(alpha = 0.6f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Lock,
                                        contentDescription = null,
                                        tint = CyberCyan,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = "Privado",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CyberCyan
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "peers_sheet_bottom_spacer") {
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    if (showConnectByIpDialog) {
        ConnectByIpDialog(
            selectedChannel = selectedChannel,
            localIpAddress = localIpAddress,
            onDismiss = { showConnectByIpDialog = false },
            onConfirm = { targetIp ->
                showConnectByIpDialog = false
                onConnectByIp(targetIp)
            }
        )
    }

    if (showFavoriteIpDialog) {
        FavoriteStaticIpDialog(
            localIpAddress = localIpAddress,
            existingPeer = editingFrequentPeer,
            onDismiss = {
                showFavoriteIpDialog = false
                editingFrequentPeer = null
            },
            onSaveAndConnect = { alias, ip, existingId ->
                showFavoriteIpDialog = false
                editingFrequentPeer = null
                onSaveFavoriteStaticIp(alias, ip, existingId)
            }
        )
    }
}

@Composable
private fun FavoriteStaticIpDialog(
    localIpAddress: String?,
    existingPeer: FrequentPeer?,
    onDismiss: () -> Unit,
    onSaveAndConnect: (alias: String, ipAddress: String, existingDeviceId: String?) -> Unit
) {
    val subnetPrefix = remember(localIpAddress) {
        val parts = localIpAddress?.split(".")
        if (parts != null && parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}." else ""
    }
    val exampleIp = if (subnetPrefix.isNotEmpty()) "${subnetPrefix}74" else "192.168.1.74"
    var aliasDraft by remember(existingPeer) { mutableStateOf(existingPeer?.alias.orEmpty()) }
    var ipDraft by remember(existingPeer, subnetPrefix) {
        mutableStateOf(
            existingPeer?.let { peer ->
                if (peer.port != 45455) "${peer.ipAddress}:${peer.port}" else peer.ipAddress
            } ?: subnetPrefix
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PitchSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = stringResource(
                    if (existingPeer == null) R.string.frequent_peers_dialog_add_title
                    else R.string.frequent_peers_dialog_edit_title
                ),
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.frequent_peers_alias_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = TextSecondary
                )
                OutlinedTextField(
                    value = aliasDraft,
                    onValueChange = { if (it.length <= 24) aliasDraft = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.frequent_peers_alias_hint),
                            color = TextMuted
                        )
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = TacticalAmber,
                        unfocusedBorderColor = PitchSurfaceBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = NeonEmerald,
                        focusedContainerColor = PitchBlack,
                        unfocusedContainerColor = PitchBlack
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("favorite_peer_alias_input")
                )

                Text(
                    text = stringResource(R.string.frequent_peers_ip_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = TextSecondary
                )
                OutlinedTextField(
                    value = ipDraft,
                    onValueChange = { input ->
                        if (input.length <= 21) {
                            ipDraft = input.filter { it.isDigit() || it == '.' || it == ':' }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    placeholder = {
                        Text(
                            text = stringResource(R.string.connect_by_ip_input_hint, exampleIp),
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
                        .testTag("favorite_peer_ip_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSaveAndConnect(
                        aliasDraft.trim(),
                        ipDraft.trim(),
                        existingPeer?.deviceId
                    )
                },
                enabled = ipDraft.trim().isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = NeonEmerald,
                    contentColor = PitchBlack
                ),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("confirm_save_favorite_ip_button")
            ) {
                Text(
                    text = stringResource(R.string.frequent_peers_save_and_connect),
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.height(48.dp)
            ) {
                Text(
                    text = stringResource(R.string.cancel_action),
                    color = TextSecondary
                )
            }
        }
    )
}

@Composable
private fun ConnectByIpDialog(
    selectedChannel: Int,
    localIpAddress: String?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val subnetPrefix = remember(localIpAddress) {
        val parts = localIpAddress?.split(".")
        if (parts != null && parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}." else ""
    }
    val exampleIp = if (subnetPrefix.isNotEmpty()) "${subnetPrefix}74" else "192.168.1.74"
    var ipDraft by remember(subnetPrefix) { mutableStateOf(subnetPrefix) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PitchSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = stringResource(R.string.connect_by_ip_dialog_title),
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.connect_by_ip_dialog_subtitle, selectedChannel),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                OutlinedTextField(
                    value = ipDraft,
                    onValueChange = { input ->
                        if (input.length <= 21) {
                            ipDraft = input.filter { it.isDigit() || it == '.' || it == ':' }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    placeholder = {
                        Text(
                            text = stringResource(R.string.connect_by_ip_input_hint, exampleIp),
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
                        .testTag("manual_ip_input_field")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(ipDraft.trim()) },
                enabled = ipDraft.trim().isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = NeonEmerald,
                    contentColor = PitchBlack
                ),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("confirm_connect_by_ip_button")
            ) {
                Text(
                    text = stringResource(R.string.connect_by_ip_confirm),
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.height(48.dp)
            ) {
                Text(
                    text = stringResource(R.string.cancel_action),
                    color = TextSecondary
                )
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsWizardBottomSheet(
    audioGranted: Boolean,
    bluetoothGranted: Boolean,
    wifiGranted: Boolean,
    locationGranted: Boolean,
    notificationsGranted: Boolean,
    allGranted: Boolean,
    isServiceRunning: Boolean,
    autoStartOnBoot: Boolean,
    liveRadioAutoPlay: Boolean,
    isBatteryOptimizationIgnored: Boolean,
    updateRepo: String,
    isCheckingUpdate: Boolean,
    isDownloadingUpdate: Boolean,
    updateDownloadProgress: Int,
    hasDownloadedApk: Boolean,
    availableUpdate: ReleaseInfo?,
    updateStatusMessage: String?,
    onDismiss: () -> Unit,
    onRequestAllPermissions: () -> Unit,
    onOpenSystemSettings: () -> Unit,
    onToggleAutoStartOnBoot: (Boolean) -> Unit,
    onToggleLiveRadioAutoPlay: (Boolean) -> Unit,
    onRequestBatteryOptimization: () -> Unit,
    onStartRadioService: () -> Unit,
    onStopRadioService: () -> Unit,
    onUpdateGitHubRepo: (String) -> Unit,
    onCheckForUpdate: () -> Unit,
    onDownloadAndInstallUpdate: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var repoDraft by remember(updateRepo) { mutableStateOf(updateRepo) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = PitchSurface,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.service_settings_title),
                style = MaterialTheme.typography.headlineSmall,
                color = TextPrimary
            )

            // Persistent Foreground Service Status & Explicit Stop/Start Control
            Surface(
                color = if (isServiceRunning) NeonEmeraldContainer else TacticalCrimsonContainer,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(
                    1.dp,
                    if (isServiceRunning) NeonEmerald.copy(alpha = 0.6f) else TacticalCrimson.copy(alpha = 0.6f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(
                                if (isServiceRunning) R.string.service_running_status else R.string.service_stopped_status
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (isServiceRunning) NeonEmerald else TacticalCrimson
                        )
                        Text(
                            text = if (isServiceRunning) {
                                "Seguirá recibiendo mensajes y audios aunque cierres la ventana."
                            } else {
                                "Toca Encender Radio para reanudar la escucha offline."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimary
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (isServiceRunning) onStopRadioService() else onStartRadioService()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isServiceRunning) TacticalCrimson else NeonEmerald,
                            contentColor = if (isServiceRunning) TextPrimary else PitchBlack
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.testTag("toggle_radio_service_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PowerSettingsNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(
                                if (isServiceRunning) R.string.service_stop_action else R.string.service_start_action
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Switch: Auto-start radio on device reboot (BOOT_COMPLETED)
            SettingsSwitchRow(
                icon = Icons.Rounded.PowerSettingsNew,
                title = stringResource(R.string.setting_boot_autostart_title),
                description = stringResource(R.string.setting_boot_autostart_desc),
                checked = autoStartOnBoot,
                onCheckedChange = onToggleAutoStartOnBoot,
                testTag = "boot_autostart_switch"
            )

            // Switch: Live Radio auto-play incoming voice clips
            SettingsSwitchRow(
                icon = Icons.Rounded.VolumeUp,
                title = stringResource(R.string.setting_live_radio_title),
                description = stringResource(R.string.setting_live_radio_desc),
                checked = liveRadioAutoPlay,
                onCheckedChange = onToggleLiveRadioAutoPlay,
                testTag = "live_radio_autoplay_switch"
            )

            // Quick button: Battery optimization exemption
            OutlinedButton(
                onClick = onRequestBatteryOptimization,
                border = BorderStroke(
                    1.dp,
                    if (isBatteryOptimizationIgnored) NeonEmerald else TacticalAmber
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("battery_optimization_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.BatteryChargingFull,
                    contentDescription = null,
                    tint = if (isBatteryOptimizationIgnored) NeonEmerald else TacticalAmber,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        if (isBatteryOptimizationIgnored) {
                            R.string.setting_battery_opt_done
                        } else {
                            R.string.setting_battery_opt_button
                        }
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isBatteryOptimizationIgnored) NeonEmerald else TacticalAmber,
                    fontWeight = FontWeight.Bold
                )
            }

            HorizontalDivider(color = PitchSurfaceBorder, modifier = Modifier.padding(vertical = 2.dp))

            // App Updates Section (GitHub Releases — neka160925-code/Walkie-off)
            Text(
                text = stringResource(R.string.update_section_title),
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary
            )
            Text(
                text = stringResource(R.string.update_current_version, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.labelMedium,
                color = CyberCyan
            )

            OutlinedTextField(
                value = repoDraft,
                onValueChange = {
                    repoDraft = it
                    onUpdateGitHubRepo(it)
                },
                label = {
                    Text(
                        text = stringResource(R.string.update_repo_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = PitchBlack,
                    unfocusedContainerColor = PitchBlack,
                    focusedBorderColor = CyberCyan,
                    unfocusedBorderColor = PitchSurfaceBorder,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    cursorColor = NeonEmerald
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("github_repo_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        onUpdateGitHubRepo(repoDraft)
                        onCheckForUpdate()
                    },
                    enabled = !isCheckingUpdate && !isDownloadingUpdate,
                    border = BorderStroke(1.dp, CyberCyan),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("check_updates_button")
                ) {
                    if (isCheckingUpdate) {
                        CircularProgressIndicator(
                            color = CyberCyan,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        text = stringResource(R.string.update_check_button),
                        style = MaterialTheme.typography.labelMedium,
                        color = CyberCyan,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (availableUpdate != null) {
                    Button(
                        onClick = onDownloadAndInstallUpdate,
                        enabled = !isDownloadingUpdate,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NeonEmerald,
                            contentColor = PitchBlack
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("update_now_settings_button")
                    ) {
                        Text(
                            text = when {
                                isDownloadingUpdate -> "$updateDownloadProgress%"
                                hasDownloadedApk -> stringResource(R.string.update_install_ready_button)
                                else -> stringResource(R.string.update_now_button)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (isDownloadingUpdate) {
                LinearProgressIndicator(
                    progress = { (updateDownloadProgress / 100f).coerceIn(0f, 1f) },
                    color = NeonEmerald,
                    trackColor = PitchBlack,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .testTag("update_settings_progress_bar")
                )
            }

            if (!updateStatusMessage.isNullOrBlank()) {
                Text(
                    text = updateStatusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (availableUpdate != null) NeonEmerald else TextSecondary
                )
            }

            HorizontalDivider(color = PitchSurfaceBorder, modifier = Modifier.padding(vertical = 2.dp))

            Text(
                text = stringResource(R.string.permissions_wizard_title),
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary
            )

            PermissionStatusRow(
                icon = Icons.Rounded.Mic,
                title = stringResource(R.string.perm_audio_title),
                description = stringResource(R.string.perm_audio_desc),
                granted = audioGranted
            )
            PermissionStatusRow(
                icon = Icons.Rounded.Bluetooth,
                title = stringResource(R.string.perm_bluetooth_title),
                description = stringResource(R.string.perm_bluetooth_desc),
                granted = bluetoothGranted
            )
            PermissionStatusRow(
                icon = Icons.Rounded.WifiTethering,
                title = stringResource(R.string.perm_wifi_title),
                description = stringResource(R.string.perm_wifi_desc),
                granted = wifiGranted
            )
            PermissionStatusRow(
                icon = Icons.Rounded.LocationOn,
                title = stringResource(R.string.perm_location_title),
                description = stringResource(R.string.perm_location_desc),
                granted = locationGranted
            )
            PermissionStatusRow(
                icon = Icons.Rounded.NotificationsActive,
                title = stringResource(R.string.perm_notifications_title),
                description = stringResource(R.string.perm_notifications_desc),
                granted = notificationsGranted
            )

            Spacer(modifier = Modifier.height(4.dp))

            if (!allGranted) {
                Button(
                    onClick = onRequestAllPermissions,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonEmerald,
                        contentColor = PitchBlack
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("grant_permissions_one_tap_button")
                ) {
                    Text(
                        text = stringResource(R.string.permissions_grant_one_tap),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }

                OutlinedButton(
                    onClick = onOpenSystemSettings,
                    border = BorderStroke(1.dp, PitchSurfaceBorder),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("open_system_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.permissions_open_settings),
                        color = TextSecondary
                    )
                }
            } else {
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonEmerald,
                        contentColor = PitchBlack
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Text(
                        text = "Todos los permisos activos • Listo",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Surface(
        color = PitchSurfaceElevated,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, PitchSurfaceBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (checked) NeonEmerald else TextMuted,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = PitchBlack,
                    checkedTrackColor = NeonEmerald,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = PitchBlack
                ),
                modifier = Modifier.testTag(testTag)
            )
        }
    }
}

@Composable
private fun PermissionStatusRow(
    icon: ImageVector,
    title: String,
    description: String,
    granted: Boolean
) {
    Surface(
        color = PitchSurfaceElevated,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            if (granted) NeonEmerald.copy(alpha = 0.4f) else TacticalAmber.copy(alpha = 0.45f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (granted) NeonEmerald else TacticalAmber,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            Text(
                text = stringResource(if (granted) R.string.perm_granted else R.string.perm_missing),
                style = MaterialTheme.typography.labelSmall,
                color = if (granted) NeonEmerald else TacticalAmber,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
