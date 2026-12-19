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
import com.example.update.AppUpdater
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
    val updateRepo: String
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
                ?: AppUpdater.DEFAULT_REPOSITORY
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
}
