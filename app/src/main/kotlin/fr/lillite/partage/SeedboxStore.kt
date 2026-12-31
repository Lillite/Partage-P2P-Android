package fr.lillite.partage

import android.content.Context
import android.util.Base64
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.DamagedFiles
import fr.lillite.partage.core.files.writeTextAtomically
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
class SeedboxStore private constructor(context: Context) {
    companion object {
        @Volatile private var one: SeedboxStore? = null

        /** One store per process: the Seedbox page, the sending dialog and « Clients distants » see the same list. */
        fun shared(context: Context): SeedboxStore = one ?: synchronized(this) { one ?: SeedboxStore(context.applicationContext).also { one = it } }
    }

    private val file = File(context.filesDir, "seedbox.json")
    private val sealer = KeystoreSealer("partage-seedbox")
    /**
     * The sealed form of each secret as read or last written (id → secret, sealed). A secret that could
     * not be opened (restored on another phone, Keystore hiccup) keeps its sealed form untouched, so a
     * later write never erases it; secrets are sealed again only when they change.
     */
    private val sealed = mutableMapOf<String, Pair<String, String>>()
    private val _list = MutableStateFlow(load())
    val list: StateFlow<List<SeedboxConfig>> = _list.asStateFlow()

    /** The seedbox used last comes first and is ticked by default. */
    var lastUsed: String? = readLast()
        private set

    @Synchronized
    fun save(config: SeedboxConfig) {
        // an edited entry keeps its place in the list (a new one goes last)
        val l = if (_list.value.any { it.id == config.id }) _list.value.map { if (it.id == config.id) config else it } else _list.value + config
        _list.value = l
        safeWrite(l)
    }

    @Synchronized
    fun remove(id: String) {
        val l = _list.value.filterNot { it.id == id }
        sealed.remove(id)
        _list.value = l
        safeWrite(l)
    }

    @Synchronized
    fun used(ids: Collection<String>) {
        lastUsed = ids.firstOrNull() ?: return
        safeWrite(_list.value)
    }

    private fun safeWrite(l: List<SeedboxConfig>) {
        runCatching { write(l) }.onFailure { Journal.w("Seedbox", "Seedbox non enregistrée : ${it.javaClass.simpleName}") }
    }

    private fun load(): List<SeedboxConfig> = runCatching {
        if (!file.isFile) return emptyList()
        val a = JSONObject(file.readText()).getJSONArray("seedbox")
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            runCatching {
                // Sealed on another phone (restored backup): the seedbox stays, its password is asked again.
                val blob = o.optString("secret")
                val secret = runCatching {
                    blob.takeIf { it.isNotEmpty() }?.let { String(sealer.open(Base64.decode(it, Base64.NO_WRAP)), Charsets.UTF_8) }
                }.getOrNull().orEmpty()
                if (blob.isNotEmpty()) sealed[o.getString("id")] = secret to blob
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
                    certPin = o.optString("pin"),
                    notifyFinished = o.optBoolean("notify"),
                )
            }.onFailure { Journal.w("Seedbox", "Seedbox illisible ignorée : ${it.javaClass.simpleName}") }.getOrNull()
        }.also { if (it.size < a.length()) DamagedFiles.copy(file) }
    }.getOrElse {
        Journal.w("Seedbox", "seedbox.json illisible : ${it.javaClass.simpleName}")
        DamagedFiles.copy(file)
        emptyList()
    }

    private fun readLast(): String? = runCatching { JSONObject(file.readText()).optString("last").takeIf { it.isNotEmpty() } }.getOrNull()

    private fun write(l: List<SeedboxConfig>) {
        val a = JSONArray()
        l.forEach { c ->
            a.put(
                JSONObject()
                    .put("id", c.id).put("name", c.name).put("kind", c.kind.name).put("url", c.url)
                    .put("username", c.username)
                    .put("secret", sealedSecret(c))
                    .put("folder", c.defaults.folder).put("label", c.defaults.label)
                    .put("paused", c.defaults.paused).put("sequential", c.defaults.sequential)
                    .put("pin", c.certPin).put("notify", c.notifyFinished),
            )
        }
        file.writeTextAtomically(JSONObject().put("seedbox", a).put("last", lastUsed.orEmpty()).toString())
    }

    private fun sealedSecret(c: SeedboxConfig): String {
        val known = sealed[c.id]
        // Unchanged, or never opened here and not retyped: the sealed form is kept as it is.
        if (known != null && (known.first == c.secret || (known.first.isEmpty() && c.secret.isEmpty()))) return known.second
        if (c.secret.isEmpty()) return ""
        val blob = Base64.encodeToString(sealer.seal(c.secret.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        sealed[c.id] = c.secret to blob
        return blob
    }
}
