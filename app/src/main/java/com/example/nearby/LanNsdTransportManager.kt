package com.example.nearby

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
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
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

data class LanPeerEndpoint(
    val serviceKey: String,
    val host: InetAddress,
    val port: Int,
    val lastSeenMs: Long = System.currentTimeMillis()
)

class LanNsdTransportManager(
    private val context: Context,
    private val voiceClipsDir: File,
    private val onJsonPacketReceived: (transportId: String, json: JSONObject) -> Unit,
    private val onVoicePacketReceived: (transportId: String, metaJson: JSONObject, audioFile: File) -> Unit,
    private val onPeerDiscovered: () -> Unit = {}
) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isActive = MutableStateFlow(false)
    val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private val discoveredPeers = ConcurrentHashMap<String, LanPeerEndpoint>()

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var udpListenSocket: DatagramSocket? = null
    private var udpListenJob: Job? = null
    private var udpBroadcastJob: Job? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    private var localNodeId: String = ""
    private var activeChannel: Int = 1
    private var localTcpPort: Int = -1
    private var localServiceName: String = ""
    private var activeChannelPrefix: String = ""

    fun start(nodeId: String, channel: Int) {
        stop()
        localNodeId = nodeId
        activeChannel = channel

        val port = startServerSocket()
        if (port <= 0) return
        localTcpPort = port

        activeChannelPrefix = "voxmesh_ch${channel}_"
        localServiceName = "${activeChannelPrefix}${nodeId}"

        // Start local UDP Broadcast fallback (port 45454 every 3s) for routers that block mDNS
        startUdpDiscovery(nodeId = nodeId, channel = channel, tcpPort = port)

        // Start NsdManager (mDNS / DNS-SD)
        val mgr = nsdManager ?: return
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
                Log.d(TAG, "NSD registration failed: $errorCode (UDP broadcast permanece activo)")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit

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
            Log.d(TAG, "NsdManager omitido (UDP broadcast activo): ${e.message}")
        }
    }

    private fun startUdpDiscovery(nodeId: String, channel: Int, tcpPort: Int) {
        udpListenJob = scope.launch {
            runCatching {
                val socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(UDP_DISCOVERY_PORT))
                }
                udpListenSocket = socket
                _isActive.value = true

                val buffer = ByteArray(1024)
                while (isActive && !socket.isClosed) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    val received = runCatching {
                        socket.receive(packet)
                        true
                    }.getOrDefault(false)
                    if (!received) break

                    val payload = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                    val json = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                    if (json.optString("type") != UDP_BEACON_TYPE) continue

                    val peerNodeId = json.optString("nodeId")
                    val peerChannel = json.optInt("channel", -1)
                    val peerPort = json.optInt("tcpPort", -1)
                    val senderAddr = packet.address ?: continue

                    if (peerNodeId.isBlank() || peerNodeId == localNodeId || peerChannel != activeChannel || peerPort <= 0) {
                        continue
                    }

                    val key = "udp_$peerNodeId"
                    val isNew = !discoveredPeers.containsKey(key)
                    discoveredPeers[key] = LanPeerEndpoint(
                        serviceKey = "lan_$peerNodeId",
                        host = senderAddr,
                        port = peerPort,
                        lastSeenMs = System.currentTimeMillis()
                    )
                    if (isNew) {
                        onPeerDiscovered()
                    }
                }
            }.onFailure { e ->
                Log.d(TAG, "UDP discovery listener detenido: ${e.message}")
            }
        }

        udpBroadcastJob = scope.launch {
            val beaconBytes = JSONObject().apply {
                put("type", UDP_BEACON_TYPE)
                put("nodeId", nodeId)
                put("channel", channel)
                put("tcpPort", tcpPort)
            }.toString().toByteArray(StandardCharsets.UTF_8)

            while (isActive) {
                broadcastUdpBeacon(beaconBytes)
                pruneStaleUdpPeers()
                delay(UDP_BROADCAST_INTERVAL_MS)
            }
        }
    }

    private fun broadcastUdpBeacon(beaconBytes: ByteArray) {
        val targets = resolveSubnetBroadcastAddresses()
        if (targets.isEmpty()) return
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                targets.forEach { addr ->
                    runCatching {
                        val packet = DatagramPacket(
                            beaconBytes,
                            beaconBytes.size,
                            addr,
                            UDP_DISCOVERY_PORT
                        )
                        socket.send(packet)
                    }
                }
            }
        }.onFailure { e ->
            Log.d(TAG, "Envío UDP broadcast omitido: ${e.message}")
        }
    }

    private fun resolveSubnetBroadcastAddresses(): Set<InetAddress> {
        val addresses = LinkedHashSet<InetAddress>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                nif.interfaceAddresses.forEach { ifaceAddr ->
                    val broadcast = ifaceAddr.broadcast
                    if (broadcast is Inet4Address) {
                        addresses.add(broadcast)
                    }
                }
            }
        }
        runCatching {
            addresses.add(InetAddress.getByName("255.255.255.255"))
        }
        return addresses
    }

    private fun pruneStaleUdpPeers() {
        val now = System.currentTimeMillis()
        discoveredPeers.entries.removeIf { (key, peer) ->
            key.startsWith("udp_") && (now - peer.lastSeenMs) > UDP_PEER_STALE_MS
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
                            val peerNodeId = serviceInfo.serviceName.removePrefix(activeChannelPrefix)
                            val isNew = !discoveredPeers.containsKey(serviceInfo.serviceName)
                            discoveredPeers[serviceInfo.serviceName] = LanPeerEndpoint(
                                serviceKey = "lan_$peerNodeId",
                                host = host,
                                port = port,
                                lastSeenMs = System.currentTimeMillis()
                            )
                            if (isNew) {
                                onPeerDiscovered()
                            }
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

        udpBroadcastJob?.cancel()
        udpBroadcastJob = null
        udpListenJob?.cancel()
        udpListenJob = null
        runCatching { udpListenSocket?.close() }
        udpListenSocket = null

        serverJob?.cancel()
        serverJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        localTcpPort = -1
        discoveredPeers.clear()
        _isActive.value = false
    }

    fun sendJsonToAll(json: JSONObject, excludeTransportId: String? = null) {
        if (discoveredPeers.isEmpty()) return
        // Deduplicate endpoints by host:port so NSD + UDP discoveries don't double-send
        val uniqueTargets = discoveredPeers.values
            .distinctBy { "${it.host.hostAddress}:${it.port}" }
        scope.launch {
            uniqueTargets.forEach { peer ->
                if (peer.serviceKey == excludeTransportId) return@forEach
                runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(peer.host, peer.port), CONNECT_TIMEOUT_MS)
                        socket.soTimeout = SOCKET_TIMEOUT_MS
                        PacketFrameCodec.writeJsonFrame(socket.getOutputStream(), json)
                    }
                }.onFailure { e ->
                    Log.d(TAG, "Envío LAN falló para ${peer.serviceKey}: ${e.message}")
                }
            }
        }
    }

    fun sendVoiceToAll(metaJson: JSONObject, audioFile: File, excludeTransportId: String? = null) {
        if (discoveredPeers.isEmpty() || !audioFile.exists()) return
        val uniqueTargets = discoveredPeers.values
            .distinctBy { "${it.host.hostAddress}:${it.port}" }
        scope.launch {
            uniqueTargets.forEach { peer ->
                if (peer.serviceKey == excludeTransportId) return@forEach
                runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(peer.host, peer.port), CONNECT_TIMEOUT_MS)
                        socket.soTimeout = SOCKET_TIMEOUT_MS
                        PacketFrameCodec.writeVoiceFrame(socket.getOutputStream(), metaJson, audioFile)
                    }
                }.onFailure { e ->
                    Log.d(TAG, "Envío voz LAN falló para ${peer.serviceKey}: ${e.message}")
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
            Log.d(TAG, "Error leyendo paquete LAN: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "LanNsdTransport"
        private const val SERVICE_TYPE = "_radiolink._tcp."
        private const val UDP_DISCOVERY_PORT = 45454
        private const val UDP_BROADCAST_INTERVAL_MS = 3_000L
        private const val UDP_PEER_STALE_MS = 18_000L
        private const val UDP_BEACON_TYPE = "VOXMESH_UDP_BEACON"
        private const val CONNECT_TIMEOUT_MS = 3_000
        private const val SOCKET_TIMEOUT_MS = 8_000
    }
}
