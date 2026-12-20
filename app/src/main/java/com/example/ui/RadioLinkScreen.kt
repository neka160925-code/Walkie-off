package com.example.ui

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.media.LightPhotoCompressor
import com.example.model.AppTab
import com.example.model.ChatTarget
import com.example.permissions.PermissionHelper
import java.io.File
import com.example.ui.components.ChannelSelectorStrip
import com.example.ui.components.ConnectedPeersBottomSheet
import com.example.ui.components.EditCallsignDialog
import com.example.ui.components.IncomingBeaconAlertBanner
import com.example.ui.components.LiveChatSection
import com.example.ui.components.MissingPermissionsBanner
import com.example.ui.components.PermissionsWizardBottomSheet
import com.example.ui.components.PttTransceiverDeck
import com.example.ui.components.QuickAlertsStrip
import com.example.ui.components.RadarCompassPane
import com.example.ui.components.TopRadioHeader
import com.example.ui.theme.CyberCyan
import com.example.ui.theme.CyberCyanContainer
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.NeonEmeraldContainer
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.PitchSurface
import com.example.ui.theme.PitchSurfaceBorder
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.viewmodel.RadioViewModel

@Composable
fun RadioLinkScreen(
    viewModel: RadioViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    var showEditCallsignDialog by rememberSaveable { mutableStateOf(false) }
    var showPeersSheet by rememberSaveable { mutableStateOf(false) }
    var showPermissionsSheet by rememberSaveable { mutableStateOf(false) }
    var isRadioManuallyCollapsed by rememberSaveable { mutableStateOf(false) }
    var isChatInputFocused by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.openPttRequestId) {
        if (uiState.openPttRequestId > 0L) {
            focusManager.clearFocus()
            isChatInputFocused = false
            isRadioManuallyCollapsed = false
        }
    }

    BackHandler(enabled = uiState.selectedTab == AppTab.RADAR_COMPASS) {
        viewModel.selectTab(AppTab.RADIO_CHAT)
    }

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissionsState()
    }

    // Zero-permission Android Photo Picker (Google Play Policy compliant)
    val pickGalleryPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { selectedUri ->
        if (selectedUri != null) {
            viewModel.sendPhotoFromUri(selectedUri)
        }
    }

    var pendingCameraCapture by remember { mutableStateOf<Pair<File, Uri>?>(null) }
    val takeCameraPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { captured ->
        val capture = pendingCameraCapture
        pendingCameraCapture = null
        if (captured && capture != null) {
            viewModel.sendPhotoFromUri(capture.second, tempCaptureFile = capture.first)
        } else {
            runCatching { capture?.first?.delete() }
        }
    }

    val launchGalleryPhotoPicker: () -> Unit = {
        runCatching {
            pickGalleryPhotoLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
    }

    val launchCameraPhotoCapture: () -> Unit = {
        runCatching {
            val capture = LightPhotoCompressor.createTempCameraCaptureUri(context)
            pendingCameraCapture = capture
            takeCameraPhotoLauncher.launch(capture.second)
        }
    }

    val launchOneTapPermissions: () -> Unit = {
        val missing = PermissionHelper.getMissingPermissions(context)
        if (missing.isNotEmpty()) {
            permissionsLauncher.launch(missing.toTypedArray())
        } else {
            viewModel.refreshPermissionsState()
        }
    }

    val openSystemSettings: () -> Unit = {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        )
        context.startActivity(intent)
    }

    val requestIgnoreBatteryOptimizations: () -> Unit = {
        val directIntent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        )
        runCatching {
            context.startActivity(directIntent)
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    val openEnableBluetooth: () -> Unit = {
        runCatching {
            context.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }
        }
    }

    val openEnableWifi: () -> Unit = {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }
        runCatching {
            context.startActivity(intent)
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
            }
        }
    }

    val openEnableLocation: () -> Unit = {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        }.onFailure {
            openSystemSettings()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        viewModel.setUiForeground(true)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        viewModel.setUiForeground(false)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshPermissionsState()
        viewModel.retryPendingApkInstallIfPermitted()
    }

    val density = LocalDensity.current
    val isImeVisible = WindowInsets.ime.getBottom(density) > 0
    val isPttCollapsed = isRadioManuallyCollapsed || isChatInputFocused || isImeVisible

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(PitchBlack, PitchSurface.copy(alpha = 0.45f), PitchBlack)
                )
            )
            .statusBarsPadding()
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isWideLayout = maxWidth >= 700.dp
            val isShortHeight = maxHeight < 760.dp

            Column(modifier = Modifier.fillMaxSize()) {
                // Incoming PING_LOCATE Beacon Banner visible on ANY tab
                uiState.incomingBeacon?.let { beacon ->
                    IncomingBeaconAlertBanner(
                        beacon = beacon,
                        onStopBeacon = viewModel::stopIncomingBeacon
                    )
                }

                // Update Available Banner with real-time APK download progress & native installer
                uiState.availableUpdate?.let { release ->
                    val hasDownloadedApk = !uiState.downloadedApkPath.isNullOrBlank()
                    Surface(
                        color = NeonEmeraldContainer,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, NeonEmerald),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp)
                            .testTag("update_available_banner")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (uiState.isDownloadingUpdate) {
                                        stringResource(
                                            R.string.update_downloading_progress,
                                            uiState.updateDownloadProgress
                                        )
                                    } else {
                                        stringResource(R.string.update_available_banner, release.versionName)
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = NeonEmerald,
                                    modifier = Modifier.weight(1f)
                                )
                                Surface(
                                    onClick = viewModel::downloadAndInstallUpdate,
                                    enabled = !uiState.isDownloadingUpdate,
                                    color = if (uiState.isDownloadingUpdate) PitchSurface else NeonEmerald,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.testTag("update_now_banner_button")
                                ) {
                                    Text(
                                        text = when {
                                            uiState.isDownloadingUpdate -> "${uiState.updateDownloadProgress}%"
                                            hasDownloadedApk -> stringResource(R.string.update_install_ready_button)
                                            else -> stringResource(R.string.update_now_button)
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (uiState.isDownloadingUpdate) NeonEmerald else PitchBlack,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                    )
                                }
                            }
                            if (uiState.isDownloadingUpdate) {
                                LinearProgressIndicator(
                                    progress = { (uiState.updateDownloadProgress / 100f).coerceIn(0f, 1f) },
                                    color = NeonEmerald,
                                    trackColor = PitchBlack,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .testTag("update_banner_progress_bar")
                                )
                            }
                        }
                    }
                }

                if (isWideLayout) {
                    // Canonical 2-Pane Adaptive Layout for Tablets / Landscape
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .weight(0.46f)
                                .fillMaxHeight()
                        ) {
                            TopRadioHeader(
                                callsign = uiState.callsign,
                                connectionStatus = uiState.connectionStatus,
                                connectedPeersCount = uiState.connectedPeers.size,
                                meshRelayedCount = uiState.meshRelayedCount,
                                allPermissionsGranted = uiState.allPermissionsGranted,
                                engineNearbyActive = uiState.engineNearbyActive,
                                engineLanNsdActive = uiState.engineLanNsdActive,
                                engineWifiAwareActive = uiState.engineWifiAwareActive,
                                turboWifiDirectEnabled = uiState.turboWifiDirectEnabled,
                                turboWifiDirectConnected = uiState.turboWifiDirectConnected,
                                isAutoTurboScanning = uiState.isAutoTurboScanning,
                                autoTurboSecondsRemaining = uiState.autoTurboSecondsRemaining,
                                isBluetoothEnabled = uiState.isBluetoothEnabled,
                                isWifiEnabled = uiState.isWifiEnabled,
                                isLocationServiceEnabled = uiState.isLocationServiceEnabled,
                                onEditCallsignClick = { showEditCallsignDialog = true },
                                onPeersClick = {
                                    viewModel.refreshLocalIpAddress()
                                    showPeersSheet = true
                                },
                                onPermissionsClick = { showPermissionsSheet = true },
                                onEnableBluetoothClick = openEnableBluetooth,
                                onEnableWifiClick = openEnableWifi,
                                onEnableLocationClick = openEnableLocation,
                                onGrantPermissionsClick = launchOneTapPermissions
                            )

                            ChannelSelectorStrip(
                                selectedChannel = uiState.selectedChannel,
                                onChannelSelected = viewModel::selectChannel
                            )

                            ModeTabSwitcher(
                                selectedTab = uiState.selectedTab,
                                onTabSelected = viewModel::selectTab
                            )

                            if (!uiState.allPermissionsGranted) {
                                MissingPermissionsBanner(
                                    onGrantOneTap = launchOneTapPermissions,
                                    onOpenDetails = { showPermissionsSheet = true }
                                )
                            }

                            PttTransceiverDeck(
                                selectedChannel = uiState.selectedChannel,
                                connectedPeers = uiState.connectedPeers,
                                activeChatTarget = uiState.activeChatTarget,
                                isTransmitting = uiState.isTransmitting,
                                recordingDurationMs = uiState.recordingDurationMs,
                                activeReceiverName = uiState.activeReceiverName,
                                waveformSamples = uiState.waveformSamples,
                                useSpeakerphone = uiState.useSpeakerphone,
                                liveRadioAutoPlay = uiState.liveRadioAutoPlay,
                                volumeLevel = uiState.volumeLevel,
                                audioPermissionGranted = uiState.permissionAudioGranted,
                                compactMode = false,
                                onPttPressed = viewModel::onPttPressed,
                                onPttReleased = viewModel::onPttReleased,
                                onRequestPermissions = launchOneTapPermissions,
                                onToggleSpeakerphone = viewModel::toggleSpeakerphone,
                                onToggleLiveRadioAutoPlay = viewModel::toggleLiveRadioAutoPlay,
                                onVolumeChanged = viewModel::setVolumeLevel,
                                onPeerSelectedForDm = viewModel::selectPeerForPrivateChat,
                                onOpenPeersSheet = { showPeersSheet = true }
                            )

                            QuickAlertsStrip(onSendAlert = viewModel::sendQuickAlert)
                        }

                        if (uiState.selectedTab == AppTab.RADAR_COMPASS) {
                            RadarCompassPane(
                                selectedChannel = uiState.selectedChannel,
                                selectedRadarSubTab = uiState.selectedRadarSubTab,
                                localCallsign = uiState.callsign,
                                zoneLabel = uiState.zoneLabel,
                                localGeoFix = uiState.localGeoFix,
                                deviceAzimuthDegrees = uiState.deviceAzimuthDegrees,
                                locationPermissionGranted = uiState.permissionLocationGranted,
                                connectedPeers = uiState.connectedPeers,
                                selectedPeer = uiState.selectedRadarPeer,
                                sharedMapPins = uiState.sharedMapPins,
                                guidedMeetingPin = uiState.guidedMeetingPin,
                                mapFocusPinRequestId = uiState.mapFocusPinRequestId,
                                beaconFlashEnabled = uiState.beaconFlashEnabled,
                                onSelectRadarSubTab = viewModel::selectRadarSubTab,
                                onSelectPeer = viewModel::selectRadarPeer,
                                onGuideToMeetingPin = viewModel::guideToMeetingPin,
                                onClearGuidedMeetingPin = viewModel::clearGuidedMeetingPin,
                                onUpdateZoneLabel = viewModel::updateZoneLabel,
                                onToggleBeaconFlash = viewModel::toggleBeaconFlash,
                                onSendBeaconClick = viewModel::sendBeaconToSelectedPeer,
                                onShareMapPin = viewModel::shareMapPin,
                                onRequestPermissions = launchOneTapPermissions,
                                modifier = Modifier
                                    .weight(0.54f)
                                    .fillMaxHeight()
                            )
                        } else {
                            LiveChatSection(
                                selectedChannel = uiState.selectedChannel,
                                messages = uiState.messages,
                                connectedPeers = uiState.connectedPeers,
                                activeChatTarget = uiState.activeChatTarget,
                                playingMessageId = uiState.playingMessageId,
                                playbackProgress = uiState.playbackProgress,
                                onSelectChatTarget = viewModel::selectChatTarget,
                                onOpenPeersSheet = { showPeersSheet = true },
                                onSendTextMessage = viewModel::sendTextMessage,
                                onTogglePlayVoice = viewModel::togglePlayVoiceMessage,
                                onOpenMeetingPinInMap = viewModel::guideToMeetingPinFromMessage,
                                onPickGalleryPhoto = launchGalleryPhotoPicker,
                                onTakeCameraPhoto = launchCameraPhotoCapture,
                                localCallsign = uiState.callsign,
                                modifier = Modifier
                                    .weight(0.54f)
                                    .fillMaxHeight()
                            )
                        }
                    }
                } else {
                    // Vertical Handheld Tactical Layout
                    TopRadioHeader(
                        callsign = uiState.callsign,
                        connectionStatus = uiState.connectionStatus,
                        connectedPeersCount = uiState.connectedPeers.size,
                        meshRelayedCount = uiState.meshRelayedCount,
                        allPermissionsGranted = uiState.allPermissionsGranted,
                        engineNearbyActive = uiState.engineNearbyActive,
                        engineLanNsdActive = uiState.engineLanNsdActive,
                        engineWifiAwareActive = uiState.engineWifiAwareActive,
                        turboWifiDirectEnabled = uiState.turboWifiDirectEnabled,
                        turboWifiDirectConnected = uiState.turboWifiDirectConnected,
                        isAutoTurboScanning = uiState.isAutoTurboScanning,
                        autoTurboSecondsRemaining = uiState.autoTurboSecondsRemaining,
                        isBluetoothEnabled = uiState.isBluetoothEnabled,
                        isWifiEnabled = uiState.isWifiEnabled,
                        isLocationServiceEnabled = uiState.isLocationServiceEnabled,
                        onEditCallsignClick = { showEditCallsignDialog = true },
                        onPeersClick = {
                            viewModel.refreshLocalIpAddress()
                            showPeersSheet = true
                        },
                        onPermissionsClick = { showPermissionsSheet = true },
                        onEnableBluetoothClick = openEnableBluetooth,
                        onEnableWifiClick = openEnableWifi,
                        onEnableLocationClick = openEnableLocation,
                        onGrantPermissionsClick = launchOneTapPermissions
                    )

                    ChannelSelectorStrip(
                        selectedChannel = uiState.selectedChannel,
                        onChannelSelected = viewModel::selectChannel
                    )

                    if (!isImeVisible && !isChatInputFocused) {
                        ModeTabSwitcher(
                            selectedTab = uiState.selectedTab,
                            onTabSelected = viewModel::selectTab
                        )
                    }

                    if (!uiState.allPermissionsGranted && !isImeVisible) {
                        MissingPermissionsBanner(
                            onGrantOneTap = launchOneTapPermissions,
                            onOpenDetails = { showPermissionsSheet = true }
                        )
                    }

                    when (uiState.selectedTab) {
                        AppTab.RADIO_CHAT -> {
                            PttTransceiverDeck(
                                selectedChannel = uiState.selectedChannel,
                                connectedPeers = uiState.connectedPeers,
                                activeChatTarget = uiState.activeChatTarget,
                                isTransmitting = uiState.isTransmitting,
                                recordingDurationMs = uiState.recordingDurationMs,
                                activeReceiverName = uiState.activeReceiverName,
                                waveformSamples = uiState.waveformSamples,
                                useSpeakerphone = uiState.useSpeakerphone,
                                liveRadioAutoPlay = uiState.liveRadioAutoPlay,
                                volumeLevel = uiState.volumeLevel,
                                audioPermissionGranted = uiState.permissionAudioGranted,
                                compactMode = isShortHeight,
                                isCollapsed = isPttCollapsed,
                                showCollapseControl = true,
                                onToggleCollapsed = {
                                    if (isPttCollapsed) {
                                        focusManager.clearFocus()
                                        isChatInputFocused = false
                                        isRadioManuallyCollapsed = false
                                    } else {
                                        isRadioManuallyCollapsed = true
                                    }
                                },
                                onPttPressed = viewModel::onPttPressed,
                                onPttReleased = viewModel::onPttReleased,
                                onRequestPermissions = launchOneTapPermissions,
                                onToggleSpeakerphone = viewModel::toggleSpeakerphone,
                                onToggleLiveRadioAutoPlay = viewModel::toggleLiveRadioAutoPlay,
                                onVolumeChanged = viewModel::setVolumeLevel,
                                onPeerSelectedForDm = viewModel::selectPeerForPrivateChat,
                                onOpenPeersSheet = { showPeersSheet = true }
                            )

                            if (!isPttCollapsed) {
                                QuickAlertsStrip(onSendAlert = viewModel::sendQuickAlert)
                            }

                            LiveChatSection(
                                selectedChannel = uiState.selectedChannel,
                                messages = uiState.messages,
                                connectedPeers = uiState.connectedPeers,
                                activeChatTarget = uiState.activeChatTarget,
                                playingMessageId = uiState.playingMessageId,
                                playbackProgress = uiState.playbackProgress,
                                onSelectChatTarget = viewModel::selectChatTarget,
                                onOpenPeersSheet = { showPeersSheet = true },
                                onSendTextMessage = viewModel::sendTextMessage,
                                onTogglePlayVoice = viewModel::togglePlayVoiceMessage,
                                onOpenMeetingPinInMap = viewModel::guideToMeetingPinFromMessage,
                                onPickGalleryPhoto = launchGalleryPhotoPicker,
                                onTakeCameraPhoto = launchCameraPhotoCapture,
                                localCallsign = uiState.callsign,
                                onInputFocusChanged = { focused ->
                                    isChatInputFocused = focused
                                },
                                autoScrollKey = isPttCollapsed to isImeVisible,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        AppTab.RADAR_COMPASS -> {
                            RadarCompassPane(
                                selectedChannel = uiState.selectedChannel,
                                selectedRadarSubTab = uiState.selectedRadarSubTab,
                                localCallsign = uiState.callsign,
                                zoneLabel = uiState.zoneLabel,
                                localGeoFix = uiState.localGeoFix,
                                deviceAzimuthDegrees = uiState.deviceAzimuthDegrees,
                                locationPermissionGranted = uiState.permissionLocationGranted,
                                connectedPeers = uiState.connectedPeers,
                                selectedPeer = uiState.selectedRadarPeer,
                                sharedMapPins = uiState.sharedMapPins,
                                guidedMeetingPin = uiState.guidedMeetingPin,
                                mapFocusPinRequestId = uiState.mapFocusPinRequestId,
                                beaconFlashEnabled = uiState.beaconFlashEnabled,
                                onSelectRadarSubTab = viewModel::selectRadarSubTab,
                                onSelectPeer = viewModel::selectRadarPeer,
                                onGuideToMeetingPin = viewModel::guideToMeetingPin,
                                onClearGuidedMeetingPin = viewModel::clearGuidedMeetingPin,
                                onUpdateZoneLabel = viewModel::updateZoneLabel,
                                onToggleBeaconFlash = viewModel::toggleBeaconFlash,
                                onSendBeaconClick = viewModel::sendBeaconToSelectedPeer,
                                onShareMapPin = viewModel::shareMapPin,
                                onRequestPermissions = launchOneTapPermissions,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        // Floating transient tactical toast / notice
        AnimatedVisibility(
            visible = uiState.statusBannerMessage != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 64.dp, start = 20.dp, end = 20.dp)
        ) {
            Surface(
                onClick = viewModel::dismissNotice,
                color = CyberCyanContainer,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, CyberCyan)
            ) {
                Text(
                    text = uiState.statusBannerMessage.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }
    }

    if (showEditCallsignDialog) {
        EditCallsignDialog(
            currentCallsign = uiState.callsign,
            onDismiss = { showEditCallsignDialog = false },
            onConfirm = { viewModel.updateCallsign(it) }
        )
    }

    if (showPeersSheet) {
        ConnectedPeersBottomSheet(
            selectedChannel = uiState.selectedChannel,
            peers = uiState.connectedPeers,
            activeChatTarget = uiState.activeChatTarget,
            localIpAddress = uiState.localIpAddress,
            isConnectingManualIp = uiState.isConnectingManualIp,
            turboWifiDirectEnabled = uiState.turboWifiDirectEnabled,
            turboWifiDirectConnected = uiState.turboWifiDirectConnected,
            turboWifiDirectStatus = uiState.turboWifiDirectStatus,
            isAutoTurboScanning = uiState.isAutoTurboScanning,
            autoTurboSecondsRemaining = uiState.autoTurboSecondsRemaining,
            autoTurboStatusText = uiState.autoTurboStatusText,
            wifiDirectPeers = uiState.wifiDirectPeers,
            frequentPeers = uiState.frequentPeers,
            onDismiss = { showPeersSheet = false },
            onSelectChannelBroadcast = { viewModel.selectChatTarget(ChatTarget.ChannelBroadcast) },
            onSelectPeerForPrivateChat = viewModel::selectPeerForPrivateChat,
            onReconnectClick = viewModel::reconnectRadio,
            onConnectByIp = viewModel::connectToPeerByIp,
            onSaveFavoriteStaticIp = { alias, rawIp, existingDeviceId ->
                viewModel.saveFavoriteStaticIp(
                    alias = alias,
                    rawIp = rawIp,
                    existingDeviceId = existingDeviceId,
                    connectImmediately = true
                )
            },
            onRemoveFrequentPeer = viewModel::removeFrequentPeer,
            onSearchLongRangeNow = viewModel::triggerLongRangeSearchNow,
            onConnectWifiDirectPeer = viewModel::connectWifiDirectPeer
        )
    }

    if (showPermissionsSheet) {
        PermissionsWizardBottomSheet(
            audioGranted = uiState.permissionAudioGranted,
            bluetoothGranted = uiState.permissionBluetoothGranted,
            wifiGranted = uiState.permissionWifiGranted,
            locationGranted = uiState.permissionLocationGranted,
            notificationsGranted = uiState.permissionNotificationsGranted,
            allGranted = uiState.allPermissionsGranted,
            isServiceRunning = uiState.isServiceRunning,
            autoStartOnBoot = uiState.autoStartOnBoot,
            liveRadioAutoPlay = uiState.liveRadioAutoPlay,
            isBatteryOptimizationIgnored = uiState.isBatteryOptimizationIgnored,
            updateRepo = uiState.updateRepo,
            isCheckingUpdate = uiState.isCheckingUpdate,
            isDownloadingUpdate = uiState.isDownloadingUpdate,
            updateDownloadProgress = uiState.updateDownloadProgress,
            hasDownloadedApk = !uiState.downloadedApkPath.isNullOrBlank(),
            availableUpdate = uiState.availableUpdate,
            updateStatusMessage = uiState.updateStatusMessage,
            onDismiss = { showPermissionsSheet = false },
            onRequestAllPermissions = launchOneTapPermissions,
            onOpenSystemSettings = openSystemSettings,
            onToggleAutoStartOnBoot = viewModel::setAutoStartOnBoot,
            onToggleLiveRadioAutoPlay = viewModel::setLiveRadioAutoPlay,
            onRequestBatteryOptimization = requestIgnoreBatteryOptimizations,
            onStartRadioService = viewModel::startRadioService,
            onStopRadioService = viewModel::stopRadioService,
            onUpdateGitHubRepo = viewModel::updateGitHubRepository,
            onCheckForUpdate = viewModel::checkForAppUpdate,
            onDownloadAndInstallUpdate = viewModel::downloadAndInstallUpdate
        )
    }
}

@Composable
private fun ModeTabSwitcher(
    selectedTab: AppTab,
    onTabSelected: (AppTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val radioSelected = selectedTab == AppTab.RADIO_CHAT
        val radarSelected = selectedTab == AppTab.RADAR_COMPASS

        val radioBg by animateColorAsState(
            targetValue = if (radioSelected) NeonEmeraldContainer else PitchSurface,
            label = "radioTabBg"
        )
        val radarBg by animateColorAsState(
            targetValue = if (radarSelected) CyberCyanContainer else PitchSurface,
            label = "radarTabBg"
        )

        Surface(
            onClick = { onTabSelected(AppTab.RADIO_CHAT) },
            color = radioBg,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(
                if (radioSelected) 1.5.dp else 1.dp,
                if (radioSelected) NeonEmerald else PitchSurfaceBorder
            ),
            modifier = Modifier
                .weight(1f)
                .testTag("tab_radio_chat")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Radio,
                    contentDescription = null,
                    tint = if (radioSelected) NeonEmerald else TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "  ${stringResource(R.string.tab_radio_chat)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (radioSelected) NeonEmerald else TextSecondary,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Surface(
            onClick = { onTabSelected(AppTab.RADAR_COMPASS) },
            color = radarBg,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(
                if (radarSelected) 1.5.dp else 1.dp,
                if (radarSelected) CyberCyan else PitchSurfaceBorder
            ),
            modifier = Modifier
                .weight(1f)
                .testTag("tab_radar_compass")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Explore,
                    contentDescription = null,
                    tint = if (radarSelected) CyberCyan else TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "  ${stringResource(R.string.tab_radar_compass)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (radarSelected) CyberCyan else TextSecondary,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
