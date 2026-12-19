package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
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
import java.io.File
import kotlin.math.log10

data class RecordingResult(
    val file: File,
    val durationMs: Long
)

class RadioAudioEngine(
    private val context: Context,
    private val voiceClipsDir: File
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var mediaRecorder: MediaRecorder? = null
    private var mediaPlayer: MediaPlayer? = null
    private var toneGenerator: ToneGenerator? = null

    private var currentOutputFile: File? = null
    private var recordingStartMs: Long = 0L
    private var recorderHadError: Boolean = false
    private var amplitudeJob: Job? = null
    private var playbackProgressJob: Job? = null
    private var beaconSirenJob: Job? = null

    private var useSpeakerphone: Boolean = true
    private var volumeLevel: Float = 0.85f

    private val _waveformSamples = MutableStateFlow(List(WAVEFORM_BARS) { IDLE_LEVEL })
    val waveformSamples: StateFlow<List<Float>> = _waveformSamples.asStateFlow()

    private val _recordingDurationMs = MutableStateFlow(0L)
    val recordingDurationMs: StateFlow<Long> = _recordingDurationMs.asStateFlow()

    private val _playingMessageId = MutableStateFlow<String?>(null)
    val playingMessageId: StateFlow<String?> = _playingMessageId.asStateFlow()

    private val _playbackProgress = MutableStateFlow(0f)
    val playbackProgress: StateFlow<Float> = _playbackProgress.asStateFlow()

    init {
        initToneGenerator()
    }

    private fun initToneGenerator() {
        runCatching {
            toneGenerator = ToneGenerator(AudioManager.STREAM_MUSIC, 78)
        }.onFailure { e ->
            Log.w(TAG, "ToneGenerator no disponible: ${e.message}")
        }
    }

    fun updateAudioOutput(speakerphone: Boolean, volume: Float) {
        useSpeakerphone = speakerphone
        volumeLevel = volume.coerceIn(0f, 1f)
        applyAudioRouting()
        runCatching {
            mediaPlayer?.setVolume(volumeLevel, volumeLevel)
        }
    }

    fun playTxStartBeep() {
        runCatching {
            if (toneGenerator == null) initToneGenerator()
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 85)
        }
    }

    fun playRogerBeep() {
        runCatching {
            if (toneGenerator == null) initToneGenerator()
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_ACK, 130)
        }
    }

    fun playRxChirp() {
        runCatching {
            if (toneGenerator == null) initToneGenerator()
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_PROMPT, 100)
        }
    }

    fun playAlertBeep() {
        runCatching {
            if (toneGenerator == null) initToneGenerator()
            toneGenerator?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 220)
        }
    }

    fun startBeaconSiren(durationMs: Long = 6500L, onFinished: () -> Unit = {}) {
        stopBeaconSiren()
        stopPlayback()
        beaconSirenJob = scope.launch {
            val endTime = System.currentTimeMillis() + durationMs
            try {
                while (isActive && System.currentTimeMillis() < endTime) {
                    runCatching {
                        if (toneGenerator == null) initToneGenerator()
                        toneGenerator?.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 360)
                    }
                    delay(520L)
                    if (!isActive || System.currentTimeMillis() >= endTime) break
                    runCatching {
                        toneGenerator?.startTone(ToneGenerator.TONE_SUP_PIP, 240)
                    }
                    delay(480L)
                }
            } finally {
                runCatching { toneGenerator?.stopTone() }
                onFinished()
            }
        }
    }

    fun stopBeaconSiren() {
        beaconSirenJob?.cancel()
        beaconSirenJob = null
        runCatching { toneGenerator?.stopTone() }
    }

    fun startRecording(messageId: String): Boolean {
        stopPlayback()
        cleanupRecorder()
        if (!voiceClipsDir.exists()) voiceClipsDir.mkdirs()

        val outputFile = File(voiceClipsDir, "tx_${messageId.take(12)}.m4a")
        currentOutputFile = outputFile
        recorderHadError = false

        return runCatching {
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            recorder.apply {
                setOnErrorListener { _, what, extra ->
                    Log.w(TAG, "MediaRecorder error during capture: what=$what extra=$extra")
                    recorderHadError = true
                }
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioChannels(1)
                setAudioSamplingRate(44_100)
                setAudioEncodingBitRate(32_000)
                setOutputFile(outputFile.absolutePath)
                prepare()
                start()
            }
            mediaRecorder = recorder
            recordingStartMs = System.currentTimeMillis()
            _recordingDurationMs.value = 0L
            startAmplitudePolling()
            true
        }.onFailure { e ->
            Log.e(TAG, "Error iniciando grabación PTT: ${e.message}")
            cleanupRecorder()
            outputFile.delete()
            currentOutputFile = null
        }.getOrDefault(false)
    }

    fun stopRecording(): RecordingResult? {
        amplitudeJob?.cancel()
        amplitudeJob = null
        val duration = (System.currentTimeMillis() - recordingStartMs).coerceAtLeast(0L)
        val file = currentOutputFile
        val recorder = mediaRecorder

        // Avoid calling MediaRecorder.stop() on very short taps or errored sessions,
        // which triggers native Stagefright error -1007 (no encoded frames written yet).
        val shouldAttemptStop = recorder != null && !recorderHadError && duration >= MIN_RECORDING_MS
        val stoppedCleanly = if (shouldAttemptStop) {
            runCatching {
                recorder?.stop()
                true
            }.getOrDefault(false)
        } else {
            false
        }

        cleanupRecorder()
        resetWaveform()
        _recordingDurationMs.value = 0L
        currentOutputFile = null
        recorderHadError = false

        if (!stoppedCleanly || file == null || !file.exists() || file.length() < 256L || duration < MIN_RECORDING_MS) {
            file?.delete()
            return null
        }

        return RecordingResult(file = file, durationMs = duration)
    }

    fun playVoiceClip(messageId: String, filePath: String, onFinished: () -> Unit = {}) {
        val file = File(filePath)
        if (!file.exists()) {
            onFinished()
            return
        }

        if (_playingMessageId.value == messageId) {
            stopPlayback()
            onFinished()
            return
        }

        stopPlayback()
        applyAudioRouting()

        runCatching {
            val usage = if (useSpeakerphone) {
                AudioAttributes.USAGE_MEDIA
            } else {
                AudioAttributes.USAGE_VOICE_COMMUNICATION
            }
            val contentType = if (useSpeakerphone) {
                AudioAttributes.CONTENT_TYPE_SPEECH
            } else {
                AudioAttributes.CONTENT_TYPE_SPEECH
            }

            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(contentType)
                        .build()
                )
                setDataSource(file.absolutePath)
                setVolume(volumeLevel, volumeLevel)
                setOnCompletionListener {
                    stopPlayback()
                    onFinished()
                }
                setOnErrorListener { _, _, _ ->
                    stopPlayback()
                    onFinished()
                    true
                }
                prepare()
                start()
            }
            mediaPlayer = player
            _playingMessageId.value = messageId
            _playbackProgress.value = 0f
            startPlaybackProgressPolling(player)
        }.onFailure { e ->
            Log.e(TAG, "Error reproduciendo clip de voz: ${e.message}")
            stopPlayback()
            onFinished()
        }
    }

    fun stopPlayback() {
        playbackProgressJob?.cancel()
        playbackProgressJob = null
        runCatching {
            mediaPlayer?.apply {
                if (isPlaying) stop()
                release()
            }
        }
        mediaPlayer = null
        _playingMessageId.value = null
        _playbackProgress.value = 0f
        resetWaveform()
        restoreAudioMode()
    }

    private fun startAmplitudePolling() {
        amplitudeJob?.cancel()
        amplitudeJob = scope.launch {
            val buffer = ArrayDeque<Float>(WAVEFORM_BARS).apply {
                repeat(WAVEFORM_BARS) { add(IDLE_LEVEL) }
            }
            while (isActive) {
                _recordingDurationMs.value = System.currentTimeMillis() - recordingStartMs
                val rawAmp = runCatching { mediaRecorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                val normalized = if (rawAmp <= 0) {
                    0.10f
                } else {
                    val db = 20.0 * log10(rawAmp.toDouble() / 32767.0)
                    ((db + 52.0) / 52.0).toFloat().coerceIn(0.10f, 1.0f)
                }
                if (buffer.size >= WAVEFORM_BARS) buffer.removeFirst()
                buffer.addLast(normalized)
                _waveformSamples.value = buffer.toList()
                delay(45L)
            }
        }
    }

    private fun startPlaybackProgressPolling(player: MediaPlayer) {
        playbackProgressJob?.cancel()
        playbackProgressJob = scope.launch {
            var tick = 0
            while (isActive && mediaPlayer === player) {
                val duration = runCatching { player.duration }.getOrDefault(1).coerceAtLeast(1)
                val pos = runCatching { player.currentPosition }.getOrDefault(0)
                _playbackProgress.value = (pos.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

                // Synthesize responsive RX wave envelope while playing incoming voice
                tick++
                _waveformSamples.value = List(WAVEFORM_BARS) { idx ->
                    val phase = (idx * 0.45 + tick * 0.6)
                    val envelope = kotlin.math.abs(kotlin.math.sin(phase)).toFloat()
                    (0.16f + envelope * 0.72f * volumeLevel.coerceAtLeast(0.35f)).coerceIn(0.12f, 0.96f)
                }
                delay(55L)
            }
        }
    }

    private fun applyAudioRouting() {
        runCatching {
            if (useSpeakerphone) {
                audioManager.mode = AudioManager.MODE_NORMAL
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val speaker = audioManager.availableCommunicationDevices
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    if (speaker != null) {
                        audioManager.setCommunicationDevice(speaker)
                    } else {
                        audioManager.clearCommunicationDevice()
                    }
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.isSpeakerphoneOn = true
                }
            } else {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val headsetOrEarpiece = audioManager.availableCommunicationDevices
                        .firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                                it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                        }
                    if (headsetOrEarpiece != null) {
                        audioManager.setCommunicationDevice(headsetOrEarpiece)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.isSpeakerphoneOn = false
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "No se pudo cambiar ruta de audio: ${e.message}")
        }
    }

    private fun restoreAudioMode() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            }
            audioManager.mode = AudioManager.MODE_NORMAL
        }
    }

    private fun cleanupRecorder() {
        runCatching {
            mediaRecorder?.reset()
            mediaRecorder?.release()
        }
        mediaRecorder = null
    }

    private fun resetWaveform() {
        _waveformSamples.value = List(WAVEFORM_BARS) { IDLE_LEVEL }
    }

    fun release() {
        amplitudeJob?.cancel()
        playbackProgressJob?.cancel()
        stopBeaconSiren()
        cleanupRecorder()
        stopPlayback()
        runCatching { toneGenerator?.release() }
        toneGenerator = null
    }

    companion object {
        private const val TAG = "RadioAudioEngine"
        private const val WAVEFORM_BARS = 28
        private const val IDLE_LEVEL = 0.08f
        private const val MIN_RECORDING_MS = 450L
    }
}
