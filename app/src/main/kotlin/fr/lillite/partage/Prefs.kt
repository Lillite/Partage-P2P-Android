package fr.lillite.partage

import android.content.Context
import fr.lillite.partage.bittorrent.BtSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Indexer(val name: String, val url: String, val apiKey: String, val enabled: Boolean = true)

@Serializable
data class UserSettings(
    val wifiOnly: Boolean = false,
    val poorLink: Boolean = false,
    /** Every BitTorrent engine setting; null until first launch picks the profile that suits the phone. */
    val bt: BtSettings? = null,
    val bittorrent: Boolean = true,
    val ed2k: Boolean = true,
    val kad: Boolean = true,
    val internetArchive: Boolean = true,
    val indexers: List<Indexer> = emptyList(),
)

/** User settings, stored as one JSON document in private app storage. */
class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("reglages", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<UserSettings> = _settings.asStateFlow()

    private fun load(): UserSettings =
        prefs.getString("v1", null)?.let { runCatching { json.decodeFromString<UserSettings>(it) }.getOrNull() } ?: UserSettings()

    fun update(change: (UserSettings) -> UserSettings) {
        val next = change(_settings.value)
        prefs.edit().putString("v1", json.encodeToString(UserSettings.serializer(), next)).apply()
        _settings.value = next
    }
}
