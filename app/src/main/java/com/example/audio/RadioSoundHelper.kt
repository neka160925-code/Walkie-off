package com.example.audio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Generates a synthetic tactical Walkie-Talkie "Roger Beep" WAV file (~350 ms, 22050 Hz, 16-bit PCM mono)
 * inside [Context.getCacheDir] with zero external MP3 assets, and exposes it via [FileProvider]
 * with explicit read permission for Android SystemUI so notification channels play it reliably.
 */
object RadioSoundHelper {

    private const val TAG = "RadioSoundHelper"
    private const val SAMPLE_RATE = 22_050
    private const val NUM_CHANNELS = 1
    private const val BITS_PER_SAMPLE = 16
    private const val ROGER_BEEP_FILENAME = "voxmesh_roger_beep_v2.wav"

    private const val TONE_1_FREQ_HZ = 1350.0
    private const val TONE_1_DURATION_MS = 110
    private const val PAUSE_DURATION_MS = 45
    private const val TONE_2_FREQ_HZ = 1850.0
    private const val TONE_2_DURATION_MS = 150
    private const val TAIL_SILENCE_MS = 45 // Total: 110 + 45 + 150 + 45 = 350 ms
    private const val ENVELOPE_FADE_MS = 12
    private const val PEAK_AMPLITUDE = 0.82

    private val fileLock = Any()

    /**
     * Ensures the synthetic Roger Beep `.wav` exists in `context.cacheDir`, builds its
     * [FileProvider] content URI, and grants `FLAG_GRANT_READ_URI_PERMISSION` to `com.android.systemui`.
     */
    fun getOrCreateRogerBeepUri(context: Context): Uri? {
        val appContext = context.applicationContext
        val wavFile = ensureRogerBeepWavFile(appContext) ?: return null
        return runCatching {
            val authority = "${appContext.packageName}.fileprovider"
            val uri = FileProvider.getUriForFile(appContext, authority, wavFile)
            grantNotificationReadPermission(appContext, uri)
            uri
        }.onFailure { e ->
            Log.w(TAG, "No se pudo exponer el tono Roger Beep con FileProvider: ${e.message}")
        }.getOrNull()
    }

    fun grantNotificationReadPermission(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        runCatching {
            appContext.grantUriPermission(
                "com.android.systemui",
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        runCatching {
            appContext.grantUriPermission(
                "android",
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    private fun ensureRogerBeepWavFile(context: Context): File? {
        synchronized(fileLock) {
            val wavFile = File(context.cacheDir, ROGER_BEEP_FILENAME)
            if (wavFile.exists() && wavFile.length() > 44L) {
                return wavFile
            }
            return runCatching {
                val pcmSamples = synthesizeRogerBeepPcm()
                val wavBytes = encodePcm16MonoToWav(pcmSamples)
                val tempFile = File(context.cacheDir, "$ROGER_BEEP_FILENAME.tmp")
                FileOutputStream(tempFile).use { fos ->
                    fos.write(wavBytes)
                    fos.flush()
                }
                if (wavFile.exists()) {
                    wavFile.delete()
                }
                if (!tempFile.renameTo(wavFile)) {
                    tempFile.copyTo(wavFile, overwrite = true)
                    tempFile.delete()
                }
                wavFile
            }.onFailure { e ->
                Log.e(TAG, "Error sintetizando tono Roger Beep WAV: ${e.message}")
            }.getOrNull()
        }
    }

    /**
     * Synthesizes a clean tactical dual-beep Walkie-Talkie Roger Beep:
     * - Beep 1: 1350 Hz for 110 ms (with raised-cosine fade-in/out envelope)
     * - Pause:  45 ms silence
     * - Beep 2: 1850 Hz for 150 ms (with raised-cosine fade-in/out envelope)
     * - Tail:   45 ms silence (~350 ms total)
     */
    private fun synthesizeRogerBeepPcm(): ShortArray {
        val tone1Count = msToSampleCount(TONE_1_DURATION_MS)
        val pauseCount = msToSampleCount(PAUSE_DURATION_MS)
        val tone2Count = msToSampleCount(TONE_2_DURATION_MS)
        val tailCount = msToSampleCount(TAIL_SILENCE_MS)
        val totalSamples = tone1Count + pauseCount + tone2Count + tailCount

        val output = ShortArray(totalSamples)
        writeToneSegment(
            target = output,
            offset = 0,
            sampleCount = tone1Count,
            frequencyHz = TONE_1_FREQ_HZ
        )
        // pauseCount samples remain 0 (silence)
        writeToneSegment(
            target = output,
            offset = tone1Count + pauseCount,
            sampleCount = tone2Count,
            frequencyHz = TONE_2_FREQ_HZ
        )
        // tailCount samples remain 0 (silence)
        return output
    }

    private fun writeToneSegment(
        target: ShortArray,
        offset: Int,
        sampleCount: Int,
        frequencyHz: Double
    ) {
        val fadeSamples = msToSampleCount(ENVELOPE_FADE_MS).coerceAtMost(sampleCount / 3)
        val twoPiFreqOverRate = (2.0 * PI * frequencyHz) / SAMPLE_RATE.toDouble()
        val maxVal = Short.MAX_VALUE * PEAK_AMPLITUDE

        for (i in 0 until sampleCount) {
            val envelope = when {
                fadeSamples > 0 && i < fadeSamples -> {
                    // Raised-cosine smooth attack (prevents clicking transients)
                    0.5 * (1.0 - cos(PI * i.toDouble() / fadeSamples.toDouble()))
                }
                fadeSamples > 0 && i >= sampleCount - fadeSamples -> {
                    val releaseIdx = sampleCount - 1 - i
                    0.5 * (1.0 - cos(PI * releaseIdx.toDouble() / fadeSamples.toDouble()))
                }
                else -> 1.0
            }

            // Primary sine + very subtle 2nd harmonic (6%) for crisp radio transceiver timbre
            val phase = twoPiFreqOverRate * i
            val wave = (0.94 * sin(phase)) + (0.06 * sin(2.0 * phase))
            val sample = (wave * envelope * maxVal)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            target[offset + i] = sample
        }
    }

    private fun msToSampleCount(durationMs: Int): Int =
        ((SAMPLE_RATE.toLong() * durationMs.toLong()) / 1000L).toInt().coerceAtLeast(1)

    private fun encodePcm16MonoToWav(samples: ShortArray): ByteArray {
        val dataSizeBytes = samples.size * (BITS_PER_SAMPLE / 8)
        val byteRate = SAMPLE_RATE * NUM_CHANNELS * (BITS_PER_SAMPLE / 8)
        val blockAlign = (NUM_CHANNELS * (BITS_PER_SAMPLE / 8)).toShort()

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            // RIFF chunk descriptor
            put('R'.code.toByte())
            put('I'.code.toByte())
            put('F'.code.toByte())
            put('F'.code.toByte())
            putInt(36 + dataSizeBytes)
            put('W'.code.toByte())
            put('A'.code.toByte())
            put('V'.code.toByte())
            put('E'.code.toByte())

            // fmt sub-chunk
            put('f'.code.toByte())
            put('m'.code.toByte())
            put('t'.code.toByte())
            put(' '.code.toByte())
            putInt(16) // PCM fmt chunk size
            putShort(1) // AudioFormat = 1 (PCM)
            putShort(NUM_CHANNELS.toShort())
            putInt(SAMPLE_RATE)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(BITS_PER_SAMPLE.toShort())

            // data sub-chunk
            put('d'.code.toByte())
            put('a'.code.toByte())
            put('t'.code.toByte())
            put('a'.code.toByte())
            putInt(dataSizeBytes)
        }.array()

        val pcmBytes = ByteBuffer.allocate(dataSizeBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            for (sample in samples) {
                putShort(sample)
            }
        }.array()

        return ByteArrayOutputStream(44 + dataSizeBytes).apply {
            write(header)
            write(pcmBytes)
        }.toByteArray()
    }
}
