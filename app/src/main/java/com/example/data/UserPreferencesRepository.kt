package com.example.data

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.FrequentPeer
import com.example.update.AppUpdater
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val Context.radioDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "radiolink_offline_prefs"
)

data class RadioPreferences(
    val nodeId: String,
    val callsign: String,
    val zoneLabel: String,
    val selectedChannel: Int,
    val useSpeakerphone: Boolean,
    val volumeLevel: Float,
    val beaconFlashEnabled: Boolean,
    val autoStartOnBoot: Boolean,
    val liveRadioAutoPlay: Boolean,
    val userStoppedRadio: Boolean,
    val updateRepo: String,
    val frequentPeers: List<FrequentPeer> = emptyList()
)

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val NODE_ID = stringPreferencesKey("node_id")
        val CALLSIGN = stringPreferencesKey("callsign")
        val ZONE_LABEL = stringPreferencesKey("zone_label")
        val SELECTED_CHANNEL = intPreferencesKey("selected_channel")
        val USE_SPEAKERPHONE = booleanPreferencesKey("use_speakerphone")
        val VOLUME_LEVEL = floatPreferencesKey("volume_level")
        val BEACON_FLASH_ENABLED = booleanPreferencesKey("beacon_flash_enabled")
        val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
        val LIVE_RADIO_AUTO_PLAY = booleanPreferencesKey("live_radio_auto_play")
        val USER_STOPPED_RADIO = booleanPreferencesKey("user_stopped_radio")
        val UPDATE_REPO = stringPreferencesKey("update_repo")
        val FREQUENT_PEERS_JSON = stringPreferencesKey("frequent_peers_json")
    }

    val preferencesFlow: Flow<RadioPreferences> = context.radioDataStore.data.map { prefs ->
        val savedNodeId = prefs[Keys.NODE_ID] ?: ""
        val fallbackSuffix = savedNodeId.takeLast(4).ifBlank {
            (Build.MODEL ?: "RAD").filter { it.isLetterOrDigit() }.take(4).uppercase()
        }
        RadioPreferences(
            nodeId = savedNodeId,
            callsign = prefs[Keys.CALLSIGN]?.takeIf { it.isNotBlank() } ?: "Radio-$fallbackSuffix",
            zoneLabel = prefs[Keys.ZONE_LABEL] ?: "",
            selectedChannel = (prefs[Keys.SELECTED_CHANNEL] ?: 1).coerceIn(1, 5),
            useSpeakerphone = prefs[Keys.USE_SPEAKERPHONE] ?: true,
            volumeLevel = (prefs[Keys.VOLUME_LEVEL] ?: 0.85f).coerceIn(0f, 1f),
            beaconFlashEnabled = prefs[Keys.BEACON_FLASH_ENABLED] ?: true,
            autoStartOnBoot = prefs[Keys.AUTO_START_ON_BOOT] ?: true,
            liveRadioAutoPlay = prefs[Keys.LIVE_RADIO_AUTO_PLAY] ?: true,
            userStoppedRadio = prefs[Keys.USER_STOPPED_RADIO] ?: false,
            updateRepo = prefs[Keys.UPDATE_REPO]?.takeIf { it.isNotBlank() }
                ?: AppUpdater.DEFAULT_REPOSITORY,
            frequentPeers = parseFrequentPeers(prefs[Keys.FREQUENT_PEERS_JSON])
        )
    }

    suspend fun readCurrentPreferences(): RadioPreferences = preferencesFlow.first()

    suspend fun ensureNodeIdentity(): String {
        val current = context.radioDataStore.data.first()
        val existingId = current[Keys.NODE_ID]
        if (!existingId.isNullOrBlank()) return existingId

        val newId = "RL-" + UUID.randomUUID().toString().replace("-", "").take(6).uppercase()
        val defaultCallsign = "Alfa-${newId.takeLast(3)}"
        context.radioDataStore.edit { prefs ->
            prefs[Keys.NODE_ID] = newId
            if (prefs[Keys.CALLSIGN].isNullOrBlank()) {
                prefs[Keys.CALLSIGN] = defaultCallsign
            }
        }
        return newId
    }

    suspend fun setCallsign(newCallsign: String) {
        val sanitized = newCallsign.trim().replace("|", "").take(22)
        if (sanitized.isBlank()) return
        context.radioDataStore.edit { prefs ->
            prefs[Keys.CALLSIGN] = sanitized
        }
    }

    suspend fun setZoneLabel(newZone: String) {
        val sanitized = newZone.trim().take(28)
        context.radioDataStore.edit { prefs ->
            prefs[Keys.ZONE_LABEL] = sanitized
        }
    }

    suspend fun setSelectedChannel(channel: Int) {
        context.radioDataStore.edit { prefs ->
            prefs[Keys.SELECTED_CHANNEL] = channel.coerceIn(1, 5)
        }
    }

    suspend fun setUseSpeakerphone(enabled: Boolean) {
        context.radioDataStore.edit { prefs ->
            prefs[Keys.USE_SPEAKERPHONE] = enabled
        }
    }

    suspend fun setVolumeLevel(level: Float) {
        context.radioDataStore.edit { prefs ->
            prefs[Keys.VOLUME_LEVEL] = level.coerceIn(0f, 1f)
        }
    }

    suspend fun setBeaconFlashEnabled(enabled: Boolean) {
        context.radioDataStore.edit { prefs ->
            prefs[Keys.BEACON_FLASH_ENABLED] = enabled
        }
    }

    suspend fun setAutoStartOnBoot(enabled: Boolean) {
        context.radioDataStore.edit { prefs ->
            prefs[Keys.AUTO_START_ON_BOOT] = enabled
        }
    }

    suspend fun setLiveRadioAutoPlay(enabled: Boolean) {
        context.radioDataStore.edit { prefs ->
            prefs[Keys.LIVE_RADIO_AUTO_PLAY] = enabled
        }
    }

    suspend fun setUserStoppedRadio(stopped: Boolean) {
        context.radioDataStore.edit { prefs ->
            prefs[Keys.USER_STOPPED_RADIO] = stopped
        }
    }

    suspend fun setUpdateRepo(repo: String) {
        val clean = AppUpdater.sanitizeRepository(repo)
        context.radioDataStore.edit { prefs ->
            prefs[Keys.UPDATE_REPO] = clean
        }
    }

    /**
     * Automatically records or updates a peer's last successful TCP IP address in DataStore.
     * Merges seamlessly with any manually pinned static favorite IP entry.
     */
    suspend fun upsertFrequentPeerFromTcp(
        deviceId: String,
        alias: String,
        ipAddress: String,
        port: Int = 45455
    ) {
        val cleanId = deviceId.trim()
        val cleanIp = ipAddress.trim()
        if (cleanId.isBlank() || cleanIp.isBlank()) return
        val cleanAlias = alias.trim().ifBlank { cleanIp }.take(24)
        val validPort = port.takeIf { it in 1..65535 } ?: 45455
        val now = System.currentTimeMillis()

        context.radioDataStore.edit { prefs ->
            val existing = parseFrequentPeers(prefs[Keys.FREQUENT_PEERS_JSON]).toMutableList()
            val byDeviceIdx = existing.indexOfFirst { it.deviceId == cleanId }
            val byManualIpIdx = existing.indexOfFirst {
                it.deviceId.startsWith("fav_") && it.ipAddress == cleanIp
            }

            if (byDeviceIdx >= 0) {
                val current = existing[byDeviceIdx]
                // If user also had a manual placeholder for this same IP, merge & keep static flag
                val manualFavoriteMatch = if (byManualIpIdx >= 0 && byManualIpIdx != byDeviceIdx) {
                    existing.removeAt(byManualIpIdx)
                } else {
                    null
                }
                val targetIdx = existing.indexOfFirst { it.deviceId == cleanId }
                if (targetIdx >= 0) {
                    existing[targetIdx] = current.copy(
                        alias = cleanAlias,
                        ipAddress = cleanIp,
                        port = validPort,
                        isStaticFavorite = current.isStaticFavorite || (manualFavoriteMatch?.isStaticFavorite == true),
                        lastConnectedMs = now
                    )
                }
            } else if (byManualIpIdx >= 0) {
                val manual = existing[byManualIpIdx]
                existing[byManualIpIdx] = manual.copy(
                    deviceId = cleanId,
                    alias = if (manual.alias.isBlank() || manual.alias == cleanIp) cleanAlias else manual.alias,
                    ipAddress = cleanIp,
                    port = validPort,
                    lastConnectedMs = now
                )
            } else {
                existing.add(
                    FrequentPeer(
                        deviceId = cleanId,
                        alias = cleanAlias,
                        ipAddress = cleanIp,
                        port = validPort,
                        isStaticFavorite = false,
                        lastConnectedMs = now
                    )
                )
            }

            prefs[Keys.FREQUENT_PEERS_JSON] = serializeFrequentPeers(trimAndSortFrequentPeers(existing))
        }
    }

    /**
     * Saves or edits a manually pinned favorite static IP in DataStore.
     */
    suspend fun saveFavoriteStaticPeer(
        alias: String,
        ipAddress: String,
        port: Int = 45455,
        existingDeviceId: String? = null
    ) {
        val cleanIp = ipAddress.trim()
        if (cleanIp.isBlank()) return
        val cleanAlias = alias.trim().ifBlank { cleanIp }.take(24)
        val validPort = port.takeIf { it in 1..65535 } ?: 45455
        val now = System.currentTimeMillis()

        context.radioDataStore.edit { prefs ->
            val existing = parseFrequentPeers(prefs[Keys.FREQUENT_PEERS_JSON]).toMutableList()
            val idx = when {
                !existingDeviceId.isNullOrBlank() -> existing.indexOfFirst { it.deviceId == existingDeviceId }
                else -> existing.indexOfFirst { it.ipAddress == cleanIp }
            }

            if (idx >= 0) {
                val current = existing[idx]
                existing[idx] = current.copy(
                    alias = cleanAlias,
                    ipAddress = cleanIp,
                    port = validPort,
                    isStaticFavorite = true,
                    lastConnectedMs = now
                )
            } else {
                existing.add(
                    FrequentPeer(
                        deviceId = "fav_${cleanIp.replace(".", "_")}",
                        alias = cleanAlias,
                        ipAddress = cleanIp,
                        port = validPort,
                        isStaticFavorite = true,
                        lastConnectedMs = now
                    )
                )
            }

            prefs[Keys.FREQUENT_PEERS_JSON] = serializeFrequentPeers(trimAndSortFrequentPeers(existing))
        }
    }

    suspend fun removeFrequentPeer(deviceId: String) {
        if (deviceId.isBlank()) return
        context.radioDataStore.edit { prefs ->
            val updated = parseFrequentPeers(prefs[Keys.FREQUENT_PEERS_JSON])
                .filterNot { it.deviceId == deviceId }
            prefs[Keys.FREQUENT_PEERS_JSON] = serializeFrequentPeers(updated)
        }
    }

    private fun trimAndSortFrequentPeers(list: List<FrequentPeer>): List<FrequentPeer> {
        return list
            .distinctBy { it.deviceId }
            .sortedWith(
                compareByDescending<FrequentPeer> { it.isStaticFavorite }
                    .thenByDescending { it.lastConnectedMs }
            )
            .take(MAX_FREQUENT_PEERS)
    }

    private fun parseFrequentPeers(rawJson: String?): List<FrequentPeer> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(rawJson)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val deviceId = obj.optString("deviceId").trim()
                    val ipAddress = obj.optString("ipAddress").trim()
                    if (deviceId.isBlank() || ipAddress.isBlank()) continue
                    add(
                        FrequentPeer(
                            deviceId = deviceId,
                            alias = obj.optString("alias").ifBlank { ipAddress },
                            ipAddress = ipAddress,
                            port = obj.optInt("port", 45455).takeIf { it in 1..65535 } ?: 45455,
                            isStaticFavorite = obj.optBoolean("isStaticFavorite", false),
                            lastConnectedMs = obj.optLong("lastConnectedMs", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun serializeFrequentPeers(peers: List<FrequentPeer>): String {
        val array = JSONArray()
        peers.forEach { peer ->
            array.put(
                JSONObject().apply {
                    put("deviceId", peer.deviceId)
                    put("alias", peer.alias)
                    put("ipAddress", peer.ipAddress)
                    put("port", peer.port)
                    put("isStaticFavorite", peer.isStaticFavorite)
                    put("lastConnectedMs", peer.lastConnectedMs)
                }
            )
        }
        return array.toString()
    }

    companion object {
        private const val MAX_FREQUENT_PEERS = 20
    }
}
