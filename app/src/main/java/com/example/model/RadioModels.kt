package com.example.model

import com.example.update.AppUpdater
import com.example.update.ReleaseInfo

enum class AppTab {
    RADIO_CHAT,
    RADAR_COMPASS
}

enum class RadarSubTab {
    COMPASS_RADAR,
    OFFLINE_MAP
}

data class RadioChannel(
    val number: Int,
    val frequencyMhz: String,
    val tacticalName: String
) {
    companion object {
        val ALL = listOf(
            RadioChannel(1, "446.006", "Alfa"),
            RadioChannel(2, "446.018", "Bravo"),
            RadioChannel(3, "446.031", "Charlie"),
            RadioChannel(4, "446.043", "Delta"),
            RadioChannel(5, "446.056", "Emergencia")
        )

        fun byNumber(number: Int): RadioChannel =
            ALL.firstOrNull { it.number == number } ?: ALL.first()
    }
}

enum class ConnectionStatus {
    PERMISSIONS_REQUIRED,
    OFFLINE,
    SCANNING,
    CONNECTED,
    TRANSMITTING,
    RECEIVING
}

enum class MessageType {
    VOICE,
    TEXT,
    ALERT,
    MEETING_PIN,
    IMAGE
}

enum class DeliveryStatus {
    PENDING,
    SENDING,
    SENT,
    DELIVERED
}

enum class PeerLinkEngine(val label: String) {
    WIFI_LAN("Wi-Fi LAN"),
    WIFI_DIRECT("Wi-Fi Direct"),
    WIFI_AWARE("Wi-Fi Aware"),
    MESH_BT("Mesh BT")
}

enum class SignalQualityLevel(val emoji: String, val label: String) {
    STRONG("🟢", "Fuerte"),
    MEDIUM("🟡", "Media"),
    WEAK("🔴", "Débil")
}

enum class QuickAlertType(val label: String, val wireKey: String) {
    RALLY("📍 Reunión aquí", "RALLY"),
    COPY("✅ Enterado", "COPY"),
    CAUTION("⚠️ Atención", "CAUTION");

    companion object {
        fun fromWireKey(key: String?): QuickAlertType =
            entries.firstOrNull { it.wireKey == key } ?: CAUTION
    }
}

enum class ProximityBand {
    VERY_CLOSE, // < 10m
    CLOSE,      // 10-25m
    FAR         // > 30m
}

data class GeoFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val timestampMs: Long
) {
    fun isFresh(nowMs: Long = System.currentTimeMillis()): Boolean =
        (nowMs - timestampMs) <= 45_000L
}

data class IncomingBeaconState(
    val senderName: String,
    val flashActive: Boolean,
    val startedAtMs: Long = System.currentTimeMillis()
)

data class SharedMapPin(
    val pinId: String,
    val senderId: String,
    val senderName: String,
    val channel: Int,
    val label: String,
    val zoneLabel: String = "",
    val latitude: Double,
    val longitude: Double,
    val timestamp: Long = System.currentTimeMillis(),
    val hopCount: Int = 0
)

data class WifiDirectPeerInfo(
    val deviceName: String,
    val deviceAddress: String,
    val isConnected: Boolean = false,
    val isInvited: Boolean = false
)

data class FrequentPeer(
    val deviceId: String,
    val alias: String,
    val ipAddress: String,
    val port: Int = 45455,
    val isStaticFavorite: Boolean = false,
    val lastConnectedMs: Long = System.currentTimeMillis()
)

data class ConnectedPeer(
    val endpointId: String,
    val nodeId: String,
    val callsign: String,
    val channel: Int,
    val signalBars: Int, // 1..4
    val rttMs: Long = 0L,
    val isHighBandwidth: Boolean = false,
    val linkEngine: PeerLinkEngine = PeerLinkEngine.MESH_BT,
    val lastSeenMs: Long = System.currentTimeMillis(),
    val zoneLabel: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
    val gpsAccuracyMeters: Float? = null,
    val gpsTimestampMs: Long = 0L
) {
    val hasValidGpsFix: Boolean
        get() = latitude != null && longitude != null &&
            (System.currentTimeMillis() - gpsTimestampMs) <= 60_000L

    val signalQuality: SignalQualityLevel
        get() = when {
            signalBars >= 3 -> SignalQualityLevel.STRONG
            signalBars == 2 -> SignalQualityLevel.MEDIUM
            else -> SignalQualityLevel.WEAK
        }

    val proximityBand: ProximityBand
        get() = when {
            signalBars >= 4 || (isHighBandwidth && rttMs in 1L..55L) -> ProximityBand.VERY_CLOSE
            signalBars == 3 || (rttMs in 1L..140L) -> ProximityBand.CLOSE
            else -> ProximityBand.FAR
        }
}

data class RadioMessage(
    val messageId: String,
    val senderId: String,
    val senderName: String,
    val channel: Int,
    val targetId: String? = null,
    val targetName: String? = null,
    val type: MessageType,
    val text: String,
    val alertType: QuickAlertType? = null,
    val audioFilePath: String? = null,
    val durationMs: Long = 0L,
    val audioExpiresAtMs: Long? = null,
    val imageFilePath: String? = null,
    val imageSizeBytes: Long = 0L,
    val pinLatitude: Double? = null,
    val pinLongitude: Double? = null,
    val pinZoneLabel: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val hopCount: Int = 0,
    val isFromMe: Boolean = false,
    val deliveryStatus: DeliveryStatus = DeliveryStatus.SENT,
    val deliveredByCount: Int = 0
) {
    val isPrivate: Boolean
        get() = !targetId.isNullOrBlank()
}

sealed interface ChatTarget {
    data object ChannelBroadcast : ChatTarget
    data class PrivatePeer(
        val nodeId: String,
        val callsign: String
    ) : ChatTarget
}

data class RadioUiState(
    val selectedTab: AppTab = AppTab.RADIO_CHAT,
    val selectedRadarSubTab: RadarSubTab = RadarSubTab.COMPASS_RADAR,
    val localNodeId: String = "",
    val callsign: String = "Operador",
    val zoneLabel: String = "",
    val selectedChannel: Int = 1,
    val connectionStatus: ConnectionStatus = ConnectionStatus.OFFLINE,
    val connectedPeers: List<ConnectedPeer> = emptyList(),
    val selectedRadarPeerNodeId: String? = null,
    val guidedMeetingPin: SharedMapPin? = null,
    val mapFocusPinRequestId: Long = 0L,
    val openPttRequestId: Long = 0L,
    val lastPrivateReplyNodeId: String? = null,
    val lastPrivateReplyCallsign: String? = null,
    val lastQuickReplyConfirmation: String? = null,
    val localGeoFix: GeoFix? = null,
    val deviceAzimuthDegrees: Float = 0f,
    val hasCompassSensor: Boolean = true,
    val beaconFlashEnabled: Boolean = true,
    val incomingBeacon: IncomingBeaconState? = null,
    val sharedMapPins: List<SharedMapPin> = emptyList(),
    val messages: List<RadioMessage> = emptyList(),
    val activeChatTarget: ChatTarget = ChatTarget.ChannelBroadcast,
    val isTransmitting: Boolean = false,
    val recordingDurationMs: Long = 0L,
    val waveformSamples: List<Float> = List(28) { 0.08f },
    val activeReceiverName: String? = null,
    val playingMessageId: String? = null,
    val playbackProgress: Float = 0f,
    val useSpeakerphone: Boolean = true,
    val volumeLevel: Float = 0.85f,
    val meshRelayedCount: Int = 0,
    val engineNearbyActive: Boolean = false,
    val engineLanNsdActive: Boolean = false,
    val engineWifiAwareActive: Boolean = false,
    val turboWifiDirectEnabled: Boolean = false,
    val turboWifiDirectConnected: Boolean = false,
    val turboWifiDirectStatus: String? = null,
    val isAutoTurboScanning: Boolean = false,
    val autoTurboSecondsRemaining: Int = 0,
    val autoTurboStatusText: String? = null,
    val wifiDirectPeers: List<WifiDirectPeerInfo> = emptyList(),
    val frequentPeers: List<FrequentPeer> = emptyList(),
    val localIpAddress: String? = null,
    val isConnectingManualIp: Boolean = false,
    val isServiceRunning: Boolean = false,
    val autoStartOnBoot: Boolean = true,
    val liveRadioAutoPlay: Boolean = true,
    val isBatteryOptimizationIgnored: Boolean = false,
    val allPermissionsGranted: Boolean = false,
    val missingPermissions: List<String> = emptyList(),
    val permissionAudioGranted: Boolean = false,
    val permissionBluetoothGranted: Boolean = false,
    val permissionWifiGranted: Boolean = false,
    val permissionLocationGranted: Boolean = false,
    val permissionNotificationsGranted: Boolean = true,
    val isBluetoothEnabled: Boolean = true,
    val isWifiEnabled: Boolean = true,
    val isLocationServiceEnabled: Boolean = true,
    val updateRepo: String = AppUpdater.DEFAULT_REPOSITORY,
    val isCheckingUpdate: Boolean = false,
    val isDownloadingUpdate: Boolean = false,
    val updateDownloadProgress: Int = 0,
    val downloadedApkPath: String? = null,
    val availableUpdate: ReleaseInfo? = null,
    val updateStatusMessage: String? = null,
    val statusBannerMessage: String? = null
) {
    val selectedRadarPeer: ConnectedPeer?
        get() = connectedPeers.firstOrNull { it.nodeId == selectedRadarPeerNodeId }
            ?: connectedPeers.firstOrNull()
}
