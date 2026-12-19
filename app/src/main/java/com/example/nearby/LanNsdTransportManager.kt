package com.example.nearby

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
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
    val lastSeenMs: Long = System.currentTimeMillis(),
    val isManualPinned: Boolean = false
)

sealed interface ManualIpConnectResult {
    data class Connected(val peerName: String, val ipAddress: String) : ManualIpConnectResult
    data class WrongChannel(val peerName: String, val peerChannel: Int) : ManualIpConnectResult
    data class InvalidIp(val rawInput: String) : ManualIpConnectResult
    data object SelfIp : ManualIpConnectResult
    data class Unreachable(val ipAddress: String, val port: Int) : ManualIpConnectResult
}

class LanNsdTransportManager(
    private val context: Context,
    private val voiceClipsDir: File,
    private val presenceJsonProvider: () -> JSONObject,
    private val onJsonPacketReceived: (transportId: String, json: JSONObject) -> Unit,
    private val onVoicePacketReceived: (transportId: String, metaJson: JSONObject, audioFile: File) -> Unit,
    private val onPeerDiscovered: () -> Unit = {}
) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isActive = MutableStateFlow(false)
    val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private val _localIpAddress = MutableStateFlow<String?>(resolveLocalWifiIpv4(context))
    val localIpAddress: StateFlow<String?> = _localIpAddress.asStateFlow()

    private val discoveredPeers = ConcurrentHashMap<String, LanPeerEndpoint>()

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var tcpSubnetScanJob: Job? = null
    private var udpListenSocket: DatagramSocket? = null
    private var udpListenJob: Job? = null
    private var udpBroadcastJob: Job? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    private var localNodeId: String = ""
    private var activeChannel: Int = 1
    @Volatile
    private var localTcpPort: Int = TCP_MESH_PORT
    private var localServiceName: String = ""
    private var activeChannelPrefix: String = ""

    fun refreshLocalIpAddress(): String? {
        val ip = resolveLocalWifiIpv4(context)
        _localIpAddress.value = ip
        return ip
    }

    fun getListeningPort(): Int = localTcpPort

    fun start(nodeId: String, channel: Int) {
        stop()
        localNodeId = nodeId
        activeChannel = channel
        refreshLocalIpAddress()

        // 1. Bind lightweight TCP ServerSocket on fixed port 45455 (fallback to ephemeral if unavailable)
        val port = startServerSocket()
        if (port <= 0) return
        localTcpPort = port
        _isActive.value = true

        activeChannelPrefix = "voxmesh_ch${channel}_"
        localServiceName = "${activeChannelPrefix}${nodeId}"

        // 2. Start fast parallel /24 TCP subnet sweep on port 45455 every 5 seconds (150ms timeout/IP)
        //    Works even when routers block mDNS & UDP broadcast (AP Isolation / office Wi-Fi).
        startTcpSubnetScanner()

        // 3. Start local UDP Broadcast fallback (port 45454 every 3s)
        startUdpDiscovery(nodeId = nodeId, channel = channel, tcpPort = port)

        // 4. Start NsdManager (mDNS / DNS-SD)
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
                Log.d(TAG, "NSD registration failed: $errorCode (TCP 45455 + UDP broadcast activos)")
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
            Log.d(TAG, "NsdManager omitido (TCP 45455 + UDP broadcast activos): ${e.message}")
        }
    }

    suspend fun connectToManualIp(rawInput: String): ManualIpConnectResult = withContext(Dispatchers.IO) {
        val cleaned = rawInput.trim()
        val (hostPart, port) = if (cleaned.contains(":")) {
            val parts = cleaned.split(":", limit = 2)
            val parsedPort = parts[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: TCP_MESH_PORT
            parts[0].trim() to parsedPort
        } else {
            cleaned to TCP_MESH_PORT
        }

        if (!isValidIpv4Address(hostPart)) {
            return@withContext ManualIpConnectResult.InvalidIp(rawInput)
        }

        val myIp = refreshLocalIpAddress()
        if (myIp != null && hostPart == myIp && port == localTcpPort) {
            return@withContext ManualIpConnectResult.SelfIp
        }

        val replyJson = probeTcpPeerAndHandshake(
            hostIp = hostPart,
            port = port,
            connectTimeoutMs = MANUAL_CONNECT_TIMEOUT_MS,
            readTimeoutMs = MANUAL_READ_TIMEOUT_MS,
            pinAsManual = true
        ) ?: return@withContext ManualIpConnectResult.Unreachable(hostPart, port)

        val peerChannel = replyJson.optInt("channel", activeChannel)
        val peerName = replyJson.optString("senderName", hostPart).ifBlank { hostPart }

        if (peerChannel != activeChannel) {
            return@withContext ManualIpConnectResult.WrongChannel(peerName, peerChannel)
        }

        ManualIpConnectResult.Connected(peerName = peerName, ipAddress = hostPart)
    }

    private fun startTcpSubnetScanner() {
        tcpSubnetScanJob?.cancel()
        tcpSubnetScanJob = scope.launch(Dispatchers.IO) {
            // Brief startup delay so ServerSocket(45455) is fully ready before scanning
            delay(350L)
            while (isActive) {
                val localIp = refreshLocalIpAddress()
                if (localIp != null) {
                    val octets = localIp.split(".")
                    if (octets.size == 4) {
                        val prefix = "${octets[0]}.${octets[1]}.${octets[2]}."
                        val ownLastOctet = octets[3].toIntOrNull() ?: -1
                        scanSubnet24(prefix, ownLastOctet)
                    }
                }
                pruneStaleAutoPeers()
                delay(TCP_SUBNET_SCAN_INTERVAL_MS)
            }
        }
    }

    private suspend fun scanSubnet24(subnetPrefix: String, ownLastOctet: Int) = coroutineScope {
        val semaphore = Semaphore(TCP_SCAN_MAX_CONCURRENCY)
        val now = System.currentTimeMillis()
        val recentlyConfirmedIps = discoveredPeers.values
            .filter { (now - it.lastSeenMs) < TCP_RECENT_SKIP_MS }
            .mapNotNull { it.host.hostAddress }
            .toSet()

        (1..254)
            .filter { it != ownLastOctet }
            .map { hostOctet ->
                async(Dispatchers.IO) {
                    val candidateIp = "$subnetPrefix$hostOctet"
                    if (candidateIp in recentlyConfirmedIps) return@async
                    semaphore.withPermit {
                        if (!isActive) return@withPermit
                        probeTcpPeerAndHandshake(
                            hostIp = candidateIp,
                            port = TCP_MESH_PORT,
                            connectTimeoutMs = TCP_SCAN_CONNECT_TIMEOUT_MS,
                            readTimeoutMs = TCP_SCAN_READ_TIMEOUT_MS,
                            pinAsManual = false
                        )
                    }
                }
            }
            .awaitAll()
    }

    private fun probeTcpPeerAndHandshake(
        hostIp: String,
        port: Int,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        pinAsManual: Boolean
    ): JSONObject? {
        return runCatching {
            val remoteAddr = InetAddress.getByName(hostIp)
            Socket().use { socket ->
                socket.connect(InetSocketAddress(remoteAddr, port), connectTimeoutMs)
                socket.soTimeout = readTimeoutMs

                val handshakePayload = JSONObject(presenceJsonProvider().toString()).apply {
                    put("tcpPort", localTcpPort)
                    put("replyRequested", true)
                }
                PacketFrameCodec.writeJsonFrame(socket.getOutputStream(), handshakePayload)

                val response = PacketFrameCodec.readFrame(socket.getInputStream(), voiceClipsDir)
                if (response is DecodedSocketPacket.JsonControl) {
                    val replyJson = response.json
                    val peerNodeId = replyJson.optString("senderId")
                    val peerChannel = replyJson.optInt("channel", -1)
                    val peerPort = replyJson.optInt("tcpPort", port).takeIf { it in 1..65535 } ?: port

                    if (peerNodeId.isNotBlank() && peerNodeId != localNodeId && peerChannel == activeChannel) {
                        val key = if (pinAsManual) "manual_$hostIp" else "tcp_$hostIp"
                        val isNew = !discoveredPeers.containsKey(key)
                        discoveredPeers[key] = LanPeerEndpoint(
                            serviceKey = "lan_$peerNodeId",
                            host = remoteAddr,
                            port = peerPort,
                            lastSeenMs = System.currentTimeMillis(),
                            isManualPinned = pinAsManual
                        )
                        onJsonPacketReceived("lan_$peerNodeId", replyJson)
                        if (isNew) {
                            onPeerDiscovered()
                        }
                    }
                    replyJson
                } else {
                    null
                }
            }
        }.getOrNull()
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
                pruneStaleAutoPeers()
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

    private fun pruneStaleAutoPeers() {
        val now = System.currentTimeMillis()
        discoveredPeers.entries.removeIf { (key, peer) ->
            !peer.isManualPinned &&
                (key.startsWith("udp_") || key.startsWith("tcp_")) &&
                (now - peer.lastSeenMs) > AUTO_PEER_STALE_MS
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

        tcpSubnetScanJob?.cancel()
        tcpSubnetScanJob = null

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
        localTcpPort = TCP_MESH_PORT
        discoveredPeers.clear()
        _isActive.value = false
    }

    fun sendJsonToAll(json: JSONObject, excludeTransportId: String? = null) {
        if (discoveredPeers.isEmpty()) return
        val outboundJson = JSONObject(json.toString()).apply {
            if (!has("tcpPort")) put("tcpPort", localTcpPort)
        }
        // Deduplicate endpoints by host:port so NSD + UDP + TCP scan discoveries don't double-send
        val uniqueTargets = discoveredPeers.values
            .distinctBy { "${it.host.hostAddress}:${it.port}" }
        scope.launch {
            uniqueTargets.forEach { peer ->
                if (peer.serviceKey == excludeTransportId) return@forEach
                runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(peer.host, peer.port), CONNECT_TIMEOUT_MS)
                        socket.soTimeout = SOCKET_TIMEOUT_MS
                        PacketFrameCodec.writeJsonFrame(socket.getOutputStream(), outboundJson)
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
        val ss = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(TCP_MESH_PORT))
            }
        }.getOrElse { firstErr ->
            Log.w(TAG, "Puerto fijo $TCP_MESH_PORT ocupado (${firstErr.message}), usando puerto dinámico")
            runCatching { ServerSocket(0) }.getOrNull()
        } ?: return -1

        serverSocket = ss
        val port = ss.localPort
        serverJob = scope.launch(Dispatchers.IO) {
            while (isActive && !ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                launch(Dispatchers.IO) {
                    handleIncomingSocket(client)
                }
            }
        }
        return port
    }

    private fun handleIncomingSocket(socket: Socket) {
        val remoteAddr = socket.inetAddress
        val remoteIp = remoteAddr?.hostAddress ?: socket.hashCode().toString()
        runCatching {
            socket.soTimeout = SOCKET_TIMEOUT_MS
            socket.use { s ->
                when (val packet = PacketFrameCodec.readFrame(s.getInputStream(), voiceClipsDir)) {
                    is DecodedSocketPacket.JsonControl -> {
                        val json = packet.json
                        val packetType = json.optString("packetType")
                        val peerNodeId = json.optString("senderId")
                        val peerChannel = json.optInt("channel", activeChannel)
                        val peerPort = json.optInt("tcpPort", TCP_MESH_PORT)
                            .takeIf { it in 1..65535 } ?: TCP_MESH_PORT

                        val transportId = if (peerNodeId.isNotBlank()) "lan_$peerNodeId" else "lan_$remoteIp"

                        // Register/refresh incoming LAN peer if on the same active channel
                        if (remoteAddr != null && peerNodeId.isNotBlank() && peerNodeId != localNodeId &&
                            peerChannel == activeChannel
                        ) {
                            val key = "tcp_$remoteIp"
                            val existingManual = discoveredPeers["manual_$remoteIp"]
                            if (existingManual != null) {
                                discoveredPeers["manual_$remoteIp"] = existingManual.copy(
                                    serviceKey = transportId,
                                    port = peerPort,
                                    lastSeenMs = System.currentTimeMillis()
                                )
                            } else {
                                discoveredPeers[key] = LanPeerEndpoint(
                                    serviceKey = transportId,
                                    host = remoteAddr,
                                    port = peerPort,
                                    lastSeenMs = System.currentTimeMillis()
                                )
                            }
                        }

                        // Reply directly over the same TCP socket when peer is probing/handshaking
                        if ((packetType == "PRESENCE" || packetType == "HELLO") &&
                            json.optBoolean("replyRequested", false)
                        ) {
                            val reply = JSONObject(presenceJsonProvider().toString()).apply {
                                put("tcpPort", localTcpPort)
                                put("replyRequested", false)
                            }
                            runCatching {
                                PacketFrameCodec.writeJsonFrame(s.getOutputStream(), reply)
                            }
                        }

                        onJsonPacketReceived(transportId, json)
                    }
                    is DecodedSocketPacket.VoiceTransfer -> {
                        val senderId = packet.metaJson.optString("senderId")
                        val transportId = if (senderId.isNotBlank()) "lan_$senderId" else "lan_$remoteIp"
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
        const val TCP_MESH_PORT = 45455
        private const val UDP_DISCOVERY_PORT = 45454
        private const val UDP_BROADCAST_INTERVAL_MS = 3_000L
        private const val TCP_SUBNET_SCAN_INTERVAL_MS = 5_000L
        private const val TCP_SCAN_CONNECT_TIMEOUT_MS = 150
        private const val TCP_SCAN_READ_TIMEOUT_MS = 1_200
        private const val TCP_SCAN_MAX_CONCURRENCY = 48
        private const val TCP_RECENT_SKIP_MS = 10_000L
        private const val MANUAL_CONNECT_TIMEOUT_MS = 2_500
        private const val MANUAL_READ_TIMEOUT_MS = 2_500
        private const val AUTO_PEER_STALE_MS = 25_000L
        private const val UDP_BEACON_TYPE = "VOXMESH_UDP_BEACON"
        private const val CONNECT_TIMEOUT_MS = 2_500
        private const val SOCKET_TIMEOUT_MS = 8_000

        fun isValidIpv4Address(input: String): Boolean {
            val parts = input.split(".")
            if (parts.size != 4) return false
            return parts.all { part ->
                if (part.isEmpty() || part.length > 3) return false
                val n = part.toIntOrNull() ?: return false
                n in 0..255
            }
        }

        @Suppress("DEPRECATION")
        fun resolveLocalWifiIpv4(context: Context): String? {
            // 1. Prefer WifiManager IPv4 when connected to a Wi-Fi AP
            runCatching {
                val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val ipInt = wifiManager?.connectionInfo?.ipAddress ?: 0
                if (ipInt != 0) {
                    val ipStr = "${ipInt and 0xFF}.${ipInt shr 8 and 0xFF}.${ipInt shr 16 and 0xFF}.${ipInt shr 24 and 0xFF}"
                    if (ipStr != "0.0.0.0" && !ipStr.startsWith("127.")) {
                        return ipStr
                    }
                }
            }

            // 2. Fallback to NetworkInterface (covers Android Wi-Fi Hotspot / tethering / modern APIs)
            var fallbackPrivateIp: String? = null
            runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
                while (interfaces.hasMoreElements()) {
                    val nif = interfaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    val name = nif.name.orEmpty().lowercase()
                    val isWifiOrHotspot = name.startsWith("wlan") ||
                        name.startsWith("ap") ||
                        name.startsWith("swlan") ||
                        name.startsWith("eth")

                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val host = addr.hostAddress ?: continue
                            if (addr.isSiteLocalAddress) {
                                if (isWifiOrHotspot) return host
                                if (fallbackPrivateIp == null) fallbackPrivateIp = host
                            }
                        }
                    }
                }
            }
            return fallbackPrivateIp
        }
    }
}
