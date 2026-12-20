package com.example.audio

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Reusable audio routing helper that guarantees voice notes and Push-To-Talk clips
 * always play through the device's main external speakerphone (never the top earpiece),
 * while safely releasing communication routing when playback finishes or pauses.
 */
class SpeakerphoneAudioHelper(
    private val audioManager: AudioManager
) {
    @Volatile
    private var communicationDeviceForced: Boolean = false

    @Volatile
    private var audioModeModifiedByUs: Boolean = false

    /**
     * Standard AudioAttributes for radio/PTT voice playback through the external speaker:
     * USAGE_MEDIA + CONTENT_TYPE_SPEECH.
     */
    fun buildSpeakerMediaAttributes(): AudioAttributes {
        return AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    /**
     * Forces audio output to the built-in loudspeaker right before MediaPlayer.start().
     * Never hijacks routing if an external phone or VoIP call is already active.
     */
    fun forceSpeakerphoneForPlayback(isExternalCallActive: () -> Boolean) {
        if (isExternalCallActive()) {
            Log.i(TAG, "Omitiendo enrutamiento a altavoz: llamada externa en curso")
            return
        }

        runCatching {
            val currentMode = audioManager.mode
            val isHardCall = currentMode == AudioManager.MODE_IN_CALL ||
                currentMode == AudioManager.MODE_RINGTONE ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && currentMode == AudioManager.MODE_CALL_SCREENING)
            if (isHardCall) return

            // Keep MODE_NORMAL for USAGE_MEDIA loudspeaker output unless the system is already in communication mode
            if (currentMode != AudioManager.MODE_NORMAL && currentMode != AudioManager.MODE_IN_COMMUNICATION) {
                audioManager.mode = AudioManager.MODE_NORMAL
                audioModeModifiedByUs = true
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val builtInSpeaker = audioManager.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (builtInSpeaker != null) {
                    val applied = audioManager.setCommunicationDevice(builtInSpeaker)
                    if (applied) {
                        communicationDeviceForced = true
                    } else {
                        Log.w(TAG, "setCommunicationDevice(TYPE_BUILTIN_SPEAKER) devolvió false")
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = true
                communicationDeviceForced = true
            }
        }.onFailure { e ->
            Log.w(TAG, "No se pudo forzar salida al altavoz principal: ${e.message}")
        }
    }

    /**
     * Releases forced speakerphone communication routing cleanly after playback finishes,
     * errors out, is stopped by the user, or is interrupted by an incoming phone/VoIP call.
     */
    fun releaseSpeakerphoneRouting(preserveExternalCallMode: Boolean = false) {
        if (communicationDeviceForced) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    audioManager.clearCommunicationDevice()
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.isSpeakerphoneOn = false
                }
            }.onFailure { e ->
                Log.w(TAG, "Error liberando dispositivo de comunicación: ${e.message}")
            }
            communicationDeviceForced = false
        }

        if (!preserveExternalCallMode && audioModeModifiedByUs) {
            runCatching {
                val currentMode = audioManager.mode
                val externalHardCall = currentMode == AudioManager.MODE_IN_CALL ||
                    currentMode == AudioManager.MODE_RINGTONE ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && currentMode == AudioManager.MODE_CALL_SCREENING)
                if (!externalHardCall) {
                    audioManager.mode = AudioManager.MODE_NORMAL
                }
            }.onFailure { e ->
                Log.w(TAG, "Error restaurando AudioManager.MODE_NORMAL: ${e.message}")
            }
        }
        audioModeModifiedByUs = false
    }

    fun hasActiveForcedRouting(): Boolean = communicationDeviceForced || audioModeModifiedByUs

    companion object {
        private const val TAG = "SpeakerphoneAudioHelper"
    }
}
