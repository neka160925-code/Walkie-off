package com.example.nearby

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

sealed interface DecodedSocketPacket {
    data class JsonControl(val json: JSONObject) : DecodedSocketPacket
    data class VoiceTransfer(val metaJson: JSONObject, val audioFile: File) : DecodedSocketPacket
    data class ImageTransfer(val metaJson: JSONObject, val imageFile: File) : DecodedSocketPacket
}

object PacketFrameCodec {

    private const val FRAME_JSON: Byte = 1
    private const val FRAME_VOICE: Byte = 2
    private const val FRAME_IMAGE: Byte = 3
    private const val MAX_JSON_BYTES = 256 * 1024
    private const val MAX_AUDIO_BYTES = 4 * 1024 * 1024
    private const val MAX_IMAGE_BYTES = 512 * 1024

    fun writeJsonFrame(output: OutputStream, json: JSONObject) {
        val dos = DataOutputStream(BufferedOutputStream(output))
        writeJsonFrame(dos, json)
    }

    fun writeJsonFrame(dos: DataOutputStream, json: JSONObject) {
        val bytes = json.toString().toByteArray(StandardCharsets.UTF_8)
        dos.writeByte(FRAME_JSON.toInt())
        dos.writeInt(bytes.size)
        dos.write(bytes)
        dos.flush()
    }

    fun writeVoiceFrame(output: OutputStream, metaJson: JSONObject, audioFile: File) {
        val dos = DataOutputStream(BufferedOutputStream(output))
        writeVoiceFrame(dos, metaJson, audioFile)
    }

    fun writeVoiceFrame(dos: DataOutputStream, metaJson: JSONObject, audioFile: File) {
        val metaBytes = metaJson.toString().toByteArray(StandardCharsets.UTF_8)
        val audioBytes = audioFile.readBytes()
        dos.writeByte(FRAME_VOICE.toInt())
        dos.writeInt(metaBytes.size)
        dos.write(metaBytes)
        dos.writeInt(audioBytes.size)
        dos.write(audioBytes)
        dos.flush()
    }

    fun writeImageFrame(output: OutputStream, metaJson: JSONObject, imageFile: File) {
        val dos = DataOutputStream(BufferedOutputStream(output))
        writeImageFrame(dos, metaJson, imageFile)
    }

    fun writeImageFrame(dos: DataOutputStream, metaJson: JSONObject, imageFile: File) {
        val metaBytes = metaJson.toString().toByteArray(StandardCharsets.UTF_8)
        val imageBytes = imageFile.readBytes()
        dos.writeByte(FRAME_IMAGE.toInt())
        dos.writeInt(metaBytes.size)
        dos.write(metaBytes)
        dos.writeInt(imageBytes.size)
        dos.write(imageBytes)
        dos.flush()
    }

    fun readFrame(input: InputStream, voiceClipsDir: File): DecodedSocketPacket? {
        val dis = DataInputStream(BufferedInputStream(input))
        return readFrame(dis, voiceClipsDir)
    }

    fun readFrame(dis: DataInputStream, voiceClipsDir: File): DecodedSocketPacket? {
        val frameType = dis.readByte()
        val jsonLen = dis.readInt()
        if (jsonLen <= 0 || jsonLen > MAX_JSON_BYTES) return null

        val jsonBytes = ByteArray(jsonLen)
        dis.readFully(jsonBytes)
        val json = JSONObject(String(jsonBytes, StandardCharsets.UTF_8))

        return when (frameType) {
            FRAME_JSON -> DecodedSocketPacket.JsonControl(json)
            FRAME_VOICE -> {
                val audioLen = dis.readInt()
                if (audioLen <= 0 || audioLen > MAX_AUDIO_BYTES) return null
                val audioBytes = ByteArray(audioLen)
                dis.readFully(audioBytes)
                if (!voiceClipsDir.exists()) voiceClipsDir.mkdirs()
                val msgId = json.optString("messageId").ifBlank { UUID.randomUUID().toString() }
                val dest = File(voiceClipsDir, "rx_wifi_${msgId.take(12)}.m4a")
                FileOutputStream(dest).use { it.write(audioBytes) }
                DecodedSocketPacket.VoiceTransfer(json, dest)
            }
            FRAME_IMAGE -> {
                val imageLen = dis.readInt()
                if (imageLen <= 0 || imageLen > MAX_IMAGE_BYTES) return null
                val imageBytes = ByteArray(imageLen)
                dis.readFully(imageBytes)
                val imagesDir = File(voiceClipsDir.parentFile ?: voiceClipsDir, "chat_images")
                if (!imagesDir.exists()) imagesDir.mkdirs()
                val msgId = json.optString("messageId").ifBlank { UUID.randomUUID().toString() }
                val dest = File(imagesDir, "rx_img_${msgId.take(12)}.jpg")
                FileOutputStream(dest).use { it.write(imageBytes) }
                DecodedSocketPacket.ImageTransfer(json, dest)
            }
            else -> null
        }
    }
}
