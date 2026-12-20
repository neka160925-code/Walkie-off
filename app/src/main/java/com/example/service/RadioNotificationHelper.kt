package com.example.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.example.MainActivity
import com.example.R
import com.example.audio.RadioSoundHelper
import com.example.model.MessageType
import com.example.model.RadioChannel
import com.example.model.RadioMessage
import com.example.permissions.PermissionHelper

object RadioNotificationHelper {

    const val CHANNEL_SERVICE_ID = "radiolink_persistent_service"
    const val CHANNEL_ALERTS_ID = "voxmesh_radio_alerts_v2"
    private const val LEGACY_CHANNEL_ALERTS_ID = "radiolink_high_priority_messages"

    private val TACTICAL_VIBRATION_PATTERN = longArrayOf(0L, 80L, 60L, 140L)

    const val SERVICE_NOTIFICATION_ID = 1001
    private const val BEACON_NOTIFICATION_ID = 1002

    const val KEY_TEXT_REPLY = "key_mesh_text_reply"

    const val ACTION_QUICK_REPLY = "com.example.action.NOTIFICATION_QUICK_REPLY"
    const val ACTION_TOGGLE_AUTO_LISTEN = "com.example.action.NOTIFICATION_TOGGLE_AUTO_LISTEN"

    const val EXTRA_OPEN_CHANNEL = "extra_open_channel"
    const val EXTRA_OPEN_PRIVATE_NODE_ID = "extra_open_private_node_id"
    const val EXTRA_OPEN_PRIVATE_CALLSIGN = "extra_open_private_callsign"
    const val EXTRA_OPEN_PTT_VIEW = "extra_open_ptt_view"

    const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
    const val EXTRA_IS_PERSISTENT_SERVICE = "extra_is_persistent_service"
    const val EXTRA_REPLY_CHANNEL = "extra_reply_channel"
    const val EXTRA_REPLY_TARGET_NODE_ID = "extra_reply_target_node_id"
    const val EXTRA_REPLY_TARGET_CALLSIGN = "extra_reply_target_callsign"
    const val EXTRA_ORIGINAL_TITLE = "extra_original_title"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val serviceChannel = NotificationChannel(
            CHANNEL_SERVICE_ID,
            context.getString(R.string.notif_channel_service_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Mantiene activa la escucha Mesh, Walkie-Talkie y chat sin Internet."
            setShowBadge(false)
        }

        val radioBeepUri = RadioSoundHelper.getOrCreateRogerBeepUri(context)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        // Remove previous default-sound channel so Android uses the custom Roger Beep channel cleanly
        runCatching { manager.deleteNotificationChannel(LEGACY_CHANNEL_ALERTS_ID) }

        val alertsChannel = NotificationChannel(
            CHANNEL_ALERTS_ID,
            context.getString(R.string.notif_channel_alerts_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Notificaciones tácticas con tono Roger Beep para mensajes, fotos, audios PTT y balizas."
            enableVibration(true)
            vibrationPattern = TACTICAL_VIBRATION_PATTERN
            setSound(radioBeepUri, audioAttrs)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(true)
        }

        manager.createNotificationChannel(serviceChannel)
        manager.createNotificationChannel(alertsChannel)
    }

    fun buildPersistentServiceNotification(
        context: Context,
        channelNumber: Int,
        peersCount: Int,
        enginesSummary: String,
        liveRadioAutoPlay: Boolean = true,
        replyTargetNodeId: String? = null,
        replyTargetCallsign: String? = null,
        activeReceiverName: String? = null,
        lastReplyConfirmation: String? = null
    ): Notification {
        ensureChannels(context)
        val channelInfo = RadioChannel.byNumber(channelNumber)

        val openIntent = buildOpenAppIntent(
            context = context,
            channel = channelNumber,
            privateNodeId = replyTargetNodeId,
            privateCallsign = replyTargetCallsign,
            openPttView = false
        )
        val openPendingIntent = PendingIntent.getActivity(
            context,
            10,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openPttIntent = buildOpenAppIntent(
            context = context,
            channel = channelNumber,
            privateNodeId = replyTargetNodeId,
            privateCallsign = replyTargetCallsign,
            openPttView = true
        )
        val openPttPendingIntent = PendingIntent.getActivity(
            context,
            12,
            openPttIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Action 1: Inline Quick Reply (RemoteInput) targeting active channel or last private chat
        val replyAction = buildQuickReplyAction(
            context = context,
            requestCode = 13,
            notificationId = SERVICE_NOTIFICATION_ID,
            isPersistentService = true,
            channel = channelNumber,
            targetNodeId = replyTargetNodeId,
            targetCallsign = replyTargetCallsign,
            originalTitle = "RadioLink CH-${channelInfo.number}"
        )

        // Action 2: One-tap Auto-escucha ON/OFF toggle right in the notification bar
        val toggleAutoListenIntent = Intent(context, NotificationReplyReceiver::class.java).apply {
            action = ACTION_TOGGLE_AUTO_LISTEN
        }
        val toggleAutoListenPendingIntent = PendingIntent.getBroadcast(
            context,
            14,
            toggleAutoListenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val autoListenLabel = if (liveRadioAutoPlay) {
            context.getString(R.string.auto_listen_on)
        } else {
            context.getString(R.string.auto_listen_off)
        }

        val peersText = when (peersCount) {
            0 -> "Escuchando en segundo plano"
            1 -> "1 radio conectado"
            else -> "$peersCount radios conectados"
        }
        val targetLabel = if (!replyTargetNodeId.isNullOrBlank() && !replyTargetCallsign.isNullOrBlank()) {
            context.getString(R.string.notif_reply_target_private, replyTargetCallsign)
        } else {
            context.getString(R.string.notif_reply_target_channel, channelInfo.number)
        }

        val contentText = when {
            !activeReceiverName.isNullOrBlank() ->
                context.getString(R.string.notif_playing_voice_status, activeReceiverName)
            !lastReplyConfirmation.isNullOrBlank() ->
                lastReplyConfirmation
            else -> buildString {
                append(peersText)
                if (enginesSummary.isNotBlank()) {
                    append(" • ")
                    append(enginesSummary)
                }
            }
        }

        val expandedText = buildString {
            append(contentText)
            append("\n")
            append(autoListenLabel)
            append(" • Respuesta rápida → ")
            append(targetLabel)
        }

        return NotificationCompat.Builder(context, CHANNEL_SERVICE_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("RadioLink CH-${channelInfo.number} (${channelInfo.frequencyMhz} MHz)")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openPendingIntent)
            .addAction(replyAction)
            .addAction(
                if (liveRadioAutoPlay) android.R.drawable.ic_lock_silent_mode_off
                else android.R.drawable.ic_lock_silent_mode,
                autoListenLabel,
                toggleAutoListenPendingIntent
            )
            .addAction(
                android.R.drawable.ic_btn_speak_now,
                context.getString(R.string.notif_open_ptt_action),
                openPttPendingIntent
            )
            .build()
    }

    @SuppressLint("MissingPermission")
    fun showIncomingMessageNotification(context: Context, message: RadioMessage) {
        if (!PermissionHelper.isNotificationsGranted(context)) return
        ensureChannels(context)

        val notificationId = 2000 + (message.messageId.hashCode() and 0x0FFF)
        val privateNodeId = if (message.isPrivate && message.senderId.isNotBlank()) message.senderId else null
        val privateCallsign = if (message.isPrivate && message.senderName.isNotBlank()) message.senderName else null

        val openIntent = buildOpenAppIntent(
            context = context,
            channel = message.channel,
            privateNodeId = privateNodeId,
            privateCallsign = privateCallsign,
            openPttView = false
        )
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openChatPttIntent = buildOpenAppIntent(
            context = context,
            channel = message.channel,
            privateNodeId = privateNodeId,
            privateCallsign = privateCallsign,
            openPttView = true
        )
        val openChatPttPendingIntent = PendingIntent.getActivity(
            context,
            notificationId + 10_000,
            openChatPttIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = when {
            message.isPrivate -> "🔒 Privado · ${message.senderName}"
            message.type == MessageType.VOICE -> "🎙️ Nota de voz · ${message.senderName} (CH-${message.channel})"
            message.type == MessageType.IMAGE -> "📷 Foto · ${message.senderName} (CH-${message.channel})"
            message.type == MessageType.ALERT -> "⚠️ Alerta · ${message.senderName} (CH-${message.channel})"
            message.type == MessageType.MEETING_PIN -> "📍 Punto de Reunión · ${message.senderName} (CH-${message.channel})"
            else -> "📻 CH-${message.channel} · ${message.senderName}"
        }

        val body = when (message.type) {
            MessageType.VOICE -> {
                val secs = (message.durationMs / 1000L).coerceAtLeast(1L)
                "Audio Walkie-Talkie (${secs}s) · Toca para abrir y volver a escuchar"
            }
            MessageType.IMAGE -> {
                val kb = ((message.imageSizeBytes + 512L) / 1024L).coerceAtLeast(1L)
                "Foto ligera (${kb} KB) recibida sin Internet"
            }
            MessageType.MEETING_PIN -> {
                val zonePart = message.pinZoneLabel?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                "📍 ${message.text}$zonePart · Toca para ver y guiar en el mapa"
            }
            MessageType.ALERT -> message.text
            MessageType.TEXT -> message.text
        }

        val replyAction = buildQuickReplyAction(
            context = context,
            requestCode = notificationId + 20_000,
            notificationId = notificationId,
            isPersistentService = false,
            channel = message.channel,
            targetNodeId = privateNodeId,
            targetCallsign = privateCallsign,
            originalTitle = title
        )

        // Ensure Roger Beep WAV exists in cacheDir and SystemUI still holds READ permission
        val radioBeepUri = RadioSoundHelper.getOrCreateRogerBeepUri(context)

        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSound(radioBeepUri)
            .setVibrate(TACTICAL_VIBRATION_PATTERN)
            .setDefaults(NotificationCompat.DEFAULT_LIGHTS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(pendingIntent)
            .addAction(replyAction)
            .addAction(
                android.R.drawable.ic_btn_speak_now,
                context.getString(R.string.notif_open_chat_ptt_action),
                openChatPttPendingIntent
            )
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }
    }

    /**
     * Updates an incoming message notification right after a RemoteInput reply is sent,
     * confirming delivery and cleanly clearing Android's inline reply loading spinner.
     */
    @SuppressLint("MissingPermission")
    fun showQuickReplyConfirmedNotification(
        context: Context,
        notificationId: Int,
        title: String,
        confirmationText: String,
        channel: Int,
        targetNodeId: String?,
        targetCallsign: String?
    ) {
        if (!PermissionHelper.isNotificationsGranted(context)) return
        ensureChannels(context)

        val openChatPttIntent = buildOpenAppIntent(
            context = context,
            channel = channel,
            privateNodeId = targetNodeId,
            privateCallsign = targetCallsign,
            openPttView = true
        )
        val openPendingIntent = PendingIntent.getActivity(
            context,
            notificationId + 30_000,
            openChatPttIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val replyAction = buildQuickReplyAction(
            context = context,
            requestCode = notificationId + 20_000,
            notificationId = notificationId,
            isPersistentService = false,
            channel = channel,
            targetNodeId = targetNodeId,
            targetCallsign = targetCallsign,
            originalTitle = title
        )

        val updated = NotificationCompat.Builder(context, CHANNEL_ALERTS_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(confirmationText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(confirmationText))
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openPendingIntent)
            .addAction(replyAction)
            .addAction(
                android.R.drawable.ic_btn_speak_now,
                context.getString(R.string.notif_open_chat_ptt_action),
                openPendingIntent
            )
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, updated)
        }
    }

    @SuppressLint("MissingPermission")
    fun showIncomingBeaconNotification(context: Context, senderName: String) {
        if (!PermissionHelper.isNotificationsGranted(context)) return
        ensureChannels(context)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            BEACON_NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val radioBeepUri = RadioSoundHelper.getOrCreateRogerBeepUri(context)

        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(context.getString(R.string.beacon_incoming_title))
            .setContentText(context.getString(R.string.beacon_incoming_subtitle, senderName))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSound(radioBeepUri)
            .setVibrate(TACTICAL_VIBRATION_PATTERN)
            .setDefaults(NotificationCompat.DEFAULT_LIGHTS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(pendingIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(BEACON_NOTIFICATION_ID, notification)
        }
    }

    private fun buildQuickReplyAction(
        context: Context,
        requestCode: Int,
        notificationId: Int,
        isPersistentService: Boolean,
        channel: Int,
        targetNodeId: String?,
        targetCallsign: String?,
        originalTitle: String
    ): NotificationCompat.Action {
        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel(context.getString(R.string.notif_quick_reply_hint))
            .build()

        // Explicit Intent required on Android 14+ when combining with PendingIntent.FLAG_MUTABLE
        val replyIntent = Intent(context, NotificationReplyReceiver::class.java).apply {
            action = ACTION_QUICK_REPLY
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            putExtra(EXTRA_IS_PERSISTENT_SERVICE, isPersistentService)
            putExtra(EXTRA_REPLY_CHANNEL, channel)
            if (!targetNodeId.isNullOrBlank()) {
                putExtra(EXTRA_REPLY_TARGET_NODE_ID, targetNodeId)
            }
            if (!targetCallsign.isNullOrBlank()) {
                putExtra(EXTRA_REPLY_TARGET_CALLSIGN, targetCallsign)
            }
            putExtra(EXTRA_ORIGINAL_TITLE, originalTitle)
        }

        val replyFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

        val replyPendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            replyIntent,
            replyFlags
        )

        return NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            context.getString(R.string.notif_quick_reply_action),
            replyPendingIntent
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .setShowsUserInterface(false)
            .build()
    }

    private fun buildOpenAppIntent(
        context: Context,
        channel: Int,
        privateNodeId: String?,
        privateCallsign: String?,
        openPttView: Boolean
    ): Intent {
        return Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_CHANNEL, channel)
            putExtra(EXTRA_OPEN_PTT_VIEW, openPttView)
            if (!privateNodeId.isNullOrBlank() && !privateCallsign.isNullOrBlank()) {
                putExtra(EXTRA_OPEN_PRIVATE_NODE_ID, privateNodeId)
                putExtra(EXTRA_OPEN_PRIVATE_CALLSIGN, privateCallsign)
            }
        }
    }
}
