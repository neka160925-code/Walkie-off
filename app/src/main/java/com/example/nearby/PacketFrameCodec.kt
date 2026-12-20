package com.example.nearby

import android.util.Base64
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.nio.charset.StandardCharsets

/**
 * Instant Newline-Delimited JSON (NDJSON) codec for local TCP sockets
 * (Wi-Fi LAN, Wi-Fi Direct, and Wi-Fi Aware).
 *
 * Every packet is serialized as a single-line UTF-8 JSON string terminated with '\n'
 * and flushed immediately on Dispatchers.IO so peers process messages in milliseconds
 * without waiting for socket closure or binary length framing.
 */
object PacketFrameCodec {

    private const val MAX_JSON_LINE_CHARS = 6 * 1024 * 1024

    fun createLineReader(input: InputStream): BufferedReader =
        BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8))

    fun createLineWriter(output: OutputStream): PrintWriter =
        PrintWriter(BufferedWriter(OutputStreamWriter(output, StandardCharsets.UTF_8)), false)

    @Throws(IOException::class)
    fun writeJsonLine(writer: PrintWriter, json: JSONObject) {
        val compact = json.toString()
            .replace("\r", "")
            .replace("\n", "")
        writer.print(compact)
        writer.print("\n")
        writer.flush()
        if (writer.checkError()) {
            throw IOException("Error escribiendo paquete NDJSON en socket TCP")
        }
    }

    @Throws(IOException::class)
    fun writeJsonLine(output: OutputStream, json: JSONObject) {
        val writer = createLineWriter(output)
        writeJsonLine(writer, json)
    }

    fun readJsonLine(reader: BufferedReader): JSONObject? {
        while (true) {
            val line = reader.readLine() ?: return null
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.length > MAX_JSON_LINE_CHARS) continue
            val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
            if (parsed != null) return parsed
        }
    }

    fun buildInlineVoiceJson(metaJson: JSONObject, audioBytes: ByteArray): JSONObject {
        val encoded = Base64.encodeToString(audioBytes, Base64.NO_WRAP)
        return JSONObject(metaJson.toString()).apply {
            put("packetType", "VOICE_PTT")
            put("type", "VOICE_PTT")
            put("audioBase64", encoded)
            put("sizeBytes", audioBytes.size)
        }
    }

    fun buildInlineImageJson(metaJson: JSONObject, imageBytes: ByteArray): JSONObject {
        val encoded = Base64.encodeToString(imageBytes, Base64.NO_WRAP)
        return JSONObject(metaJson.toString()).apply {
            put("packetType", "IMAGE_INLINE")
            put("type", "IMAGE_INLINE")
            put("imageBase64", encoded)
            put("sizeBytes", imageBytes.size)
        }
    }
}
