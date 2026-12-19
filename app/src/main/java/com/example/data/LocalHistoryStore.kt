package com.example.data

import android.content.Context
import com.example.model.DeliveryStatus
import com.example.model.MessageType
import com.example.model.QuickAlertType
import com.example.model.RadioMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class LocalHistoryStore(private val context: Context) {

    private val historyFile: File
        get() = File(context.filesDir, "radiolink_history.json")

    val voiceClipsDir: File
        get() = File(context.filesDir, "voice_clips").apply {
            if (!exists()) mkdirs()
        }

    val chatImagesDir: File
        get() = File(context.filesDir, "chat_images").apply {
            if (!exists()) mkdirs()
        }

    suspend fun loadMessages(): List<RadioMessage> = withContext(Dispatchers.IO) {
        if (!historyFile.exists()) return@withContext emptyList()
        val now = System.currentTimeMillis()
        var purgedAny = false
        val loaded = runCatching {
            val raw = historyFile.readText()
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val type = runCatching {
                        MessageType.valueOf(obj.optString("type", MessageType.TEXT.name))
                    }.getOrDefault(MessageType.TEXT)
                    val audioPath = obj.optString("audioFilePath").takeIf { it.isNotBlank() }
                    val audioExpiresAt = if (obj.has("audioExpiresAtMs") && !obj.isNull("audioExpiresAtMs")) {
                        obj.optLong("audioExpiresAtMs", 0L).takeIf { it > 0L }
                    } else {
                        null
                    }
                    if (type == MessageType.VOICE) {
                        val expired = audioExpiresAt != null && audioExpiresAt <= now
                        val missingFile = audioPath != null && !File(audioPath).exists()
                        if (expired || missingFile) {
                            audioPath?.let { runCatching { File(it).delete() } }
                            purgedAny = true
                            continue
                        }
                    }

                    val imagePath = obj.optString("imageFilePath").takeIf { it.isNotBlank() }
                    if (type == MessageType.IMAGE && (imagePath == null || !File(imagePath).exists())) {
                        purgedAny = true
                        continue
                    }

                    val status = runCatching {
                        DeliveryStatus.valueOf(
                            obj.optString("deliveryStatus", DeliveryStatus.SENT.name)
                        )
                    }.getOrDefault(DeliveryStatus.SENT)
                    val alertKey = obj.optString("alertType").takeIf { it.isNotBlank() }
                    val pinLat = if (obj.has("pinLatitude")) {
                        obj.optDouble("pinLatitude", Double.NaN).takeIf { !it.isNaN() }
                    } else {
                        null
                    }
                    val pinLon = if (obj.has("pinLongitude")) {
                        obj.optDouble("pinLongitude", Double.NaN).takeIf { !it.isNaN() }
                    } else {
                        null
                    }
                    val pinZone = obj.optString("pinZoneLabel").takeIf { it.isNotBlank() }
                    add(
                        RadioMessage(
                            messageId = obj.getString("messageId"),
                            senderId = obj.optString("senderId"),
                            senderName = obj.optString("senderName", "Radio"),
                            channel = obj.optInt("channel", 1),
                            targetId = obj.optString("targetId").takeIf { it.isNotBlank() },
                            targetName = obj.optString("targetName").takeIf { it.isNotBlank() },
                            type = type,
                            text = obj.optString("text"),
                            alertType = alertKey?.let { QuickAlertType.fromWireKey(it) },
                            audioFilePath = audioPath,
                            durationMs = obj.optLong("durationMs", 0L),
                            audioExpiresAtMs = audioExpiresAt,
                            imageFilePath = imagePath,
                            imageSizeBytes = obj.optLong("imageSizeBytes", 0L),
                            pinLatitude = pinLat,
                            pinLongitude = pinLon,
                            pinZoneLabel = pinZone,
                            timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                            hopCount = obj.optInt("hopCount", 0),
                            isFromMe = obj.optBoolean("isFromMe", false),
                            deliveryStatus = status,
                            deliveredByCount = obj.optInt("deliveredByCount", 0)
                        )
                    )
                }
            }.sortedBy { it.timestamp }
        }.getOrDefault(emptyList())

        if (purgedAny) {
            saveMessages(loaded)
        }
        loaded
    }

    suspend fun saveMessages(messages: List<RadioMessage>) = withContext(Dispatchers.IO) {
        val trimmed = messages.takeLast(MAX_STORED_MESSAGES)
        val array = JSONArray()
        trimmed.forEach { msg ->
            array.put(
                JSONObject().apply {
                    put("messageId", msg.messageId)
                    put("senderId", msg.senderId)
                    put("senderName", msg.senderName)
                    put("channel", msg.channel)
                    put("targetId", msg.targetId.orEmpty())
                    put("targetName", msg.targetName.orEmpty())
                    put("type", msg.type.name)
                    put("text", msg.text)
                    put("alertType", msg.alertType?.wireKey.orEmpty())
                    put("audioFilePath", msg.audioFilePath.orEmpty())
                    put("durationMs", msg.durationMs)
                    if (msg.audioExpiresAtMs != null) {
                        put("audioExpiresAtMs", msg.audioExpiresAtMs)
                    }
                    if (!msg.imageFilePath.isNullOrBlank()) {
                        put("imageFilePath", msg.imageFilePath)
                        put("imageSizeBytes", msg.imageSizeBytes)
                    }
                    if (msg.pinLatitude != null && msg.pinLongitude != null) {
                        put("pinLatitude", msg.pinLatitude)
                        put("pinLongitude", msg.pinLongitude)
                    }
                    if (!msg.pinZoneLabel.isNullOrBlank()) {
                        put("pinZoneLabel", msg.pinZoneLabel)
                    }
                    put("timestamp", msg.timestamp)
                    put("hopCount", msg.hopCount)
                    put("isFromMe", msg.isFromMe)
                    put("deliveryStatus", msg.deliveryStatus.name)
                    put("deliveredByCount", msg.deliveredByCount)
                }
            )
        }
        runCatching {
            historyFile.writeText(array.toString())
            pruneOrphanedClips(trimmed)
            pruneOrphanedImages(trimmed)
        }
    }

    private fun pruneOrphanedClips(activeMessages: List<RadioMessage>) {
        val activePaths = activeMessages.mapNotNull { it.audioFilePath }.toSet()
        voiceClipsDir.listFiles()?.forEach { file ->
            if (file.absolutePath !in activePaths &&
                System.currentTimeMillis() - file.lastModified() > 60_000L
            ) {
                file.delete()
            }
        }
    }

    private fun pruneOrphanedImages(activeMessages: List<RadioMessage>) {
        val activePaths = activeMessages.mapNotNull { it.imageFilePath }.toSet()
        chatImagesDir.listFiles()?.forEach { file ->
            if (file.absolutePath !in activePaths &&
                System.currentTimeMillis() - file.lastModified() > 120_000L
            ) {
                file.delete()
            }
        }
    }

    companion object {
        private const val MAX_STORED_MESSAGES = 80
    }
}
