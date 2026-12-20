package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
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

private data class QueuedVoiceClip(
    val messageId: String,
    val senderName: String,
    val filePath: String,
    val onStarted: (String) -> Unit,
    val onCompleted: () -> Unit,
    val onFinished: () -> Unit
)

class RadioAudioEngine(
    private val context: Context,
    private val voiceClipsDir: File,
    private val onExternalAudioInterrupt: () -> Unit = {}
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val speakerHelper = SpeakerphoneAudioHelper(audioManager)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var mediaRecorder: MediaRecorder? = null
    private var mediaPlayer: MediaPlayer? = null
    private var toneGenerator: ToneGenerator? = null
    private var playbackWakeLock: PowerManager.WakeLock? = null

    private var activeFocusRequest: AudioFocusRequest? = null
    @Volatile
    private var hasAudioFocus: Boolean = false
    @Volatile
    private var externalVoipPlaybackActive: Boolean = false
    @Volatile
    private var audioFocusLostToExternal: Boolean = false

    private var currentOutputFile: File? = null
    private var recordingStartMs: Long = 0L
    private var recorderHadError: Boolean = false
    private var amplitudeJob: Job? = null
    private var playbackProgressJob: Job? = null
    private var beaconSirenJob: Job? = null
    private var queueAdvanceJob: Job? = null

    private val autoPlayQueue = ArrayDeque<QueuedVoiceClip>()
    private var activeAutoPlayFinishedCallback: (() -> Unit)? = null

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

    private val _isPausedForExternalCall = MutableStateFlow(false)
    val isPausedForExternalCall: StateFlow<Boolean> = _isPausedForExternalCall.asStateFlow()

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                audioFocusLostToExternal = true
                handleSystemCallOrFocusLoss()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                audioFocusLostToExternal = false
                refreshExternalCallState()
            }
        }
    }

    private var audioPlaybackCallback: AudioManager.AudioPlaybackCallback? = null
    private var modeChangedListener: AudioManager.OnModeChangedListener? = null

    init {
        // Never touch AudioManager.mode, communication devices, ToneGenerator, or MediaRecorder at idle startup.
        registerSystemAudioMonitors()
        refreshExternalCallState()
    }

    private fun registerSystemAudioMonitors() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val playbackCb = object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                    val hasExternalCallPlayback = configs.any { config ->
                        val usage = config.audioAttributes.usage
                        usage == AudioAttributes.USAGE_VOICE_COMMUNICATION ||
                            usage == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING ||
                            usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE
                    }
                    externalVoipPlaybackActive = hasExternalCallPlayback
                    if (hasExternalCallPlayback) {
                        handleSystemCallOrFocusLoss()
                    } else {
                        refreshExternalCallState()
                    }
                }
            }
            audioPlaybackCallback = playbackCb
            runCatching {
                audioManager.registerAudioPlaybackCallback(playbackCb, mainHandler)
            }.onFailure { e ->
                Log.w(TAG, "No se pudo registrar AudioPlaybackCallback: ${e.message}")
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val modeListener = AudioManager.OnModeChangedListener { newMode ->
                val isHardCellularCall = newMode == AudioManager.MODE_IN_CALL ||
                    newMode == AudioManager.MODE_RINGTONE ||
                    newMode == AudioManager.MODE_CALL_SCREENING
                val isExternalCommMode = newMode == AudioManager.MODE_IN_COMMUNICATION &&
                    !speakerHelper.hasActiveForcedRouting()
                if (isExternalCommMode || isHardCellularCall) {
                    handleSystemCallOrFocusLoss()
                } else {
                    refreshExternalCallState()
                }
            }
            modeChangedListener = modeListener
            runCatching {
                audioManager.addOnModeChangedListener(ContextCompat.getMainExecutor(context), modeListener)
            }.onFailure { e ->
                Log.w(TAG, "No se pudo registrar OnModeChangedListener: ${e.message}")
            }
        }
    }

    fun isExternalCallOrVoipActive(): Boolean {
        val currentMode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        val hardCallMode = currentMode == AudioManager.MODE_IN_CALL ||
            currentMode == AudioManager.MODE_RINGTONE ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && currentMode == AudioManager.MODE_CALL_SCREENING)
        val externalCommMode = currentMode == AudioManager.MODE_IN_COMMUNICATION &&
            !speakerHelper.hasActiveForcedRouting()
        val active = hardCallMode || externalCommMode || externalVoipPlaybackActive || audioFocusLostToExternal
        _isPausedForExternalCall.value = active
        return active
    }

    private fun refreshExternalCallState() {
        val currentMode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        val inExternalMode = isSystemCallMode(currentMode) && !speakerHelper.hasActiveForcedRouting()
        if (!inExternalMode && !externalVoipPlaybackActive) {
            audioFocusLostToExternal = false
        }
        _isPausedForExternalCall.value = inExternalMode || externalVoipPlaybackActive || audioFocusLostToExternal
    }

    private fun isSystemCallMode(mode: Int): Boolean {
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mode == AudioManager.MODE_CALL_SCREENING)
    }

    private fun handleSystemCallOrFocusLoss() {
        _isPausedForExternalCall.value = true
        val hadActiveRadioAudio = mediaRecorder != null || mediaPlayer != null ||
            beaconSirenJob != null || autoPlayQueue.isNotEmpty()

        // Immediately release microphone, queued playback, wake lock, sirens, tone generator, and audio focus
        // without overwriting the active phone/WhatsApp call's AudioManager.mode.
        clearAutoPlayQueue()
        abortRecording(skipRestoreAudioMode = true)
        stopBeaconSiren()
        stopPlayback(skipRestoreAudioMode = true, clearQueue = true)
        releaseToneGenerator()
        abandonAudioFocus()
        speakerHelper.releaseSpeakerphoneRouting(preserveExternalCallMode = true)

        if (hadActiveRadioAudio) {
            mainHandler.post { onExternalAudioInterrupt() }
        }
    }

    fun updateAudioOutput(speakerphone: Boolean, volume: Float) {
        // Voice notes & PTT always route through the external speakerphone per design
        useSpeakerphone = true
        volumeLevel = volume.coerceIn(0f, 1f)
        if (mediaPlayer != null && !isExternalCallOrVoipActive()) {
            speakerHelper.forceSpeakerphoneForPlayback { isExternalCallOrVoipActive() }
            runCatching {
                mediaPlayer?.setVolume(volumeLevel, volumeLevel)
            }
        }
    }

    fun playTxStartBeep() {
        if (isExternalCallOrVoipActive()) return
        runCatching {
            ensureToneGenerator()?.startTone(ToneGenerator.TONE_PROP_BEEP, 85)
        }
    }

    fun playRogerBeep() {
        if (isExternalCallOrVoipActive()) return
        runCatching {
            ensureToneGenerator()?.startTone(ToneGenerator.TONE_PROP_ACK, 130)
        }
    }

    fun playRxChirp() {
        if (isExternalCallOrVoipActive()) return
        runCatching {
            ensureToneGenerator()?.startTone(ToneGenerator.TONE_PROP_PROMPT, 100)
        }
    }

    fun playAlertBeep() {
        if (isExternalCallOrVoipActive()) return
        runCatching {
            ensureToneGenerator()?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 220)
        }
    }

    fun startBeaconSiren(durationMs: Long = 6500L, onFinished: () -> Unit = {}) {
        stopBeaconSiren()
        if (isExternalCallOrVoipActive()) {
            onFinished()
            return
        }
        stopPlayback()
        beaconSirenJob = scope.launch {
            val endTime = System.currentTimeMillis() + durationMs
            try {
                while (isActive && System.currentTimeMillis() < endTime) {
                    if (isExternalCallOrVoipActive()) break
                    runCatching {
                        ensureToneGenerator()?.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 360)
                    }
                    delay(520L)
                    if (!isActive || System.currentTimeMillis() >= endTime || isExternalCallOrVoipActive()) break
                    runCatching {
                        ensureToneGenerator()?.startTone(ToneGenerator.TONE_SUP_PIP, 240)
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
        // Never open MediaRecorder if the user is in a phone or WhatsApp call
        if (isExternalCallOrVoipActive()) {
            Log.i(TAG, "Grabación PTT omitida: llamada telefónica o VoIP en curso")
            return false
        }

        stopPlayback(clearQueue = true)
        releaseRecorderSafely()
        if (!voiceClipsDir.exists()) voiceClipsDir.mkdirs()

        if (!requestAudioFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)) {
            Log.w(TAG, "No se concedió foco de audio para grabación PTT")
            return false
        }

        val outputFile = File(voiceClipsDir, "tx_${messageId.take(12)}.m4a")
        currentOutputFile = outputFile
        recorderHadError = false

        return runCatching {
            // Keep AudioManager.MODE_NORMAL during PTT mic capture so we never lock call mode
            ensureIdleNormalAudioMode()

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
                setAudioSamplingRate(22_050)
                setAudioEncodingBitRate(24_000)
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
            releaseRecorderSafely()
            abandonAudioFocus()
            restoreAudioModeSafely()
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
        mediaRecorder = null

        var stoppedCleanly = false
        try {
            // Avoid calling MediaRecorder.stop() on very short taps or errored sessions,
            // which triggers native Stagefright error -1007 (no encoded frames written yet).
            val shouldAttemptStop = recorder != null && !recorderHadError && duration >= MIN_RECORDING_MS
            if (shouldAttemptStop) {
                stoppedCleanly = runCatching {
                    recorder.stop()
                    true
                }.getOrDefault(false)
            }
        } finally {
            // Always reset() and release() MediaRecorder immediately upon PTT release
            try {
                recorder?.reset()
            } catch (_: Throwable) {
            }
            try {
                recorder?.release()
            } catch (_: Throwable) {
            }
            resetWaveform()
            _recordingDurationMs.value = 0L
            currentOutputFile = null
            recorderHadError = false
            abandonAudioFocus()
            restoreAudioModeSafely()
        }

        if (!stoppedCleanly || file == null || !file.exists() || file.length() < 256L || duration < MIN_RECORDING_MS) {
            file?.delete()
            return null
        }

        return RecordingResult(file = file, durationMs = duration)
    }

    fun abortRecording(skipRestoreAudioMode: Boolean = false) {
        amplitudeJob?.cancel()
        amplitudeJob = null
        val file = currentOutputFile
        val recorder = mediaRecorder
        mediaRecorder = null

        try {
            if (recorder != null) {
                runCatching { recorder.stop() }
            }
        } finally {
            try {
                recorder?.reset()
            } catch (_: Throwable) {
            }
            try {
                recorder?.release()
            } catch (_: Throwable) {
            }
            file?.delete()
            currentOutputFile = null
            recorderHadError = false
            resetWaveform()
            _recordingDurationMs.value = 0L
            abandonAudioFocus()
            if (!skipRestoreAudioMode) {
                restoreAudioModeSafely()
            }
        }
    }

    /**
     * Enqueues an incoming voice note for sequential background/foreground auto-playback
     * so consecutive clips play one after another without cutting or overlapping.
     */
    fun enqueueAutoPlayVoiceClip(
        messageId: String,
        senderName: String,
        filePath: String,
        onStarted: (String) -> Unit = {},
        onCompleted: () -> Unit = {},
        onFinished: () -> Unit = {}
    ) {
        scope.launch {
            val file = File(filePath)
            if (!file.exists()) {
                onFinished()
                return@launch
            }
            if (isExternalCallOrVoipActive()) {
                Log.i(TAG, "Auto-escucha omitida: llamada telefónica o VoIP en curso")
                onFinished()
                return@launch
            }
            // Deduplicate if already playing or queued
            if (_playingMessageId.value == messageId || autoPlayQueue.any { it.messageId == messageId }) {
                return@launch
            }

            val item = QueuedVoiceClip(
                messageId = messageId,
                senderName = senderName,
                filePath = filePath,
                onStarted = onStarted,
                onCompleted = onCompleted,
                onFinished = onFinished
            )
            autoPlayQueue.addLast(item)

            // Start draining immediately if idle and no pending transition gap is scheduled
            if (mediaPlayer == null && queueAdvanceJob == null) {
                playNextQueuedClip()
            }
        }
    }

    fun clearAutoPlayQueue() {
        queueAdvanceJob?.cancel()
        queueAdvanceJob = null
        while (autoPlayQueue.isNotEmpty()) {
            val dropped = autoPlayQueue.removeFirst()
            runCatching { dropped.onFinished() }
        }
    }

    private fun playNextQueuedClip() {
        queueAdvanceJob?.cancel()
        queueAdvanceJob = null

        if (isExternalCallOrVoipActive()) {
            clearAutoPlayQueue()
            return
        }

        val next = autoPlayQueue.removeFirstOrNull() ?: return
        val file = File(next.filePath)
        if (!file.exists()) {
            next.onFinished()
            scheduleNextQueuedClip()
            return
        }

        next.onStarted(next.senderName)
        activeAutoPlayFinishedCallback = next.onFinished
        startMediaPlayerInternal(
            messageId = next.messageId,
            file = file,
            isAutoPlay = true,
            onCompleted = next.onCompleted,
            onFinished = {
                activeAutoPlayFinishedCallback = null
                next.onFinished()
                if (autoPlayQueue.isNotEmpty() && !isExternalCallOrVoipActive()) {
                    scheduleNextQueuedClip()
                }
            }
        )
    }

    private fun scheduleNextQueuedClip() {
        queueAdvanceJob?.cancel()
        queueAdvanceJob = scope.launch {
            delay(AUTO_PLAY_QUEUE_GAP_MS)
            queueAdvanceJob = null
            if (mediaPlayer == null && autoPlayQueue.isNotEmpty()) {
                playNextQueuedClip()
            }
        }
    }

    fun playVoiceClip(
        messageId: String,
        filePath: String,
        isAutoPlay: Boolean = false,
        onCompleted: () -> Unit = {},
        onFinished: () -> Unit = {}
    ) {
        val file = File(filePath)
        if (!file.exists()) {
            onFinished()
            return
        }

        if (_playingMessageId.value == messageId) {
            stopPlayback(clearQueue = !isAutoPlay)
            onFinished()
            return
        }

        // Automatically pause radio playback whenever a phone/WhatsApp call is active
        if (isExternalCallOrVoipActive()) {
            Log.i(TAG, "Reproducción omitida (autoPlay=$isAutoPlay): llamada telefónica o VoIP en curso")
            onFinished()
            return
        }

        // Manual Play interrupts current clip and clears pending background auto-play queue
        stopPlayback(clearQueue = !isAutoPlay)
        startMediaPlayerInternal(
            messageId = messageId,
            file = file,
            isAutoPlay = isAutoPlay,
            onCompleted = onCompleted,
            onFinished = onFinished
        )
    }

    private fun startMediaPlayerInternal(
        messageId: String,
        file: File,
        isAutoPlay: Boolean,
        onCompleted: () -> Unit,
        onFinished: () -> Unit
    ) {
        val mediaAttributes = speakerHelper.buildSpeakerMediaAttributes()
        val focusGain = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        if (!requestAudioFocus(focusGain, mediaAttributes)) {
            Log.w(TAG, "Foco de audio denegado para reproducción PTT")
            onFinished()
            return
        }

        // Acquire temporary PARTIAL_WAKE_LOCK solely for the duration of this voice playback
        acquirePlaybackWakeLock()

        // Force external built-in speakerphone before playback (Android 12+ setCommunicationDevice / <12 isSpeakerphoneOn)
        speakerHelper.forceSpeakerphoneForPlayback { isExternalCallOrVoipActive() }

        if (isAutoPlay) {
            playRogerBeep()
        }

        runCatching {
            val player = MediaPlayer().apply {
                setAudioAttributes(mediaAttributes)
                setDataSource(file.absolutePath)
                setVolume(volumeLevel, volumeLevel)
                setOnCompletionListener {
                    stopPlayback(clearQueue = false)
                    if (isAutoPlay) {
                        playRogerBeep()
                    }
                    onCompleted()
                    onFinished()
                }
                setOnErrorListener { _, _, _ ->
                    stopPlayback(clearQueue = false)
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
            stopPlayback(clearQueue = false)
            onFinished()
        }
    }

    fun stopPlayback(skipRestoreAudioMode: Boolean = false, clearQueue: Boolean = true) {
        if (clearQueue) {
            clearAutoPlayQueue()
        }
        playbackProgressJob?.cancel()
        playbackProgressJob = null
        val player = mediaPlayer
        mediaPlayer = null
        try {
            if (player != null) {
                runCatching {
                    if (player.isPlaying) player.stop()
                }
            }
        } finally {
            try {
                player?.reset()
            } catch (_: Throwable) {
            }
            try {
                player?.release()
            } catch (_: Throwable) {
            }
            _playingMessageId.value = null
            _playbackProgress.value = 0f
            resetWaveform()
            releasePlaybackWakeLock()
            abandonAudioFocus()
            speakerHelper.releaseSpeakerphoneRouting(preserveExternalCallMode = skipRestoreAudioMode)
            if (clearQueue) {
                activeAutoPlayFinishedCallback?.let { cb ->
                    activeAutoPlayFinishedCallback = null
                    runCatching { cb() }
                }
            }
        }
    }

    private fun acquirePlaybackWakeLock() {
        runCatching {
            val pm = powerManager ?: return
            val lock = playbackWakeLock ?: pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "${context.packageName}:VoicePlaybackWakeLock"
            ).apply {
                setReferenceCounted(false)
            }
            playbackWakeLock = lock
            if (!lock.isHeld) {
                lock.acquire(PLAYBACK_WAKELOCK_TIMEOUT_MS)
            }
        }.onFailure { e ->
            Log.w(TAG, "No se pudo adquirir PARTIAL_WAKE_LOCK para audio: ${e.message}")
        }
    }

    private fun releasePlaybackWakeLock() {
        runCatching {
            playbackWakeLock?.let { lock ->
                if (lock.isHeld) {
                    lock.release()
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "Error liberando PARTIAL_WAKE_LOCK de audio: ${e.message}")
        }
    }

    private fun ensureToneGenerator(): ToneGenerator? {
        if (isExternalCallOrVoipActive()) return null
        val existing = toneGenerator
        if (existing != null) return existing
        return runCatching {
            ToneGenerator(AudioManager.STREAM_MUSIC, 78).also { toneGenerator = it }
        }.onFailure { e ->
            Log.w(TAG, "ToneGenerator no disponible: ${e.message}")
        }.getOrNull()
    }

    private fun releaseToneGenerator() {
        runCatching { toneGenerator?.stopTone() }
        runCatching { toneGenerator?.release() }
        toneGenerator = null
    }

    private fun requestAudioFocus(
        focusGain: Int,
        attributes: AudioAttributes = speakerHelper.buildSpeakerMediaAttributes()
    ): Boolean {
        return runCatching {
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = AudioFocusRequest.Builder(focusGain)
                    .setAudioAttributes(attributes)
                    .setAcceptsDelayedFocusGain(false)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(audioFocusChangeListener, mainHandler)
                    .build()
                activeFocusRequest = request
                audioManager.requestAudioFocus(request)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    audioFocusChangeListener,
                    AudioManager.STREAM_MUSIC,
                    focusGain
                )
            }
            val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            hasAudioFocus = granted
            if (granted) {
                audioFocusLostToExternal = false
            }
            granted
        }.getOrDefault(false)
    }

    private fun abandonAudioFocus() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeFocusRequest?.let { req ->
                    audioManager.abandonAudioFocusRequest(req)
                }
                activeFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(audioFocusChangeListener)
            }
        }
        hasAudioFocus = false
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

    private fun ensureIdleNormalAudioMode() {
        speakerHelper.releaseSpeakerphoneRouting(preserveExternalCallMode = false)
    }

    private fun restoreAudioModeSafely() {
        speakerHelper.releaseSpeakerphoneRouting(preserveExternalCallMode = false)
    }

    private fun releaseRecorderSafely() {
        val recorder = mediaRecorder
        mediaRecorder = null
        try {
            recorder?.reset()
        } catch (_: Throwable) {
        }
        try {
            recorder?.release()
        } catch (_: Throwable) {
        }
    }

    private fun resetWaveform() {
        _waveformSamples.value = List(WAVEFORM_BARS) { IDLE_LEVEL }
    }

    fun release() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioPlaybackCallback?.let { cb ->
                runCatching { audioManager.unregisterAudioPlaybackCallback(cb) }
            }
            audioPlaybackCallback = null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            modeChangedListener?.let { listener ->
                runCatching { audioManager.removeOnModeChangedListener(listener) }
            }
            modeChangedListener = null
        }
        amplitudeJob?.cancel()
        playbackProgressJob?.cancel()
        queueAdvanceJob?.cancel()
        clearAutoPlayQueue()
        stopBeaconSiren()
        abortRecording()
        stopPlayback(clearQueue = true)
        releasePlaybackWakeLock()
        releaseToneGenerator()
        abandonAudioFocus()
        restoreAudioModeSafely()
    }

    companion object {
        private const val TAG = "RadioAudioEngine"
        private const val WAVEFORM_BARS = 28
        private const val IDLE_LEVEL = 0.08f
        private const val MIN_RECORDING_MS = 450L
        private const val AUTO_PLAY_QUEUE_GAP_MS = 180L
        private const val PLAYBACK_WAKELOCK_TIMEOUT_MS = 120_000L
    }
}
