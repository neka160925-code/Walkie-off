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

    const val EXTRA_OPEN_CHANNEL = "extra_open_channel"
    const val EXTRA_OPEN_PRIVATE_NODE_ID = "extra_open_private_node_id"
    const val EXTRA_OPEN_PRIVATE_CALLSIGN = "extra_open_private_callsign"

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
        enginesSummary: String
    ): Notification {
        ensureChannels(context)
        val channelInfo = RadioChannel.byNumber(channelNumber)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            context,
            10,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(context, MeshRadioService::class.java).apply {
            action = MeshRadioService.ACTION_STOP_RADIO
        }
        val stopPendingIntent = PendingIntent.getService(
            context,
            11,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val peersText = when (peersCount) {
            0 -> "Escuchando en segundo plano"
            1 -> "1 radio conectado"
            else -> "$peersCount radios conectados"
        }
        val contentText = buildString {
            append(peersText)
            if (enginesSummary.isNotBlank()) {
                append(" • ")
                append(enginesSummary)
            }
        }

        return NotificationCompat.Builder(context, CHANNEL_SERVICE_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("RadioLink CH-${channelInfo.number} (${channelInfo.frequencyMhz} MHz)")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openPendingIntent)
            .addAction(
                android.R.drawable.ic_lock_power_off,
                context.getString(R.string.service_stop_action),
                stopPendingIntent
            )
            .build()
    }

    @SuppressLint("MissingPermission")
    fun showIncomingMessageNotification(context: Context, message: RadioMessage) {
        if (!PermissionHelper.isNotificationsGranted(context)) return
        ensureChannels(context)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_CHANNEL, message.channel)
            if (message.isPrivate && message.senderId.isNotBlank()) {
                putExtra(EXTRA_OPEN_PRIVATE_NODE_ID, message.senderId)
                putExtra(EXTRA_OPEN_PRIVATE_CALLSIGN, message.senderName)
            }
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            message.messageId.hashCode(),
            openIntent,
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
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(
                2000 + (message.messageId.hashCode() and 0x0FFF),
                notification
            )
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
}
