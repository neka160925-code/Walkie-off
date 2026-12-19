package com.example.nearby

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.model.WifiDirectPeerInfo
import com.example.permissions.PermissionHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

private class DirectSocketChannel(
    val key: String,
    val socket: Socket,
    val output: DataOutputStream,
    val writeLock: Any = Any()
)

/**
 * Optional on-demand "Turbo Alcance (Wi-Fi Direct 150m)" transport backed by WifiP2pManager.
 * Stays completely OFF by default to save battery. Only initializes WifiP2pManager, registers
 * receivers, and starts peer discovery when explicitly enabled by the user, and cleans up with
 * stopPeerDiscovery() + removeGroup() upon disable or radio stop.
 */
class WifiDirectTransportManager(
    private val context: Context,
    private val voiceClipsDir: File,
    private val presenceJsonProvider: () -> JSONObject,
    private val onJsonPacketReceived: (transportId: String, json: JSONObject) -> Unit,
    private val onVoicePacketReceived: (transportId: String, metaJson: JSONObject, audioFile: File) -> Unit,
    private val onImagePacketReceived: (transportId: String, metaJson: JSONObject, imageFile: File) -> Unit = { _, _, _ -> },
    private val onStatusNotice: (String) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isEnabled = MutableStateFlow(false)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _isGroupConnected = MutableStateFlow(false)
    val isGroupConnected: StateFlow<Boolean> = _isGroupConnected.asStateFlow()

    private val _discoveredPeers = MutableStateFlow<List<WifiDirectPeerInfo>>(emptyList())
    val discoveredPeers: StateFlow<List<WifiDirectPeerInfo>> = _discoveredPeers.asStateFlow()

    private val _statusText = MutableStateFlow<String?>(null)
    val statusText: StateFlow<String?> = _statusText.asStateFlow()

    private var wifiP2pManager: WifiP2pManager? = null
    private var p2pChannel: WifiP2pManager.Channel? = null
    private var p2pReceiver: BroadcastReceiver? = null

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var clientConnectorJob: Job? = null
    private var discoveryRefreshJob: Job? = null
    private var keepAliveJob: Job? = null

    private val activeSockets = ConcurrentHashMap<String, Socket>()
    private val activeChannels = ConcurrentHashMap<String, DirectSocketChannel>()

    private var localNodeId: String = ""
    private var activeChannel: Int = 1

    @SuppressLint("MissingPermission")
    fun enableTurboRange(nodeId: String, channel: Int): Boolean {
        localNodeId = nodeId
        activeChannel = channel

        if (!hasWifiDirectPermission()) {
            onStatusNotice("Activa permisos de Wi-Fi cercano y Ubicación para Turbo Alcance.")
            return false
        }

        if (_isEnabled.value && wifiP2pManager != null && p2pChannel != null) {
            triggerPeerDiscovery()
            return true
        }

        val mgr = appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
        if (mgr == null) {
            onStatusNotice("Este dispositivo no soporta Wi-Fi Direct.")
            return false
        }

        val ch = mgr.initialize(appContext, Looper.getMainLooper(), null)
        if (ch == null) {
            onStatusNotice("No se pudo inicializar el canal Wi-Fi Direct.")
            return false
        }

        wifiP2pManager = mgr
        p2pChannel = ch
        _isEnabled.value = true
        _statusText.value = "Buscando radios Wi-Fi Direct (hasta 150m)…"

        registerP2pReceiver()
        triggerPeerDiscovery()
        startDiscoveryRefreshLoop()
        startKeepAliveLoop()
        return true
    }

    fun updateActiveChannel(nodeId: String, channel: Int) {
        localNodeId = nodeId
        activeChannel = channel
        if (_isEnabled.value && _isGroupConnected.value) {
            sendJsonToAll(presenceJsonProvider())
        }
    }

    @SuppressLint("MissingPermission")
    fun connectToPeer(deviceAddress: String) {
        val mgr = wifiP2pManager
        val ch = p2pChannel
        if (!_isEnabled.value || mgr == null || ch == null) return
        if (!hasWifiDirectPermission()) return

        _statusText.value = "Conectando enlace Wi-Fi Direct…"
        val config = WifiP2pConfig().apply {
            this.deviceAddress = deviceAddress
            wps.setup = WpsInfo.PBC
        }
        runCatching {
            mgr.connect(
                ch,
                config,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        _statusText.value = "Invitación Wi-Fi Direct enviada…"
                        onStatusNotice("Solicitud Wi-Fi Direct enviada al compañero.")
                    }

                    override fun onFailure(reason: Int) {
                        _statusText.value = "No se pudo enlazar (código $reason)"
                        onStatusNotice("No se pudo conectar por Wi-Fi Direct (código $reason).")
                    }
                }
            )
        }.onFailure { e ->
            Log.w(TAG, "Error en WifiP2pManager.connect: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun disableTurboRange() {
        val wasEnabled = _isEnabled.value
        _isEnabled.value = false
        _isGroupConnected.value = false
        _discoveredPeers.value = emptyList()
        _statusText.value = null

        discoveryRefreshJob?.cancel()
        discoveryRefreshJob = null
        keepAliveJob?.cancel()
        keepAliveJob = null
        closeTunnelResources()

        val mgr = wifiP2pManager
        val ch = p2pChannel
        if (mgr != null && ch != null) {
            runCatching {
                mgr.stopPeerDiscovery(ch, null)
            }
            runCatching {
                mgr.removeGroup(ch, null)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                runCatching { ch.close() }
            }
        }

        unregisterP2pReceiver()
        wifiP2pManager = null
        p2pChannel = null

        if (wasEnabled) {
            Log.i(TAG, "Turbo Alcance Wi-Fi Direct apagado limpiamente (stopPeerDiscovery + removeGroup)")
        }
    }

    fun sendJsonToAll(json: JSONObject, excludeTransportId: String? = null) {
        if (!_isEnabled.value || activeChannels.isEmpty()) return
        val snapshot = activeChannels.values.toList()
        scope.launch(Dispatchers.IO) {
            snapshot.forEach { channel ->
                if ("direct_${channel.key}" == excludeTransportId) return@forEach
                val ok = writeJson(channel, json)
                if (!ok) {
                    closeChannel(channel.key, expectedSocket = channel.socket)
                }
            }
        }
    }

    fun sendVoiceToAll(metaJson: JSONObject, audioFile: File, excludeTransportId: String? = null) {
        if (!_isEnabled.value || activeChannels.isEmpty() || !audioFile.exists()) return
        val snapshot = activeChannels.values.toList()
        scope.launch(Dispatchers.IO) {
            snapshot.forEach { channel ->
                if ("direct_${channel.key}" == excludeTransportId) return@forEach
                val ok = writeVoice(channel, metaJson, audioFile)
                if (!ok) {
                    closeChannel(channel.key, expectedSocket = channel.socket)
                }
            }
        }
    }

    fun sendImageToAll(metaJson: JSONObject, imageFile: File, excludeTransportId: String? = null) {
        if (!_isEnabled.value || activeChannels.isEmpty() || !imageFile.exists()) return
        val snapshot = activeChannels.values.toList()
        scope.launch(Dispatchers.IO) {
            snapshot.forEach { channel ->
                if ("direct_${channel.key}" == excludeTransportId) return@forEach
                val ok = writeImage(channel, metaJson, imageFile)
                if (!ok) {
                    closeChannel(channel.key, expectedSocket = channel.socket)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun triggerPeerDiscovery() {
        val mgr = wifiP2pManager ?: return
        val ch = p2pChannel ?: return
        if (!_isEnabled.value || !hasWifiDirectPermission()) return

        runCatching {
            mgr.discoverPeers(
                ch,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        if (!_isGroupConnected.value) {
                            _statusText.value = "Buscando radios Wi-Fi Direct (150m)…"
                        }
                    }

                    override fun onFailure(reason: Int) {
                        Log.d(TAG, "discoverPeers falló (código $reason)")
                    }
                }
            )
        }
    }

    private fun startDiscoveryRefreshLoop() {
        discoveryRefreshJob?.cancel()
        discoveryRefreshJob = scope.launch(Dispatchers.IO) {
            while (isActive && _isEnabled.value) {
                delay(DISCOVERY_REFRESH_MS)
                if (!_isEnabled.value) break
                if (!_isGroupConnected.value) {
                    triggerPeerDiscovery()
                }
            }
        }
    }

    private fun startKeepAliveLoop() {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch(Dispatchers.IO) {
            while (isActive && _isEnabled.value) {
                delay(KEEP_ALIVE_INTERVAL_MS)
                if (activeChannels.isEmpty()) continue
                val keepAlive = JSONObject().apply {
                    put("packetType", PACKET_KEEP_ALIVE)
                    put("senderId", localNodeId)
                    put("channel", activeChannel)
                    put("timestamp", System.currentTimeMillis())
                }
                activeChannels.values.toList().forEach { channel ->
                    if (!writeJson(channel, keepAlive)) {
                        closeChannel(channel.key, expectedSocket = channel.socket)
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerP2pReceiver() {
        unregisterP2pReceiver()
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (!_isEnabled.value || intent == null) return
                val mgr = wifiP2pManager ?: return
                val ch = p2pChannel ?: return

                when (intent.action) {
                    WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                        val state = intent.getIntExtra(
                            WifiP2pManager.EXTRA_WIFI_STATE,
                            WifiP2pManager.WIFI_P2P_STATE_DISABLED
                        )
                        if (state != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                            _statusText.value = "Activa el Wi-Fi para usar Turbo Alcance"
                        }
                    }

                    WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                        if (!hasWifiDirectPermission()) return
                        runCatching {
                            mgr.requestPeers(ch) { peerList ->
                                val mapped = peerList.deviceList.map { device ->
                                    WifiDirectPeerInfo(
                                        deviceName = device.deviceName.ifBlank { "Radio Wi-Fi Direct" },
                                        deviceAddress = device.deviceAddress,
                                        isConnected = device.status == WifiP2pDevice.CONNECTED,
                                        isInvited = device.status == WifiP2pDevice.INVITED
                                    )
                                }.sortedByDescending { it.isConnected }
                                _discoveredPeers.value = mapped
                            }
                        }
                    }

                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                        if (!hasWifiDirectPermission()) return
                        runCatching {
                            mgr.requestConnectionInfo(ch) { info ->
                                handleConnectionInfo(info)
                            }
                        }
                    }
                }
            }
        }
        p2pReceiver = receiver
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
        }.onFailure { e ->
            Log.w(TAG, "No se pudo registrar BroadcastReceiver Wi-Fi P2P: ${e.message}")
        }
    }

    private fun unregisterP2pReceiver() {
        p2pReceiver?.let { receiver ->
            runCatching { appContext.unregisterReceiver(receiver) }
        }
        p2pReceiver = null
    }

    private fun handleConnectionInfo(info: WifiP2pInfo?) {
        if (!_isEnabled.value) return
        if (info == null || !info.groupFormed) {
            _isGroupConnected.value = false
            closeTunnelResources()
            _statusText.value = "Buscando radios Wi-Fi Direct (150m)…"
            return
        }

        _isGroupConnected.value = true
        if (info.isGroupOwner) {
            _statusText.value = "📡 Túnel Wi-Fi Direct activo (Anfitrión)"
            startGroupOwnerTcpServer()
        } else {
            val ownerAddr = info.groupOwnerAddress ?: return
            _statusText.value = "📡 Túnel Wi-Fi Direct activo (${ownerAddr.hostAddress})"
            startClientTcpConnector(ownerAddr)
        }
    }

    private fun startGroupOwnerTcpServer() {
        if (serverSocket != null && serverSocket?.isClosed == false) return
        closeTunnelResources()

        serverJob = scope.launch(Dispatchers.IO) {
            val ss = runCatching {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(DIRECT_TCP_PORT))
                }
            }.getOrNull() ?: return@launch
            serverSocket = ss

            while (isActive && _isEnabled.value && !ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                launch(Dispatchers.IO) {
                    attachDirectSocket(client, isOwnerServer = true)
                }
            }
        }
    }

    private fun startClientTcpConnector(ownerAddress: InetAddress) {
        clientConnectorJob?.cancel()
        clientConnectorJob = scope.launch(Dispatchers.IO) {
            while (isActive && _isEnabled.value && _isGroupConnected.value) {
                val existing = activeSockets[OWNER_CHANNEL_KEY]
                if (existing != null && !existing.isClosed && existing.isConnected) {
                    delay(2_000L)
                    continue
                }

                var socket: Socket? = null
                try {
                    val s = Socket().apply {
                        tcpNoDelay = true
                        keepAlive = true
                        connect(InetSocketAddress(ownerAddress, DIRECT_TCP_PORT), CONNECT_TIMEOUT_MS)
                        soTimeout = PERSISTENT_READ_TIMEOUT_MS
                    }
                    socket = s
                    attachDirectSocket(s, isOwnerServer = false)
                } catch (e: Throwable) {
                    runCatching { socket?.close() }
                    Log.d(TAG, "Reintentando túnel TCP Wi-Fi Direct hacia GO: ${e.message}")
                }
                delay(1_500L)
            }
        }
    }

    private fun attachDirectSocket(socket: Socket, isOwnerServer: Boolean) {
        val remoteIp = socket.inetAddress?.hostAddress ?: socket.hashCode().toString()
        val channelKey = if (isOwnerServer) remoteIp else OWNER_CHANNEL_KEY
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.soTimeout = PERSISTENT_READ_TIMEOUT_MS

            val dis = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val dos = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
            val channel = DirectSocketChannel(
                key = channelKey,
                socket = socket,
                output = dos
            )
            installChannel(channel)

            // Immediately exchange PRESENCE across the Wi-Fi Direct tunnel
            writeJson(channel, presenceJsonProvider())

            while (_isEnabled.value && !socket.isClosed) {
                val packet = PacketFrameCodec.readFrame(dis, voiceClipsDir) ?: break
                val transportId = "direct_$channelKey"
                when (packet) {
                    is DecodedSocketPacket.JsonControl -> {
                        val json = packet.json
                        if (json.optString("packetType") == PACKET_KEEP_ALIVE) continue
                        onJsonPacketReceived(transportId, json)
                        // Group owner relays packets to other Wi-Fi Direct clients in the same group
                        if (isOwnerServer && activeChannels.size > 1) {
                            sendJsonToAll(json, excludeTransportId = transportId)
                        }
                    }
                    is DecodedSocketPacket.VoiceTransfer -> {
                        onVoicePacketReceived(transportId, packet.metaJson, packet.audioFile)
                        if (isOwnerServer && activeChannels.size > 1) {
                            sendVoiceToAll(packet.metaJson, packet.audioFile, excludeTransportId = transportId)
                        }
                    }
                    is DecodedSocketPacket.ImageTransfer -> {
                        onImagePacketReceived(transportId, packet.metaJson, packet.imageFile)
                        if (isOwnerServer && activeChannels.size > 1) {
                            sendImageToAll(packet.metaJson, packet.imageFile, excludeTransportId = transportId)
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            Log.d(TAG, "Túnel Wi-Fi Direct cerrado ($channelKey): ${e.message}")
        } finally {
            closeChannel(channelKey, expectedSocket = socket)
        }
    }

    private fun installChannel(channel: DirectSocketChannel) {
        val previous = activeChannels.put(channel.key, channel)
        activeSockets[channel.key] = channel.socket
        if (previous != null && previous.socket !== channel.socket) {
            runCatching { previous.socket.close() }
        }
    }

    private fun closeChannel(key: String, expectedSocket: Socket? = null) {
        val current = activeChannels[key]
        if (expectedSocket != null && current != null && current.socket !== expectedSocket) return
        activeChannels.remove(key)?.let { runCatching { it.socket.close() } }
        activeSockets.remove(key)?.let { runCatching { it.close() } }
    }

    private fun closeTunnelResources() {
        clientConnectorJob?.cancel()
        clientConnectorJob = null
        serverJob?.cancel()
        serverJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeChannels.keys.toList().forEach { closeChannel(it) }
        activeSockets.values.forEach { runCatching { it.close() } }
        activeSockets.clear()
        activeChannels.clear()
    }

    private fun writeJson(channel: DirectSocketChannel, json: JSONObject): Boolean {
        if (channel.socket.isClosed || !channel.socket.isConnected) return false
        return runCatching {
            synchronized(channel.writeLock) {
                PacketFrameCodec.writeJsonFrame(channel.output, json)
            }
            true
        }.getOrDefault(false)
    }

    private fun writeVoice(channel: DirectSocketChannel, metaJson: JSONObject, audioFile: File): Boolean {
        if (channel.socket.isClosed || !channel.socket.isConnected) return false
        return runCatching {
            synchronized(channel.writeLock) {
                PacketFrameCodec.writeVoiceFrame(channel.output, metaJson, audioFile)
            }
            true
        }.getOrDefault(false)
    }

    private fun writeImage(channel: DirectSocketChannel, metaJson: JSONObject, imageFile: File): Boolean {
        if (channel.socket.isClosed || !channel.socket.isConnected) return false
        return runCatching {
            synchronized(channel.writeLock) {
                PacketFrameCodec.writeImageFrame(channel.output, metaJson, imageFile)
            }
            true
        }.getOrDefault(false)
    }

    private fun hasWifiDirectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionHelper.isNearbyWifiGranted(appContext)
        } else {
            PermissionHelper.isLocationGranted(appContext)
        }
    }

    companion object {
        private const val TAG = "WifiDirectTransport"
        private const val DIRECT_TCP_PORT = 45456
        private const val OWNER_CHANNEL_KEY = "group_owner"
        private const val CONNECT_TIMEOUT_MS = 3_000
        private const val PERSISTENT_READ_TIMEOUT_MS = 16_000
        private const val KEEP_ALIVE_INTERVAL_MS = 4_000L
        private const val DISCOVERY_REFRESH_MS = 12_000L
        private const val PACKET_KEEP_ALIVE = "KEEP_ALIVE"
    }
}
