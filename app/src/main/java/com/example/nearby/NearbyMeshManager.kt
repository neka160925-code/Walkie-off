package com.example.nearby

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.Log
import com.example.model.ConnectedPeer
import com.example.model.DeliveryStatus
import com.example.model.FrequentPeer
import com.example.model.GeoFix
import com.example.model.MessageType
import com.example.model.PeerLinkEngine
import com.example.model.QuickAlertType
import com.example.model.RadioMessage
import com.example.model.SharedMapPin
import com.example.model.WifiDirectPeerInfo
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.BandwidthInfo
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

sealed interface MeshEvent {
    data class IncomingMessage(val message: RadioMessage, val shouldAutoPlay: Boolean) : MeshEvent
    data class DeliveryAckReceived(val messageId: String, val ackFromNodeId: String) : MeshEvent
    data class MessageRelayed(val messageId: String, val hopCount: Int) : MeshEvent
    data class LocateBeaconReceived(
        val messageId: String,
        val senderId: String,
        val senderName: String,
        val flashEnabled: Boolean
    ) : MeshEvent
    data class MapPinReceived(val pin: SharedMapPin) : MeshEvent
    data class Error(val reason: String) : MeshEvent
}

private data class VoiceMetaPacket(
    val filePayloadId: Long,
    val messageId: String,
    val senderId: String,
    val senderName: String,
    val channel: Int,
    val targetId: String?,
    val targetName: String?,
    val durationMs: Long,
    val timestamp: Long,
    val hops: Int,
    val ttl: Int,
    val fromEndpointId: String
)

private data class ImageMetaPacket(
    val filePayloadId: Long,
    val messageId: String,
    val senderId: String,
    val senderName: String,
    val channel: Int,
    val targetId: String?,
    val targetName: String?,
    val caption: String,
    val sizeBytes: Long,
    val timestamp: Long,
    val hops: Int,
    val ttl: Int,
    val fromEndpointId: String
)

class NearbyMeshManager(
    private val context: Context,
    private val voiceClipsDir: File,
    private val frequentPeersProvider: () -> List<FrequentPeer> = { emptyList() },
    private val onTcpPeerConnected: (deviceId: String, alias: String, ipAddress: String, port: Int) -> Unit = { _, _, _, _ -> }
) {
    private val chatImagesDir: File = File(voiceClipsDir.parentFile ?: voiceClipsDir, "chat_images")
    private val connectionsClient: ConnectionsClient = Nearby.getConnectionsClient(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _peers = MutableStateFlow<List<ConnectedPeer>>(emptyList())
    val peers: StateFlow<List<ConnectedPeer>> = _peers.asStateFlow()

    private val _isRadioActive = MutableStateFlow(false)
    val isRadioActive: StateFlow<Boolean> = _isRadioActive.asStateFlow()

    private val lanNsdTransport = LanNsdTransportManager(
        context = context,
        voiceClipsDir = voiceClipsDir,
        presenceJsonProvider = { buildPresenceJson() },
        onJsonPacketReceived = { transportId, json ->
            scope.launch { handleBytesPacket(transportId, json.toString()) }
        },
        onVoicePacketReceived = { transportId, metaJson, audioFile ->
            scope.launch { handleDirectSocketVoicePacket(transportId, metaJson, audioFile) }
        },
        onImagePacketReceived = { transportId, metaJson, imageFile ->
            scope.launch { handleDirectSocketImagePacket(transportId, metaJson, imageFile) }
        },
        onPeerDiscovered = {
            if (_isRadioActive.value) {
                broadcastPresencePacket(emptyList())
            }
        },
        frequentPeersProvider = frequentPeersProvider,
        onTcpPeerConnected = onTcpPeerConnected
    )

    private val wifiAwareTransport = WifiAwareTransportManager(
        context = context,
        voiceClipsDir = voiceClipsDir,
        onJsonPacketReceived = { transportId, json ->
            scope.launch { handleBytesPacket(transportId, json.toString()) }
        },
        onVoicePacketReceived = { transportId, metaJson, audioFile ->
            scope.launch { handleDirectSocketVoicePacket(transportId, metaJson, audioFile) }
        },
        onImagePacketReceived = { transportId, metaJson, imageFile ->
            scope.launch { handleDirectSocketImagePacket(transportId, metaJson, imageFile) }
        }
    )

    private val wifiDirectTransport = WifiDirectTransportManager(
        context = context,
        voiceClipsDir = voiceClipsDir,
        presenceJsonProvider = { buildPresenceJson() },
        onJsonPacketReceived = { transportId, json ->
            scope.launch { handleBytesPacket(transportId, json.toString()) }
        },
        onVoicePacketReceived = { transportId, metaJson, audioFile ->
            scope.launch { handleDirectSocketVoicePacket(transportId, metaJson, audioFile) }
        },
        onImagePacketReceived = { transportId, metaJson, imageFile ->
            scope.launch { handleDirectSocketImagePacket(transportId, metaJson, imageFile) }
        },
        onStatusNotice = { notice ->
            scope.launch { _events.emit(MeshEvent.Error(notice)) }
        }
    )

    val isLanNsdActive: StateFlow<Boolean> = lanNsdTransport.isActive
    val isWifiAwareActive: StateFlow<Boolean> = wifiAwareTransport.isActive
    val isTurboWifiDirectEnabled: StateFlow<Boolean> = wifiDirectTransport.isEnabled
    val isTurboWifiDirectConnected: StateFlow<Boolean> = wifiDirectTransport.isGroupConnected
    val wifiDirectPeers: StateFlow<List<WifiDirectPeerInfo>> = wifiDirectTransport.discoveredPeers
    val wifiDirectStatusText: StateFlow<String?> = wifiDirectTransport.statusText
    val localIpAddress: StateFlow<String?> = lanNsdTransport.localIpAddress

    private val _isAutoTurboScanning = MutableStateFlow(false)
    val isAutoTurboScanning: StateFlow<Boolean> = _isAutoTurboScanning.asStateFlow()

    private val _autoTurboSecondsRemaining = MutableStateFlow(0)
    val autoTurboSecondsRemaining: StateFlow<Int> = _autoTurboSecondsRemaining.asStateFlow()

    private val _autoTurboStatusText = MutableStateFlow<String?>(null)
    val autoTurboStatusText: StateFlow<String?> = _autoTurboStatusText.asStateFlow()

    fun refreshLocalIpAddress(): String? = lanNsdTransport.refreshLocalIpAddress()

    fun triggerFrequentPeersPriorityConnect() {
        lanNsdTransport.triggerPriorityFrequentPeersConnect()
    }

    suspend fun connectToManualIp(rawInput: String): ManualIpConnectResult =
        lanNsdTransport.connectToManualIp(rawInput)

    /**
     * Triggers an immediate 20-second long-range sweep (Strategy.P2P_STAR + WifiP2pManager.discoverPeers)
     * manually on demand without waiting for the 60-second automatic staggered cycle.
     */
    fun triggerLongRangeSearchNow(): Boolean {
        if (!_isRadioActive.value || localNodeId.isBlank()) return false
        launchLongRangeBurst(isManual = true)
        return true
    }

    fun setTurboWifiDirectEnabled(enabled: Boolean): Boolean {
        return if (enabled) {
            triggerLongRangeSearchNow()
        } else {
            cancelAutoTurboBurst(keepConnectedDirectTunnel = false)
            wifiDirectTransport.disableTurboRange()
            val removedAny = connectedMap.keys
                .filter { it.startsWith("direct_") }
                .fold(false) { acc, key -> (connectedMap.remove(key) != null) || acc }
            if (removedAny) publishPeers()
            false
        }
    }

    fun connectWifiDirectPeer(deviceAddress: String) {
        wifiDirectTransport.connectToPeer(deviceAddress)
    }

    private val _events = MutableSharedFlow<MeshEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<MeshEvent> = _events.asSharedFlow()

    private var localNodeId: String = ""
    private var localCallsign: String = "Radio"
    private var localZoneLabel: String = ""
    @Volatile
    private var localGeoFix: GeoFix? = null
    private var activeChannel: Int = 1

    private val connectedMap = ConcurrentHashMap<String, ConnectedPeer>()
    private val pendingEndpoints = ConcurrentHashMap<String, String>() // endpointId -> rawEndpointName
    private val discoveredEndpoints = ConcurrentHashMap<String, String>() // endpointId -> rawEndpointName
    private val connectingEndpoints = Collections.synchronizedSet(mutableSetOf<String>())
    private val retryJobs = ConcurrentHashMap<String, Job>()

    // Deduplication caches for Mesh single-hop forwarding (prevents broadcast storms)
    private val seenMessageIds = Collections.synchronizedSet(LinkedHashSet<String>())
    private val seenAckKeys = Collections.synchronizedSet(LinkedHashSet<String>())

    // Voice & image file payload pairing
    private val pendingVoiceMeta = ConcurrentHashMap<Long, VoiceMetaPacket>()
    private val pendingImageMeta = ConcurrentHashMap<Long, ImageMetaPacket>()
    private val incomingFilePayloads = ConcurrentHashMap<Long, Pair<String, Payload>>()
    private val completedFilePayloadIds = ConcurrentHashMap<Long, Boolean>()

    private var heartbeatJob: Job? = null
    private var autoTurboMonitorJob: Job? = null
    private var autoTurboBurstJob: Job? = null

    @Volatile
    private var currentNearbyStrategy: Strategy = Strategy.P2P_CLUSTER
    @Volatile
    private var manualBurstActive: Boolean = false
    @Volatile
    private var lastAutoTurboBurstStartMs: Long = 0L

    fun startRadio(nodeId: String, callsign: String, channel: Int) {
        stopRadio(disableTurboDirect = false)
        val cleanCallsign = sanitizeReadableAlias(callsign, nodeId)
        localNodeId = nodeId
        localCallsign = cleanCallsign
        activeChannel = channel
        lastAutoTurboBurstStartMs = 0L

        _isRadioActive.value = true
        startNearbyAdvertisingAndDiscovery(Strategy.P2P_CLUSTER)

        // Start local Wi-Fi LAN (NsdManager + UDP + TCP 45455) and Wi-Fi Aware (NAN) engines
        lanNsdTransport.start(nodeId = nodeId, channel = channel)
        wifiAwareTransport.start(nodeId = nodeId, callsign = cleanCallsign, channel = channel)
        if (wifiDirectTransport.isEnabled.value) {
            wifiDirectTransport.updateActiveChannel(nodeId = nodeId, channel = channel)
        }

        startHeartbeatLoop()
        startAutoTurboMonitorLoop()
    }

    private fun startNearbyAdvertisingAndDiscovery(strategy: Strategy) {
        if (!_isRadioActive.value || localNodeId.isBlank()) return
        currentNearbyStrategy = strategy
        val serviceId = buildServiceId(activeChannel)
        val endpointName = encodeEndpointName(alias = localCallsign, deviceId = localNodeId)

        runCatching { connectionsClient.stopAdvertising() }
        runCatching { connectionsClient.stopDiscovery() }

        val advertisingOptions = AdvertisingOptions.Builder()
            .setStrategy(strategy)
            .build()

        val discoveryOptions = DiscoveryOptions.Builder()
            .setStrategy(strategy)
            .build()

        connectionsClient.startAdvertising(
            endpointName,
            serviceId,
            connectionLifecycleCallback,
            advertisingOptions
        ).addOnFailureListener { e ->
            Log.w(TAG, "startAdvertising ($strategy) falló: ${e.message}")
        }

        connectionsClient.startDiscovery(
            serviceId,
            endpointDiscoveryCallback,
            discoveryOptions
        ).addOnFailureListener { e ->
            Log.w(TAG, "startDiscovery ($strategy) falló: ${e.message}")
        }
    }

    private fun startAutoTurboMonitorLoop() {
        autoTurboMonitorJob?.cancel()
        autoTurboMonitorJob = scope.launch {
            var zeroPeersSinceMs: Long? = null
            while (isActive && _isRadioActive.value) {
                delay(1_000L)
                val now = System.currentTimeMillis()
                val currentPeers = _peers.value

                if (currentPeers.isEmpty()) {
                    if (zeroPeersSinceMs == null) {
                        zeroPeersSinceMs = now
                    }
                } else {
                    zeroPeersSinceMs = null
                }

                val hasWeakLatencyPeer = currentPeers.any { it.rttMs > AUTO_TURBO_WEAK_RTT_MS }
                val hasStrongLink = currentPeers.isNotEmpty() &&
                    !hasWeakLatencyPeer &&
                    currentPeers.all { it.signalBars >= 3 }
                val hasStrongNonDirectLink = currentPeers.any {
                    it.linkEngine != PeerLinkEngine.WIFI_DIRECT &&
                        it.signalBars >= 3 &&
                        it.rttMs <= AUTO_TURBO_WEAK_RTT_MS
                }

                val noPeersElapsedMs = zeroPeersSinceMs?.let { now - it } ?: 0L
                val needsLongRange = (currentPeers.isEmpty() && noPeersElapsedMs >= AUTO_TURBO_ZERO_PEERS_TRIGGER_MS) ||
                    hasWeakLatencyPeer

                if (hasStrongLink) {
                    if (_isAutoTurboScanning.value && !manualBurstActive) {
                        cancelAutoTurboBurst(keepConnectedDirectTunnel = !hasStrongNonDirectLink)
                    } else if (hasStrongNonDirectLink && wifiDirectTransport.isEnabled.value && !manualBurstActive) {
                        // Strong LAN / Mesh BT link restored — turn off Wi-Fi Direct to save battery
                        wifiDirectTransport.disableTurboRange()
                    }
                    if (!_isAutoTurboScanning.value) {
                        _autoTurboStatusText.value = "Enlace fuerte · Auto-Turbo en ahorro de batería"
                    }
                } else if (needsLongRange && !_isAutoTurboScanning.value) {
                    val sinceLastBurstMs = if (lastAutoTurboBurstStartMs == 0L) {
                        AUTO_TURBO_CYCLE_INTERVAL_MS
                    } else {
                        now - lastAutoTurboBurstStartMs
                    }
                    if (sinceLastBurstMs >= AUTO_TURBO_CYCLE_INTERVAL_MS) {
                        launchLongRangeBurst(isManual = false)
                    } else {
                        val nextInSec = ((AUTO_TURBO_CYCLE_INTERVAL_MS - sinceLastBurstMs) / 1_000L)
                            .coerceAtLeast(1L)
                        _autoTurboStatusText.value = if (hasWeakLatencyPeer) {
                            "Señal débil (>300 ms) · próximo Auto-Turbo en ${nextInSec}s"
                        } else {
                            "Auto-Turbo en espera · próximo barrido en ${nextInSec}s"
                        }
                    }
                } else if (!_isAutoTurboScanning.value) {
                    if (currentPeers.isEmpty()) {
                        val triggerInSec = ((AUTO_TURBO_ZERO_PEERS_TRIGGER_MS - noPeersElapsedMs) / 1_000L)
                            .coerceAtLeast(1L)
                        _autoTurboStatusText.value = "Sin nodos · Auto-Turbo automático en ${triggerInSec}s"
                    } else {
                        _autoTurboStatusText.value = "Auto-Turbo en vigilancia (se activa si cae la señal >300 ms)"
                    }
                }
            }
        }
    }

    private fun launchLongRangeBurst(isManual: Boolean) {
        if (!_isRadioActive.value || localNodeId.isBlank()) return
        autoTurboBurstJob?.cancel()
        manualBurstActive = isManual
        lastAutoTurboBurstStartMs = System.currentTimeMillis()

        autoTurboBurstJob = scope.launch {
            val totalSeconds = (AUTO_TURBO_BURST_DURATION_MS / 1_000L).toInt()
            _isAutoTurboScanning.value = true
            _autoTurboSecondsRemaining.value = totalSeconds
            _autoTurboStatusText.value = "📡 Auto-Turbo activo (${totalSeconds}s) · P2P Star + Wi-Fi Direct"

            try {
                // 1. Escalate Nearby Connections discovery/advertising to Strategy.P2P_STAR (long-range Wi-Fi star)
                startNearbyAdvertisingAndDiscovery(Strategy.P2P_STAR)

                // 2. Pulse WifiP2pManager.discoverPeers() simultaneously for 150m direct link
                wifiDirectTransport.startDiscoveryPulse(
                    nodeId = localNodeId,
                    channel = activeChannel,
                    silent = !isManual
                )

                for (secLeft in totalSeconds downTo 1) {
                    if (!isActive || !_isRadioActive.value) break
                    _autoTurboSecondsRemaining.value = secLeft
                    _autoTurboStatusText.value = if (isManual) {
                        "📡 Buscando Largo Alcance (${secLeft}s) · P2P Star + Wi-Fi Direct"
                    } else {
                        "📡 Auto-Turbo activo (${secLeft}s) · P2P Star + Wi-Fi Direct"
                    }

                    // Mid-burst refresh pulse for Wi-Fi Direct peer discovery
                    if (secLeft == totalSeconds / 2) {
                        wifiDirectTransport.triggerDiscoveryPulseNow()
                    }

                    // If automatic burst restores a strong link early, stop scanning immediately to save battery
                    if (!isManual) {
                        val peersNow = _peers.value
                        val restoredStrong = peersNow.isNotEmpty() &&
                            peersNow.all { it.signalBars >= 3 && it.rttMs <= AUTO_TURBO_WEAK_RTT_MS }
                        if (restoredStrong) {
                            break
                        }
                    }
                    delay(1_000L)
                }
            } finally {
                _isAutoTurboScanning.value = false
                _autoTurboSecondsRemaining.value = 0
                manualBurstActive = false

                if (_isRadioActive.value) {
                    // Restore standard battery-friendly P2P_CLUSTER strategy after the 20s long-range sweep
                    if (currentNearbyStrategy != Strategy.P2P_CLUSTER) {
                        startNearbyAdvertisingAndDiscovery(Strategy.P2P_CLUSTER)
                    }
                    val peersNow = _peers.value
                    val hasStrongNonDirect = peersNow.any {
                        it.linkEngine != PeerLinkEngine.WIFI_DIRECT &&
                            it.signalBars >= 3 &&
                            it.rttMs <= AUTO_TURBO_WEAK_RTT_MS
                    }
                    // Stop Wi-Fi Direct peer discovery (keep active P2P tunnel only if it is our working link)
                    wifiDirectTransport.finishDiscoveryPulse(keepIfGroupConnected = !hasStrongNonDirect)
                }
            }
        }
    }

    private fun cancelAutoTurboBurst(keepConnectedDirectTunnel: Boolean) {
        autoTurboBurstJob?.cancel()
        autoTurboBurstJob = null
        manualBurstActive = false
        _isAutoTurboScanning.value = false
        _autoTurboSecondsRemaining.value = 0

        if (_isRadioActive.value && currentNearbyStrategy != Strategy.P2P_CLUSTER) {
            startNearbyAdvertisingAndDiscovery(Strategy.P2P_CLUSTER)
        }
        wifiDirectTransport.finishDiscoveryPulse(keepIfGroupConnected = keepConnectedDirectTunnel)
    }

    fun updateCallsign(newCallsign: String) {
        val cleanCallsign = sanitizeReadableAlias(newCallsign, localNodeId)
        val changed = localCallsign != cleanCallsign
        localCallsign = cleanCallsign
        if (!_isRadioActive.value) return

        // Broadcast updated readable DataStore alias immediately to all active peers
        broadcastPresencePacket(nearbyEndpointsOnly())

        // Refresh advertising endpoint name without dropping active connections so newly discovered peers get the latest alias
        if (changed && localNodeId.isNotBlank()) {
            val serviceId = buildServiceId(activeChannel)
            val endpointName = encodeEndpointName(alias = cleanCallsign, deviceId = localNodeId)
            val advertisingOptions = AdvertisingOptions.Builder()
                .setStrategy(currentNearbyStrategy)
                .build()
            runCatching { connectionsClient.stopAdvertising() }
            runCatching {
                connectionsClient.startAdvertising(
                    endpointName,
                    serviceId,
                    connectionLifecycleCallback,
                    advertisingOptions
                )
            }
        }
    }

    fun updateLocalPresence(zoneLabel: String, geoFix: GeoFix?, broadcastNow: Boolean = false) {
        localZoneLabel = zoneLabel
        localGeoFix = geoFix
        if (broadcastNow && _isRadioActive.value) {
            broadcastPresencePacket(nearbyEndpointsOnly())
        }
    }

    fun sendPingLocate(messageId: String, targetNodeId: String, flashEnabled: Boolean): Boolean {
        markMessageSeen(messageId)
        val targets = nearbyEndpointsOnly()
        if (targetNodeId.isBlank()) return false

        val json = JSONObject().apply {
            put("packetType", PACKET_PING_LOCATE)
            put("messageId", messageId)
            put("senderId", localNodeId)
            put("senderName", localCallsign)
            put("channel", activeChannel)
            put("targetId", targetNodeId)
            put("flashEnabled", flashEnabled)
            put("timestamp", System.currentTimeMillis())
            put("hops", 0)
            put("ttl", DEFAULT_MESH_TTL)
        }
        sendBytesToEndpoints(targets, json)
        lanNsdTransport.sendJsonToAll(json)
        wifiAwareTransport.sendJsonToAll(json)
        wifiDirectTransport.sendJsonToAll(json)
        return targets.isNotEmpty() ||
            lanNsdTransport.isActive.value ||
            wifiAwareTransport.isActive.value ||
            wifiDirectTransport.isGroupConnected.value
    }

    fun sendMapPin(pin: SharedMapPin): Boolean {
        markMessageSeen(pin.pinId)
        val targets = nearbyEndpointsOnly()

        val json = JSONObject().apply {
            put("packetType", PACKET_MEETING_PIN)
            put("type", PACKET_MEETING_PIN)
            put("messageId", pin.pinId)
            put("senderId", pin.senderId)
            put("senderName", pin.senderName)
            put("channel", pin.channel)
            put("label", pin.label)
            put("zoneLabel", pin.zoneLabel)
            put("lat", pin.latitude)
            put("lon", pin.longitude)
            put("timestamp", pin.timestamp)
            put("hops", 0)
            put("ttl", DEFAULT_MESH_TTL)
        }
        sendBytesToEndpoints(targets, json)
        lanNsdTransport.sendJsonToAll(json)
        wifiAwareTransport.sendJsonToAll(json)
        wifiDirectTransport.sendJsonToAll(json)
        return targets.isNotEmpty() || connectedMap.isNotEmpty() || wifiDirectTransport.isGroupConnected.value
    }

    private fun buildPresenceJson(): JSONObject {
        val fix = localGeoFix?.takeIf { it.isFresh() }
        return JSONObject().apply {
            put("packetType", PACKET_PRESENCE)
            put("senderId", localNodeId)
            put("senderName", localCallsign)
            put("channel", activeChannel)
            put("tcpPort", lanNsdTransport.getListeningPort())
            put("zoneLabel", localZoneLabel)
            put("hasGpsFix", fix != null)
            if (fix != null) {
                put("lat", fix.latitude)
                put("lon", fix.longitude)
                put("accuracy", fix.accuracyMeters.toDouble())
                put("gpsTime", fix.timestampMs)
            }
            put("timestamp", System.currentTimeMillis())
        }
    }

    private fun broadcastPresencePacket(endpoints: List<String>) {
        if (localNodeId.isBlank()) return
        val json = buildPresenceJson()
        if (endpoints.isNotEmpty()) {
            sendBytesToEndpoints(endpoints, json)
        }
        lanNsdTransport.sendJsonToAll(json)
        wifiAwareTransport.sendJsonToAll(json)
        wifiDirectTransport.sendJsonToAll(json)
    }

    fun stopRadio(disableTurboDirect: Boolean = true) {
        heartbeatJob?.cancel()
        heartbeatJob = null
        autoTurboMonitorJob?.cancel()
        autoTurboMonitorJob = null
        autoTurboBurstJob?.cancel()
        autoTurboBurstJob = null
        manualBurstActive = false
        currentNearbyStrategy = Strategy.P2P_CLUSTER
        _isAutoTurboScanning.value = false
        _autoTurboSecondsRemaining.value = 0
        _autoTurboStatusText.value = null
        retryJobs.values.forEach { it.cancel() }
        retryJobs.clear()
        lanNsdTransport.stop()
        wifiAwareTransport.stop()
        if (disableTurboDirect) {
            wifiDirectTransport.disableTurboRange()
        }
        releaseNearbyClientResources()
        connectedMap.clear()
        pendingEndpoints.clear()
        discoveredEndpoints.clear()
        connectingEndpoints.clear()
        pendingVoiceMeta.clear()
        pendingImageMeta.clear()
        incomingFilePayloads.clear()
        completedFilePayloadIds.clear()
        _peers.value = emptyList()
        _isRadioActive.value = false
    }

    fun hasActiveLinkForTarget(targetId: String?): Boolean {
        val currentPeers = _peers.value
        if (currentPeers.isEmpty()) return false
        return if (targetId.isNullOrBlank()) {
            true
        } else {
            currentPeers.any { it.nodeId == targetId }
        }
    }

    /**
     * Cleanly releases Nearby.getConnectionsClient advertising, discovery, and endpoint sessions
     * so Android immediately restores the phone's original Bluetooth device name.
     */
    fun releaseNearbyClientResources() {
        val client = Nearby.getConnectionsClient(context.applicationContext)
        runCatching { client.stopAdvertising() }
            .onFailure { Log.w(TAG, "Error en stopAdvertising(): ${it.message}") }
        runCatching { client.stopDiscovery() }
            .onFailure { Log.w(TAG, "Error en stopDiscovery(): ${it.message}") }
        runCatching { client.stopAllEndpoints() }
            .onFailure { Log.w(TAG, "Error en stopAllEndpoints(): ${it.message}") }
    }

    fun sendTextMessage(message: RadioMessage): Boolean {
        markMessageSeen(message.messageId)
        val targets = nearbyEndpointsOnly()

        val json = JSONObject().apply {
            put("packetType", PACKET_TEXT)
            put("messageId", message.messageId)
            put("senderId", message.senderId)
            put("senderName", message.senderName)
            put("channel", message.channel)
            put("targetId", message.targetId.orEmpty())
            put("targetName", message.targetName.orEmpty())
            put("text", message.text)
            put("timestamp", message.timestamp)
            put("hops", 0)
            put("ttl", DEFAULT_MESH_TTL)
        }
        sendBytesToEndpoints(targets, json)
        lanNsdTransport.sendJsonToAll(json)
        wifiAwareTransport.sendJsonToAll(json)
        wifiDirectTransport.sendJsonToAll(json)
        return targets.isNotEmpty() || connectedMap.isNotEmpty() || wifiDirectTransport.isGroupConnected.value
    }

    fun sendQuickAlert(message: RadioMessage): Boolean {
        markMessageSeen(message.messageId)
        val targets = nearbyEndpointsOnly()

        val json = JSONObject().apply {
            put("packetType", PACKET_ALERT)
            put("messageId", message.messageId)
            put("senderId", message.senderId)
            put("senderName", message.senderName)
            put("channel", message.channel)
            put("targetId", message.targetId.orEmpty())
            put("targetName", message.targetName.orEmpty())
            put("alertType", message.alertType?.wireKey ?: QuickAlertType.CAUTION.wireKey)
            put("text", message.text)
            put("timestamp", message.timestamp)
            put("hops", 0)
            put("ttl", DEFAULT_MESH_TTL)
        }
        sendBytesToEndpoints(targets, json)
        lanNsdTransport.sendJsonToAll(json)
        wifiAwareTransport.sendJsonToAll(json)
        wifiDirectTransport.sendJsonToAll(json)
        return targets.isNotEmpty() || connectedMap.isNotEmpty() || wifiDirectTransport.isGroupConnected.value
    }

    fun sendVoiceFile(message: RadioMessage, audioFile: File): Boolean {
        markMessageSeen(message.messageId)
        if (!audioFile.exists()) return false
        val targets = nearbyEndpointsOnly()
        val hasAnyPeer = targets.isNotEmpty() || connectedMap.isNotEmpty() || wifiDirectTransport.isGroupConnected.value

        scope.launch(Dispatchers.IO) {
            val audioBytes = runCatching { audioFile.readBytes() }.getOrNull() ?: return@launch
            if (audioBytes.isEmpty()) return@launch

            val baseMeta = JSONObject().apply {
                put("packetType", PACKET_VOICE_PTT)
                put("type", PACKET_VOICE_PTT)
                put("messageId", message.messageId)
                put("senderId", message.senderId)
                put("senderName", message.senderName)
                put("channel", message.channel)
                put("targetId", message.targetId.orEmpty())
                put("targetName", message.targetName.orEmpty())
                put("durationMs", message.durationMs)
                put("timestamp", message.timestamp)
                put("hops", 0)
                put("ttl", DEFAULT_MESH_TTL)
            }
            val voicePttJson = PacketFrameCodec.buildInlineVoiceJson(baseMeta, audioBytes)

            // Instant newline-delimited JSON with immediate flush() over all active TCP links
            lanNsdTransport.sendJsonToAll(voicePttJson)
            wifiAwareTransport.sendJsonToAll(voicePttJson)
            wifiDirectTransport.sendJsonToAll(voicePttJson)

            // For Nearby Connections: prefer instant Payload.fromBytes for short PTT clips (< 60 KB & within 32 KB Nearby limit)
            if (targets.isNotEmpty()) {
                val jsonBytes = voicePttJson.toString().toByteArray(StandardCharsets.UTF_8)
                if (audioBytes.size < INLINE_VOICE_MAX_BYTES && jsonBytes.size <= NEARBY_SAFE_BYTES_PAYLOAD_LIMIT) {
                    sendRawBytesToEndpoints(targets, jsonBytes)
                } else {
                    sendVoiceToEndpoints(
                        endpoints = targets,
                        messageId = message.messageId,
                        senderId = message.senderId,
                        senderName = message.senderName,
                        channel = message.channel,
                        targetId = message.targetId,
                        targetName = message.targetName,
                        durationMs = message.durationMs,
                        timestamp = message.timestamp,
                        hops = 0,
                        ttl = DEFAULT_MESH_TTL,
                        audioFile = audioFile
                    )
                }
            }
        }
        return hasAnyPeer
    }

    private fun sendVoiceToEndpoints(
        endpoints: List<String>,
        messageId: String,
        senderId: String,
        senderName: String,
        channel: Int,
        targetId: String?,
        targetName: String?,
        durationMs: Long,
        timestamp: Long,
        hops: Int,
        ttl: Int,
        audioFile: File
    ): Boolean {
        if (endpoints.isEmpty() || !audioFile.exists()) return false
        return runCatching {
            val filePayload = Payload.fromFile(audioFile)
            val metaJson = JSONObject().apply {
                put("packetType", PACKET_VOICE_META)
                put("filePayloadId", filePayload.id)
                put("messageId", messageId)
                put("senderId", senderId)
                put("senderName", senderName)
                put("channel", channel)
                put("targetId", targetId.orEmpty())
                put("targetName", targetName.orEmpty())
                put("durationMs", durationMs)
                put("timestamp", timestamp)
                put("hops", hops)
                put("ttl", ttl)
            }
            sendBytesToEndpoints(endpoints, metaJson)
            connectionsClient.sendPayload(endpoints, filePayload)
            true
        }.getOrElse { e ->
            Log.e(TAG, "Error enviando archivo de voz: ${e.message}")
            false
        }
    }

    fun sendImageFile(message: RadioMessage, imageFile: File): Boolean {
        markMessageSeen(message.messageId)
        if (!imageFile.exists()) return false
        val targets = nearbyEndpointsOnly()
        val hasAnyPeer = targets.isNotEmpty() || connectedMap.isNotEmpty() || wifiDirectTransport.isGroupConnected.value

        scope.launch(Dispatchers.IO) {
            val imageBytes = runCatching { imageFile.readBytes() }.getOrNull() ?: return@launch
            if (imageBytes.isEmpty()) return@launch

            val baseMeta = JSONObject().apply {
                put("packetType", PACKET_IMAGE_INLINE)
                put("type", PACKET_IMAGE_INLINE)
                put("messageId", message.messageId)
                put("senderId", message.senderId)
                put("senderName", message.senderName)
                put("channel", message.channel)
                put("targetId", message.targetId.orEmpty())
                put("targetName", message.targetName.orEmpty())
                put("caption", message.text)
                put("sizeBytes", imageBytes.size)
                put("timestamp", message.timestamp)
                put("hops", 0)
                put("ttl", DEFAULT_MESH_TTL)
            }
            val inlineImageJson = PacketFrameCodec.buildInlineImageJson(baseMeta, imageBytes)

            lanNsdTransport.sendJsonToAll(inlineImageJson)
            wifiAwareTransport.sendJsonToAll(inlineImageJson)
            wifiDirectTransport.sendJsonToAll(inlineImageJson)

            if (targets.isNotEmpty()) {
                val jsonBytes = inlineImageJson.toString().toByteArray(StandardCharsets.UTF_8)
                if (jsonBytes.size <= NEARBY_SAFE_BYTES_PAYLOAD_LIMIT) {
                    sendRawBytesToEndpoints(targets, jsonBytes)
                } else {
                    sendImageToEndpoints(
                        endpoints = targets,
                        messageId = message.messageId,
                        senderId = message.senderId,
                        senderName = message.senderName,
                        channel = message.channel,
                        targetId = message.targetId,
                        targetName = message.targetName,
                        caption = message.text,
                        sizeBytes = imageBytes.size.toLong(),
                        timestamp = message.timestamp,
                        hops = 0,
                        ttl = DEFAULT_MESH_TTL,
                        imageFile = imageFile
                    )
                }
            }
        }
        return hasAnyPeer
    }

    private fun sendImageToEndpoints(
        endpoints: List<String>,
        messageId: String,
        senderId: String,
        senderName: String,
        channel: Int,
        targetId: String?,
        targetName: String?,
        caption: String,
        sizeBytes: Long,
        timestamp: Long,
        hops: Int,
        ttl: Int,
        imageFile: File
    ): Boolean {
        if (endpoints.isEmpty() || !imageFile.exists()) return false
        return runCatching {
            val filePayload = Payload.fromFile(imageFile)
            val metaJson = JSONObject().apply {
                put("packetType", PACKET_IMAGE_META)
                put("filePayloadId", filePayload.id)
                put("messageId", messageId)
                put("senderId", senderId)
                put("senderName", senderName)
                put("channel", channel)
                put("targetId", targetId.orEmpty())
                put("targetName", targetName.orEmpty())
                put("caption", caption)
                put("sizeBytes", sizeBytes)
                put("timestamp", timestamp)
                put("hops", hops)
                put("ttl", ttl)
            }
            sendBytesToEndpoints(endpoints, metaJson)
            connectionsClient.sendPayload(endpoints, filePayload)
            true
        }.getOrElse { e ->
            Log.e(TAG, "Error enviando imagen ligera: ${e.message}")
            false
        }
    }

    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (connectedMap.containsKey(endpointId)) return
            discoveredEndpoints[endpointId] = info.endpointName
            pendingEndpoints[endpointId] = info.endpointName

            // Deterministic tie-breaker to prevent simultaneous requestConnection collisions:
            // Only the device with the lexicographically smaller ID initiates immediately,
            // while the peer accepts automatically in onConnectionInitiated().
            val (remoteCompareId, _) = decodeEndpointName(info.endpointName, endpointId)
            val myCompareId = localNodeId.ifBlank { encodeEndpointName(alias = localCallsign, deviceId = localNodeId) }
            val shouldInitiate = myCompareId < remoteCompareId

            if (shouldInitiate) {
                requestConnectionWithRetry(endpointId, info.endpointName, attempt = 1)
            } else {
                // Passive side waits for incoming onConnectionInitiated; if asymmetric discovery
                // prevents remote from initiating within 6s, initiate safely as fallback.
                scheduleConnectionRetry(
                    endpointId = endpointId,
                    remoteEndpointName = info.endpointName,
                    delayMs = PASSIVE_FALLBACK_DELAY_MS,
                    nextAttempt = 1
                )
            }
        }

        override fun onEndpointLost(endpointId: String) {
            discoveredEndpoints.remove(endpointId)
            pendingEndpoints.remove(endpointId)
            connectingEndpoints.remove(endpointId)
            retryJobs.remove(endpointId)?.cancel()
        }
    }

    private fun requestConnectionWithRetry(
        endpointId: String,
        remoteEndpointName: String,
        attempt: Int
    ) {
        if (!_isRadioActive.value || connectedMap.containsKey(endpointId) || connectingEndpoints.contains(endpointId)) {
            return
        }
        retryJobs.remove(endpointId)?.cancel()
        pendingEndpoints[endpointId] = remoteEndpointName
        connectingEndpoints.add(endpointId)

        val localEndpointName = encodeEndpointName(alias = localCallsign, deviceId = localNodeId)
        connectionsClient.requestConnection(
            localEndpointName,
            endpointId,
            connectionLifecycleCallback
        ).addOnFailureListener { e ->
            Log.d(TAG, "requestConnection falló para $endpointId (intento $attempt): ${e.message}")
            connectingEndpoints.remove(endpointId)
            if (attempt < MAX_CONNECT_RETRIES && discoveredEndpoints.containsKey(endpointId)) {
                scheduleConnectionRetry(
                    endpointId = endpointId,
                    remoteEndpointName = remoteEndpointName,
                    delayMs = CONNECTION_RETRY_DELAY_MS,
                    nextAttempt = attempt + 1
                )
            }
        }
    }

    private fun scheduleConnectionRetry(
        endpointId: String,
        remoteEndpointName: String,
        delayMs: Long,
        nextAttempt: Int
    ) {
        retryJobs.remove(endpointId)?.cancel()
        retryJobs[endpointId] = scope.launch {
            delay(delayMs)
            if (!isActive || !_isRadioActive.value) return@launch
            if (connectedMap.containsKey(endpointId) || connectingEndpoints.contains(endpointId)) return@launch
            if (!discoveredEndpoints.containsKey(endpointId)) return@launch
            requestConnectionWithRetry(endpointId, remoteEndpointName, nextAttempt)
        }
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, connectionInfo: ConnectionInfo) {
            retryJobs.remove(endpointId)?.cancel()
            pendingEndpoints[endpointId] = connectionInfo.endpointName
            connectionsClient.acceptConnection(endpointId, payloadCallback)
                .addOnFailureListener { e ->
                    Log.d(TAG, "acceptConnection falló para $endpointId: ${e.message}")
                    connectingEndpoints.remove(endpointId)
                }
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            connectingEndpoints.remove(endpointId)
            if (result.status.statusCode == ConnectionsStatusCodes.STATUS_OK) {
                retryJobs.remove(endpointId)?.cancel()
                val rawName = pendingEndpoints.remove(endpointId)
                    ?: discoveredEndpoints[endpointId]
                    ?: "Radio|$endpointId"
                val (peerNodeId, peerCallsign) = decodeEndpointName(rawName, endpointId)
                val peer = ConnectedPeer(
                    endpointId = endpointId,
                    nodeId = peerNodeId,
                    callsign = peerCallsign,
                    channel = activeChannel,
                    signalBars = 3,
                    rttMs = 35L,
                    isHighBandwidth = false,
                    linkEngine = PeerLinkEngine.MESH_BT,
                    lastSeenMs = System.currentTimeMillis()
                )
                connectedMap[endpointId] = peer
                publishPeers()

                // Exchange full presence (identity + floor/zone + offline GPS fix)
                broadcastPresencePacket(listOf(endpointId))
            } else {
                val remoteName = pendingEndpoints.remove(endpointId) ?: discoveredEndpoints[endpointId]
                if (remoteName != null && discoveredEndpoints.containsKey(endpointId)) {
                    val (remoteCompareId, _) = decodeEndpointName(remoteName, endpointId)
                    if (localNodeId < remoteCompareId) {
                        scheduleConnectionRetry(
                            endpointId = endpointId,
                            remoteEndpointName = remoteName,
                            delayMs = CONNECTION_RETRY_DELAY_MS,
                            nextAttempt = 2
                        )
                    }
                }
            }
        }

        override fun onBandwidthChanged(endpointId: String, bandwidthInfo: BandwidthInfo) {
            val existing = connectedMap[endpointId] ?: return
            val isHigh = bandwidthInfo.quality == BandwidthInfo.Quality.HIGH
            val updatedBars = when (bandwidthInfo.quality) {
                BandwidthInfo.Quality.HIGH -> 4
                BandwidthInfo.Quality.MEDIUM -> 3
                BandwidthInfo.Quality.LOW -> 2
                else -> existing.signalBars
            }
            connectedMap[endpointId] = existing.copy(
                signalBars = updatedBars,
                isHighBandwidth = isHigh,
                lastSeenMs = System.currentTimeMillis()
            )
            publishPeers()
        }

        override fun onDisconnected(endpointId: String) {
            connectedMap.remove(endpointId)
            pendingEndpoints.remove(endpointId)
            connectingEndpoints.remove(endpointId)
            retryJobs.remove(endpointId)?.cancel()
            publishPeers()
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            when (payload.type) {
                Payload.Type.BYTES -> {
                    val raw = payload.asBytes()?.toString(StandardCharsets.UTF_8) ?: return
                    scope.launch {
                        handleBytesPacket(endpointId, raw)
                    }
                }
                Payload.Type.FILE -> {
                    incomingFilePayloads[payload.id] = endpointId to payload
                }
                else -> Unit
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (update.status == PayloadTransferUpdate.Status.SUCCESS &&
                incomingFilePayloads.containsKey(update.payloadId)
            ) {
                completedFilePayloadIds[update.payloadId] = true
                scope.launch {
                    tryAssembleVoiceMessage(update.payloadId)
                    tryAssembleImageMessage(update.payloadId)
                }
            } else if (update.status == PayloadTransferUpdate.Status.FAILURE ||
                update.status == PayloadTransferUpdate.Status.CANCELED
            ) {
                incomingFilePayloads.remove(update.payloadId)
                pendingVoiceMeta.remove(update.payloadId)
                pendingImageMeta.remove(update.payloadId)
                completedFilePayloadIds.remove(update.payloadId)
            }
        }
    }

    private suspend fun handleBytesPacket(fromEndpointId: String, rawJson: String) {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
        val packetType = obj.optString("packetType").ifBlank { obj.optString("type") }

        when (packetType) {
            PACKET_HELLO, PACKET_PRESENCE -> {
                val peerNodeId = obj.optString("senderId")
                val rawPeerName = obj.optString("senderName")
                val peerName = sanitizeReadableAlias(rawPeerName, peerNodeId)
                val peerChannel = obj.optInt("channel", activeChannel)
                val peerZone = obj.optString("zoneLabel", "")
                val hasFix = obj.optBoolean("hasGpsFix", false)
                val lat = if (hasFix && obj.has("lat")) obj.optDouble("lat") else null
                val lon = if (hasFix && obj.has("lon")) obj.optDouble("lon") else null
                val accuracy = if (hasFix && obj.has("accuracy")) obj.optDouble("accuracy").toFloat() else null
                val gpsTime = if (hasFix) obj.optLong("gpsTime", System.currentTimeMillis()) else 0L

                val resolvedEngine = resolveLinkEngine(fromEndpointId)
                val existing = connectedMap[fromEndpointId]
                if (existing != null) {
                    val resolvedCallsign = if (rawPeerName.isNotBlank() && !isGenericFallbackAlias(peerName)) {
                        peerName
                    } else {
                        existing.callsign
                    }
                    val refreshedBars = if (isDirectSocketTransportId(fromEndpointId)) 4 else existing.signalBars
                    connectedMap[fromEndpointId] = existing.copy(
                        nodeId = peerNodeId.ifBlank { existing.nodeId },
                        callsign = resolvedCallsign,
                        channel = peerChannel,
                        signalBars = refreshedBars,
                        linkEngine = resolvedEngine,
                        zoneLabel = if (obj.has("zoneLabel")) peerZone else existing.zoneLabel,
                        latitude = if (hasFix) lat else null,
                        longitude = if (hasFix) lon else null,
                        gpsAccuracyMeters = if (hasFix) accuracy else null,
                        gpsTimestampMs = if (hasFix) gpsTime else 0L,
                        lastSeenMs = System.currentTimeMillis()
                    )
                    publishPeers()
                } else if (peerNodeId.isNotBlank() && peerNodeId != localNodeId && peerChannel == activeChannel) {
                    // Register peer discovered over Wi-Fi LAN (NSD/UDP/TCP), Wi-Fi Direct, or Wi-Fi Aware
                    connectedMap[fromEndpointId] = ConnectedPeer(
                        endpointId = fromEndpointId,
                        nodeId = peerNodeId,
                        callsign = peerName,
                        channel = peerChannel,
                        signalBars = 4,
                        rttMs = 18L,
                        isHighBandwidth = true,
                        linkEngine = resolvedEngine,
                        lastSeenMs = System.currentTimeMillis(),
                        zoneLabel = peerZone,
                        latitude = if (hasFix) lat else null,
                        longitude = if (hasFix) lon else null,
                        gpsAccuracyMeters = if (hasFix) accuracy else null,
                        gpsTimestampMs = if (hasFix) gpsTime else 0L
                    )
                    publishPeers()
                }
            }

            PACKET_PING -> {
                if (!isDirectSocketTransportId(fromEndpointId)) {
                    val sentAt = obj.optLong("sentAt", System.currentTimeMillis())
                    val pong = JSONObject().apply {
                        put("packetType", PACKET_PONG)
                        put("sentAt", sentAt)
                    }
                    sendBytesToEndpoints(listOf(fromEndpointId), pong)
                }
            }

            PACKET_PONG -> {
                val sentAt = obj.optLong("sentAt", 0L)
                if (sentAt > 0L) {
                    val rtt = (System.currentTimeMillis() - sentAt).coerceIn(1L, 5000L)
                    val existing = connectedMap[fromEndpointId]
                    if (existing != null) {
                        val barsFromRtt = when {
                            rtt < 60L -> 4
                            rtt < 140L -> 3
                            rtt < 280L -> 2
                            else -> 1
                        }
                        val combinedBars = if (existing.isHighBandwidth) {
                            maxOf(barsFromRtt, 3)
                        } else {
                            barsFromRtt
                        }
                        connectedMap[fromEndpointId] = existing.copy(
                            signalBars = combinedBars,
                            rttMs = rtt,
                            lastSeenMs = System.currentTimeMillis()
                        )
                        publishPeers()
                    }
                }
            }

            PACKET_TEXT, PACKET_ALERT -> {
                handleTextOrAlertPacket(fromEndpointId, packetType, obj)
            }

            PACKET_VOICE_META -> {
                val senderId = obj.optString("senderId")
                val meta = VoiceMetaPacket(
                    filePayloadId = obj.optLong("filePayloadId", -1L),
                    messageId = obj.optString("messageId"),
                    senderId = senderId,
                    senderName = resolveSenderAlias(senderId, obj.optString("senderName", "")),
                    channel = obj.optInt("channel", activeChannel),
                    targetId = obj.optString("targetId").takeIf { it.isNotBlank() },
                    targetName = obj.optString("targetName").takeIf { it.isNotBlank() },
                    durationMs = obj.optLong("durationMs", 0L),
                    timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                    hops = obj.optInt("hops", 0),
                    ttl = obj.optInt("ttl", DEFAULT_MESH_TTL),
                    fromEndpointId = fromEndpointId
                )
                if (meta.filePayloadId != -1L && meta.messageId.isNotBlank()) {
                    pendingVoiceMeta[meta.filePayloadId] = meta
                    tryAssembleVoiceMessage(meta.filePayloadId)
                }
            }

            PACKET_IMAGE_META -> {
                val senderId = obj.optString("senderId")
                val meta = ImageMetaPacket(
                    filePayloadId = obj.optLong("filePayloadId", -1L),
                    messageId = obj.optString("messageId"),
                    senderId = senderId,
                    senderName = resolveSenderAlias(senderId, obj.optString("senderName", "")),
                    channel = obj.optInt("channel", activeChannel),
                    targetId = obj.optString("targetId").takeIf { it.isNotBlank() },
                    targetName = obj.optString("targetName").takeIf { it.isNotBlank() },
                    caption = obj.optString("caption", ""),
                    sizeBytes = obj.optLong("sizeBytes", 0L),
                    timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                    hops = obj.optInt("hops", 0),
                    ttl = obj.optInt("ttl", DEFAULT_MESH_TTL),
                    fromEndpointId = fromEndpointId
                )
                if (meta.filePayloadId != -1L && meta.messageId.isNotBlank()) {
                    pendingImageMeta[meta.filePayloadId] = meta
                    tryAssembleImageMessage(meta.filePayloadId)
                }
            }

            PACKET_VOICE_PTT -> {
                handleInlineVoicePacket(fromEndpointId, obj)
            }

            PACKET_IMAGE_INLINE -> {
                handleInlineImagePacket(fromEndpointId, obj)
            }

            PACKET_ACK -> {
                handleAckPacket(fromEndpointId, obj)
            }

            PACKET_PING_LOCATE -> {
                handlePingLocatePacket(fromEndpointId, obj)
            }

            PACKET_MEETING_PIN, PACKET_PIN_MAP -> {
                handlePinMapPacket(fromEndpointId, obj)
            }
        }
    }

    private suspend fun handleInlineVoicePacket(fromEndpointId: String, obj: JSONObject) {
        val messageId = obj.optString("messageId")
        val channel = obj.optInt("channel", activeChannel)
        val audioBase64 = obj.optString("audioBase64")
        if (messageId.isBlank() || audioBase64.isBlank() || channel != activeChannel) return
        if (!markMessageSeen(messageId)) return

        val audioBytes = runCatching { Base64.decode(audioBase64, Base64.DEFAULT) }.getOrNull()
        if (audioBytes == null || audioBytes.isEmpty()) return

        // Write decoded PTT audio bytes directly into cacheDir for instantaneous MediaPlayer playback
        val tempAudioFile = File(context.cacheDir, "ptt_rx_${messageId.take(12)}.m4a")
        val written = runCatching {
            FileOutputStream(tempAudioFile).use { it.write(audioBytes) }
            tempAudioFile.length() > 0L
        }.getOrDefault(false)
        if (!written) return

        val senderId = obj.optString("senderId")
        val senderName = resolveSenderAlias(senderId, obj.optString("senderName", ""))
        val targetId = obj.optString("targetId").takeIf { it.isNotBlank() }
        val targetName = obj.optString("targetName").takeIf { it.isNotBlank() }
        val durationMs = obj.optLong("durationMs", 0L)
        val timestamp = obj.optLong("timestamp", System.currentTimeMillis())
        val hops = obj.optInt("hops", 0)
        val ttl = obj.optInt("ttl", 0)

        // Relay across other transports if TTL allows
        if (ttl > 0) {
            val relayObj = JSONObject(obj.toString()).apply {
                put("hops", hops + 1)
                put("ttl", ttl - 1)
            }
            lanNsdTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
            wifiAwareTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
            wifiDirectTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)

            val otherNearby = nearbyEndpointsOnly().filter { it != fromEndpointId }
            if (otherNearby.isNotEmpty()) {
                val relayBytes = relayObj.toString().toByteArray(StandardCharsets.UTF_8)
                val relayed = if (audioBytes.size < INLINE_VOICE_MAX_BYTES &&
                    relayBytes.size <= NEARBY_SAFE_BYTES_PAYLOAD_LIMIT
                ) {
                    sendRawBytesToEndpoints(otherNearby, relayBytes)
                    true
                } else {
                    sendVoiceToEndpoints(
                        endpoints = otherNearby,
                        messageId = messageId,
                        senderId = senderId,
                        senderName = senderName,
                        channel = channel,
                        targetId = targetId,
                        targetName = targetName,
                        durationMs = durationMs,
                        timestamp = timestamp,
                        hops = hops + 1,
                        ttl = ttl - 1,
                        audioFile = tempAudioFile
                    )
                }
                if (relayed) {
                    _events.emit(MeshEvent.MessageRelayed(messageId, hops + 1))
                }
            }
        }

        deliverLocalVoiceMessage(
            messageId = messageId,
            senderId = senderId,
            senderName = senderName,
            channel = channel,
            targetId = targetId,
            targetName = targetName,
            durationMs = durationMs,
            timestamp = timestamp,
            hops = hops,
            fromEndpointId = fromEndpointId,
            savedFile = tempAudioFile
        )
    }

    private suspend fun handleInlineImagePacket(fromEndpointId: String, obj: JSONObject) {
        val messageId = obj.optString("messageId")
        val channel = obj.optInt("channel", activeChannel)
        val imageBase64 = obj.optString("imageBase64")
        if (messageId.isBlank() || imageBase64.isBlank() || channel != activeChannel) return
        if (!markMessageSeen(messageId)) return

        val imageBytes = runCatching { Base64.decode(imageBase64, Base64.DEFAULT) }.getOrNull()
        if (imageBytes == null || imageBytes.isEmpty()) return

        if (!chatImagesDir.exists()) chatImagesDir.mkdirs()
        val destFile = File(chatImagesDir, "rx_img_${messageId.take(12)}.jpg")
        val written = runCatching {
            FileOutputStream(destFile).use { it.write(imageBytes) }
            destFile.length() > 0L
        }.getOrDefault(false)
        if (!written) return

        val senderId = obj.optString("senderId")
        val senderName = resolveSenderAlias(senderId, obj.optString("senderName", ""))
        val targetId = obj.optString("targetId").takeIf { it.isNotBlank() }
        val targetName = obj.optString("targetName").takeIf { it.isNotBlank() }
        val caption = obj.optString("caption", "")
        val timestamp = obj.optLong("timestamp", System.currentTimeMillis())
        val hops = obj.optInt("hops", 0)
        val ttl = obj.optInt("ttl", 0)

        if (ttl > 0) {
            val relayObj = JSONObject(obj.toString()).apply {
                put("hops", hops + 1)
                put("ttl", ttl - 1)
            }
            lanNsdTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
            wifiAwareTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
            wifiDirectTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)

            val otherNearby = nearbyEndpointsOnly().filter { it != fromEndpointId }
            if (otherNearby.isNotEmpty()) {
                val relayBytes = relayObj.toString().toByteArray(StandardCharsets.UTF_8)
                val relayed = if (relayBytes.size <= NEARBY_SAFE_BYTES_PAYLOAD_LIMIT) {
                    sendRawBytesToEndpoints(otherNearby, relayBytes)
                    true
                } else {
                    sendImageToEndpoints(
                        endpoints = otherNearby,
                        messageId = messageId,
                        senderId = senderId,
                        senderName = senderName,
                        channel = channel,
                        targetId = targetId,
                        targetName = targetName,
                        caption = caption,
                        sizeBytes = destFile.length(),
                        timestamp = timestamp,
                        hops = hops + 1,
                        ttl = ttl - 1,
                        imageFile = destFile
                    )
                }
                if (relayed) {
                    _events.emit(MeshEvent.MessageRelayed(messageId, hops + 1))
                }
            }
        }

        deliverLocalImageMessage(
            messageId = messageId,
            senderId = senderId,
            senderName = senderName,
            channel = channel,
            targetId = targetId,
            targetName = targetName,
            caption = caption,
            timestamp = timestamp,
            hops = hops,
            fromEndpointId = fromEndpointId,
            savedFile = destFile
        )
    }

    private suspend fun handlePinMapPacket(fromEndpointId: String, obj: JSONObject) {
        val pinId = obj.optString("messageId")
        if (pinId.isBlank() || !markMessageSeen(pinId)) return

        val senderId = obj.optString("senderId")
        val senderName = resolveSenderAlias(senderId, obj.optString("senderName", ""))
        val channel = obj.optInt("channel", activeChannel)
        val label = obj.optString("label", "Punto de Reunión").ifBlank { "Punto de Reunión" }
        val zoneLabel = obj.optString("zoneLabel", "").trim()
        val lat = obj.optDouble("lat", Double.NaN)
        val lon = obj.optDouble("lon", Double.NaN)
        val timestamp = obj.optLong("timestamp", System.currentTimeMillis())
        val hops = obj.optInt("hops", 0)
        val ttl = obj.optInt("ttl", 0)

        if (channel != activeChannel || lat.isNaN() || lon.isNaN()) return

        // Relay once across all transports in Mesh
        val otherNearby = nearbyEndpointsOnly().filter { it != fromEndpointId }
        if (ttl > 0 && (otherNearby.isNotEmpty() || lanNsdTransport.isActive.value || wifiAwareTransport.isActive.value || wifiDirectTransport.isGroupConnected.value)) {
            val relayObj = JSONObject(obj.toString()).apply {
                put("hops", hops + 1)
                put("ttl", ttl - 1)
            }
            if (otherNearby.isNotEmpty()) {
                sendBytesToEndpoints(otherNearby, relayObj)
            }
            lanNsdTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
            wifiAwareTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
            wifiDirectTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
            if (otherNearby.isNotEmpty()) {
                _events.emit(MeshEvent.MessageRelayed(pinId, hops + 1))
            }
        }

        if (senderId == localNodeId) return

        val pin = SharedMapPin(
            pinId = pinId,
            senderId = senderId,
            senderName = senderName,
            channel = channel,
            label = label,
            zoneLabel = zoneLabel,
            latitude = lat,
            longitude = lon,
            timestamp = timestamp,
            hopCount = hops
        )
        _events.emit(MeshEvent.MapPinReceived(pin))
        sendDeliveryAck(pinId, senderId, fromEndpointId)
    }

    private suspend fun handlePingLocatePacket(fromEndpointId: String, obj: JSONObject) {
        val messageId = obj.optString("messageId")
        if (messageId.isBlank() || !markMessageSeen(messageId)) return

        val senderId = obj.optString("senderId")
        val senderName = resolveSenderAlias(senderId, obj.optString("senderName", ""))
        val channel = obj.optInt("channel", activeChannel)
        val targetId = obj.optString("targetId")
        val flashEnabled = obj.optBoolean("flashEnabled", true)
        val hops = obj.optInt("hops", 0)
        val ttl = obj.optInt("ttl", 0)

        if (channel != activeChannel) return

        // Relay once via Mesh if intermediate node
        val otherNearby = nearbyEndpointsOnly().filter { it != fromEndpointId }
        if (ttl > 0 && targetId != localNodeId && (otherNearby.isNotEmpty() || lanNsdTransport.isActive.value || wifiAwareTransport.isActive.value || wifiDirectTransport.isGroupConnected.value)) {
            val relayObj = JSONObject(obj.toString()).apply {
                put("hops", hops + 1)
                put("ttl", ttl - 1)
            }
            if (otherNearby.isNotEmpty()) {
                sendBytesToEndpoints(otherNearby, relayObj)
                _events.emit(MeshEvent.MessageRelayed(messageId, hops + 1))
            }
            lanNsdTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
            wifiAwareTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
            wifiDirectTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
        }

        if (targetId == localNodeId && senderId != localNodeId) {
            _events.emit(
                MeshEvent.LocateBeaconReceived(
                    messageId = messageId,
                    senderId = senderId,
                    senderName = senderName,
                    flashEnabled = flashEnabled
                )
            )
            sendDeliveryAck(messageId, senderId, fromEndpointId)
        }
    }

    private suspend fun handleTextOrAlertPacket(
        fromEndpointId: String,
        packetType: String,
        obj: JSONObject
    ) {
        val messageId = obj.optString("messageId")
        if (messageId.isBlank() || !markMessageSeen(messageId)) {
            return // Duplicate message already processed or relayed
        }

        val senderId = obj.optString("senderId")
        val senderName = resolveSenderAlias(senderId, obj.optString("senderName", ""))
        val channel = obj.optInt("channel", activeChannel)
        val targetId = obj.optString("targetId").takeIf { it.isNotBlank() }
        val targetName = obj.optString("targetName").takeIf { it.isNotBlank() }
        val text = obj.optString("text")
        val timestamp = obj.optLong("timestamp", System.currentTimeMillis())
        val hops = obj.optInt("hops", 0)
        val ttl = obj.optInt("ttl", 0)

        if (channel != activeChannel) return

        // Relay once to other connected neighbors across all transports if TTL allows
        val otherNearby = nearbyEndpointsOnly().filter { it != fromEndpointId }
        if (ttl > 0 && (otherNearby.isNotEmpty() || lanNsdTransport.isActive.value || wifiAwareTransport.isActive.value || wifiDirectTransport.isGroupConnected.value)) {
            val relayObj = JSONObject(obj.toString()).apply {
                put("hops", hops + 1)
                put("ttl", ttl - 1)
            }
            if (otherNearby.isNotEmpty()) {
                sendBytesToEndpoints(otherNearby, relayObj)
            }
            lanNsdTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
            wifiAwareTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
            wifiDirectTransport.sendJsonToAll(relayObj, excludeTransportId = fromEndpointId)
            if (otherNearby.isNotEmpty()) {
                _events.emit(MeshEvent.MessageRelayed(messageId, hops + 1))
            }
        }

        // Only deliver to local user if broadcast OR specifically addressed to this node
        val isForMe = targetId == null || targetId == localNodeId
        if (!isForMe || senderId == localNodeId) return

        val msgType = if (packetType == PACKET_ALERT) MessageType.ALERT else MessageType.TEXT
        val alertType = if (msgType == MessageType.ALERT) {
            QuickAlertType.fromWireKey(obj.optString("alertType"))
        } else {
            null
        }

        val incoming = RadioMessage(
            messageId = messageId,
            senderId = senderId,
            senderName = senderName,
            channel = channel,
            targetId = targetId,
            targetName = targetName,
            type = msgType,
            text = text,
            alertType = alertType,
            timestamp = timestamp,
            hopCount = hops,
            isFromMe = false,
            deliveryStatus = DeliveryStatus.DELIVERED
        )

        _events.emit(MeshEvent.IncomingMessage(incoming, shouldAutoPlay = false))
        sendDeliveryAck(messageId = messageId, originalSenderId = senderId, preferredEndpoint = fromEndpointId)
    }

    private suspend fun tryAssembleVoiceMessage(filePayloadId: Long) {
        val meta = pendingVoiceMeta[filePayloadId] ?: return
        if (completedFilePayloadIds[filePayloadId] != true) return
        val fileEntry = incomingFilePayloads.remove(filePayloadId) ?: return
        pendingVoiceMeta.remove(filePayloadId)
        completedFilePayloadIds.remove(filePayloadId)

        if (!markMessageSeen(meta.messageId)) return
        if (meta.channel != activeChannel) return

        val savedFile = copyPayloadToVoiceFile(fileEntry.second, meta.messageId) ?: return

        // Mesh relay voice clip once to all other connected neighbors
        val otherNearby = nearbyEndpointsOnly().filter { it != meta.fromEndpointId }
        if (meta.ttl > 0) {
            val relayMeta = JSONObject().apply {
                put("packetType", PACKET_VOICE_META)
                put("messageId", meta.messageId)
                put("senderId", meta.senderId)
                put("senderName", meta.senderName)
                put("channel", meta.channel)
                put("targetId", meta.targetId.orEmpty())
                put("targetName", meta.targetName.orEmpty())
                put("durationMs", meta.durationMs)
                put("timestamp", meta.timestamp)
                put("hops", meta.hops + 1)
                put("ttl", meta.ttl - 1)
            }
            lanNsdTransport.sendVoiceToAll(relayMeta, savedFile, excludeTransportId = meta.fromEndpointId)
            wifiAwareTransport.sendVoiceToAll(relayMeta, savedFile, excludeTransportId = meta.fromEndpointId)
            wifiDirectTransport.sendVoiceToAll(relayMeta, savedFile, excludeTransportId = meta.fromEndpointId)

            if (otherNearby.isNotEmpty()) {
                val relayed = sendVoiceToEndpoints(
                    endpoints = otherNearby,
                    messageId = meta.messageId,
                    senderId = meta.senderId,
                    senderName = meta.senderName,
                    channel = meta.channel,
                    targetId = meta.targetId,
                    targetName = meta.targetName,
                    durationMs = meta.durationMs,
                    timestamp = meta.timestamp,
                    hops = meta.hops + 1,
                    ttl = meta.ttl - 1,
                    audioFile = savedFile
                )
                if (relayed) {
                    _events.emit(MeshEvent.MessageRelayed(meta.messageId, meta.hops + 1))
                }
            }
        }

        deliverLocalVoiceMessage(
            messageId = meta.messageId,
            senderId = meta.senderId,
            senderName = meta.senderName,
            channel = meta.channel,
            targetId = meta.targetId,
            targetName = meta.targetName,
            durationMs = meta.durationMs,
            timestamp = meta.timestamp,
            hops = meta.hops,
            fromEndpointId = meta.fromEndpointId,
            savedFile = savedFile
        )
    }

    private suspend fun handleDirectSocketVoicePacket(
        fromTransportId: String,
        metaJson: JSONObject,
        savedFile: File
    ) {
        val messageId = metaJson.optString("messageId")
        val channel = metaJson.optInt("channel", activeChannel)
        if (messageId.isBlank() || channel != activeChannel) return
        // Unified messageId deduplication filter across Nearby, Wi-Fi LAN, and Wi-Fi Aware
        if (!markMessageSeen(messageId)) return

        val senderId = metaJson.optString("senderId")
        val senderName = resolveSenderAlias(senderId, metaJson.optString("senderName", ""))
        val targetId = metaJson.optString("targetId").takeIf { it.isNotBlank() }
        val targetName = metaJson.optString("targetName").takeIf { it.isNotBlank() }
        val durationMs = metaJson.optLong("durationMs", 0L)
        val timestamp = metaJson.optLong("timestamp", System.currentTimeMillis())
        val hops = metaJson.optInt("hops", 0)
        val ttl = metaJson.optInt("ttl", 0)

        if (ttl > 0) {
            val relayMeta = JSONObject(metaJson.toString()).apply {
                put("hops", hops + 1)
                put("ttl", ttl - 1)
            }
            val nearbyTargets = nearbyEndpointsOnly()
            if (nearbyTargets.isNotEmpty()) {
                sendVoiceToEndpoints(
                    endpoints = nearbyTargets,
                    messageId = messageId,
                    senderId = senderId,
                    senderName = senderName,
                    channel = channel,
                    targetId = targetId,
                    targetName = targetName,
                    durationMs = durationMs,
                    timestamp = timestamp,
                    hops = hops + 1,
                    ttl = ttl - 1,
                    audioFile = savedFile
                )
            }
            lanNsdTransport.sendVoiceToAll(relayMeta, savedFile, excludeTransportId = fromTransportId)
            wifiAwareTransport.sendVoiceToAll(relayMeta, savedFile, excludeTransportId = fromTransportId)
            wifiDirectTransport.sendVoiceToAll(relayMeta, savedFile, excludeTransportId = fromTransportId)
        }

        deliverLocalVoiceMessage(
            messageId = messageId,
            senderId = senderId,
            senderName = senderName,
            channel = channel,
            targetId = targetId,
            targetName = targetName,
            durationMs = durationMs,
            timestamp = timestamp,
            hops = hops,
            fromEndpointId = fromTransportId,
            savedFile = savedFile
        )
    }

    private suspend fun deliverLocalVoiceMessage(
        messageId: String,
        senderId: String,
        senderName: String,
        channel: Int,
        targetId: String?,
        targetName: String?,
        durationMs: Long,
        timestamp: Long,
        hops: Int,
        fromEndpointId: String,
        savedFile: File
    ) {
        val isForMe = targetId == null || targetId == localNodeId
        if (!isForMe || senderId == localNodeId) return

        val voiceMsg = RadioMessage(
            messageId = messageId,
            senderId = senderId,
            senderName = senderName,
            channel = channel,
            targetId = targetId,
            targetName = targetName,
            type = MessageType.VOICE,
            text = "",
            audioFilePath = savedFile.absolutePath,
            durationMs = durationMs,
            timestamp = timestamp,
            hopCount = hops,
            isFromMe = false,
            deliveryStatus = DeliveryStatus.DELIVERED
        )

        _events.emit(MeshEvent.IncomingMessage(voiceMsg, shouldAutoPlay = true))
        sendDeliveryAck(
            messageId = messageId,
            originalSenderId = senderId,
            preferredEndpoint = fromEndpointId
        )
    }

    private fun copyPayloadToVoiceFile(payload: Payload, messageId: String): File? {
        if (!voiceClipsDir.exists()) voiceClipsDir.mkdirs()
        val destFile = File(voiceClipsDir, "rx_${messageId.take(12)}.m4a")
        return copyPayloadToFile(payload, destFile)
    }

    private fun copyPayloadToImageFile(payload: Payload, messageId: String): File? {
        if (!chatImagesDir.exists()) chatImagesDir.mkdirs()
        val destFile = File(chatImagesDir, "rx_img_${messageId.take(12)}.jpg")
        return copyPayloadToFile(payload, destFile)
    }

    private fun copyPayloadToFile(payload: Payload, destFile: File): File? {
        return runCatching {
            val payloadFile = payload.asFile() ?: return null
            val pfd = payloadFile.asParcelFileDescriptor()
            if (pfd != null) {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                    FileOutputStream(destFile).use { output ->
                        input.copyTo(output)
                    }
                }
            } else {
                val uri = payloadFile.asUri() ?: return null
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destFile).use { output ->
                        input.copyTo(output)
                    }
                } ?: return null
            }
            if (destFile.length() > 0L) destFile else null
        }.onFailure { e ->
            Log.e(TAG, "Error copiando archivo recibido: ${e.message}")
        }.getOrNull()
    }

    private suspend fun tryAssembleImageMessage(filePayloadId: Long) {
        val meta = pendingImageMeta[filePayloadId] ?: return
        if (completedFilePayloadIds[filePayloadId] != true) return
        val fileEntry = incomingFilePayloads.remove(filePayloadId) ?: return
        pendingImageMeta.remove(filePayloadId)
        completedFilePayloadIds.remove(filePayloadId)

        if (!markMessageSeen(meta.messageId)) return
        if (meta.channel != activeChannel) return

        val savedFile = copyPayloadToImageFile(fileEntry.second, meta.messageId) ?: return

        val otherNearby = nearbyEndpointsOnly().filter { it != meta.fromEndpointId }
        if (meta.ttl > 0) {
            val relayMeta = JSONObject().apply {
                put("packetType", PACKET_IMAGE_META)
                put("messageId", meta.messageId)
                put("senderId", meta.senderId)
                put("senderName", meta.senderName)
                put("channel", meta.channel)
                put("targetId", meta.targetId.orEmpty())
                put("targetName", meta.targetName.orEmpty())
                put("caption", meta.caption)
                put("sizeBytes", savedFile.length())
                put("timestamp", meta.timestamp)
                put("hops", meta.hops + 1)
                put("ttl", meta.ttl - 1)
            }
            lanNsdTransport.sendImageToAll(relayMeta, savedFile, excludeTransportId = meta.fromEndpointId)
            wifiAwareTransport.sendImageToAll(relayMeta, savedFile, excludeTransportId = meta.fromEndpointId)
            wifiDirectTransport.sendImageToAll(relayMeta, savedFile, excludeTransportId = meta.fromEndpointId)

            if (otherNearby.isNotEmpty()) {
                val relayed = sendImageToEndpoints(
                    endpoints = otherNearby,
                    messageId = meta.messageId,
                    senderId = meta.senderId,
                    senderName = meta.senderName,
                    channel = meta.channel,
                    targetId = meta.targetId,
                    targetName = meta.targetName,
                    caption = meta.caption,
                    sizeBytes = savedFile.length(),
                    timestamp = meta.timestamp,
                    hops = meta.hops + 1,
                    ttl = meta.ttl - 1,
                    imageFile = savedFile
                )
                if (relayed) {
                    _events.emit(MeshEvent.MessageRelayed(meta.messageId, meta.hops + 1))
                }
            }
        }

        deliverLocalImageMessage(
            messageId = meta.messageId,
            senderId = meta.senderId,
            senderName = meta.senderName,
            channel = meta.channel,
            targetId = meta.targetId,
            targetName = meta.targetName,
            caption = meta.caption,
            timestamp = meta.timestamp,
            hops = meta.hops,
            fromEndpointId = meta.fromEndpointId,
            savedFile = savedFile
        )
    }

    private suspend fun handleDirectSocketImagePacket(
        fromTransportId: String,
        metaJson: JSONObject,
        savedFile: File
    ) {
        val messageId = metaJson.optString("messageId")
        val channel = metaJson.optInt("channel", activeChannel)
        if (messageId.isBlank() || channel != activeChannel) return
        if (!markMessageSeen(messageId)) return

        val senderId = metaJson.optString("senderId")
        val senderName = resolveSenderAlias(senderId, metaJson.optString("senderName", ""))
        val targetId = metaJson.optString("targetId").takeIf { it.isNotBlank() }
        val targetName = metaJson.optString("targetName").takeIf { it.isNotBlank() }
        val caption = metaJson.optString("caption", "")
        val timestamp = metaJson.optLong("timestamp", System.currentTimeMillis())
        val hops = metaJson.optInt("hops", 0)
        val ttl = metaJson.optInt("ttl", 0)

        if (ttl > 0) {
            val relayMeta = JSONObject(metaJson.toString()).apply {
                put("hops", hops + 1)
                put("ttl", ttl - 1)
            }
            val nearbyTargets = nearbyEndpointsOnly()
            if (nearbyTargets.isNotEmpty()) {
                sendImageToEndpoints(
                    endpoints = nearbyTargets,
                    messageId = messageId,
                    senderId = senderId,
                    senderName = senderName,
                    channel = channel,
                    targetId = targetId,
                    targetName = targetName,
                    caption = caption,
                    sizeBytes = savedFile.length(),
                    timestamp = timestamp,
                    hops = hops + 1,
                    ttl = ttl - 1,
                    imageFile = savedFile
                )
            }
            lanNsdTransport.sendImageToAll(relayMeta, savedFile, excludeTransportId = fromTransportId)
            wifiAwareTransport.sendImageToAll(relayMeta, savedFile, excludeTransportId = fromTransportId)
            wifiDirectTransport.sendImageToAll(relayMeta, savedFile, excludeTransportId = fromTransportId)
        }

        deliverLocalImageMessage(
            messageId = messageId,
            senderId = senderId,
            senderName = senderName,
            channel = channel,
            targetId = targetId,
            targetName = targetName,
            caption = caption,
            timestamp = timestamp,
            hops = hops,
            fromEndpointId = fromTransportId,
            savedFile = savedFile
        )
    }

    private suspend fun deliverLocalImageMessage(
        messageId: String,
        senderId: String,
        senderName: String,
        channel: Int,
        targetId: String?,
        targetName: String?,
        caption: String,
        timestamp: Long,
        hops: Int,
        fromEndpointId: String,
        savedFile: File
    ) {
        val isForMe = targetId == null || targetId == localNodeId
        if (!isForMe || senderId == localNodeId) return

        val imageMsg = RadioMessage(
            messageId = messageId,
            senderId = senderId,
            senderName = senderName,
            channel = channel,
            targetId = targetId,
            targetName = targetName,
            type = MessageType.IMAGE,
            text = caption,
            imageFilePath = savedFile.absolutePath,
            imageSizeBytes = savedFile.length(),
            timestamp = timestamp,
            hopCount = hops,
            isFromMe = false,
            deliveryStatus = DeliveryStatus.DELIVERED
        )

        _events.emit(MeshEvent.IncomingMessage(imageMsg, shouldAutoPlay = false))
        sendDeliveryAck(
            messageId = messageId,
            originalSenderId = senderId,
            preferredEndpoint = fromEndpointId
        )
    }

    private fun sendDeliveryAck(
        messageId: String,
        originalSenderId: String,
        preferredEndpoint: String
    ) {
        val ackKey = "$messageId:$localNodeId"
        markAckSeen(ackKey)
        val ackJson = JSONObject().apply {
            put("packetType", PACKET_ACK)
            put("messageId", messageId)
            put("ackFromId", localNodeId)
            put("ackFromName", localCallsign)
            put("originalSenderId", originalSenderId)
            put("channel", activeChannel)
            put("hops", 0)
            put("ttl", DEFAULT_MESH_TTL)
        }
        val targets = nearbyEndpointsOnly()
        if (targets.isNotEmpty()) {
            sendBytesToEndpoints(targets, ackJson)
        }
        lanNsdTransport.sendJsonToAll(ackJson)
        wifiAwareTransport.sendJsonToAll(ackJson)
        wifiDirectTransport.sendJsonToAll(ackJson)
    }

    private suspend fun handleAckPacket(fromEndpointId: String, obj: JSONObject) {
        val messageId = obj.optString("messageId")
        val ackFromId = obj.optString("ackFromId")
        val originalSenderId = obj.optString("originalSenderId")
        val hops = obj.optInt("hops", 0)
        val ttl = obj.optInt("ttl", 0)

        val ackKey = "$messageId:$ackFromId"
        if (messageId.isBlank() || !markAckSeen(ackKey)) return

        if (originalSenderId == localNodeId) {
            _events.emit(MeshEvent.DeliveryAckReceived(messageId, ackFromId))
            return
        }

        // Relay ACK back through the Mesh so the original sender receives ✓✓
        val otherNearby = nearbyEndpointsOnly().filter { it != fromEndpointId }
        if (ttl > 0 && (otherNearby.isNotEmpty() || lanNsdTransport.isActive.value || wifiAwareTransport.isActive.value || wifiDirectTransport.isGroupConnected.value)) {
            val relayAck = JSONObject(obj.toString()).apply {
                put("hops", hops + 1)
                put("ttl", ttl - 1)
            }
            if (otherNearby.isNotEmpty()) {
                sendBytesToEndpoints(otherNearby, relayAck)
            }
            lanNsdTransport.sendJsonToAll(relayAck, excludeTransportId = fromEndpointId)
            wifiAwareTransport.sendJsonToAll(relayAck, excludeTransportId = fromEndpointId)
            wifiDirectTransport.sendJsonToAll(relayAck, excludeTransportId = fromEndpointId)
        }
    }

    private fun startHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(HEARTBEAT_INTERVAL_MS)
                val nearbyEndpoints = nearbyEndpointsOnly()
                if (nearbyEndpoints.isNotEmpty()) {
                    val ping = JSONObject().apply {
                        put("packetType", PACKET_PING)
                        put("sentAt", System.currentTimeMillis())
                    }
                    sendBytesToEndpoints(nearbyEndpoints, ping)
                }
                broadcastPresencePacket(nearbyEndpoints)
                refreshDirectSocketPeerHealth()
            }
        }
    }

    private fun refreshDirectSocketPeerHealth() {
        val now = System.currentTimeMillis()
        var changed = false
        connectedMap.entries.forEach { (key, peer) ->
            if (!isDirectSocketTransportId(key)) return@forEach
            val ageMs = now - peer.lastSeenMs
            if (ageMs > SOCKET_PEER_OFFLINE_MS) {
                if (connectedMap.remove(key) != null) {
                    changed = true
                }
            } else {
                val liveBars = when {
                    ageMs < 14_000L -> 4
                    ageMs < 26_000L -> 3
                    else -> 2
                }
                if (peer.signalBars != liveBars) {
                    connectedMap[key] = peer.copy(signalBars = liveBars)
                    changed = true
                }
            }
        }
        if (changed) {
            publishPeers()
        }
    }

    private fun resolveLinkEngine(transportId: String): PeerLinkEngine = when {
        transportId.startsWith("lan_") -> PeerLinkEngine.WIFI_LAN
        transportId.startsWith("direct_") -> PeerLinkEngine.WIFI_DIRECT
        transportId.startsWith("aware_") -> PeerLinkEngine.WIFI_AWARE
        else -> PeerLinkEngine.MESH_BT
    }

    private fun enginePriority(engine: PeerLinkEngine): Int = when (engine) {
        PeerLinkEngine.WIFI_LAN -> 4
        PeerLinkEngine.WIFI_DIRECT -> 3
        PeerLinkEngine.WIFI_AWARE -> 2
        PeerLinkEngine.MESH_BT -> 1
    }

    private fun isDirectSocketTransportId(endpointId: String): Boolean =
        endpointId.startsWith("lan_") || endpointId.startsWith("aware_") || endpointId.startsWith("direct_")

    private fun nearbyEndpointsOnly(): List<String> =
        connectedMap.keys.filterNot { isDirectSocketTransportId(it) }

    private fun sendBytesToEndpoints(endpoints: List<String>, json: JSONObject) {
        if (endpoints.isEmpty()) return
        val bytes = json.toString().toByteArray(StandardCharsets.UTF_8)
        sendRawBytesToEndpoints(endpoints, bytes)
    }

    private fun sendRawBytesToEndpoints(endpoints: List<String>, bytes: ByteArray) {
        if (endpoints.isEmpty() || bytes.isEmpty()) return
        runCatching {
            connectionsClient.sendPayload(endpoints, Payload.fromBytes(bytes))
        }.onFailure { e ->
            Log.w(TAG, "Error enviando Payload bytes (${bytes.size} B): ${e.message}")
        }
    }

    private fun markMessageSeen(messageId: String): Boolean {
        synchronized(seenMessageIds) {
            if (seenMessageIds.contains(messageId)) return false
            seenMessageIds.add(messageId)
            if (seenMessageIds.size > MAX_SEEN_CACHE) {
                val iterator = seenMessageIds.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            return true
        }
    }

    private fun markAckSeen(ackKey: String): Boolean {
        synchronized(seenAckKeys) {
            if (seenAckKeys.contains(ackKey)) return false
            seenAckKeys.add(ackKey)
            if (seenAckKeys.size > MAX_SEEN_CACHE) {
                val iterator = seenAckKeys.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            return true
        }
    }

    private fun publishPeers() {
        // Deduplicate & merge peers discovered across Nearby BT + Wi-Fi LAN + Wi-Fi Direct + Wi-Fi Aware by nodeId,
        // preferring the strongest signal and fastest active transport engine, and keeping the latest DataStore alias.
        val deduped = connectedMap.values
            .groupBy { it.nodeId }
            .values
            .map { group ->
                val bestLink = group.maxWithOrNull(
                    compareBy<ConnectedPeer> { it.signalBars }
                        .thenBy { enginePriority(it.linkEngine) }
                        .thenBy { it.lastSeenMs }
                ) ?: group.first()
                val bestAlias = group
                    .sortedByDescending { it.lastSeenMs }
                    .firstOrNull { !isGenericFallbackAlias(it.callsign) }
                    ?.callsign
                    ?: bestLink.callsign
                val bestGps = group
                    .filter { it.hasValidGpsFix }
                    .maxByOrNull { it.gpsTimestampMs }
                val bestZone = group
                    .sortedByDescending { it.lastSeenMs }
                    .firstOrNull { it.zoneLabel.isNotBlank() }
                    ?.zoneLabel
                    ?: bestLink.zoneLabel

                bestLink.copy(
                    callsign = sanitizeReadableAlias(bestAlias, bestLink.nodeId),
                    zoneLabel = bestZone,
                    latitude = bestGps?.latitude ?: bestLink.latitude,
                    longitude = bestGps?.longitude ?: bestLink.longitude,
                    gpsAccuracyMeters = bestGps?.gpsAccuracyMeters ?: bestLink.gpsAccuracyMeters,
                    gpsTimestampMs = bestGps?.gpsTimestampMs ?: bestLink.gpsTimestampMs
                )
            }
            .sortedByDescending { it.signalBars }
        _peers.value = deduped
    }

    private fun buildServiceId(channel: Int): String = "${SERVICE_ID_PREFIX}${channel}"

    private fun encodeEndpointName(alias: String, deviceId: String): String =
        "${sanitizeReadableAlias(alias, deviceId)}|${deviceId.trim()}"

    private fun decodeEndpointName(raw: String, fallbackId: String): Pair<String, String> {
        val parts = raw.split("|", limit = 2)
        return if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
            val left = parts[0].trim()
            val right = parts[1].trim()
            // Primary format: "$alias|$deviceId"; keep compatibility if legacy "$deviceId|$alias" arrives
            if (left.startsWith("RL-", ignoreCase = true) && !right.startsWith("RL-", ignoreCase = true)) {
                left to sanitizeReadableAlias(right, left)
            } else {
                right to sanitizeReadableAlias(left, right)
            }
        } else {
            fallbackId to sanitizeReadableAlias(raw, fallbackId)
        }
    }

    private fun resolveSenderAlias(senderId: String, rawName: String): String {
        val cleaned = sanitizeReadableAlias(rawName, senderId)
        if (rawName.isNotBlank() && !isGenericFallbackAlias(cleaned)) {
            return cleaned
        }
        val knownPeerAlias = connectedMap.values
            .filter { it.nodeId == senderId && !isGenericFallbackAlias(it.callsign) }
            .maxByOrNull { it.lastSeenMs }
            ?.callsign
        return knownPeerAlias ?: cleaned
    }

    private fun sanitizeReadableAlias(rawName: String, fallbackNodeId: String): String {
        val extracted = if (rawName.contains("|")) {
            val left = rawName.substringBefore("|").trim()
            val right = rawName.substringAfter("|").trim()
            if (left.startsWith("RL-", ignoreCase = true) && right.isNotBlank()) right else left
        } else {
            rawName
        }
        val stripped = extracted
            .replace("|", "")
            .trim()
            .take(22)
        if (stripped.isNotBlank() && !stripped.startsWith("RL-", ignoreCase = true)) {
            return stripped
        }
        val suffix = fallbackNodeId.removePrefix("RL-").takeLast(4).ifBlank { "Mesh" }
        return "Radio-$suffix"
    }

    private fun isGenericFallbackAlias(alias: String): Boolean {
        val normalized = alias.trim()
        return normalized.isBlank() ||
            normalized.equals("Radio", ignoreCase = true) ||
            normalized.equals("Operador", ignoreCase = true) ||
            normalized.startsWith("RL-", ignoreCase = true)
    }

    companion object {
        private const val TAG = "NearbyMeshManager"
        private const val SERVICE_ID_PREFIX = "com.neka.walkieoff.CH_"
        private const val DEFAULT_MESH_TTL = 4
        private const val MAX_SEEN_CACHE = 500
        private const val HEARTBEAT_INTERVAL_MS = 4500L
        private const val SOCKET_PEER_OFFLINE_MS = 40_000L
        private const val CONNECTION_RETRY_DELAY_MS = 3_000L
        private const val PASSIVE_FALLBACK_DELAY_MS = 6_000L
        private const val MAX_CONNECT_RETRIES = 3

        private const val AUTO_TURBO_ZERO_PEERS_TRIGGER_MS = 6_000L
        private const val AUTO_TURBO_WEAK_RTT_MS = 300L
        private const val AUTO_TURBO_BURST_DURATION_MS = 20_000L
        private const val AUTO_TURBO_CYCLE_INTERVAL_MS = 60_000L

        private const val INLINE_VOICE_MAX_BYTES = 60 * 1024
        private const val NEARBY_SAFE_BYTES_PAYLOAD_LIMIT = 30_000

        private const val PACKET_HELLO = "HELLO"
        private const val PACKET_PRESENCE = "PRESENCE"
        private const val PACKET_PING = "PING"
        private const val PACKET_PONG = "PONG"
        private const val PACKET_TEXT = "TEXT"
        private const val PACKET_ALERT = "ALERT"
        private const val PACKET_VOICE_PTT = "VOICE_PTT"
        private const val PACKET_VOICE_META = "VOICE_META"
        private const val PACKET_IMAGE_INLINE = "IMAGE_INLINE"
        private const val PACKET_IMAGE_META = "IMAGE_META"
        private const val PACKET_ACK = "ACK"
        private const val PACKET_PING_LOCATE = "PING_LOCATE"
        private const val PACKET_MEETING_PIN = "MEETING_PIN"
        private const val PACKET_PIN_MAP = "PIN_MAP"
    }
}
