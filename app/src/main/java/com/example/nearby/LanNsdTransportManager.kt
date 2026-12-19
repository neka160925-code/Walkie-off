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
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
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

private class PersistentSocketChannel(
    val peerKey: String,
    val host: InetAddress,
    val port: Int,
    val socket: Socket,
    val output: DataOutputStream,
    val writeLock: Any = Any()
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
    private val onImagePacketReceived: (transportId: String, metaJson: JSONObject, imageFile: File) -> Unit = { _, _, _ -> },
    private val onPeerDiscovered: () -> Unit = {}
) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isActive = MutableStateFlow(false)
    val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private val _localIpAddress = MutableStateFlow<String?>(resolveLocalWifiIpv4(context))
    val localIpAddress: StateFlow<String?> = _localIpAddress.asStateFlow()

    private val discoveredPeers = ConcurrentHashMap<String, LanPeerEndpoint>()

    // Persistent TCP sockets per remote IP for uninterrupted, zero-jitter LAN link
    private val activeTcpSockets = ConcurrentHashMap<String, Socket>()
    private val activeChannels = ConcurrentHashMap<String, PersistentSocketChannel>()
    private val connectingIps = ConcurrentHashMap<String, Boolean>()
    private val reconnectJobs = ConcurrentHashMap<String, Job>()

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var tcpSubnetScanJob: Job? = null
    private var keepAliveJob: Job? = null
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

        // 2. Maintain persistent TCP connections with KEEP_ALIVE heartbeat every 4 seconds
        startKeepAliveLoop()

        // 3. Fast parallel /24 TCP subnet sweep on port 45455 every 5 seconds (150ms timeout/IP)
        startTcpSubnetScanner()

        // 4. Directed Subnet UDP Broadcast every 2 seconds (InterfaceAddress.getBroadcast())
        startUdpDiscovery(nodeId = nodeId, channel = channel, tcpPort = port)

        // 5. NsdManager (mDNS / DNS-SD)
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

        val replyJson = openAndHandshakePersistentSocket(
            hostIp = hostPart,
            port = port,
            connectTimeoutMs = MANUAL_CONNECT_TIMEOUT_MS,
            readTimeoutMs = MANUAL_READ_TIMEOUT_MS,
            pinAsManual = true
        ) ?: return@withContext ManualIpConnectResult.Unreachable(hostPart, port)

        val peerChannel = replyJson.optInt("channel", activeChannel)
        val peerName = replyJson.optString("senderName", hostPart).ifBlank { hostPart }

        if (peerChannel != activeChannel) {
            closePersistentChannel(hostPart)
            return@withContext ManualIpConnectResult.WrongChannel(peerName, peerChannel)
        }

        ManualIpConnectResult.Connected(peerName = peerName, ipAddress = hostPart)
    }

    private fun startKeepAliveLoop() {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch(Dispatchers.IO) {
            while (isActive && _isActive.value) {
                delay(KEEP_ALIVE_INTERVAL_MS)
                val keepAliveJson = JSONObject().apply {
                    put("packetType", PACKET_KEEP_ALIVE)
                    put("senderId", localNodeId)
                    put("channel", activeChannel)
                    put("tcpPort", localTcpPort)
                    put("timestamp", System.currentTimeMillis())
                }

                // Send KEEP_ALIVE over every open persistent socket; auto-reconnect immediately if broken
                val snapshot = activeChannels.entries.toList()
                snapshot.forEach { (peerIp, channel) ->
                    val ok = writeJsonOnPersistentChannel(channel, keepAliveJson)
                    if (!ok) {
                        Log.d(TAG, "KEEP_ALIVE falló en $peerIp — reconectando inmediatamente")
                        closePersistentChannel(peerIp)
                        findPeerByIp(peerIp)?.let { peer ->
                            scheduleImmediateReconnect(peer)
                        }
                    }
                }

                // Also ensure any known discovered peer without an open socket connects right away
                discoveredPeers.values
                    .distinctBy { it.host.hostAddress }
                    .forEach { peer ->
                        val ip = peer.host.hostAddress ?: return@forEach
                        val existing = activeTcpSockets[ip]
                        if (existing == null || existing.isClosed || !existing.isConnected) {
                            ensurePersistentSocketAsync(peer)
                        }
                    }
            }
        }
    }

    private fun startTcpSubnetScanner() {
        tcpSubnetScanJob?.cancel()
        tcpSubnetScanJob = scope.launch(Dispatchers.IO) {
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
        val connectedIps = activeTcpSockets.entries
            .filter { !it.value.isClosed && it.value.isConnected }
            .map { it.key }
            .toSet()

        (1..254)
            .filter { it != ownLastOctet }
            .map { hostOctet ->
                async(Dispatchers.IO) {
                    val candidateIp = "$subnetPrefix$hostOctet"
                    if (candidateIp in connectedIps) return@async
                    semaphore.withPermit {
                        if (!isActive) return@withPermit
                        openAndHandshakePersistentSocket(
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

    private fun ensurePersistentSocketAsync(peer: LanPeerEndpoint) {
        val ip = peer.host.hostAddress ?: return
        val current = activeTcpSockets[ip]
        if (current != null && !current.isClosed && current.isConnected) return
        if (connectingIps.putIfAbsent(ip, true) != null) return

        scope.launch(Dispatchers.IO) {
            try {
                openAndHandshakePersistentSocket(
                    hostIp = ip,
                    port = peer.port,
                    connectTimeoutMs = CONNECT_TIMEOUT_MS,
                    readTimeoutMs = MANUAL_READ_TIMEOUT_MS,
                    pinAsManual = peer.isManualPinned
                )
            } finally {
                connectingIps.remove(ip)
            }
        }
    }

    private fun scheduleImmediateReconnect(peer: LanPeerEndpoint) {
        val ip = peer.host.hostAddress ?: return
        if (!_isActive.value) return
        if (reconnectJobs[ip]?.isActive == true) return

        reconnectJobs[ip] = scope.launch(Dispatchers.IO) {
            val delaysMs = longArrayOf(300L, 1_200L, 2_500L)
            for (waitMs in delaysMs) {
                delay(waitMs)
                if (!isActive || !_isActive.value) return@launch
                val current = activeTcpSockets[ip]
                if (current != null && !current.isClosed && current.isConnected) return@launch

                val reply = openAndHandshakePersistentSocket(
                    hostIp = ip,
                    port = peer.port,
                    connectTimeoutMs = CONNECT_TIMEOUT_MS,
                    readTimeoutMs = MANUAL_READ_TIMEOUT_MS,
                    pinAsManual = peer.isManualPinned
                )
                if (reply != null) {
                    return@launch
                }
            }
        }
    }

    /**
     * Opens a persistent TCP socket to [hostIp]:[port], performs a live PRESENCE handshake,
     * registers the open socket in [activeTcpSockets], and launches a continuous reader loop.
     */
    private fun openAndHandshakePersistentSocket(
        hostIp: String,
        port: Int,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        pinAsManual: Boolean
    ): JSONObject? {
        var socket: Socket? = null
        return try {
            val remoteAddr = InetAddress.getByName(hostIp)
            val s = Socket().apply {
                tcpNoDelay = true
                keepAlive = true
                connect(InetSocketAddress(remoteAddr, port), connectTimeoutMs)
                soTimeout = readTimeoutMs
            }
            socket = s

            val dis = DataInputStream(BufferedInputStream(s.getInputStream()))
            val dos = DataOutputStream(BufferedOutputStream(s.getOutputStream()))

            val handshakePayload = JSONObject(presenceJsonProvider().toString()).apply {
                put("tcpPort", localTcpPort)
                put("replyRequested", true)
            }
            PacketFrameCodec.writeJsonFrame(dos, handshakePayload)

            val response = PacketFrameCodec.readFrame(dis, voiceClipsDir)
            if (response !is DecodedSocketPacket.JsonControl) {
                runCatching { s.close() }
                return null
            }

            val replyJson = response.json
            val peerNodeId = replyJson.optString("senderId")
            val peerChannel = replyJson.optInt("channel", -1)
            val peerPort = replyJson.optInt("tcpPort", port).takeIf { it in 1..65535 } ?: port

            if (peerNodeId.isBlank() || peerNodeId == localNodeId || peerChannel != activeChannel) {
                runCatching { s.close() }
                return replyJson
            }

            val peerEndpoint = registerPeerEndpoint(
                hostIp = hostIp,
                remoteAddr = remoteAddr,
                peerNodeId = peerNodeId,
                peerPort = peerPort,
                pinAsManual = pinAsManual
            )

            // Promote socket to persistent long-lived connection
            s.soTimeout = PERSISTENT_READ_TIMEOUT_MS
            val channel = PersistentSocketChannel(
                peerKey = hostIp,
                host = remoteAddr,
                port = peerPort,
                socket = s,
                output = dos
            )
            installPersistentChannel(channel)
            onJsonPacketReceived(peerEndpoint.serviceKey, replyJson)

            // Launch dedicated continuous reader loop for this persistent TCP socket
            launchPersistentReaderLoop(channel, dis, peerEndpoint)
            replyJson
        } catch (_: Throwable) {
            runCatching { socket?.close() }
            null
        }
    }

    private fun registerPeerEndpoint(
        hostIp: String,
        remoteAddr: InetAddress,
        peerNodeId: String,
        peerPort: Int,
        pinAsManual: Boolean
    ): LanPeerEndpoint {
        val serviceKey = "lan_$peerNodeId"
        val mapKey = if (pinAsManual || discoveredPeers.containsKey("manual_$hostIp")) {
            "manual_$hostIp"
        } else {
            "tcp_$hostIp"
        }
        val isNew = !discoveredPeers.containsKey(mapKey)
        val endpoint = LanPeerEndpoint(
            serviceKey = serviceKey,
            host = remoteAddr,
            port = peerPort,
            lastSeenMs = System.currentTimeMillis(),
            isManualPinned = pinAsManual || mapKey.startsWith("manual_")
        )
        discoveredPeers[mapKey] = endpoint
        if (isNew) {
            onPeerDiscovered()
        }
        return endpoint
    }

    private fun installPersistentChannel(newChannel: PersistentSocketChannel) {
        val previous = activeChannels.put(newChannel.peerKey, newChannel)
        activeTcpSockets[newChannel.peerKey] = newChannel.socket
        if (previous != null && previous.socket !== newChannel.socket) {
            runCatching { previous.socket.close() }
        }
    }

    private fun closePersistentChannel(peerIp: String, expectedSocket: Socket? = null) {
        val existing = activeChannels[peerIp]
        if (expectedSocket != null && existing != null && existing.socket !== expectedSocket) {
            return
        }
        activeChannels.remove(peerIp)?.let { runCatching { it.socket.close() } }
        activeTcpSockets.remove(peerIp)?.let { runCatching { it.close() } }
    }

    private fun launchPersistentReaderLoop(
        channel: PersistentSocketChannel,
        dis: DataInputStream,
        initialPeer: LanPeerEndpoint
    ) {
        scope.launch(Dispatchers.IO) {
            var currentPeer = initialPeer
            try {
                while (isActive && _isActive.value && !channel.socket.isClosed) {
                    val packet = PacketFrameCodec.readFrame(dis, voiceClipsDir) ?: break
                    touchPeerLastSeen(channel.peerKey)
                    when (packet) {
                        is DecodedSocketPacket.JsonControl -> {
                            val json = packet.json
                            val packetType = json.optString("packetType")
                            if (packetType == PACKET_KEEP_ALIVE) {
                                // Heartbeat received — link is healthy
                                continue
                            }
                            val senderId = json.optString("senderId")
                            val transportId = if (senderId.isNotBlank()) "lan_$senderId" else currentPeer.serviceKey
                            if (senderId.isNotBlank() && senderId != localNodeId) {
                                val peerPort = json.optInt("tcpPort", currentPeer.port)
                                    .takeIf { it in 1..65535 } ?: currentPeer.port
                                currentPeer = registerPeerEndpoint(
                                    hostIp = channel.peerKey,
                                    remoteAddr = channel.host,
                                    peerNodeId = senderId,
                                    peerPort = peerPort,
                                    pinAsManual = currentPeer.isManualPinned
                                )
                            }
                            if ((packetType == "PRESENCE" || packetType == "HELLO") &&
                                json.optBoolean("replyRequested", false)
                            ) {
                                val reply = JSONObject(presenceJsonProvider().toString()).apply {
                                    put("tcpPort", localTcpPort)
                                    put("replyRequested", false)
                                }
                                writeJsonOnPersistentChannel(channel, reply)
                            }
                            onJsonPacketReceived(transportId, json)
                        }
                        is DecodedSocketPacket.VoiceTransfer -> {
                            val senderId = packet.metaJson.optString("senderId")
                            val transportId = if (senderId.isNotBlank()) "lan_$senderId" else currentPeer.serviceKey
                            onVoicePacketReceived(transportId, packet.metaJson, packet.audioFile)
                        }
                        is DecodedSocketPacket.ImageTransfer -> {
                            val senderId = packet.metaJson.optString("senderId")
                            val transportId = if (senderId.isNotBlank()) "lan_$senderId" else currentPeer.serviceKey
                            onImagePacketReceived(transportId, packet.metaJson, packet.imageFile)
                        }
                    }
                }
            } catch (e: Throwable) {
                Log.d(TAG, "Socket TCP persistente cerrado (${channel.peerKey}): ${e.message}")
            } finally {
                val wasCurrent = activeChannels[channel.peerKey]?.socket === channel.socket
                closePersistentChannel(channel.peerKey, expectedSocket = channel.socket)
                if (wasCurrent && _isActive.value) {
                    scheduleImmediateReconnect(currentPeer)
                }
            }
        }
    }

    private fun writeJsonOnPersistentChannel(channel: PersistentSocketChannel, json: JSONObject): Boolean {
        if (channel.socket.isClosed || !channel.socket.isConnected) return false
        return runCatching {
            synchronized(channel.writeLock) {
                PacketFrameCodec.writeJsonFrame(channel.output, json)
            }
            true
        }.getOrDefault(false)
    }

    private fun writeVoiceOnPersistentChannel(
        channel: PersistentSocketChannel,
        metaJson: JSONObject,
        audioFile: File
    ): Boolean {
        if (channel.socket.isClosed || !channel.socket.isConnected) return false
        return runCatching {
            synchronized(channel.writeLock) {
                PacketFrameCodec.writeVoiceFrame(channel.output, metaJson, audioFile)
            }
            true
        }.getOrDefault(false)
    }

    private fun writeImageOnPersistentChannel(
        channel: PersistentSocketChannel,
        metaJson: JSONObject,
        imageFile: File
    ): Boolean {
        if (channel.socket.isClosed || !channel.socket.isConnected) return false
        return runCatching {
            synchronized(channel.writeLock) {
                PacketFrameCodec.writeImageFrame(channel.output, metaJson, imageFile)
            }
            true
        }.getOrDefault(false)
    }

    private fun touchPeerLastSeen(hostIp: String) {
        val now = System.currentTimeMillis()
        discoveredPeers.forEach { (key, peer) ->
            if (peer.host.hostAddress == hostIp) {
                discoveredPeers[key] = peer.copy(lastSeenMs = now)
            }
        }
    }

    private fun findPeerByIp(hostIp: String): LanPeerEndpoint? {
        return discoveredPeers.values.firstOrNull { it.host.hostAddress == hostIp }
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
                    val peer = LanPeerEndpoint(
                        serviceKey = "lan_$peerNodeId",
                        host = senderAddr,
                        port = peerPort,
                        lastSeenMs = System.currentTimeMillis()
                    )
                    discoveredPeers[key] = peer
                    // Immediately open persistent TCP socket upon UDP discovery
                    ensurePersistentSocketAsync(peer)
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
        val targets = resolveDirectedSubnetBroadcastAddresses()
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

    /**
     * Computes exact directed subnet broadcast addresses (InterfaceAddress.getBroadcast(), e.g. 192.168.1.255)
     * across every active Wi-Fi / LAN network interface, falling back to 255.255.255.255 as secondary target.
     */
    private fun resolveDirectedSubnetBroadcastAddresses(): Set<InetAddress> {
        val directedAddresses = LinkedHashSet<InetAddress>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                nif.interfaceAddresses.forEach { ifaceAddr ->
                    val broadcast = ifaceAddr.broadcast
                    if (broadcast is Inet4Address && !broadcast.isLoopbackAddress) {
                        directedAddresses.add(broadcast)
                    }
                }
            }
        }
        runCatching {
            directedAddresses.add(InetAddress.getByName("255.255.255.255"))
        }
        return directedAddresses
    }

    private fun pruneStaleAutoPeers() {
        val now = System.currentTimeMillis()
        discoveredPeers.entries.removeIf { (key, peer) ->
            val ip = peer.host.hostAddress
            val hasOpenSocket = ip != null && activeTcpSockets[ip]?.let { !it.isClosed && it.isConnected } == true
            !peer.isManualPinned &&
                !hasOpenSocket &&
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
                            val peer = LanPeerEndpoint(
                                serviceKey = "lan_$peerNodeId",
                                host = host,
                                port = port,
                                lastSeenMs = System.currentTimeMillis()
                            )
                            discoveredPeers[serviceInfo.serviceName] = peer
                            ensurePersistentSocketAsync(peer)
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
        _isActive.value = false

        val mgr = nsdManager
        registrationListener?.let { listener ->
            runCatching { mgr?.unregisterService(listener) }
        }
        registrationListener = null

        discoveryListener?.let { listener ->
            runCatching { mgr?.stopServiceDiscovery(listener) }
        }
        discoveryListener = null

        keepAliveJob?.cancel()
        keepAliveJob = null

        tcpSubnetScanJob?.cancel()
        tcpSubnetScanJob = null

        reconnectJobs.values.forEach { it.cancel() }
        reconnectJobs.clear()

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

        activeChannels.keys.toList().forEach { closePersistentChannel(it) }
        activeTcpSockets.values.forEach { runCatching { it.close() } }
        activeTcpSockets.clear()
        activeChannels.clear()
        connectingIps.clear()

        localTcpPort = TCP_MESH_PORT
        discoveredPeers.clear()
    }

    fun sendJsonToAll(json: JSONObject, excludeTransportId: String? = null) {
        if (discoveredPeers.isEmpty() && activeChannels.isEmpty()) return
        val outboundJson = JSONObject(json.toString()).apply {
            if (!has("tcpPort")) put("tcpPort", localTcpPort)
        }
        val uniqueTargets = discoveredPeers.values
            .distinctBy { it.host.hostAddress }

        scope.launch(Dispatchers.IO) {
            uniqueTargets.forEach { peer ->
                if (peer.serviceKey == excludeTransportId) return@forEach
                val ip = peer.host.hostAddress ?: return@forEach
                val channel = activeChannels[ip]
                if (channel != null && writeJsonOnPersistentChannel(channel, outboundJson)) {
                    return@forEach
                }
                // Persistent channel was missing or dropped — reconnect & send directly
                if (channel != null) {
                    closePersistentChannel(ip, expectedSocket = channel.socket)
                }
                val reconnected = openAndHandshakePersistentSocket(
                    hostIp = ip,
                    port = peer.port,
                    connectTimeoutMs = CONNECT_TIMEOUT_MS,
                    readTimeoutMs = MANUAL_READ_TIMEOUT_MS,
                    pinAsManual = peer.isManualPinned
                )
                val freshChannel = activeChannels[ip]
                if (reconnected != null && freshChannel != null) {
                    writeJsonOnPersistentChannel(freshChannel, outboundJson)
                }
            }
        }
    }

    fun sendVoiceToAll(metaJson: JSONObject, audioFile: File, excludeTransportId: String? = null) {
        if ((discoveredPeers.isEmpty() && activeChannels.isEmpty()) || !audioFile.exists()) return
        val uniqueTargets = discoveredPeers.values
            .distinctBy { it.host.hostAddress }

        scope.launch(Dispatchers.IO) {
            uniqueTargets.forEach { peer ->
                if (peer.serviceKey == excludeTransportId) return@forEach
                val ip = peer.host.hostAddress ?: return@forEach
                val channel = activeChannels[ip]
                if (channel != null && writeVoiceOnPersistentChannel(channel, metaJson, audioFile)) {
                    return@forEach
                }
                if (channel != null) {
                    closePersistentChannel(ip, expectedSocket = channel.socket)
                }
                val reconnected = openAndHandshakePersistentSocket(
                    hostIp = ip,
                    port = peer.port,
                    connectTimeoutMs = CONNECT_TIMEOUT_MS,
                    readTimeoutMs = MANUAL_READ_TIMEOUT_MS,
                    pinAsManual = peer.isManualPinned
                )
                val freshChannel = activeChannels[ip]
                if (reconnected != null && freshChannel != null) {
                    writeVoiceOnPersistentChannel(freshChannel, metaJson, audioFile)
                }
            }
        }
    }

    fun sendImageToAll(metaJson: JSONObject, imageFile: File, excludeTransportId: String? = null) {
        if ((discoveredPeers.isEmpty() && activeChannels.isEmpty()) || !imageFile.exists()) return
        val uniqueTargets = discoveredPeers.values
            .distinctBy { it.host.hostAddress }

        scope.launch(Dispatchers.IO) {
            uniqueTargets.forEach { peer ->
                if (peer.serviceKey == excludeTransportId) return@forEach
                val ip = peer.host.hostAddress ?: return@forEach
                val channel = activeChannels[ip]
                if (channel != null && writeImageOnPersistentChannel(channel, metaJson, imageFile)) {
                    return@forEach
                }
                if (channel != null) {
                    closePersistentChannel(ip, expectedSocket = channel.socket)
                }
                val reconnected = openAndHandshakePersistentSocket(
                    hostIp = ip,
                    port = peer.port,
                    connectTimeoutMs = CONNECT_TIMEOUT_MS,
                    readTimeoutMs = MANUAL_READ_TIMEOUT_MS,
                    pinAsManual = peer.isManualPinned
                )
                val freshChannel = activeChannels[ip]
                if (reconnected != null && freshChannel != null) {
                    writeImageOnPersistentChannel(freshChannel, metaJson, imageFile)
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
                    handleIncomingPersistentSocket(client)
                }
            }
        }
        return port
    }

    private fun handleIncomingPersistentSocket(socket: Socket) {
        val remoteAddr = socket.inetAddress
        val remoteIp = remoteAddr?.hostAddress ?: socket.hashCode().toString()
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.soTimeout = PERSISTENT_READ_TIMEOUT_MS

            val dis = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val dos = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))

            // Read first frame to validate peer & channel
            val firstPacket = PacketFrameCodec.readFrame(dis, voiceClipsDir)
            if (firstPacket == null) {
                runCatching { socket.close() }
                return
            }

            when (firstPacket) {
                is DecodedSocketPacket.JsonControl -> {
                    val json = firstPacket.json
                    val packetType = json.optString("packetType")
                    val peerNodeId = json.optString("senderId")
                    val peerChannel = json.optInt("channel", activeChannel)
                    val peerPort = json.optInt("tcpPort", TCP_MESH_PORT)
                        .takeIf { it in 1..65535 } ?: TCP_MESH_PORT

                    // Reply immediately if peer is probing / handshaking
                    if ((packetType == "PRESENCE" || packetType == "HELLO") &&
                        json.optBoolean("replyRequested", false)
                    ) {
                        val reply = JSONObject(presenceJsonProvider().toString()).apply {
                            put("tcpPort", localTcpPort)
                            put("replyRequested", false)
                        }
                        runCatching {
                            PacketFrameCodec.writeJsonFrame(dos, reply)
                        }
                    }

                    if (remoteAddr == null || peerNodeId.isBlank() || peerNodeId == localNodeId ||
                        peerChannel != activeChannel
                    ) {
                        runCatching { socket.close() }
                        return
                    }

                    val peerEndpoint = registerPeerEndpoint(
                        hostIp = remoteIp,
                        remoteAddr = remoteAddr,
                        peerNodeId = peerNodeId,
                        peerPort = peerPort,
                        pinAsManual = discoveredPeers.containsKey("manual_$remoteIp")
                    )

                    val channel = PersistentSocketChannel(
                        peerKey = remoteIp,
                        host = remoteAddr,
                        port = peerPort,
                        socket = socket,
                        output = dos
                    )
                    installPersistentChannel(channel)
                    if (packetType != PACKET_KEEP_ALIVE) {
                        onJsonPacketReceived(peerEndpoint.serviceKey, json)
                    }

                    // Stay open as a persistent bidirectional TCP channel
                    launchPersistentReaderLoop(channel, dis, peerEndpoint)
                }
                is DecodedSocketPacket.VoiceTransfer -> {
                    val senderId = firstPacket.metaJson.optString("senderId")
                    val transportId = if (senderId.isNotBlank()) "lan_$senderId" else "lan_$remoteIp"
                    onVoicePacketReceived(transportId, firstPacket.metaJson, firstPacket.audioFile)
                    runCatching { socket.close() }
                }
                is DecodedSocketPacket.ImageTransfer -> {
                    val senderId = firstPacket.metaJson.optString("senderId")
                    val transportId = if (senderId.isNotBlank()) "lan_$senderId" else "lan_$remoteIp"
                    onImagePacketReceived(transportId, firstPacket.metaJson, firstPacket.imageFile)
                    runCatching { socket.close() }
                }
            }
        } catch (e: Throwable) {
            Log.d(TAG, "Conexión entrante LAN cerrada ($remoteIp): ${e.message}")
            runCatching { socket.close() }
        }
    }

    companion object {
        private const val TAG = "LanNsdTransport"
        private const val SERVICE_TYPE = "_radiolink._tcp."
        const val TCP_MESH_PORT = 45455
        private const val UDP_DISCOVERY_PORT = 45454
        private const val UDP_BROADCAST_INTERVAL_MS = 2_000L
        private const val KEEP_ALIVE_INTERVAL_MS = 4_000L
        private const val TCP_SUBNET_SCAN_INTERVAL_MS = 5_000L
        private const val TCP_SCAN_CONNECT_TIMEOUT_MS = 150
        private const val TCP_SCAN_READ_TIMEOUT_MS = 1_200
        private const val TCP_SCAN_MAX_CONCURRENCY = 48
        private const val MANUAL_CONNECT_TIMEOUT_MS = 2_500
        private const val MANUAL_READ_TIMEOUT_MS = 2_500
        private const val PERSISTENT_READ_TIMEOUT_MS = 15_000
        private const val AUTO_PEER_STALE_MS = 25_000L
        private const val UDP_BEACON_TYPE = "VOXMESH_UDP_BEACON"
        private const val PACKET_KEEP_ALIVE = "KEEP_ALIVE"
        private const val CONNECT_TIMEOUT_MS = 2_500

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
