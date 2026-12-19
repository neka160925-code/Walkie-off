package com.example.nearby

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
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
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

data class LanPeerEndpoint(
    val serviceKey: String,
    val host: InetAddress,
    val port: Int
)

class LanNsdTransportManager(
    private val context: Context,
    private val voiceClipsDir: File,
    private val onJsonPacketReceived: (transportId: String, json: JSONObject) -> Unit,
    private val onVoicePacketReceived: (transportId: String, metaJson: JSONObject, audioFile: File) -> Unit
) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isActive = MutableStateFlow(false)
    val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private val discoveredPeers = ConcurrentHashMap<String, LanPeerEndpoint>()

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    private var localServiceName: String = ""
    private var activeChannelPrefix: String = ""

    fun start(nodeId: String, channel: Int) {
        stop()
        val mgr = nsdManager ?: return

        val port = startServerSocket()
        if (port <= 0) return

        activeChannelPrefix = "voxmesh_ch${channel}_"
        localServiceName = "${activeChannelPrefix}${nodeId}"

        val serviceInfo = NsdServiceInfo().apply {
            serviceName = localServiceName
            serviceType = SERVICE_TYPE
            setPort(port)
        }

        val regListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                localServiceName = info.serviceName
                _isActive.value = true
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                _isActive.value = false
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                _isActive.value = false
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        registrationListener = regListener

        val discListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit

            override fun onServiceFound(service: NsdServiceInfo) {
                val name = service.serviceName ?: return
                if (!name.startsWith(activeChannelPrefix) || name == localServiceName) return
                resolvePeerService(mgr, service)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                service.serviceName?.let { discoveredPeers.remove(it) }
            }

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                runCatching { mgr.stopServiceDiscovery(this) }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                runCatching { mgr.stopServiceDiscovery(this) }
            }
        }
        discoveryListener = discListener

        runCatching {
            mgr.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, regListener)
            mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discListener)
        }.onFailure { e ->
            Log.d(TAG, "NsdManager omitido: ${e.message}")
            _isActive.value = false
        }
    }

    @Suppress("DEPRECATION")
    private fun resolvePeerService(mgr: NsdManager, service: NsdServiceInfo) {
        runCatching {
            mgr.resolveService(
                service,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val host = serviceInfo.host ?: return
                        val port = serviceInfo.port
                        if (port > 0 && serviceInfo.serviceName != localServiceName) {
                            discoveredPeers[serviceInfo.serviceName] = LanPeerEndpoint(
                                serviceKey = "lan_${serviceInfo.serviceName}",
                                host = host,
                                port = port
                            )
                        }
                    }
                }
            )
        }
    }

    fun stop() {
        val mgr = nsdManager
        registrationListener?.let { listener ->
            runCatching { mgr?.unregisterService(listener) }
        }
        registrationListener = null

        discoveryListener?.let { listener ->
            runCatching { mgr?.stopServiceDiscovery(listener) }
        }
        discoveryListener = null

        serverJob?.cancel()
        serverJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        discoveredPeers.clear()
        _isActive.value = false
    }

    fun sendJsonToAll(json: JSONObject, excludeTransportId: String? = null) {
        if (discoveredPeers.isEmpty()) return
        scope.launch {
            discoveredPeers.values.forEach { peer ->
                if (peer.serviceKey == excludeTransportId) return@forEach
                runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(peer.host, peer.port), CONNECT_TIMEOUT_MS)
                        socket.soTimeout = SOCKET_TIMEOUT_MS
                        PacketFrameCodec.writeJsonFrame(socket.getOutputStream(), json)
                    }
                }.onFailure { e ->
                    Log.d(TAG, "Envío LAN NSD falló para ${peer.serviceKey}: ${e.message}")
                }
            }
        }
    }

    fun sendVoiceToAll(metaJson: JSONObject, audioFile: File, excludeTransportId: String? = null) {
        if (discoveredPeers.isEmpty() || !audioFile.exists()) return
        scope.launch {
            discoveredPeers.values.forEach { peer ->
                if (peer.serviceKey == excludeTransportId) return@forEach
                runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(peer.host, peer.port), CONNECT_TIMEOUT_MS)
                        socket.soTimeout = SOCKET_TIMEOUT_MS
                        PacketFrameCodec.writeVoiceFrame(socket.getOutputStream(), metaJson, audioFile)
                    }
                }.onFailure { e ->
                    Log.d(TAG, "Envío voz LAN NSD falló para ${peer.serviceKey}: ${e.message}")
                }
            }
        }
    }

    private fun startServerSocket(): Int {
        return runCatching {
            val ss = ServerSocket(0)
            serverSocket = ss
            val port = ss.localPort
            serverJob = scope.launch {
                while (isActive && !ss.isClosed) {
                    val client = runCatching { ss.accept() }.getOrNull() ?: break
                    launch {
                        handleIncomingSocket(client)
                    }
                }
            }
            port
        }.getOrDefault(-1)
    }

    private fun handleIncomingSocket(socket: Socket) {
        val transportId = "lan_${socket.inetAddress?.hostAddress ?: socket.hashCode()}"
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
                    null -> Unit
                }
            }
        }.onFailure { e ->
            Log.d(TAG, "Error leyendo paquete LAN NSD: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "LanNsdTransport"
        private const val SERVICE_TYPE = "_radiolink._tcp."
        private const val CONNECT_TIMEOUT_MS = 3_000
        private const val SOCKET_TIMEOUT_MS = 8_000
    }
}
