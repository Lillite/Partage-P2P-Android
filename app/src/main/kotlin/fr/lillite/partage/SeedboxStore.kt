package fr.lillite.partage

import android.content.Context
import android.util.Base64
import fr.lillite.partage.core.Journal
import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxKind
import fr.lillite.partage.search.seedbox.SendOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The user's seedboxes. The address, user name and options are kept in seedbox.json; the password or
 * API key is sealed with a key that never leaves the Android Keystore (AES-256-GCM), as the eMule
 * identity is. A backup copy of the file therefore never holds a usable secret.
 */
class SeedboxStore(context: Context) {
    private val file = File(context.filesDir, "seedbox.json")
    private val sealer = KeystoreSealer("partage-seedbox")
    private val _list = MutableStateFlow(load())
    val list: StateFlow<List<SeedboxConfig>> = _list.asStateFlow()

    /** The seedbox used last comes first and is ticked by default. */
    var lastUsed: String? = readLast()
        private set

    @Synchronized
    fun save(config: SeedboxConfig) {
        val l = _list.value.filterNot { it.id == config.id } + config
        write(l)
        _list.value = l
    }

    @Synchronized
    fun remove(id: String) {
        val l = _list.value.filterNot { it.id == id }
        write(l)
        _list.value = l
    }

    @Synchronized
    fun used(ids: Collection<String>) {
        lastUsed = ids.firstOrNull() ?: return
        write(_list.value)
    }

    private fun load(): List<SeedboxConfig> = runCatching {
        if (!file.isFile) return emptyList()
        val a = JSONObject(file.readText()).getJSONArray("seedbox")
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            runCatching {
                // Sealed on another phone (restored backup): the seedbox stays, its password is asked again.
                val secret = runCatching {
                    o.optString("secret").takeIf { it.isNotEmpty() }?.let { String(sealer.open(Base64.decode(it, Base64.NO_WRAP)), Charsets.UTF_8) }
                }.getOrNull().orEmpty()
                SeedboxConfig(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    kind = SeedboxKind.valueOf(o.getString("kind")),
                    url = o.getString("url"),
                    username = o.optString("username"),
                    secret = secret,
                    defaults = SendOptions(
                        folder = o.optString("folder"),
                        label = o.optString("label"),
                        paused = o.optBoolean("paused"),
                        sequential = o.optBoolean("sequential"),
                    ),
                )
            }.onFailure { Journal.w("Seedbox", "Seedbox illisible ignorée : ${it.javaClass.simpleName}") }.getOrNull()
        }
    }.getOrElse { Journal.w("Seedbox", "seedbox.json illisible : ${it.javaClass.simpleName}"); emptyList() }

    private fun readLast(): String? = runCatching { JSONObject(file.readText()).optString("last").takeIf { it.isNotEmpty() } }.getOrNull()

    private fun write(l: List<SeedboxConfig>) {
        val a = JSONArray()
        l.forEach { c ->
            a.put(
                JSONObject()
                    .put("id", c.id).put("name", c.name).put("kind", c.kind.name).put("url", c.url)
                    .put("username", c.username)
                    .put("secret", if (c.secret.isEmpty()) "" else Base64.encodeToString(sealer.seal(c.secret.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
                    .put("folder", c.defaults.folder).put("label", c.defaults.label)
                    .put("paused", c.defaults.paused).put("sequential", c.defaults.sequential),
            )
        }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(JSONObject().put("seedbox", a).put("last", lastUsed.orEmpty()).toString())
        tmp.renameTo(file)
    }
}
