package com.example.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.model.ChatTarget
import com.example.model.RadioUiState
import com.google.android.gms.nearby.Nearby
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private data class ServiceNotificationSnapshot(
    val channel: Int,
    val peersCount: Int,
    val enginesSummary: String,
    val liveRadioAutoPlay: Boolean,
    val replyTargetNodeId: String?,
    val replyTargetCallsign: String?,
    val activeReceiverName: String?,
    val lastQuickReplyConfirmation: String?
)

class MeshRadioService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notificationObserverJob: Job? = null
    private var explicitStopRequested = false
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wifiNetworkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var lastWifiSignature: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        RadioNotificationHelper.ensureChannels(this)
        acquireWifiAndMulticastLocks()
        registerWifiNetworkCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = RadioRuntimeController.getInstance(applicationContext)

        when (intent?.action) {
            ACTION_STOP_RADIO -> {
                explicitStopRequested = true
                notificationObserverJob?.cancel()
                releaseWifiAndMulticastLocks()
                controller.onServiceStoppedExplicitly()
                releaseNearbyConnectionsClient()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_REFRESH_NOTIFICATION -> {
                if (!explicitStopRequested) {
                    updateNotificationNow(controller)
                }
                return START_STICKY
            }
        }

        explicitStopRequested = false
        acquireWifiAndMulticastLocks()
        controller.refreshLocalIpAddress()
        startForegroundSafely(controller)
        controller.onServiceStarted()
        observeNotificationUpdates(controller)

        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Keep the radio and background voice auto-playback alive even when swiped from Recents.
        if (!explicitStopRequested) {
            val controller = RadioRuntimeController.getInstance(applicationContext)
            updateNotificationNow(controller)
        }
    }

    override fun onDestroy() {
        notificationObserverJob?.cancel()
        unregisterWifiNetworkCallback()
        releaseWifiAndMulticastLocks()
        val controller = RadioRuntimeController.getInstance(applicationContext)
        controller.onServiceDestroyed(explicitStop = explicitStopRequested)
        // Guarantee Nearby.getConnectionsClient stops advertising/discovery so Android restores original Bluetooth name immediately
        releaseNearbyConnectionsClient()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun registerWifiNetworkCallback() {
        if (wifiNetworkCallback != null) return
        val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                handleWifiNetworkChanged("avail_${network}")
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val ipv4 = linkProperties.linkAddresses
                    .mapNotNull { it.address?.hostAddress }
                    .firstOrNull { !it.contains(":") && !it.startsWith("127.") }
                if (!ipv4.isNullOrBlank()) {
                    handleWifiNetworkChanged("ip_$ipv4")
                }
            }

            override fun onLost(network: Network) {
                lastWifiSignature = null
                serviceScope.launch {
                    RadioRuntimeController.getInstance(applicationContext).refreshLocalIpAddress()
                }
            }
        }

        runCatching {
            cm.registerNetworkCallback(request, callback)
            wifiNetworkCallback = callback
        }.onFailure { e ->
            Log.w(TAG, "No se pudo registrar ConnectivityManager.NetworkCallback para Wi-Fi: ${e.message}")
        }
    }

    private fun handleWifiNetworkChanged(signature: String) {
        if (explicitStopRequested) return
        if (signature == lastWifiSignature) return
        lastWifiSignature = signature
        serviceScope.launch {
            RadioRuntimeController.getInstance(applicationContext).onWifiNetworkChanged()
        }
    }

    private fun unregisterWifiNetworkCallback() {
        val cb = wifiNetworkCallback ?: return
        wifiNetworkCallback = null
        val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun releaseNearbyConnectionsClient() {
        val client = runCatching { Nearby.getConnectionsClient(applicationContext) }.getOrNull() ?: return
        runCatching { client.stopAdvertising() }
            .onFailure { Log.w(TAG, "Error en Nearby stopAdvertising(): ${it.message}") }
        runCatching { client.stopDiscovery() }
            .onFailure { Log.w(TAG, "Error en Nearby stopDiscovery(): ${it.message}") }
        runCatching { client.stopAllEndpoints() }
            .onFailure { Log.w(TAG, "Error en Nearby stopAllEndpoints(): ${it.message}") }
    }

    private fun acquireWifiAndMulticastLocks() {
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return

        // 1. Keep Wi-Fi radio awake in low-latency / high-performance mode so background LAN sockets never drop
        runCatching {
            if (wifiLock?.isHeld != true) {
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                val lock = wifiLock ?: wifiManager.createWifiLock(lockMode, "voxmesh_wifi_lock").apply {
                    setReferenceCounted(false)
                }
                wifiLock = lock
                if (!lock.isHeld) {
                    lock.acquire()
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "No se pudo adquirir WifiManager.WifiLock: ${e.message}")
        }

        // 2. Keep multicast packets flowing for NsdManager / mDNS discovery
        runCatching {
            if (multicastLock?.isHeld != true) {
                val lock = multicastLock ?: wifiManager.createMulticastLock("voxmesh_nsd_lock").apply {
                    setReferenceCounted(true)
                }
                multicastLock = lock
                if (!lock.isHeld) {
                    lock.acquire()
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "No se pudo adquirir WifiManager.MulticastLock: ${e.message}")
        }
    }

    private fun releaseWifiAndMulticastLocks() {
        runCatching {
            wifiLock?.let { lock ->
                if (lock.isHeld) {
                    lock.release()
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "Error liberando WifiManager.WifiLock: ${e.message}")
        }
        wifiLock = null

        runCatching {
            multicastLock?.let { lock ->
                while (lock.isHeld) {
                    lock.release()
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "Error liberando WifiManager.MulticastLock: ${e.message}")
        }
        multicastLock = null
    }

    private fun startForegroundSafely(controller: RadioRuntimeController) {
        val snapshot = buildSnapshot(controller.uiState.value, forceNearbyLabel = true)
        val notification = buildNotificationFromSnapshot(snapshot)

        val elevated = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    RadioNotificationHelper.SERVICE_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(RadioNotificationHelper.SERVICE_NOTIFICATION_ID, notification)
            }
            true
        }.getOrElse { e ->
            Log.w(TAG, "Fallo FGS combinado mediaPlayback|connectedDevice: ${e.message}")
            false
        }

        // Fallback to mediaPlayback alone if Android 14+ blocks connectedDevice before BT/Wi-Fi grants
        if (!elevated && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                ServiceCompat.startForeground(
                    this,
                    RadioNotificationHelper.SERVICE_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            }.onFailure { e ->
                Log.w(TAG, "No se pudo elevar MeshRadioService a primer plano: ${e.message}")
            }
        }
    }

    private fun observeNotificationUpdates(controller: RadioRuntimeController) {
        notificationObserverJob?.cancel()
        notificationObserverJob = serviceScope.launch {
            controller.uiState
                .map { state -> buildSnapshot(state, forceNearbyLabel = false) }
                .distinctUntilChanged()
                .collect { snapshot ->
                    if (!explicitStopRequested) {
                        val notification = buildNotificationFromSnapshot(snapshot)
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        nm.notify(RadioNotificationHelper.SERVICE_NOTIFICATION_ID, notification)
                    }
                }
        }
    }

    private fun updateNotificationNow(controller: RadioRuntimeController) {
        val notification = buildNotificationFromSnapshot(
            buildSnapshot(controller.uiState.value, forceNearbyLabel = false)
        )
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(RadioNotificationHelper.SERVICE_NOTIFICATION_ID, notification)
        }
    }

    private fun buildSnapshot(
        state: RadioUiState,
        forceNearbyLabel: Boolean
    ): ServiceNotificationSnapshot {
        val (replyNodeId, replyCallsign) = resolveQuickReplyTarget(state)
        return ServiceNotificationSnapshot(
            channel = state.selectedChannel,
            peersCount = state.connectedPeers.size,
            enginesSummary = buildEnginesSummary(
                nearby = state.engineNearbyActive || forceNearbyLabel,
                lan = state.engineLanNsdActive,
                aware = state.engineWifiAwareActive,
                autoTurbo = state.isAutoTurboScanning,
                turboDirect = state.turboWifiDirectConnected
            ),
            liveRadioAutoPlay = state.liveRadioAutoPlay,
            replyTargetNodeId = replyNodeId,
            replyTargetCallsign = replyCallsign,
            activeReceiverName = state.activeReceiverName,
            lastQuickReplyConfirmation = state.lastQuickReplyConfirmation
        )
    }

    private fun resolveQuickReplyTarget(state: RadioUiState): Pair<String?, String?> {
        return when (val target = state.activeChatTarget) {
            is ChatTarget.PrivatePeer -> target.nodeId to target.callsign
            is ChatTarget.ChannelBroadcast -> {
                if (!state.lastPrivateReplyNodeId.isNullOrBlank() &&
                    !state.lastPrivateReplyCallsign.isNullOrBlank()
                ) {
                    state.lastPrivateReplyNodeId to state.lastPrivateReplyCallsign
                } else {
                    null to null
                }
            }
        }
    }

    private fun buildNotificationFromSnapshot(snapshot: ServiceNotificationSnapshot) =
        RadioNotificationHelper.buildPersistentServiceNotification(
            context = this,
            channelNumber = snapshot.channel,
            peersCount = snapshot.peersCount,
            enginesSummary = snapshot.enginesSummary,
            liveRadioAutoPlay = snapshot.liveRadioAutoPlay,
            replyTargetNodeId = snapshot.replyTargetNodeId,
            replyTargetCallsign = snapshot.replyTargetCallsign,
            activeReceiverName = snapshot.activeReceiverName,
            lastReplyConfirmation = snapshot.lastQuickReplyConfirmation
        )

    private fun buildEnginesSummary(
        nearby: Boolean,
        lan: Boolean,
        aware: Boolean,
        autoTurbo: Boolean,
        turboDirect: Boolean
    ): String {
        val active = buildList {
            if (nearby) add("Mesh BT")
            if (lan) add("Wi-Fi LAN")
            if (aware) add("Wi-Fi Aware")
            if (autoTurbo) add("Auto-Turbo")
            else if (turboDirect) add("Wi-Fi Direct")
        }
        return active.joinToString(" • ")
    }

    companion object {
        private const val TAG = "MeshRadioService"
        const val ACTION_START_RADIO = "com.example.action.START_RADIO"
        const val ACTION_STOP_RADIO = "com.example.action.STOP_RADIO"
        const val ACTION_REFRESH_NOTIFICATION = "com.example.action.REFRESH_NOTIFICATION"

        fun start(context: Context) {
            val intent = Intent(context, MeshRadioService::class.java).apply {
                action = ACTION_START_RADIO
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { e ->
                Log.w(TAG, "startForegroundService bloqueado por sistema: ${e.message}")
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, MeshRadioService::class.java).apply {
                action = ACTION_STOP_RADIO
            }
            runCatching {
                context.startService(intent)
            }.onFailure {
                RadioRuntimeController.getInstance(context).onServiceStoppedExplicitly()
            }
        }

        fun refreshNotification(context: Context) {
            val controller = RadioRuntimeController.getInstance(context.applicationContext)
            val state = controller.uiState.value
            val (replyNodeId, replyCallsign) = when (val target = state.activeChatTarget) {
                is ChatTarget.PrivatePeer -> target.nodeId to target.callsign
                is ChatTarget.ChannelBroadcast -> state.lastPrivateReplyNodeId to state.lastPrivateReplyCallsign
            }
            val engines = buildList {
                if (state.engineNearbyActive) add("Mesh BT")
                if (state.engineLanNsdActive) add("Wi-Fi LAN")
                if (state.engineWifiAwareActive) add("Wi-Fi Aware")
                if (state.isAutoTurboScanning) add("Auto-Turbo")
                else if (state.turboWifiDirectConnected) add("Wi-Fi Direct")
            }.joinToString(" • ")

            val notification = RadioNotificationHelper.buildPersistentServiceNotification(
                context = context.applicationContext,
                channelNumber = state.selectedChannel,
                peersCount = state.connectedPeers.size,
                enginesSummary = engines,
                liveRadioAutoPlay = state.liveRadioAutoPlay,
                replyTargetNodeId = replyNodeId,
                replyTargetCallsign = replyCallsign,
                activeReceiverName = state.activeReceiverName,
                lastReplyConfirmation = state.lastQuickReplyConfirmation
            )
            runCatching {
                val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(RadioNotificationHelper.SERVICE_NOTIFICATION_ID, notification)
            }
        }
    }
}
