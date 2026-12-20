package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import com.example.model.AppTab
import com.example.model.ChatTarget
import com.example.model.ConnectedPeer
import com.example.model.QuickAlertType
import com.example.model.RadarSubTab
import com.example.model.RadioMessage
import com.example.model.RadioUiState
import com.example.model.SharedMapPin
import com.example.service.RadioRuntimeController
import kotlinx.coroutines.flow.StateFlow
import java.io.File

class RadioViewModel(application: Application) : AndroidViewModel(application) {

    private val controller = RadioRuntimeController.getInstance(application)

    val uiState: StateFlow<RadioUiState> = controller.uiState

    fun setUiForeground(foreground: Boolean) = controller.setUiForeground(foreground)

    fun refreshPermissionsState() = controller.refreshPermissionsState()

    fun selectTab(tab: AppTab) = controller.selectTab(tab)

    fun selectRadarSubTab(subTab: RadarSubTab) = controller.selectRadarSubTab(subTab)

    fun selectRadarPeer(peer: ConnectedPeer) = controller.selectRadarPeer(peer)

    fun guideToMeetingPin(pin: SharedMapPin) = controller.guideToMeetingPin(pin)

    fun guideToMeetingPinFromMessage(message: RadioMessage) =
        controller.guideToMeetingPinFromMessage(message)

    fun clearGuidedMeetingPin() = controller.clearGuidedMeetingPin()

    fun selectChannel(channel: Int) = controller.selectChannel(channel)

    fun updateCallsign(newCallsign: String) = controller.updateCallsign(newCallsign)

    fun updateZoneLabel(newZone: String) = controller.updateZoneLabel(newZone)

    fun toggleSpeakerphone() = controller.toggleSpeakerphone()

    fun setVolumeLevel(level: Float) = controller.setVolumeLevel(level)

    fun toggleBeaconFlash(enabled: Boolean) = controller.toggleBeaconFlash(enabled)

    fun setAutoStartOnBoot(enabled: Boolean) = controller.setAutoStartOnBoot(enabled)

    fun setLiveRadioAutoPlay(enabled: Boolean) = controller.setLiveRadioAutoPlay(enabled)

    fun toggleLiveRadioAutoPlay() = controller.toggleLiveRadioAutoPlay()

    fun updateGitHubRepository(repo: String) = controller.updateGitHubRepository(repo)

    fun checkForAppUpdate() = controller.checkForAppUpdate(silent = false)

    fun downloadAndInstallUpdate() = controller.downloadAndInstallUpdate()

    fun retryPendingApkInstallIfPermitted() = controller.retryPendingApkInstallIfPermitted()

    fun dismissUpdateBanner() = controller.dismissUpdateBanner()

    fun startRadioService() = controller.requestStartRadioService()

    fun stopRadioService() = controller.requestStopRadioService()

    fun reconnectRadio() = controller.reconnectRadio()

    fun refreshLocalIpAddress() = controller.refreshLocalIpAddress()

    fun connectToPeerByIp(rawIp: String) = controller.connectToPeerByIp(rawIp)

    fun saveFavoriteStaticIp(
        alias: String,
        rawIp: String,
        existingDeviceId: String? = null,
        connectImmediately: Boolean = true
    ) = controller.saveFavoriteStaticIp(
        alias = alias,
        rawIp = rawIp,
        existingDeviceId = existingDeviceId,
        connectImmediately = connectImmediately
    )

    fun removeFrequentPeer(deviceId: String) = controller.removeFrequentPeer(deviceId)

    fun triggerLongRangeSearchNow() = controller.triggerLongRangeSearchNow()

    fun setTurboWifiDirectEnabled(enabled: Boolean) = controller.setTurboWifiDirectEnabled(enabled)

    fun connectWifiDirectPeer(deviceAddress: String) = controller.connectWifiDirectPeer(deviceAddress)

    fun selectChatTarget(target: ChatTarget) = controller.selectChatTarget(target)

    fun selectPeerForPrivateChat(peer: ConnectedPeer) = controller.selectPeerForPrivateChat(peer)

    fun sendBeaconToSelectedPeer() = controller.sendBeaconToSelectedPeer()

    fun shareMapPin(latitude: Double, longitude: Double, label: String) =
        controller.shareMapPin(latitude, longitude, label)

    fun removeMapPin(pinId: String) = controller.removeMapPin(pinId)

    fun stopIncomingBeacon() = controller.stopIncomingBeacon()

    fun onPttPressed(): Boolean = controller.onPttPressed()

    fun onPttReleased() = controller.onPttReleased()

    fun sendQuickAlert(alertType: QuickAlertType) = controller.sendQuickAlert(alertType)

    fun sendTextMessage(rawText: String) = controller.sendTextMessage(rawText)

    fun sendPhotoFromUri(sourceUri: Uri, tempCaptureFile: File? = null) =
        controller.sendPhotoFromUri(sourceUri, tempCaptureFile)

    fun togglePlayVoiceMessage(message: RadioMessage) = controller.togglePlayVoiceMessage(message)

    fun dismissNotice() = controller.dismissNotice()
}
