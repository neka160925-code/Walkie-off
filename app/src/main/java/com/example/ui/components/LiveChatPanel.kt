package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ChatTarget
import com.example.model.ConnectedPeer
import com.example.model.DeliveryStatus
import com.example.model.MessageType
import com.example.model.QuickAlertType
import com.example.model.RadioMessage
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun QuickAlertsStrip(
    onSendAlert: (QuickAlertType) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(QuickAlertType.entries, key = { it.wireKey }) { alert ->
            val (bg, border, textColor) = when (alert) {
                QuickAlertType.RALLY -> Triple(CyberCyanContainer, CyberCyan.copy(alpha = 0.55f), CyberCyan)
                QuickAlertType.COPY -> Triple(NeonEmeraldContainer, NeonEmerald.copy(alpha = 0.55f), NeonEmerald)
                QuickAlertType.CAUTION -> Triple(TacticalAmberContainer, TacticalAmber.copy(alpha = 0.65f), TacticalAmber)
            }
            Surface(
                onClick = { onSendAlert(alert) },
                color = bg,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, border),
                modifier = Modifier.testTag("quick_alert_${alert.wireKey.lowercase()}")
            ) {
                Text(
                    text = alert.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = textColor,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                )
            }
        }
    }
}

@Composable
fun LiveChatSection(
    selectedChannel: Int,
    messages: List<RadioMessage>,
    connectedPeers: List<ConnectedPeer>,
    activeChatTarget: ChatTarget,
    playingMessageId: String?,
    playbackProgress: Float,
    onSelectChatTarget: (ChatTarget) -> Unit,
    onOpenPeersSheet: () -> Unit,
    onSendTextMessage: (String) -> Unit,
    onTogglePlayVoice: (RadioMessage) -> Unit,
    onOpenMeetingPinInMap: (RadioMessage) -> Unit = {},
    localCallsign: String = "",
    onInputFocusChanged: (Boolean) -> Unit = {},
    autoScrollKey: Any = Unit,
    modifier: Modifier = Modifier
) {
    val channelMessages = messages.filter { it.channel == selectedChannel }
    val peerAliasByNodeId = connectedPeers.associate { it.nodeId to it.callsign }
    val lastMessageId = channelMessages.lastOrNull()?.messageId
    val listState = rememberLazyListState()
    var messageDraft by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(channelMessages.size, lastMessageId, selectedChannel, autoScrollKey) {
        if (channelMessages.isNotEmpty()) {
            listState.animateScrollToItem(channelMessages.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .navigationBarsPadding()
    ) {
        // Live Chat Target Selector Bar (Channel Broadcast vs Private 1-to-1 DM)
        ChatTargetHeaderRow(
            selectedChannel = selectedChannel,
            activeChatTarget = activeChatTarget,
            connectedPeers = connectedPeers,
            onResetToChannel = { onSelectChatTarget(ChatTarget.ChannelBroadcast) },
            onOpenPeersSheet = onOpenPeersSheet
        )

        // Messages & Voice History Stream (guaranteed minimum readable height of 220.dp)
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 220.dp)
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
        ) {
            if (channelMessages.isEmpty()) {
                EmptyChatState(
                    selectedChannel = selectedChannel,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(top = 8.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .heightIn(min = 220.dp)
                        .testTag("live_chat_list")
                ) {
                    items(channelMessages, key = { it.messageId }) { msg ->
                        val resolvedSenderName = if (msg.isFromMe) {
                            localCallsign.ifBlank { msg.senderName }
                        } else {
                            peerAliasByNodeId[msg.senderId]?.takeIf { it.isNotBlank() }
                                ?: msg.senderName.substringAfter("|", msg.senderName)
                        }
                        val resolvedTargetName = msg.targetId?.let { tid ->
                            peerAliasByNodeId[tid]?.takeIf { it.isNotBlank() }
                        } ?: msg.targetName?.substringAfter("|", msg.targetName)
                        RadioMessageCard(
                            message = msg,
                            displaySenderName = resolvedSenderName,
                            displayTargetName = resolvedTargetName,
                            isPlaying = playingMessageId == msg.messageId,
                            playbackProgress = if (playingMessageId == msg.messageId) playbackProgress else 0f,
                            onPlayClick = { onTogglePlayVoice(msg) },
                            onOpenMeetingPinClick = { onOpenMeetingPinInMap(msg) },
                            onSenderClick = {
                                if (!msg.isFromMe && msg.senderId.isNotBlank()) {
                                    onSelectChatTarget(
                                        ChatTarget.PrivatePeer(
                                            nodeId = msg.senderId,
                                            callsign = resolvedSenderName
                                        )
                                    )
                                }
                            }
                        )
                    }
                }
            }
        }

        // Bottom Live Text Input Bar (pinned cleanly above soft keyboard via .imePadding())
        Surface(
            color = PitchSurface,
            tonalElevation = 4.dp,
            border = BorderStroke(1.dp, PitchSurfaceBorder),
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val hintText = when (activeChatTarget) {
                    is ChatTarget.ChannelBroadcast -> stringResource(R.string.text_message_hint, selectedChannel)
                    is ChatTarget.PrivatePeer -> "Privado para ${activeChatTarget.callsign}…"
                }

                OutlinedTextField(
                    value = messageDraft,
                    onValueChange = { if (it.length <= 280) messageDraft = it },
                    placeholder = {
                        Text(
                            text = hintText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (messageDraft.isNotBlank()) {
                                onSendTextMessage(messageDraft)
                                messageDraft = ""
                            }
                        }
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = PitchBlack,
                        unfocusedContainerColor = PitchBlack,
                        focusedBorderColor = if (activeChatTarget is ChatTarget.PrivatePeer) CyberCyan else NeonEmerald,
                        unfocusedBorderColor = PitchSurfaceBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = NeonEmerald
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { focusState ->
                            onInputFocusChanged(focusState.isFocused)
                        }
                        .testTag("chat_text_input")
                )

                val canSend = messageDraft.isNotBlank()
                Surface(
                    shape = CircleShape,
                    color = when {
                        !canSend -> PitchSurfaceElevated
                        activeChatTarget is ChatTarget.PrivatePeer -> CyberCyan
                        else -> NeonEmerald
                    },
                    modifier = Modifier.size(48.dp)
                ) {
                    IconButton(
                        onClick = {
                            if (messageDraft.isNotBlank()) {
                                onSendTextMessage(messageDraft)
                                messageDraft = ""
                            }
                        },
                        enabled = canSend,
                        modifier = Modifier.testTag("chat_send_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = stringResource(R.string.cd_send_message),
                            tint = if (canSend) PitchBlack else TextMuted,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatTargetHeaderRow(
    selectedChannel: Int,
    activeChatTarget: ChatTarget,
    connectedPeers: List<ConnectedPeer>,
    onResetToChannel: () -> Unit,
    onOpenPeersSheet: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        when (activeChatTarget) {
            is ChatTarget.ChannelBroadcast -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Campaign,
                        contentDescription = null,
                        tint = NeonEmerald,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "CHAT EN VIVO • CANAL CH-$selectedChannel",
                        style = MaterialTheme.typography.labelMedium,
                        color = NeonEmerald
                    )
                }
            }
            is ChatTarget.PrivatePeer -> {
                Surface(
                    color = CyberCyanContainer,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, CyberCyan)
                ) {
                    Row(
                        modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = CyberCyan,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "PRIVADO: ${activeChatTarget.callsign}",
                            style = MaterialTheme.typography.labelMedium,
                            color = CyberCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        IconButton(
                            onClick = onResetToChannel,
                            modifier = Modifier.testTag("exit_private_chat_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Volver al canal grupal",
                                tint = CyberCyan,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        Surface(
            onClick = onOpenPeersSheet,
            color = PitchSurface,
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, PitchSurfaceBorder),
            modifier = Modifier.testTag("select_private_target_button")
        ) {
            Text(
                text = if (connectedPeers.isEmpty()) "Nodos (0)" else "1 a 1 (${connectedPeers.size})",
                style = MaterialTheme.typography.labelSmall,
                color = CyberCyan,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun RadioMessageCard(
    message: RadioMessage,
    displaySenderName: String,
    displayTargetName: String?,
    isPlaying: Boolean,
    playbackProgress: Float,
    onPlayClick: () -> Unit,
    onOpenMeetingPinClick: () -> Unit,
    onSenderClick: () -> Unit
) {
    val alignment = if (message.isFromMe) Alignment.End else Alignment.Start
    val isAlert = message.type == MessageType.ALERT
    val isMeetingPin = message.type == MessageType.MEETING_PIN

    val containerColor = when {
        isMeetingPin -> TacticalCrimsonContainer
        isAlert && message.alertType == QuickAlertType.CAUTION -> TacticalAmberContainer
        isAlert && message.alertType == QuickAlertType.RALLY -> CyberCyanContainer
        isAlert -> NeonEmeraldContainer
        message.isPrivate -> CyberCyanContainer.copy(alpha = 0.85f)
        message.isFromMe -> PitchSurfaceElevated
        else -> PitchSurface
    }

    val borderColor = when {
        isMeetingPin -> TacticalCrimson.copy(alpha = 0.85f)
        isAlert && message.alertType == QuickAlertType.CAUTION -> TacticalAmber.copy(alpha = 0.7f)
        isAlert && message.alertType == QuickAlertType.RALLY -> CyberCyan.copy(alpha = 0.7f)
        isAlert -> NeonEmerald.copy(alpha = 0.7f)
        message.isPrivate -> CyberCyan.copy(alpha = 0.65f)
        message.isFromMe -> NeonEmerald.copy(alpha = 0.35f)
        else -> PitchSurfaceBorder
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Surface(
            color = containerColor,
            shape = RoundedCornerShape(
                topStart = 14.dp,
                topEnd = 14.dp,
                bottomStart = if (message.isFromMe) 14.dp else 4.dp,
                bottomEnd = if (message.isFromMe) 4.dp else 14.dp
            ),
            border = BorderStroke(1.dp, borderColor),
            modifier = Modifier
                .widthIn(min = 180.dp, max = 320.dp)
                .testTag("message_card_${message.messageId}")
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
            ) {
                // Header row: sender name (clickable to DM), private tag, mesh hop badge, timestamp
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clickable(enabled = !message.isFromMe, onClick = onSenderClick)
                    ) {
                        Text(
                            text = if (message.isFromMe) {
                                "$displaySenderName (${stringResource(R.string.badge_self)})"
                            } else {
                                displaySenderName
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (message.isFromMe) NeonEmerald else CyberCyan,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (message.isPrivate) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = "Privado",
                                tint = CyberCyan,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = if (message.isFromMe && !displayTargetName.isNullOrBlank()) {
                                    "→ $displayTargetName"
                                } else {
                                    "PRIVADO"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = CyberCyan,
                                maxLines = 1
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (message.hopCount > 0) {
                            Icon(
                                imageVector = Icons.Rounded.Hub,
                                contentDescription = null,
                                tint = CyberCyan,
                                modifier = Modifier.size(11.dp)
                            )
                            Text(
                                text = stringResource(R.string.badge_relayed, message.hopCount),
                                style = MaterialTheme.typography.labelSmall,
                                color = CyberCyan
                            )
                        }
                        Text(
                            text = formatTimestamp(message.timestamp),
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Body by message type
                when (message.type) {
                    MessageType.VOICE -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = if (isPlaying) TacticalCrimson else NeonEmerald,
                                modifier = Modifier.size(48.dp)
                            ) {
                                IconButton(
                                    onClick = onPlayClick,
                                    modifier = Modifier.testTag("play_voice_${message.messageId}")
                                ) {
                                    Icon(
                                        imageVector = if (isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                        contentDescription = stringResource(
                                            if (isPlaying) R.string.cd_stop_voice else R.string.cd_play_voice
                                        ),
                                        tint = PitchBlack,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(
                                        R.string.voice_clip_label,
                                        formatDuration(message.durationMs)
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextPrimary,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(modifier = Modifier.height(5.dp))
                                LinearProgressIndicator(
                                    progress = { if (isPlaying) playbackProgress else 0f },
                                    color = if (isPlaying) CyberCyan else NeonEmerald,
                                    trackColor = PitchBlack,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                )
                            }
                        }
                    }

                    MessageType.ALERT -> {
                        Text(
                            text = message.text,
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    MessageType.MEETING_PIN -> {
                        val coordsText = if (message.pinLatitude != null && message.pinLongitude != null) {
                            String.format(Locale.US, "%.5f, %.5f", message.pinLatitude, message.pinLongitude)
                        } else {
                            ""
                        }
                        val locationSummary = when {
                            !message.pinZoneLabel.isNullOrBlank() && coordsText.isNotBlank() ->
                                "${message.pinZoneLabel} ($coordsText)"
                            !message.pinZoneLabel.isNullOrBlank() -> message.pinZoneLabel
                            coordsText.isNotBlank() -> coordsText
                            else -> "Mapa Offline"
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Surface(
                                color = PitchBlack.copy(alpha = 0.7f),
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, TacticalCrimson.copy(alpha = 0.7f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.LocationOn,
                                        contentDescription = null,
                                        tint = TacticalCrimson,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.chat_meeting_pin_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TacticalCrimson,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Text(
                                text = stringResource(
                                    R.string.chat_meeting_pin_headline,
                                    displaySenderName,
                                    locationSummary
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                color = TextPrimary,
                                fontWeight = FontWeight.Bold
                            )

                            if (message.text.isNotBlank() &&
                                !message.text.equals("Punto de Reunión", ignoreCase = true)
                            ) {
                                Text(
                                    text = "Etiqueta: ${message.text}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CyberCyan,
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            if (message.pinLatitude != null && message.pinLongitude != null) {
                                Button(
                                    onClick = onOpenMeetingPinClick,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = NeonEmerald,
                                        contentColor = PitchBlack
                                    ),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("guide_meeting_pin_button_${message.messageId}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Explore,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.chat_meeting_pin_guide_button),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    MessageType.TEXT -> {
                        Text(
                            text = message.text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = TextPrimary
                        )
                    }
                }

                // Delivery confirmation checkmarks (✓ / ✓✓) for outgoing messages
                if (message.isFromMe) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val isDelivered = message.deliveryStatus == DeliveryStatus.DELIVERED
                        Text(
                            text = if (isDelivered) "Recibido" else "Enviado",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isDelivered) CyberCyan else TextMuted
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = if (isDelivered) Icons.Rounded.DoneAll else Icons.Rounded.Done,
                            contentDescription = if (isDelivered) "Confirmación recibido" else "Enviado",
                            tint = if (isDelivered) CyberCyan else TextMuted,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyChatState(
    selectedChannel: Int,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Rounded.Forum,
            contentDescription = null,
            tint = PitchSurfaceBorder,
            modifier = Modifier.size(34.dp)
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "${stringResource(R.string.history_empty_title)} (CH-$selectedChannel)",
            style = MaterialTheme.typography.titleSmall,
            color = TextSecondary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = stringResource(R.string.history_empty_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted
        )
    }
}

private fun formatTimestamp(timestampMs: Long): String {
    val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
    return formatter.format(Date(timestampMs))
}
