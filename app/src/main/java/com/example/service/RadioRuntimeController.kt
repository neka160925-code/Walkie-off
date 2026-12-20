package com.example.service

import android.content.Context
import android.net.Uri
import com.example.R
import com.example.audio.RadioAudioEngine
import com.example.data.LocalHistoryStore
import com.example.data.UserPreferencesRepository
import com.example.location.TacticalSensorLocationEngine
import com.example.media.LightPhotoCompressor
import com.example.model.AppTab
import com.example.model.ChatTarget
import com.example.model.ConnectedPeer
import com.example.model.ConnectionStatus
import com.example.model.DeliveryStatus
import com.example.model.IncomingBeaconState
import com.example.model.MessageType
import com.example.model.QuickAlertType
import com.example.model.RadarSubTab
import com.example.model.RadioMessage
import com.example.model.RadioUiState
import com.example.model.SharedMapPin
import com.example.nearby.LanNsdTransportManager
import com.example.nearby.ManualIpConnectResult
import com.example.nearby.MeshEvent
import com.example.nearby.NearbyMeshManager
import com.example.permissions.PermissionHelper
import com.example.update.ApkDownloadResult
import com.example.update.ApkInstallResult
import com.example.update.AppUpdater
import com.example.update.UpdateCheckResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class QuickReplyResult(
    val sentImmediately: Boolean,
    val channel: Int,
    val targetNodeId: String?,
    val targetCallsign: String?,
    val targetLabel: String,
    val messageText: String
)

class RadioRuntimeController private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val preferencesRepo = UserPreferencesRepository(appContext)
    private val historyStore = LocalHistoryStore(appContext)
    private val meshManager = NearbyMeshManager(
        context = appContext,
        voiceClipsDir = historyStore.voiceClipsDir,
        frequentPeersProvider = { _uiState.value.frequentPeers },
        onTcpPeerConnected = { deviceId, alias, ipAddress, port ->
            saveTcpPeerAsFrequent(deviceId, alias, ipAddress, port)
        }
    )
    private val audioEngine = RadioAudioEngine(
        context = appContext,
        voiceClipsDir = historyStore.voiceClipsDir,
        onExternalAudioInterrupt = { handleExternalAudioInterrupt() }
    )
    private val sensorLocationEngine = TacticalSensorLocationEngine(appContext)

    private val _uiState = MutableStateFlow(RadioUiState())
    val uiState: StateFlow<RadioUiState> = _uiState.asStateFlow()

    @Volatile
    private var isUiForeground: Boolean = false
    private var activePttMessageId: String? = null
    private var radioStartedForChannel: Int? = null
    private var isInitialized = false
    private var userExplicitlyStopped = false
    private var pendingInstallAfterPermission = false
    private var hardwareMonitorJob: Job? = null
    private var voiceExpirationPurgeJob: Job? = null
    private var pendingFlushRetryJob: Job? = null

    init {
        RadioNotificationHelper.ensureChannels(appContext)
        refreshPermissionsState()
        observeDataAndEngines()
        startVoiceExpirationPurgeLoop()
        startPendingQueueRetryLoop()
    }

    private fun observeDataAndEngines() {
        scope.launch {
            val nodeId = preferencesRepo.ensureNodeIdentity()
            val prefs = preferencesRepo.readCurrentPreferences()
            userExplicitlyStopped = prefs.userStoppedRadio
            val storedHistory = historyStore.loadMessages()
            _uiState.update {
                it.copy(
                    localNodeId = nodeId,
                    callsign = prefs.callsign,
                    zoneLabel = prefs.zoneLabel,
                    selectedChannel = prefs.selectedChannel,
                    useSpeakerphone = prefs.useSpeakerphone,
                    volumeLevel = prefs.volumeLevel,
                    beaconFlashEnabled = prefs.beaconFlashEnabled,
                    autoStartOnBoot = prefs.autoStartOnBoot,
                    liveRadioAutoPlay = prefs.liveRadioAutoPlay,
                    updateRepo = prefs.updateRepo,
                    frequentPeers = prefs.frequentPeers,
                    messages = storedHistory
                )
            }
            isInitialized = true
            purgeExpiredVoiceMessages()
            if (!userExplicitlyStopped && PermissionHelper.hasCoreRadioPermissions(appContext)) {
                MeshRadioService.start(appContext)
            }
            checkForAppUpdate(silent = true)
        }

        scope.launch {
            preferencesRepo.preferencesFlow.collect { prefs ->
                val channelChanged = _uiState.value.selectedChannel != prefs.selectedChannel
                val callsignChanged = _uiState.value.callsign != prefs.callsign
                userExplicitlyStopped = prefs.userStoppedRadio
                audioEngine.updateAudioOutput(prefs.useSpeakerphone, prefs.volumeLevel)
                if (callsignChanged) {
                    meshManager.updateCallsign(prefs.callsign)
                }
                meshManager.updateLocalPresence(
                    zoneLabel = prefs.zoneLabel,
                    geoFix = _uiState.value.localGeoFix,
                    broadcastNow = _uiState.value.zoneLabel != prefs.zoneLabel
                )
                _uiState.update { state ->
                    state.copy(
                        localNodeId = prefs.nodeId.ifBlank { state.localNodeId },
                        callsign = prefs.callsign,
                        zoneLabel = prefs.zoneLabel,
                        selectedChannel = prefs.selectedChannel,
                        useSpeakerphone = prefs.useSpeakerphone,
                        volumeLevel = prefs.volumeLevel,
                        beaconFlashEnabled = prefs.beaconFlashEnabled,
                        autoStartOnBoot = prefs.autoStartOnBoot,
                        liveRadioAutoPlay = prefs.liveRadioAutoPlay,
                        updateRepo = prefs.updateRepo,
                        frequentPeers = prefs.frequentPeers,
                        activeChatTarget = if (channelChanged) {
                            ChatTarget.ChannelBroadcast
                        } else {
                            state.activeChatTarget
                        },
                        lastPrivateReplyNodeId = if (channelChanged) null else state.lastPrivateReplyNodeId,
                        lastPrivateReplyCallsign = if (channelChanged) null else state.lastPrivateReplyCallsign,
                        selectedRadarPeerNodeId = if (channelChanged) null else state.selectedRadarPeerNodeId
                    )
                }
                if (isInitialized && channelChanged && _uiState.value.isServiceRunning) {
                    ensureMeshEnginesRunning(forceRestart = true)
                }
            }
        }

        scope.launch {
            sensorLocationEngine.localGeoFix.collect { fix ->
                meshManager.updateLocalPresence(
                    zoneLabel = _uiState.value.zoneLabel,
                    geoFix = fix,
                    broadcastNow = false
                )
                _uiState.update { it.copy(localGeoFix = fix) }
            }
        }

        scope.launch {
            sensorLocationEngine.azimuthDegrees.collect { deg ->
                _uiState.update { it.copy(deviceAzimuthDegrees = deg) }
            }
        }

        scope.launch {
            sensorLocationEngine.hasCompassSensor.collect { available ->
                _uiState.update { it.copy(hasCompassSensor = available) }
            }
        }

        scope.launch {
            meshManager.peers.collect { peers ->
                _uiState.update { state ->
                    val currentSelectedId = state.selectedRadarPeerNodeId
                    val validSelectedId = if (peers.any { it.nodeId == currentSelectedId }) {
                        currentSelectedId
                    } else {
                        peers.firstOrNull()?.nodeId
                    }
                    val updatedChatTarget = when (val currentTarget = state.activeChatTarget) {
                        is ChatTarget.PrivatePeer -> {
                            val matchingPeer = peers.firstOrNull { it.nodeId == currentTarget.nodeId }
                            if (matchingPeer != null && matchingPeer.callsign.isNotBlank()) {
                                currentTarget.copy(callsign = matchingPeer.callsign)
                            } else {
                                currentTarget
                            }
                        }
                        is ChatTarget.ChannelBroadcast -> currentTarget
                    }
                    state.copy(
                        connectedPeers = peers,
                        activeChatTarget = updatedChatTarget,
                        selectedRadarPeerNodeId = validSelectedId,
                        connectionStatus = computeConnectionStatus(
                            permissionsGranted = PermissionHelper.hasCoreRadioPermissions(appContext),
                            isTransmitting = state.isTransmitting,
                            isReceiving = state.activeReceiverName != null,
                            peersCount = peers.size,
                            isRadioActive = meshManager.isRadioActive.value
                        )
                    )
                }
                if (peers.isNotEmpty()) {
                    flushPendingMessages(peers)
                }
            }
        }

        scope.launch {
            meshManager.isRadioActive.collect { active ->
                _uiState.update { state ->
                    state.copy(
                        engineNearbyActive = active,
                        connectionStatus = computeConnectionStatus(
                            permissionsGranted = PermissionHelper.hasCoreRadioPermissions(appContext),
                            isTransmitting = state.isTransmitting,
                            isReceiving = state.activeReceiverName != null,
                            peersCount = state.connectedPeers.size,
                            isRadioActive = active
                        )
                    )
                }
            }
        }

        scope.launch {
            meshManager.isLanNsdActive.collect { active ->
                _uiState.update { it.copy(engineLanNsdActive = active) }
            }
        }

        scope.launch {
            meshManager.localIpAddress.collect { ip ->
                _uiState.update { it.copy(localIpAddress = ip) }
            }
        }

        scope.launch {
            meshManager.isWifiAwareActive.collect { active ->
                _uiState.update { it.copy(engineWifiAwareActive = active) }
            }
        }

        scope.launch {
            meshManager.isTurboWifiDirectEnabled.collect { enabled ->
                _uiState.update { it.copy(turboWifiDirectEnabled = enabled) }
            }
        }

        scope.launch {
            meshManager.isTurboWifiDirectConnected.collect { connected ->
                _uiState.update { it.copy(turboWifiDirectConnected = connected) }
                if (connected) {
                    flushPendingMessages(_uiState.value.connectedPeers)
                }
            }
        }

        scope.launch {
            meshManager.wifiDirectPeers.collect { directPeers ->
                _uiState.update { it.copy(wifiDirectPeers = directPeers) }
            }
        }

        scope.launch {
            meshManager.wifiDirectStatusText.collect { status ->
                _uiState.update { it.copy(turboWifiDirectStatus = status) }
            }
        }

        scope.launch {
            meshManager.isAutoTurboScanning.collect { scanning ->
                _uiState.update { it.copy(isAutoTurboScanning = scanning) }
            }
        }

        scope.launch {
            meshManager.autoTurboSecondsRemaining.collect { seconds ->
                _uiState.update { it.copy(autoTurboSecondsRemaining = seconds) }
            }
        }

        scope.launch {
            meshManager.autoTurboStatusText.collect { statusText ->
                _uiState.update { it.copy(autoTurboStatusText = statusText) }
            }
        }

        scope.launch {
            audioEngine.waveformSamples.collect { samples ->
                _uiState.update { it.copy(waveformSamples = samples) }
            }
        }

        scope.launch {
            audioEngine.recordingDurationMs.collect { duration ->
                _uiState.update { it.copy(recordingDurationMs = duration) }
            }
        }

        scope.launch {
            audioEngine.playingMessageId.collect { playingId ->
                _uiState.update { state ->
                    val receiver = if (playingId == null) null else state.activeReceiverName
                    state.copy(
                        playingMessageId = playingId,
                        activeReceiverName = receiver,
                        connectionStatus = computeConnectionStatus(
                            permissionsGranted = PermissionHelper.hasCoreRadioPermissions(appContext),
                            isTransmitting = state.isTransmitting,
                            isReceiving = receiver != null,
                            peersCount = state.connectedPeers.size,
                            isRadioActive = meshManager.isRadioActive.value
                        )
                    )
                }
            }
        }

        scope.launch {
            audioEngine.playbackProgress.collect { progress ->
                _uiState.update { it.copy(playbackProgress = progress) }
            }
        }

        scope.launch {
            meshManager.events.collect { event ->
                when (event) {
                    is MeshEvent.IncomingMessage -> handleIncomingMessage(event.message, event.shouldAutoPlay)
                    is MeshEvent.DeliveryAckReceived -> markMessageDelivered(event.messageId)
                    is MeshEvent.MessageRelayed -> {
                        _uiState.update { it.copy(meshRelayedCount = it.meshRelayedCount + 1) }
                    }
                    is MeshEvent.LocateBeaconReceived -> {
                        handleIncomingLocateBeacon(event.senderName, event.flashEnabled)
                    }
                    is MeshEvent.MapPinReceived -> {
                        handleIncomingMapPin(event.pin)
                    }
                    is MeshEvent.Error -> showTransientNotice(event.reason)
                }
            }
        }
    }

    fun setUiForeground(foreground: Boolean) {
        isUiForeground = foreground
        if (foreground) {
            sensorLocationEngine.startCompassSensor()
            refreshPermissionsState()
            purgeExpiredVoiceMessages()
            startForegroundHardwareMonitor()
        } else {
            // Immediately release PTT microphone if Activity loses foreground (e.g., incoming call screen)
            if (_uiState.value.isTransmitting) {
                activePttMessageId = null
                audioEngine.abortRecording()
                _uiState.update { state ->
                    state.copy(
                        isTransmitting = false,
                        connectionStatus = computeConnectionStatus(
                            permissionsGranted = PermissionHelper.hasCoreRadioPermissions(appContext),
                            isTransmitting = false,
                            isReceiving = state.activeReceiverName != null,
                            peersCount = state.connectedPeers.size,
                            isRadioActive = meshManager.isRadioActive.value
                        )
                    )
                }
            }
            // Save battery on magnetic compass & hardware polling when UI is closed; keep radio & GPS presence alive in service
            sensorLocationEngine.stopCompassSensor()
            hardwareMonitorJob?.cancel()
            hardwareMonitorJob = null
        }
    }

    private fun handleExternalAudioInterrupt() {
        activePttMessageId = null
        sensorLocationEngine.stopBeaconFlashAndVibration()
        _uiState.update { state ->
            state.copy(
                isTransmitting = false,
                activeReceiverName = null,
                incomingBeacon = null,
                connectionStatus = computeConnectionStatus(
                    permissionsGranted = PermissionHelper.hasCoreRadioPermissions(appContext),
                    isTransmitting = false,
                    isReceiving = false,
                    peersCount = state.connectedPeers.size,
                    isRadioActive = meshManager.isRadioActive.value
                )
            )
        }
    }

    private fun startForegroundHardwareMonitor() {
        hardwareMonitorJob?.cancel()
        hardwareMonitorJob = scope.launch {
            while (isActive && isUiForeground) {
                delay(3_000L)
                val btOn = PermissionHelper.isBluetoothEnabled(appContext)
                val wifiOn = PermissionHelper.isWifiEnabled(appContext)
                val gpsOn = PermissionHelper.isLocationServiceEnabled(appContext)
                _uiState.update { state ->
                    if (state.isBluetoothEnabled == btOn &&
                        state.isWifiEnabled == wifiOn &&
                        state.isLocationServiceEnabled == gpsOn
                    ) {
                        state
                    } else {
                        state.copy(
                            isBluetoothEnabled = btOn,
                            isWifiEnabled = wifiOn,
                            isLocationServiceEnabled = gpsOn
                        )
                    }
                }
            }
        }
    }

    fun openFromNotification(
        channel: Int?,
        privateNodeId: String?,
        privateCallsign: String?,
        openPttView: Boolean = false
    ) {
        _uiState.update { state ->
            val target = if (!privateNodeId.isNullOrBlank() && !privateCallsign.isNullOrBlank()) {
                ChatTarget.PrivatePeer(nodeId = privateNodeId, callsign = privateCallsign)
            } else {
                state.activeChatTarget
            }
            state.copy(
                selectedTab = AppTab.RADIO_CHAT,
                activeChatTarget = target,
                openPttRequestId = if (openPttView) System.currentTimeMillis() else state.openPttRequestId
            )
        }
        if (channel != null && channel in 1..5 && channel != _uiState.value.selectedChannel) {
            selectChannel(channel)
        }
    }

    fun onServiceStarted() {
        _uiState.update { it.copy(isServiceRunning = true) }
        scope.launch {
            if (!isInitialized) {
                val nodeId = preferencesRepo.ensureNodeIdentity()
                val prefs = preferencesRepo.readCurrentPreferences()
                _uiState.update {
                    it.copy(
                        localNodeId = nodeId,
                        callsign = prefs.callsign,
                        zoneLabel = prefs.zoneLabel,
                        selectedChannel = prefs.selectedChannel,
                        liveRadioAutoPlay = prefs.liveRadioAutoPlay,
                        autoStartOnBoot = prefs.autoStartOnBoot,
                        frequentPeers = prefs.frequentPeers
                    )
                }
                isInitialized = true
            }
            preferencesRepo.setUserStoppedRadio(false)
            userExplicitlyStopped = false
            refreshPermissionsState(autoStartService = false)
            ensureMeshEnginesRunning(forceRestart = false)
            meshManager.triggerFrequentPeersPriorityConnect()
        }
    }

    fun onServiceStoppedExplicitly() {
        onServiceDestroyed(explicitStop = true)
    }

    fun onServiceDestroyed(explicitStop: Boolean) {
        if (explicitStop) {
            userExplicitlyStopped = true
            scope.launch {
                preferencesRepo.setUserStoppedRadio(true)
            }
        }
        radioStartedForChannel = null
        audioEngine.stopPlayback(clearQueue = true)
        meshManager.stopRadio()
        sensorLocationEngine.stopGpsSatelliteUpdates()
        stopIncomingBeacon()
        _uiState.update { state ->
            state.copy(
                isServiceRunning = false,
                engineNearbyActive = false,
                engineLanNsdActive = false,
                engineWifiAwareActive = false,
                turboWifiDirectEnabled = false,
                turboWifiDirectConnected = false,
                turboWifiDirectStatus = null,
                isAutoTurboScanning = false,
                autoTurboSecondsRemaining = 0,
                autoTurboStatusText = null,
                wifiDirectPeers = emptyList(),
                connectedPeers = emptyList(),
                connectionStatus = ConnectionStatus.OFFLINE
            )
        }
    }

    fun requestStartRadioService() {
        userExplicitlyStopped = false
        scope.launch { preferencesRepo.setUserStoppedRadio(false) }
        if (PermissionHelper.hasCoreRadioPermissions(appContext)) {
            MeshRadioService.start(appContext)
        } else {
            showTransientNotice("Activa los permisos requeridos para encender el radio.")
        }
    }

    fun requestStopRadioService() {
        MeshRadioService.stop(appContext)
    }

    fun refreshPermissionsState(autoStartService: Boolean = true) {
        val missing = PermissionHelper.getMissingPermissions(appContext)
        val audioOk = PermissionHelper.isAudioGranted(appContext)
        val btOk = PermissionHelper.isBluetoothGranted(appContext)
        val wifiOk = PermissionHelper.isNearbyWifiGranted(appContext)
        val locOk = PermissionHelper.isLocationGranted(appContext)
        val notifOk = PermissionHelper.isNotificationsGranted(appContext)
        val btHardwareOn = PermissionHelper.isBluetoothEnabled(appContext)
        val wifiHardwareOn = PermissionHelper.isWifiEnabled(appContext)
        val gpsHardwareOn = PermissionHelper.isLocationServiceEnabled(appContext)
        val batteryIgnored = PermissionHelper.isIgnoringBatteryOptimizations(appContext)
        val allGranted = missing.isEmpty()
        val coreReady = PermissionHelper.hasCoreRadioPermissions(appContext)

        if (locOk) {
            sensorLocationEngine.startGpsSatelliteUpdates()
        }
        purgeExpiredVoiceMessages()

        val currentLocalIp = meshManager.refreshLocalIpAddress()

        _uiState.update { state ->
            state.copy(
                allPermissionsGranted = allGranted,
                missingPermissions = missing,
                permissionAudioGranted = audioOk,
                permissionBluetoothGranted = btOk,
                permissionWifiGranted = wifiOk,
                permissionLocationGranted = locOk,
                permissionNotificationsGranted = notifOk,
                isBluetoothEnabled = btHardwareOn,
                isWifiEnabled = wifiHardwareOn,
                isLocationServiceEnabled = gpsHardwareOn,
                isBatteryOptimizationIgnored = batteryIgnored,
                localIpAddress = currentLocalIp,
                connectionStatus = computeConnectionStatus(
                    permissionsGranted = coreReady,
                    isTransmitting = state.isTransmitting,
                    isReceiving = state.activeReceiverName != null,
                    peersCount = state.connectedPeers.size,
                    isRadioActive = meshManager.isRadioActive.value
                )
            )
        }

        if (autoStartService && coreReady && isInitialized && !userExplicitlyStopped) {
            if (!_uiState.value.isServiceRunning) {
                MeshRadioService.start(appContext)
            } else {
                ensureMeshEnginesRunning(forceRestart = false)
            }
        }
    }

    fun refreshLocalIpAddress() {
        val ip = meshManager.refreshLocalIpAddress()
        _uiState.update { it.copy(localIpAddress = ip) }
    }

    /**
     * Called by MeshRadioService's ConnectivityManager.NetworkCallback whenever Wi-Fi connects
     * or changes IP: refreshes the local IP and immediately fires 300ms parallel TCP connections
     * to every saved Frequent Peer before the general subnet sweep.
     */
    fun onWifiNetworkChanged() {
        refreshLocalIpAddress()
        if (_uiState.value.isServiceRunning && PermissionHelper.hasCoreRadioPermissions(appContext)) {
            if (!meshManager.isRadioActive.value) {
                ensureMeshEnginesRunning(forceRestart = false)
            }
            meshManager.triggerFrequentPeersPriorityConnect()
        }
    }

    private fun saveTcpPeerAsFrequent(
        deviceId: String,
        alias: String,
        ipAddress: String,
        port: Int
    ) {
        if (deviceId.isBlank() || deviceId == _uiState.value.localNodeId) return
        if (!LanNsdTransportManager.isValidIpv4Address(ipAddress)) return
        scope.launch {
            preferencesRepo.upsertFrequentPeerFromTcp(
                deviceId = deviceId,
                alias = alias,
                ipAddress = ipAddress,
                port = port
            )
        }
    }

    fun saveFavoriteStaticIp(
        alias: String,
        rawIp: String,
        existingDeviceId: String? = null,
        connectImmediately: Boolean = true
    ) {
        val cleaned = rawIp.trim()
        val (hostPart, port) = if (cleaned.contains(":")) {
            val parts = cleaned.split(":", limit = 2)
            val parsedPort = parts[1].toIntOrNull()?.takeIf { it in 1..65535 }
                ?: LanNsdTransportManager.TCP_MESH_PORT
            parts[0].trim() to parsedPort
        } else {
            cleaned to LanNsdTransportManager.TCP_MESH_PORT
        }

        if (!LanNsdTransportManager.isValidIpv4Address(hostPart)) {
            showTransientNotice(appContext.getString(R.string.manual_ip_invalid_notice))
            return
        }

        val myIp = meshManager.refreshLocalIpAddress()
        if (myIp != null && hostPart == myIp && port == LanNsdTransportManager.TCP_MESH_PORT) {
            showTransientNotice(appContext.getString(R.string.manual_ip_self_notice))
            return
        }

        val finalAlias = alias.trim().ifBlank { hostPart }.take(24)
        scope.launch {
            preferencesRepo.saveFavoriteStaticPeer(
                alias = finalAlias,
                ipAddress = hostPart,
                port = port,
                existingDeviceId = existingDeviceId
            )
            showTransientNotice(
                appContext.getString(R.string.frequent_peers_saved_notice, finalAlias, hostPart)
            )
            if (connectImmediately) {
                val target = if (port != LanNsdTransportManager.TCP_MESH_PORT) "$hostPart:$port" else hostPart
                connectToPeerByIp(target)
            }
        }
    }

    fun removeFrequentPeer(deviceId: String) {
        if (deviceId.isBlank()) return
        scope.launch {
            preferencesRepo.removeFrequentPeer(deviceId)
            showTransientNotice(appContext.getString(R.string.frequent_peers_removed_notice))
        }
    }

    fun triggerLongRangeSearchNow() {
        if (!PermissionHelper.hasCoreRadioPermissions(appContext)) {
            showTransientNotice(appContext.getString(R.string.turbo_wifi_direct_perms_notice))
            return
        }
        if (!_uiState.value.isServiceRunning) {
            MeshRadioService.start(appContext)
        }
        ensureMeshEnginesRunning(forceRestart = false)
        val started = meshManager.triggerLongRangeSearchNow()
        if (started) {
            showTransientNotice(appContext.getString(R.string.auto_turbo_manual_started_notice))
        }
    }

    fun setTurboWifiDirectEnabled(enabled: Boolean) {
        if (enabled) {
            triggerLongRangeSearchNow()
        } else {
            meshManager.setTurboWifiDirectEnabled(false)
            showTransientNotice(appContext.getString(R.string.turbo_wifi_direct_disabled_notice))
        }
    }

    fun connectWifiDirectPeer(deviceAddress: String) {
        if (deviceAddress.isBlank()) return
        meshManager.connectWifiDirectPeer(deviceAddress)
    }

    fun connectToPeerByIp(rawIp: String) {
        val trimmed = rawIp.trim()
        if (trimmed.isBlank()) return
        if (_uiState.value.isConnectingManualIp) return

        // Ensure the radio / TCP 45455 server is running so the remote peer can talk back immediately
        if (PermissionHelper.hasCoreRadioPermissions(appContext)) {
            if (!_uiState.value.isServiceRunning) {
                MeshRadioService.start(appContext)
            }
            ensureMeshEnginesRunning(forceRestart = false)
        }

        _uiState.update { it.copy(isConnectingManualIp = true) }
        showTransientNotice(appContext.getString(R.string.manual_ip_connecting_notice, trimmed))

        scope.launch {
            val result = meshManager.connectToManualIp(trimmed)
            _uiState.update { it.copy(isConnectingManualIp = false) }
            when (result) {
                is ManualIpConnectResult.Connected -> {
                    showTransientNotice(
                        appContext.getString(
                            R.string.manual_ip_connected_notice,
                            result.peerName,
                            result.ipAddress
                        )
                    )
                }
                is ManualIpConnectResult.WrongChannel -> {
                    showTransientNotice(
                        appContext.getString(
                            R.string.manual_ip_wrong_channel_notice,
                            result.peerName,
                            result.peerChannel
                        )
                    )
                }
                is ManualIpConnectResult.InvalidIp -> {
                    showTransientNotice(appContext.getString(R.string.manual_ip_invalid_notice))
                }
                ManualIpConnectResult.SelfIp -> {
                    showTransientNotice(appContext.getString(R.string.manual_ip_self_notice))
                }
                is ManualIpConnectResult.Unreachable -> {
                    showTransientNotice(
                        appContext.getString(
                            R.string.manual_ip_unreachable_notice,
                            result.ipAddress,
                            result.port
                        )
                    )
                }
            }
        }
    }

    fun reconnectRadio() {
        refreshPermissionsState(autoStartService = false)
        if (PermissionHelper.hasCoreRadioPermissions(appContext)) {
            userExplicitlyStopped = false
            scope.launch { preferencesRepo.setUserStoppedRadio(false) }
            if (!_uiState.value.isServiceRunning) {
                MeshRadioService.start(appContext)
            } else {
                ensureMeshEnginesRunning(forceRestart = true)
            }
        }
    }

    private fun ensureMeshEnginesRunning(forceRestart: Boolean) {
        val state = _uiState.value
        if (!PermissionHelper.hasCoreRadioPermissions(appContext) || state.localNodeId.isBlank()) return
        if (!forceRestart && radioStartedForChannel == state.selectedChannel && meshManager.isRadioActive.value) {
            return
        }
        radioStartedForChannel = state.selectedChannel
        meshManager.updateLocalPresence(state.zoneLabel, state.localGeoFix, broadcastNow = false)
        meshManager.startRadio(
            nodeId = state.localNodeId,
            callsign = state.callsign,
            channel = state.selectedChannel
        )
    }

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun selectRadarSubTab(subTab: RadarSubTab) {
        _uiState.update { it.copy(selectedRadarSubTab = subTab) }
    }

    fun selectRadarPeer(peer: ConnectedPeer) {
        _uiState.update {
            it.copy(
                selectedRadarPeerNodeId = peer.nodeId,
                guidedMeetingPin = null
            )
        }
    }

    fun guideToMeetingPin(pin: SharedMapPin) {
        _uiState.update { state ->
            val updatedPins = if (state.sharedMapPins.any { it.pinId == pin.pinId }) {
                state.sharedMapPins
            } else {
                (state.sharedMapPins + pin).takeLast(30)
            }
            state.copy(
                selectedTab = AppTab.RADAR_COMPASS,
                selectedRadarSubTab = RadarSubTab.OFFLINE_MAP,
                sharedMapPins = updatedPins,
                guidedMeetingPin = pin,
                mapFocusPinRequestId = System.currentTimeMillis()
            )
        }
    }

    fun guideToMeetingPinFromMessage(message: RadioMessage) {
        val lat = message.pinLatitude ?: return
        val lon = message.pinLongitude ?: return
        val existing = _uiState.value.sharedMapPins.firstOrNull { it.pinId == message.messageId }
        val pin = existing ?: SharedMapPin(
            pinId = message.messageId,
            senderId = message.senderId,
            senderName = message.senderName,
            channel = message.channel,
            label = message.text.ifBlank { "Punto de Reunión" },
            zoneLabel = message.pinZoneLabel.orEmpty(),
            latitude = lat,
            longitude = lon,
            timestamp = message.timestamp,
            hopCount = message.hopCount
        )
        guideToMeetingPin(pin)
    }

    fun clearGuidedMeetingPin() {
        _uiState.update { it.copy(guidedMeetingPin = null) }
    }

    fun selectChannel(channel: Int) {
        val validChannel = channel.coerceIn(1, 5)
        if (_uiState.value.selectedChannel == validChannel) return
        scope.launch {
            preferencesRepo.setSelectedChannel(validChannel)
        }
    }

    fun updateCallsign(newCallsign: String) {
        val cleaned = newCallsign.trim().replace("|", "").take(22)
        if (cleaned.isBlank()) return
        scope.launch {
            preferencesRepo.setCallsign(cleaned)
            meshManager.updateCallsign(cleaned)
        }
    }

    fun updateZoneLabel(newZone: String) {
        val cleaned = newZone.trim().take(28)
        scope.launch {
            preferencesRepo.setZoneLabel(cleaned)
            meshManager.updateLocalPresence(
                zoneLabel = cleaned,
                geoFix = _uiState.value.localGeoFix,
                broadcastNow = true
            )
        }
    }

    fun toggleSpeakerphone() {
        val next = !_uiState.value.useSpeakerphone
        scope.launch { preferencesRepo.setUseSpeakerphone(next) }
    }

    fun setVolumeLevel(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        audioEngine.updateAudioOutput(_uiState.value.useSpeakerphone, clamped)
        _uiState.update { it.copy(volumeLevel = clamped) }
        scope.launch { preferencesRepo.setVolumeLevel(clamped) }
    }

    fun toggleBeaconFlash(enabled: Boolean) {
        scope.launch { preferencesRepo.setBeaconFlashEnabled(enabled) }
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        scope.launch { preferencesRepo.setAutoStartOnBoot(enabled) }
    }

    fun setLiveRadioAutoPlay(enabled: Boolean) {
        if (!enabled) {
            audioEngine.clearAutoPlayQueue()
        }
        _uiState.update { it.copy(liveRadioAutoPlay = enabled) }
        scope.launch { preferencesRepo.setLiveRadioAutoPlay(enabled) }
        showTransientNotice(
            appContext.getString(
                if (enabled) R.string.auto_listen_enabled_notice else R.string.auto_listen_disabled_notice
            )
        )
    }

    fun toggleLiveRadioAutoPlay() {
        setLiveRadioAutoPlay(!_uiState.value.liveRadioAutoPlay)
    }

    fun updateGitHubRepository(repo: String) {
        val clean = AppUpdater.sanitizeRepository(repo)
        scope.launch {
            preferencesRepo.setUpdateRepo(clean)
        }
    }

    fun checkForAppUpdate(silent: Boolean = false) {
        if (_uiState.value.isCheckingUpdate || _uiState.value.isDownloadingUpdate) return
        val repo = _uiState.value.updateRepo
        scope.launch {
            if (!silent) {
                _uiState.update {
                    it.copy(
                        isCheckingUpdate = true,
                        updateStatusMessage = appContext.getString(R.string.update_checking)
                    )
                }
            }
            when (val result = AppUpdater.checkForUpdate(repository = repo)) {
                is UpdateCheckResult.UpdateAvailable -> {
                    _uiState.update { state ->
                        val sameVersion = state.availableUpdate?.versionName == result.release.versionName
                        state.copy(
                            isCheckingUpdate = false,
                            availableUpdate = result.release,
                            downloadedApkPath = if (sameVersion) state.downloadedApkPath else null,
                            updateStatusMessage = appContext.getString(
                                R.string.update_available_banner,
                                result.release.versionName
                            )
                        )
                    }
                }
                is UpdateCheckResult.UpToDate -> {
                    _uiState.update {
                        it.copy(
                            isCheckingUpdate = false,
                            availableUpdate = null,
                            downloadedApkPath = null,
                            updateStatusMessage = if (silent) {
                                it.updateStatusMessage
                            } else {
                                appContext.getString(R.string.update_up_to_date, result.currentVersion)
                            }
                        )
                    }
                }
                is UpdateCheckResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isCheckingUpdate = false,
                            updateStatusMessage = if (silent) it.updateStatusMessage else result.message
                        )
                    }
                }
            }
        }
    }

    fun downloadAndInstallUpdate() {
        val state = _uiState.value
        if (state.isDownloadingUpdate) return
        val release = state.availableUpdate ?: return

        val existingPath = state.downloadedApkPath
        if (!existingPath.isNullOrBlank()) {
            val existingFile = File(existingPath)
            if (existingFile.exists() && existingFile.length() > 0L) {
                launchApkInstaller(existingFile)
                return
            }
        }

        scope.launch {
            _uiState.update {
                it.copy(
                    isDownloadingUpdate = true,
                    updateDownloadProgress = 0,
                    updateStatusMessage = appContext.getString(R.string.update_downloading_progress, 0)
                )
            }

            when (val result = AppUpdater.downloadApkToCache(
                context = appContext,
                release = release,
                onProgress = { percent ->
                    _uiState.update {
                        it.copy(
                            updateDownloadProgress = percent,
                            updateStatusMessage = appContext.getString(
                                R.string.update_downloading_progress,
                                percent
                            )
                        )
                    }
                }
            )) {
                is ApkDownloadResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isDownloadingUpdate = false,
                            updateDownloadProgress = 100,
                            downloadedApkPath = result.apkFile.absolutePath
                        )
                    }
                    launchApkInstaller(result.apkFile)
                }
                is ApkDownloadResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isDownloadingUpdate = false,
                            updateDownloadProgress = 0,
                            updateStatusMessage = result.message
                        )
                    }
                    showTransientNotice(result.message)
                }
            }
        }
    }

    fun retryPendingApkInstallIfPermitted() {
        if (!pendingInstallAfterPermission) return
        val apkPath = _uiState.value.downloadedApkPath ?: return
        val apkFile = File(apkPath)
        if (!apkFile.exists()) {
            pendingInstallAfterPermission = false
            return
        }
        if (AppUpdater.canRequestPackageInstalls(appContext)) {
            pendingInstallAfterPermission = false
            launchApkInstaller(apkFile)
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        when (val result = AppUpdater.installDownloadedApk(appContext, apkFile)) {
            ApkInstallResult.InstallerLaunched -> {
                pendingInstallAfterPermission = false
                val msg = appContext.getString(R.string.update_installer_launched)
                _uiState.update { it.copy(updateStatusMessage = msg) }
                showTransientNotice(msg)
            }
            ApkInstallResult.NeedsInstallPermission -> {
                pendingInstallAfterPermission = true
                val msg = appContext.getString(R.string.update_needs_install_permission)
                _uiState.update { it.copy(updateStatusMessage = msg) }
                showTransientNotice(msg)
            }
            is ApkInstallResult.Error -> {
                pendingInstallAfterPermission = false
                _uiState.update { it.copy(updateStatusMessage = result.message) }
                showTransientNotice(result.message)
            }
        }
    }

    fun dismissUpdateBanner() {
        _uiState.update { it.copy(availableUpdate = null) }
    }

    fun selectChatTarget(target: ChatTarget) {
        _uiState.update { state ->
            when (target) {
                is ChatTarget.ChannelBroadcast -> state.copy(
                    activeChatTarget = target,
                    lastPrivateReplyNodeId = null,
                    lastPrivateReplyCallsign = null
                )
                is ChatTarget.PrivatePeer -> state.copy(
                    activeChatTarget = target,
                    lastPrivateReplyNodeId = target.nodeId,
                    lastPrivateReplyCallsign = target.callsign
                )
            }
        }
    }

    fun selectPeerForPrivateChat(peer: ConnectedPeer) {
        _uiState.update {
            it.copy(
                activeChatTarget = ChatTarget.PrivatePeer(
                    nodeId = peer.nodeId,
                    callsign = peer.callsign
                ),
                lastPrivateReplyNodeId = peer.nodeId,
                lastPrivateReplyCallsign = peer.callsign
            )
        }
    }

    fun sendBeaconToSelectedPeer() {
        val state = _uiState.value
        val targetPeer = state.selectedRadarPeer ?: return
        val messageId = UUID.randomUUID().toString()
        val sent = meshManager.sendPingLocate(
            messageId = messageId,
            targetNodeId = targetPeer.nodeId,
            flashEnabled = state.beaconFlashEnabled
        )
        audioEngine.playAlertBeep()
        if (sent) {
            showTransientNotice(appContext.getString(R.string.beacon_sent_notice, targetPeer.callsign))
        }
    }

    fun shareMapPin(latitude: Double, longitude: Double, rawLabel: String) {
        val state = _uiState.value
        val label = rawLabel.trim().ifBlank { "Punto de Reunión" }.take(32)
        val now = System.currentTimeMillis()
        val pinId = UUID.randomUUID().toString()
        val pin = SharedMapPin(
            pinId = pinId,
            senderId = state.localNodeId,
            senderName = state.callsign,
            channel = state.selectedChannel,
            label = label,
            zoneLabel = state.zoneLabel,
            latitude = latitude,
            longitude = longitude,
            timestamp = now,
            hopCount = 0
        )
        _uiState.update { current ->
            current.copy(
                sharedMapPins = (current.sharedMapPins + pin).takeLast(30),
                guidedMeetingPin = pin,
                mapFocusPinRequestId = now
            )
        }

        // Publish automatically as a highlighted interactive card in Live Chat on sender's phone
        val chatPinMessage = RadioMessage(
            messageId = pin.pinId,
            senderId = pin.senderId,
            senderName = pin.senderName,
            channel = pin.channel,
            type = MessageType.MEETING_PIN,
            text = pin.label,
            pinLatitude = pin.latitude,
            pinLongitude = pin.longitude,
            pinZoneLabel = pin.zoneLabel.takeIf { it.isNotBlank() },
            timestamp = pin.timestamp,
            hopCount = 0,
            isFromMe = true,
            deliveryStatus = DeliveryStatus.SENT
        )
        appendAndPersistMessage(chatPinMessage)

        meshManager.sendMapPin(pin)
        audioEngine.playAlertBeep()
        showTransientNotice(appContext.getString(R.string.map_pin_sent_notice, state.selectedChannel))
    }

    fun removeMapPin(pinId: String) {
        _uiState.update { state ->
            state.copy(
                sharedMapPins = state.sharedMapPins.filterNot { it.pinId == pinId },
                guidedMeetingPin = if (state.guidedMeetingPin?.pinId == pinId) null else state.guidedMeetingPin
            )
        }
    }

    private fun handleIncomingMapPin(pin: SharedMapPin) {
        _uiState.update { state ->
            if (state.sharedMapPins.any { it.pinId == pin.pinId }) {
                state
            } else {
                state.copy(sharedMapPins = (state.sharedMapPins + pin).takeLast(30))
            }
        }

        // Publish automatically into Live Chat on every connected phone in the channel
        val chatPinMessage = RadioMessage(
            messageId = pin.pinId,
            senderId = pin.senderId,
            senderName = pin.senderName,
            channel = pin.channel,
            type = MessageType.MEETING_PIN,
            text = pin.label,
            pinLatitude = pin.latitude,
            pinLongitude = pin.longitude,
            pinZoneLabel = pin.zoneLabel.takeIf { it.isNotBlank() },
            timestamp = pin.timestamp,
            hopCount = pin.hopCount,
            isFromMe = false,
            deliveryStatus = DeliveryStatus.DELIVERED
        )
        appendAndPersistMessage(chatPinMessage)

        audioEngine.playRxChirp()
        val notice = appContext.getString(R.string.map_pin_received_notice, pin.senderName, pin.label)
        if (isUiForeground) {
            showTransientNotice(notice)
        } else {
            RadioNotificationHelper.showIncomingMessageNotification(appContext, chatPinMessage)
        }
    }

    fun stopIncomingBeacon() {
        audioEngine.stopBeaconSiren()
        sensorLocationEngine.stopBeaconFlashAndVibration()
        _uiState.update { it.copy(incomingBeacon = null) }
    }

    fun onPttPressed(): Boolean {
        val state = _uiState.value
        if (!state.permissionAudioGranted) {
            showTransientNotice(appContext.getString(R.string.ptt_no_permission_label).replace("\n", " "))
            return false
        }
        if (audioEngine.isExternalCallOrVoipActive()) {
            showTransientNotice(appContext.getString(R.string.error_audio_busy_in_call))
            return false
        }
        if (state.isTransmitting) return true

        val messageId = UUID.randomUUID().toString()
        audioEngine.playTxStartBeep()

        val started = audioEngine.startRecording(messageId)
        if (!started) {
            showTransientNotice(appContext.getString(R.string.error_recording_failed))
            return false
        }

        activePttMessageId = messageId
        _uiState.update {
            it.copy(
                isTransmitting = true,
                activeReceiverName = null,
                connectionStatus = ConnectionStatus.TRANSMITTING
            )
        }
        return true
    }

    fun onPttReleased() {
        if (!_uiState.value.isTransmitting) return

        val messageId = activePttMessageId ?: UUID.randomUUID().toString()
        activePttMessageId = null

        val result = audioEngine.stopRecording()
        audioEngine.playRogerBeep()

        val state = _uiState.value
        _uiState.update {
            it.copy(
                isTransmitting = false,
                connectionStatus = computeConnectionStatus(
                    permissionsGranted = PermissionHelper.hasCoreRadioPermissions(appContext),
                    isTransmitting = false,
                    isReceiving = it.activeReceiverName != null,
                    peersCount = it.connectedPeers.size,
                    isRadioActive = meshManager.isRadioActive.value
                )
            )
        }

        if (result == null) {
            showTransientNotice(appContext.getString(R.string.error_recording_too_short))
            return
        }

        val (targetId, targetName) = extractTarget(state.activeChatTarget)
        val now = System.currentTimeMillis()
        val message = RadioMessage(
            messageId = messageId,
            senderId = state.localNodeId,
            senderName = state.callsign,
            channel = state.selectedChannel,
            targetId = targetId,
            targetName = targetName,
            type = MessageType.VOICE,
            text = "",
            audioFilePath = result.file.absolutePath,
            durationMs = result.durationMs,
            audioExpiresAtMs = now + VOICE_EXPIRATION_MS,
            timestamp = now,
            hopCount = 0,
            isFromMe = true,
            deliveryStatus = DeliveryStatus.SENT
        )

        appendAndPersistMessage(message)
        val sentToPeers = meshManager.sendVoiceFile(message, result.file)
        if (!sentToPeers) {
            showTransientNotice(appContext.getString(R.string.sent_no_peers_notice))
        }
    }

    fun sendQuickAlert(alertType: QuickAlertType) {
        val state = _uiState.value
        audioEngine.playAlertBeep()

        val (targetId, targetName) = extractTarget(state.activeChatTarget)
        val message = RadioMessage(
            messageId = UUID.randomUUID().toString(),
            senderId = state.localNodeId,
            senderName = state.callsign,
            channel = state.selectedChannel,
            targetId = targetId,
            targetName = targetName,
            type = MessageType.ALERT,
            text = alertType.label,
            alertType = alertType,
            timestamp = System.currentTimeMillis(),
            hopCount = 0,
            isFromMe = true,
            deliveryStatus = DeliveryStatus.SENT
        )

        appendAndPersistMessage(message)
        meshManager.sendQuickAlert(message)
    }

    fun sendTextMessage(rawText: String) {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return

        val state = _uiState.value
        val (targetId, targetName) = extractTarget(state.activeChatTarget)
        val canSendNow = hasActiveLinkForTarget(targetId, state.connectedPeers)
        val message = RadioMessage(
            messageId = UUID.randomUUID().toString(),
            senderId = state.localNodeId,
            senderName = state.callsign,
            channel = state.selectedChannel,
            targetId = targetId,
            targetName = targetName,
            type = MessageType.TEXT,
            text = trimmed,
            timestamp = System.currentTimeMillis(),
            hopCount = 0,
            isFromMe = true,
            deliveryStatus = if (canSendNow) DeliveryStatus.SENT else DeliveryStatus.PENDING
        )

        appendAndPersistMessage(message)
        if (canSendNow) {
            meshManager.sendTextMessage(message)
        } else {
            showTransientNotice(appContext.getString(R.string.message_queued_pending_notice))
        }
    }

    /**
     * Sends a text reply captured from a Notification RemoteInput directly in the background
     * to either the active channel or the private chat peer without opening the app.
     */
    suspend fun sendQuickReplyFromNotification(
        rawText: String,
        channelOverride: Int? = null,
        targetNodeId: String? = null,
        targetCallsign: String? = null
    ): QuickReplyResult {
        val trimmed = rawText.trim()
        if (!isInitialized) {
            val nodeId = preferencesRepo.ensureNodeIdentity()
            val prefs = preferencesRepo.readCurrentPreferences()
            _uiState.update {
                it.copy(
                    localNodeId = nodeId,
                    callsign = prefs.callsign,
                    zoneLabel = prefs.zoneLabel,
                    selectedChannel = prefs.selectedChannel,
                    liveRadioAutoPlay = prefs.liveRadioAutoPlay
                )
            }
            isInitialized = true
        }

        val state = _uiState.value
        val effectiveChannel = (channelOverride?.takeIf { it in 1..5 }) ?: state.selectedChannel

        val (resolvedTargetId, resolvedTargetName) = when {
            !targetNodeId.isNullOrBlank() -> {
                val resolvedName = targetCallsign?.takeIf { it.isNotBlank() }
                    ?: state.connectedPeers.firstOrNull { it.nodeId == targetNodeId }?.callsign
                    ?: targetNodeId
                targetNodeId to resolvedName
            }
            else -> extractTarget(state.activeChatTarget)
        }

        val targetLabel = if (!resolvedTargetId.isNullOrBlank() && !resolvedTargetName.isNullOrBlank()) {
            appContext.getString(R.string.notif_reply_target_private, resolvedTargetName)
        } else {
            appContext.getString(R.string.notif_reply_target_channel, effectiveChannel)
        }

        if (trimmed.isEmpty()) {
            return QuickReplyResult(
                sentImmediately = false,
                channel = effectiveChannel,
                targetNodeId = resolvedTargetId,
                targetCallsign = resolvedTargetName,
                targetLabel = targetLabel,
                messageText = ""
            )
        }

        val canSendNow = hasActiveLinkForTarget(resolvedTargetId, state.connectedPeers)
        val message = RadioMessage(
            messageId = UUID.randomUUID().toString(),
            senderId = state.localNodeId,
            senderName = state.callsign,
            channel = effectiveChannel,
            targetId = resolvedTargetId,
            targetName = resolvedTargetName,
            type = MessageType.TEXT,
            text = trimmed,
            timestamp = System.currentTimeMillis(),
            hopCount = 0,
            isFromMe = true,
            deliveryStatus = if (canSendNow) DeliveryStatus.SENT else DeliveryStatus.PENDING
        )

        appendAndPersistMessage(message)
        val transmitted = if (canSendNow) {
            meshManager.sendTextMessage(message)
        } else {
            false
        }

        return QuickReplyResult(
            sentImmediately = transmitted,
            channel = effectiveChannel,
            targetNodeId = resolvedTargetId,
            targetCallsign = resolvedTargetName,
            targetLabel = targetLabel,
            messageText = trimmed
        )
    }

    fun recordQuickReplyConfirmation(confirmationText: String) {
        _uiState.update { it.copy(lastQuickReplyConfirmation = confirmationText) }
        scope.launch {
            delay(5_000L)
            _uiState.update { state ->
                if (state.lastQuickReplyConfirmation == confirmationText) {
                    state.copy(lastQuickReplyConfirmation = null)
                } else {
                    state
                }
            }
        }
    }

    fun sendPhotoFromUri(sourceUri: Uri, tempCaptureFile: File? = null) {
        scope.launch {
            val messageId = UUID.randomUUID().toString()
            val compressed = try {
                withContext(Dispatchers.IO) {
                    LightPhotoCompressor.compressUriToFile(
                        context = appContext,
                        sourceUri = sourceUri,
                        outputDir = historyStore.chatImagesDir,
                        messageId = messageId
                    )
                }
            } finally {
                if (tempCaptureFile != null) {
                    withContext(Dispatchers.IO) {
                        runCatching { tempCaptureFile.delete() }
                    }
                }
            }

            if (compressed == null) {
                showTransientNotice(appContext.getString(R.string.photo_compress_failed_notice))
                return@launch
            }

            val state = _uiState.value
            val (targetId, targetName) = extractTarget(state.activeChatTarget)
            val canSendNow = hasActiveLinkForTarget(targetId, state.connectedPeers)
            val sizeKb = ((compressed.sizeBytes + 512L) / 1024L).coerceAtLeast(1L)
            val message = RadioMessage(
                messageId = messageId,
                senderId = state.localNodeId,
                senderName = state.callsign,
                channel = state.selectedChannel,
                targetId = targetId,
                targetName = targetName,
                type = MessageType.IMAGE,
                text = "",
                imageFilePath = compressed.file.absolutePath,
                imageSizeBytes = compressed.sizeBytes,
                timestamp = System.currentTimeMillis(),
                hopCount = 0,
                isFromMe = true,
                deliveryStatus = if (canSendNow) DeliveryStatus.SENT else DeliveryStatus.PENDING
            )

            appendAndPersistMessage(message)
            if (canSendNow) {
                meshManager.sendImageFile(message, compressed.file)
                showTransientNotice(appContext.getString(R.string.photo_sent_notice, sizeKb))
            } else {
                showTransientNotice(appContext.getString(R.string.photo_queued_pending_notice, sizeKb))
            }
        }
    }

    fun togglePlayVoiceMessage(message: RadioMessage) {
        val path = message.audioFilePath ?: return
        val expiresAt = message.audioExpiresAtMs
        if (expiresAt != null && expiresAt <= System.currentTimeMillis()) {
            purgeExpiredVoiceMessages()
            return
        }
        if (!File(path).exists()) {
            purgeExpiredVoiceMessages()
            return
        }
        if (_uiState.value.isTransmitting) return
        if (audioEngine.isExternalCallOrVoipActive()) {
            showTransientNotice(appContext.getString(R.string.error_audio_busy_in_call))
            return
        }
        audioEngine.playVoiceClip(
            messageId = message.messageId,
            filePath = path,
            isAutoPlay = false,
            onCompleted = { startVoiceExpirationTimerIfNeeded(message.messageId) }
        )
    }

    fun dismissNotice() {
        _uiState.update { it.copy(statusBannerMessage = null) }
    }

    private fun handleIncomingLocateBeacon(senderName: String, flashEnabled: Boolean) {
        if (audioEngine.isExternalCallOrVoipActive()) {
            // Avoid interrupting phone/WhatsApp call audio with siren; still notify cleanly
            if (!isUiForeground) {
                RadioNotificationHelper.showIncomingBeaconNotification(appContext, senderName)
            }
            return
        }
        _uiState.update {
            it.copy(
                incomingBeacon = IncomingBeaconState(
                    senderName = senderName,
                    flashActive = flashEnabled
                )
            )
        }
        if (!isUiForeground) {
            RadioNotificationHelper.showIncomingBeaconNotification(appContext, senderName)
        }
        sensorLocationEngine.startBeaconFlashAndVibration(
            enableFlash = flashEnabled,
            durationMs = 6500L
        )
        audioEngine.startBeaconSiren(durationMs = 6500L) {
            sensorLocationEngine.stopBeaconFlashAndVibration()
            _uiState.update { it.copy(incomingBeacon = null) }
        }
    }

    private fun handleIncomingMessage(message: RadioMessage, shouldAutoPlay: Boolean) {
        appendAndPersistMessage(message)

        // Track last private sender so persistent notification RemoteInput can reply to the last 1-to-1 chat
        if (message.isPrivate && !message.isFromMe && message.senderId.isNotBlank()) {
            _uiState.update {
                it.copy(
                    lastPrivateReplyNodeId = message.senderId,
                    lastPrivateReplyCallsign = message.senderName
                )
            }
        }

        // Pop IMPORTANCE_HIGH heads-up notification (with RemoteInput quick reply) whenever UI is backgrounded
        if (!isUiForeground) {
            RadioNotificationHelper.showIncomingMessageNotification(appContext, message)
        }

        // Automatically pause radio audio & auto-play while user is in a cellular or WhatsApp call
        if (audioEngine.isExternalCallOrVoipActive()) {
            return
        }

        val liveAutoPlay = _uiState.value.liveRadioAutoPlay
        when (message.type) {
            MessageType.VOICE -> {
                if (shouldAutoPlay && liveAutoPlay && !_uiState.value.isTransmitting && message.audioFilePath != null) {
                    // Sequential FIFO queue with PARTIAL_WAKE_LOCK & forced speakerphone, works even with screen locked
                    audioEngine.enqueueAutoPlayVoiceClip(
                        messageId = message.messageId,
                        senderName = message.senderName,
                        filePath = message.audioFilePath,
                        onStarted = { senderName ->
                            _uiState.update {
                                it.copy(
                                    activeReceiverName = senderName,
                                    connectionStatus = ConnectionStatus.RECEIVING
                                )
                            }
                        },
                        onCompleted = { startVoiceExpirationTimerIfNeeded(message.messageId) },
                        onFinished = {
                            _uiState.update { state ->
                                if (state.playingMessageId == null) {
                                    state.copy(activeReceiverName = null)
                                } else {
                                    state
                                }
                            }
                        }
                    )
                } else if (isUiForeground) {
                    audioEngine.playRxChirp()
                }
            }
            MessageType.IMAGE -> {
                if (isUiForeground) {
                    audioEngine.playRxChirp()
                }
            }
            MessageType.ALERT -> {
                audioEngine.playAlertBeep()
                if (isUiForeground) {
                    showTransientNotice("${message.senderName}: ${message.text}")
                }
            }
            MessageType.MEETING_PIN -> {
                audioEngine.playRxChirp()
                if (isUiForeground) {
                    showTransientNotice(
                        appContext.getString(R.string.map_pin_received_notice, message.senderName, message.text)
                    )
                }
            }
            MessageType.TEXT -> {
                if (isUiForeground) {
                    audioEngine.playRxChirp()
                }
            }
        }
    }

    private fun hasActiveLinkForTarget(targetId: String?, peers: List<ConnectedPeer>): Boolean {
        if (targetId.isNullOrBlank()) {
            return peers.isNotEmpty() || _uiState.value.turboWifiDirectConnected
        }
        return peers.any { it.nodeId == targetId }
    }

    private fun flushPendingMessages(currentPeers: List<ConnectedPeer>) {
        val state = _uiState.value
        val activeChannel = state.selectedChannel
        val toSend = state.messages.filter { msg ->
            msg.isFromMe &&
                msg.deliveryStatus == DeliveryStatus.PENDING &&
                msg.channel == activeChannel &&
                hasActiveLinkForTarget(msg.targetId, currentPeers)
        }
        if (toSend.isEmpty()) return

        val flushedIds = mutableSetOf<String>()
        toSend.forEach { msg ->
            val sentOk = when (msg.type) {
                MessageType.TEXT -> meshManager.sendTextMessage(msg)
                MessageType.IMAGE -> {
                    val file = msg.imageFilePath?.let { File(it) }
                    if (file != null && file.exists()) {
                        meshManager.sendImageFile(msg, file)
                    } else {
                        false
                    }
                }
                else -> false
            }
            if (sentOk) {
                flushedIds.add(msg.messageId)
            }
        }

        if (flushedIds.isEmpty()) return

        var updatedList: List<RadioMessage>? = null
        _uiState.update { current ->
            val next = current.messages.map { msg ->
                if (msg.messageId in flushedIds && msg.deliveryStatus == DeliveryStatus.PENDING) {
                    msg.copy(deliveryStatus = DeliveryStatus.SENT)
                } else {
                    msg
                }
            }
            updatedList = next
            current.copy(messages = next)
        }
        updatedList?.let { list ->
            scope.launch { historyStore.saveMessages(list) }
        }
        showTransientNotice(appContext.getString(R.string.pending_messages_flushed_notice, flushedIds.size))
    }

    private fun startPendingQueueRetryLoop() {
        pendingFlushRetryJob?.cancel()
        pendingFlushRetryJob = scope.launch {
            while (isActive) {
                delay(PENDING_FLUSH_INTERVAL_MS)
                val state = _uiState.value
                val hasPending = state.messages.any {
                    it.isFromMe && it.deliveryStatus == DeliveryStatus.PENDING && it.channel == state.selectedChannel
                }
                if (hasPending && (state.connectedPeers.isNotEmpty() || state.turboWifiDirectConnected)) {
                    flushPendingMessages(state.connectedPeers)
                }
            }
        }
    }

    private fun startVoiceExpirationTimerIfNeeded(messageId: String) {
        val now = System.currentTimeMillis()
        var updatedList: List<RadioMessage>? = null
        _uiState.update { state ->
            var changed = false
            val next = state.messages.map { msg ->
                if (msg.messageId == messageId && msg.type == MessageType.VOICE && msg.audioExpiresAtMs == null) {
                    changed = true
                    msg.copy(audioExpiresAtMs = now + VOICE_EXPIRATION_MS)
                } else {
                    msg
                }
            }
            if (changed) {
                updatedList = next
                state.copy(messages = next)
            } else {
                state
            }
        }
        updatedList?.let { list ->
            scope.launch { historyStore.saveMessages(list) }
        }
    }

    private fun startVoiceExpirationPurgeLoop() {
        voiceExpirationPurgeJob?.cancel()
        voiceExpirationPurgeJob = scope.launch {
            while (isActive) {
                delay(VOICE_PURGE_INTERVAL_MS)
                purgeExpiredVoiceMessages()
            }
        }
    }

    private fun purgeExpiredVoiceMessages() {
        val now = System.currentTimeMillis()
        val currentMessages = _uiState.value.messages
        val expiredVoice = currentMessages.filter { msg ->
            msg.type == MessageType.VOICE && (
                (msg.audioExpiresAtMs != null && msg.audioExpiresAtMs <= now) ||
                    (msg.audioFilePath != null && !File(msg.audioFilePath).exists())
                )
        }
        if (expiredVoice.isEmpty()) return

        val expiredIds = expiredVoice.map { it.messageId }.toSet()
        val filesToDelete = expiredVoice.mapNotNull { it.audioFilePath }

        if (_uiState.value.playingMessageId in expiredIds) {
            audioEngine.stopPlayback()
        }

        var updatedList: List<RadioMessage>? = null
        _uiState.update { state ->
            val filtered = state.messages.filterNot { it.messageId in expiredIds }
            updatedList = filtered
            state.copy(messages = filtered)
        }

        scope.launch(Dispatchers.IO) {
            filesToDelete.forEach { path ->
                runCatching {
                    val file = File(path)
                    if (file.exists()) file.delete()
                }
            }
            updatedList?.let { list ->
                historyStore.saveMessages(list)
            }
        }
    }

    private fun markMessageDelivered(messageId: String) {
        var updatedList: List<RadioMessage>? = null
        _uiState.update { state ->
            val next = state.messages.map { msg ->
                if (msg.messageId == messageId) {
                    msg.copy(
                        deliveryStatus = DeliveryStatus.DELIVERED,
                        deliveredByCount = msg.deliveredByCount + 1
                    )
                } else {
                    msg
                }
            }
            updatedList = next
            state.copy(messages = next)
        }
        updatedList?.let { list ->
            scope.launch { historyStore.saveMessages(list) }
        }
    }

    private fun appendAndPersistMessage(message: RadioMessage) {
        var updatedList: List<RadioMessage>? = null
        _uiState.update { state ->
            if (state.messages.any { it.messageId == message.messageId }) {
                state
            } else {
                val next = (state.messages + message).takeLast(80)
                updatedList = next
                state.copy(messages = next)
            }
        }
        updatedList?.let { list ->
            scope.launch { historyStore.saveMessages(list) }
        }
    }

    private fun extractTarget(target: ChatTarget): Pair<String?, String?> = when (target) {
        is ChatTarget.ChannelBroadcast -> null to null
        is ChatTarget.PrivatePeer -> target.nodeId to target.callsign
    }

    private fun showTransientNotice(text: String) {
        _uiState.update { it.copy(statusBannerMessage = text) }
        scope.launch {
            delay(3200L)
            _uiState.update { state ->
                if (state.statusBannerMessage == text) state.copy(statusBannerMessage = null) else state
            }
        }
    }

    private fun computeConnectionStatus(
        permissionsGranted: Boolean,
        isTransmitting: Boolean,
        isReceiving: Boolean,
        peersCount: Int,
        isRadioActive: Boolean
    ): ConnectionStatus {
        return when {
            !permissionsGranted -> ConnectionStatus.PERMISSIONS_REQUIRED
            isTransmitting -> ConnectionStatus.TRANSMITTING
            isReceiving -> ConnectionStatus.RECEIVING
            peersCount > 0 -> ConnectionStatus.CONNECTED
            isRadioActive -> ConnectionStatus.SCANNING
            else -> ConnectionStatus.OFFLINE
        }
    }

    companion object {
        private const val VOICE_EXPIRATION_MS = 600_000L // 10 minutes exact
        private const val VOICE_PURGE_INTERVAL_MS = 15_000L // Check every 15 seconds
        private const val PENDING_FLUSH_INTERVAL_MS = 6_000L

        @Volatile
        private var instance: RadioRuntimeController? = null

        fun getInstance(context: Context): RadioRuntimeController {
            return instance ?: synchronized(this) {
                instance ?: RadioRuntimeController(context.applicationContext).also { instance = it }
            }
        }
    }
}
