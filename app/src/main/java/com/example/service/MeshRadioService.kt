package com.example.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.nearby.Nearby
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MeshRadioService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notificationObserverJob: Job? = null
    private var explicitStopRequested = false
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        RadioNotificationHelper.ensureChannels(this)
        acquireWifiAndMulticastLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = RadioRuntimeController.getInstance(applicationContext)

        if (intent?.action == ACTION_STOP_RADIO) {
            explicitStopRequested = true
            notificationObserverJob?.cancel()
            releaseWifiAndMulticastLocks()
            controller.onServiceStoppedExplicitly()
            releaseNearbyConnectionsClient()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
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
        // Keep the radio alive in the background even when the user swipes the app away from Recents.
        if (!explicitStopRequested) {
            val controller = RadioRuntimeController.getInstance(applicationContext)
            updateNotificationNow(controller)
        }
    }

    override fun onDestroy() {
        notificationObserverJob?.cancel()
        releaseWifiAndMulticastLocks()
        val controller = RadioRuntimeController.getInstance(applicationContext)
        controller.onServiceDestroyed(explicitStop = explicitStopRequested)
        // Guarantee Nearby.getConnectionsClient stops advertising/discovery so Android restores original Bluetooth name immediately
        releaseNearbyConnectionsClient()
        serviceScope.cancel()
        super.onDestroy()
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
        val state = controller.uiState.value
        val enginesSummary = buildEnginesSummary(
            nearby = state.engineNearbyActive || true,
            lan = state.engineLanNsdActive,
            aware = state.engineWifiAwareActive,
            autoTurbo = state.isAutoTurboScanning,
            turboDirect = state.turboWifiDirectConnected
        )
        val notification = RadioNotificationHelper.buildPersistentServiceNotification(
            context = this,
            channelNumber = state.selectedChannel,
            peersCount = state.connectedPeers.size,
            enginesSummary = enginesSummary
        )

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    RadioNotificationHelper.SERVICE_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(RadioNotificationHelper.SERVICE_NOTIFICATION_ID, notification)
            }
        }.onFailure { e ->
            Log.w(TAG, "No se pudo elevar MeshRadioService a primer plano: ${e.message}")
        }
    }

    private fun observeNotificationUpdates(controller: RadioRuntimeController) {
        notificationObserverJob?.cancel()
        notificationObserverJob = serviceScope.launch {
            controller.uiState
                .map { state ->
                    Triple(
                        state.selectedChannel,
                        state.connectedPeers.size,
                        buildEnginesSummary(
                            nearby = state.engineNearbyActive,
                            lan = state.engineLanNsdActive,
                            aware = state.engineWifiAwareActive,
                            autoTurbo = state.isAutoTurboScanning,
                            turboDirect = state.turboWifiDirectConnected
                        )
                    )
                }
                .distinctUntilChanged()
                .collect { (channel, peersCount, engines) ->
                    if (!explicitStopRequested) {
                        val notification = RadioNotificationHelper.buildPersistentServiceNotification(
                            context = this@MeshRadioService,
                            channelNumber = channel,
                            peersCount = peersCount,
                            enginesSummary = engines
                        )
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        nm.notify(RadioNotificationHelper.SERVICE_NOTIFICATION_ID, notification)
                    }
                }
        }
    }

    private fun updateNotificationNow(controller: RadioRuntimeController) {
        val state = controller.uiState.value
        val notification = RadioNotificationHelper.buildPersistentServiceNotification(
            context = this,
            channelNumber = state.selectedChannel,
            peersCount = state.connectedPeers.size,
            enginesSummary = buildEnginesSummary(
                nearby = state.engineNearbyActive,
                lan = state.engineLanNsdActive,
                aware = state.engineWifiAwareActive,
                autoTurbo = state.isAutoTurboScanning,
                turboDirect = state.turboWifiDirectConnected
            )
        )
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(RadioNotificationHelper.SERVICE_NOTIFICATION_ID, notification)
        }
    }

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
    }
}
