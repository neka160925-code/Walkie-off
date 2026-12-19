package com.example.nearby

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareNetworkInfo
import android.net.wifi.aware.WifiAwareNetworkSpecifier
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.example.permissions.PermissionHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.net.Inet6Address
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

data class AwarePeerLink(
    val peerKey: String,
    val network: Network,
    val address: Inet6Address,
    val port: Int,
    val callback: ConnectivityManager.NetworkCallback
)

class WifiAwareTransportManager(
    private val context: Context,
    private val voiceClipsDir: File,
    private val onJsonPacketReceived: (transportId: String, json: JSONObject) -> Unit,
    private val onVoicePacketReceived: (transportId: String, metaJson: JSONObject, audioFile: File) -> Unit,
    private val onImagePacketReceived: (transportId: String, metaJson: JSONObject, imageFile: File) -> Unit = { _, _, _ -> }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isSupported = MutableStateFlow(checkHardwareSupport())
    val isSupported: StateFlow<Boolean> = _isSupported.asStateFlow()

    private val _isActive = MutableStateFlow(false)
    val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private var awareSession: WifiAwareSession? = null
    private var publishSession: PublishDiscoverySession? = null
    private var subscribeSession: SubscribeDiscoverySession? = null
    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null

    private val activeLinks = ConcurrentHashMap<String, AwarePeerLink>()
    private val pendingCallbacks = ConcurrentHashMap<String, ConnectivityManager.NetworkCallback>()

    private var localNodeId: String = ""
    private var localCallsign: String = ""
    private var activeChannel: Int = 1

    private fun checkHardwareSupport(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return runCatching {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)
        }.getOrDefault(false)
    }

    fun start(nodeId: String, callsign: String, channel: Int) {
        stop()
        if (!checkHardwareSupport()) {
            _isSupported.value = false
            _isActive.value = false
            return
        }
        if (!hasRequiredWifiAwarePermission()) {
            _isActive.value = false
            return
        }
        localNodeId = nodeId
        localCallsign = callsign
        activeChannel = channel

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startAwareSessionApi29(channel)
        }
    }

    fun stop() {
        serverJob?.cancel()
        serverJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null

        pendingCallbacks.values.forEach { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        pendingCallbacks.clear()

        activeLinks.values.forEach { link ->
            runCatching { connectivityManager?.unregisterNetworkCallback(link.callback) }
        }
        activeLinks.clear()

        runCatching { publishSession?.close() }
        publishSession = null
        runCatching { subscribeSession?.close() }
        subscribeSession = null
        runCatching { awareSession?.close() }
        awareSession = null
        _isActive.value = false
    }

    fun sendJsonToAll(json: JSONObject, excludeTransportId: String? = null) {
        if (activeLinks.isEmpty()) return
        scope.launch {
            activeLinks.values.forEach { link ->
                if (link.peerKey == excludeTransportId) return@forEach
                runCatching {
                    link.network.socketFactory.createSocket(link.address, link.port).use { socket ->
                        socket.soTimeout = SOCKET_TIMEOUT_MS
                        PacketFrameCodec.writeJsonFrame(socket.getOutputStream(), json)
                    }
                }.onFailure { e ->
                    Log.d(TAG, "Envío Wi-Fi Aware JSON falló para ${link.peerKey}: ${e.message}")
                }
            }
        }
    }

    fun sendVoiceToAll(metaJson: JSONObject, audioFile: File, excludeTransportId: String? = null) {
        if (activeLinks.isEmpty() || !audioFile.exists()) return
        scope.launch {
            activeLinks.values.forEach { link ->
                if (link.peerKey == excludeTransportId) return@forEach
                runCatching {
                    link.network.socketFactory.createSocket(link.address, link.port).use { socket ->
                        socket.soTimeout = SOCKET_TIMEOUT_MS
                        PacketFrameCodec.writeVoiceFrame(socket.getOutputStream(), metaJson, audioFile)
                    }
                }.onFailure { e ->
                    Log.d(TAG, "Envío Wi-Fi Aware audio falló para ${link.peerKey}: ${e.message}")
                }
            }
        }
    }

    fun sendImageToAll(metaJson: JSONObject, imageFile: File, excludeTransportId: String? = null) {
        if (activeLinks.isEmpty() || !imageFile.exists()) return
        scope.launch {
            activeLinks.values.forEach { link ->
                if (link.peerKey == excludeTransportId) return@forEach
                runCatching {
                    link.network.socketFactory.createSocket(link.address, link.port).use { socket ->
                        socket.soTimeout = SOCKET_TIMEOUT_MS
                        PacketFrameCodec.writeImageFrame(socket.getOutputStream(), metaJson, imageFile)
                    }
                }.onFailure { e ->
                    Log.d(TAG, "Envío Wi-Fi Aware imagen falló para ${link.peerKey}: ${e.message}")
                }
            }
        }
    }

    private fun hasRequiredWifiAwarePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionHelper.isNearbyWifiGranted(context)
        } else {
            PermissionHelper.isLocationGranted(context)
        }
    }

    @SuppressLint("MissingPermission")
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun startAwareSessionApi29(channel: Int) {
        val manager = context.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager
        if (manager == null || !manager.isAvailable) {
            _isActive.value = false
            return
        }

        val localPort = startLocalServerSocket()
        if (localPort <= 0) {
            _isActive.value = false
            return
        }

        val serviceName = "voxmesh_channel_$channel"

        runCatching {
            manager.attach(
                object : AttachCallback() {
                    override fun onAttached(session: WifiAwareSession) {
                        awareSession = session
                        _isActive.value = true
                        publishServiceApi29(session, serviceName, localPort)
                        subscribeServiceApi29(session, serviceName, localPort)
                    }

                    override fun onAttachFailed() {
                        _isActive.value = false
                    }
                },
                null
            )
        }.onFailure { e ->
            Log.d(TAG, "Wi-Fi Aware attach omitido: ${e.message}")
            _isActive.value = false
        }
    }

    @SuppressLint("MissingPermission")
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun publishServiceApi29(
        session: WifiAwareSession,
        serviceName: String,
        localPort: Int
    ) {
        val infoBytes = "$localNodeId|$localCallsign|$localPort".toByteArray(StandardCharsets.UTF_8)
        val config = PublishConfig.Builder()
            .setServiceName(serviceName)
            .setServiceSpecificInfo(infoBytes)
            .build()

        runCatching {
            session.publish(
                config,
                object : DiscoverySessionCallback() {
                    override fun onPublishStarted(discoverySession: PublishDiscoverySession) {
                        publishSession = discoverySession
                    }

                    override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray) {
                        val pub = publishSession ?: return
                        val peerKey = "aware_pub_${peerHandle.hashCode()}"
                        if (pendingCallbacks.containsKey(peerKey) || activeLinks.containsKey(peerKey)) {
                            return
                        }
                        // Responder data-path: bind our ServerSocket port via WifiAwareNetworkSpecifier
                        val specifier = WifiAwareNetworkSpecifier.Builder(pub, peerHandle)
                            .setPskPassphrase(buildChannelPassphrase(activeChannel))
                            .setPort(localPort)
                            .build()
                        requestAwareNetworkApi29(peerKey, specifier)
                        // Reply with our identity & listening port so initiator opens its data-path
                        val ackBytes = "AWARE_PORT|$localNodeId|$localPort".toByteArray(StandardCharsets.UTF_8)
                        runCatching { pub.sendMessage(peerHandle, 101, ackBytes) }
                    }
                },
                null
            )
        }.onFailure { e ->
            Log.d(TAG, "Wi-Fi Aware publish falló: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun subscribeServiceApi29(
        session: WifiAwareSession,
        serviceName: String,
        localPort: Int
    ) {
        val config = SubscribeConfig.Builder()
            .setServiceName(serviceName)
            .build()

        runCatching {
            session.subscribe(
                config,
                object : DiscoverySessionCallback() {
                    override fun onSubscribeStarted(discoverySession: SubscribeDiscoverySession) {
                        subscribeSession = discoverySession
                    }

                    override fun onServiceDiscovered(
                        peerHandle: PeerHandle,
                        serviceSpecificInfo: ByteArray?,
                        matchFilter: MutableList<ByteArray>?
                    ) {
                        val sub = subscribeSession ?: return
                        val rawInfo = serviceSpecificInfo?.toString(StandardCharsets.UTF_8).orEmpty()
                        val remoteNodeId = rawInfo.substringBefore("|")
                        if (remoteNodeId == localNodeId) return

                        val peerKey = "aware_sub_${remoteNodeId.ifBlank { peerHandle.hashCode().toString() }}"
                        if (pendingCallbacks.containsKey(peerKey) || activeLinks.containsKey(peerKey)) {
                            return
                        }

                        // Notify publisher to start responder WifiAwareNetworkSpecifier
                        val helloBytes = "AWARE_HELLO|$localNodeId|$localCallsign|$localPort"
                            .toByteArray(StandardCharsets.UTF_8)
                        runCatching { sub.sendMessage(peerHandle, 100, helloBytes) }

                        val specifier = WifiAwareNetworkSpecifier.Builder(sub, peerHandle)
                            .setPskPassphrase(buildChannelPassphrase(activeChannel))
                            .build()
                        requestAwareNetworkApi29(peerKey, specifier)
                    }

                    override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray) = Unit
                },
                null
            )
        }.onFailure { e ->
            Log.d(TAG, "Wi-Fi Aware subscribe falló: ${e.message}")
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun requestAwareNetworkApi29(
        peerKey: String,
        specifier: WifiAwareNetworkSpecifier
    ) {
        val cm = connectivityManager ?: return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
            .setNetworkSpecifier(specifier)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val info = capabilities.transportInfo as? WifiAwareNetworkInfo ?: return
                val addr = info.peerIpv6Addr ?: return
                val port = info.port
                if (port > 0) {
                    activeLinks[peerKey] = AwarePeerLink(
                        peerKey = peerKey,
                        network = network,
                        address = addr,
                        port = port,
                        callback = this
                    )
                }
            }

            override fun onLost(network: Network) {
                activeLinks.remove(peerKey)
                pendingCallbacks.remove(peerKey)
            }

            override fun onUnavailable() {
                activeLinks.remove(peerKey)
                pendingCallbacks.remove(peerKey)
            }
        }

        pendingCallbacks[peerKey] = callback
        runCatching {
            cm.requestNetwork(request, callback, 15_000)
        }.onFailure {
            pendingCallbacks.remove(peerKey)
        }
    }

    private fun startLocalServerSocket(): Int {
        return runCatching {
            val ss = ServerSocket(0)
            serverSocket = ss
            val port = ss.localPort
            serverJob = scope.launch {
                while (isActive && !ss.isClosed) {
                    val client: Socket = runCatching { ss.accept() }.getOrNull() ?: break
                    launch {
                        handleIncomingSocket(client)
                    }
                }
            }
            port
        }.getOrDefault(-1)
    }

    private fun handleIncomingSocket(socket: Socket) {
        val transportId = "aware_${socket.inetAddress?.hostAddress ?: socket.hashCode()}"
        runCatching {
            socket.soTimeout = SOCKET_TIMEOUT_MS
            socket.use { s ->
                when (val packet = PacketFrameCodec.readFrame(s.getInputStream(), voiceClipsDir)) {
                    is DecodedSocketPacket.JsonControl -> {
                        onJsonPacketReceived(transportId, packet.json)
                    }
                    is DecodedSocketPacket.VoiceTransfer -> {
                        onVoicePacketReceived(transportId, packet.metaJson, packet.audioFile)
                    }
                    is DecodedSocketPacket.ImageTransfer -> {
                        onImagePacketReceived(transportId, packet.metaJson, packet.imageFile)
                    }
                    null -> Unit
                }
            }
        }.onFailure { e ->
            Log.d(TAG, "Error leyendo paquete Wi-Fi Aware: ${e.message}")
        }
    }

    private fun buildChannelPassphrase(channel: Int): String = "voxmesh_nan_ch0$channel"

    companion object {
        private const val TAG = "WifiAwareTransport"
        private const val SOCKET_TIMEOUT_MS = 8_000
    }
}
