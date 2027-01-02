package fr.lillite.partage

import android.content.Context
import android.util.Base64
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.index.InstanceHarvest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File

/**
 * RS-102: the user's own instance (bitmagnet, magneticow) whose torrents the app imports: its
 * kind, address and user name in « instance.json », its password sealed by the Android Keystore
 * (never written in clear, never in a backup that another phone could open). The screen only
 * learns whether a password is kept; the import alone reads it ([password]).
 */
class InstanceStore(context: Context) {
    /** The instance set, and whether a password is kept for it. */
    data class Saved(val instance: InstanceHarvest.Instance, val hasPassword: Boolean)

    private val file = File(context.filesDir, FILE)
    private val sealer = KeystoreSealer("partage-instance")
    private val _saved = MutableStateFlow<Saved?>(null)
    private var secret = ""

    @Volatile private var loaded = false

    val saved: StateFlow<Saved?> = _saved.asStateFlow()

    /** Reads the file and opens the password (the Keystore): off the main thread. */
    @Synchronized
    fun load(): Saved? {
        if (!loaded) {
            loaded = true
            _saved.value = read()
        }
        return _saved.value
    }

    /** The password kept for the instance (empty when none, or sealed on another phone). */
    @Synchronized
    fun password(): String {
        load()
        return secret
    }

    /** Sets the instance; a null [password] keeps the one already sealed. Off the main thread. */
    @Synchronized
    fun save(i: InstanceHarvest.Instance, password: String?) {
        require(i.valid()) { "Adresse invalide" }
        load()
        val keep = password ?: secret
        val blob = if (keep.isEmpty()) "" else Base64.encodeToString(sealer.seal(keep.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        file.writeTextAtomically(JSONObject().put("kind", i.kind.name).put("url", i.base).put("user", i.user).put("secret", blob).toString())
        secret = keep
        _saved.value = Saved(i.copy(url = i.base), keep.isNotEmpty())
    }

    @Synchronized
    fun remove() {
        file.delete()
        secret = ""
        loaded = true
        _saved.value = null
    }

    private fun read(): Saved? = runCatching {
        if (!file.isFile) return null
        val o = JSONObject(file.readText())
        val i = InstanceHarvest.Instance(InstanceHarvest.Kind.valueOf(o.getString("kind")), o.getString("url"), o.optString("user"))
        // sealed on another phone (restored backup): the instance stays, its password is asked again
        secret = runCatching {
            o.optString("secret").takeIf { it.isNotEmpty() }?.let { String(sealer.open(Base64.decode(it, Base64.NO_WRAP)), Charsets.UTF_8) }
        }.getOrNull().orEmpty()
        Saved(i, secret.isNotEmpty())
    }.getOrElse {
        Journal.w("Index", "instance.json illisible : ${it.javaClass.simpleName}")
        null
    }

    companion object {
        const val FILE = "instance.json"

        /** Whether an instance is set, without opening it (read on the main thread at start). */
        fun isSet(context: Context): Boolean = File(context.filesDir, FILE).isFile
    }
}
