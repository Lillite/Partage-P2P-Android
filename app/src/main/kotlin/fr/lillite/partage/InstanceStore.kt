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
 * (never written in clear, never in a backup that another phone could open).
 */
class InstanceStore(context: Context) {
    private val file = File(context.filesDir, "instance.json")
    private val sealer = KeystoreSealer("partage-instance")
    private val _instance = MutableStateFlow(load())

    /** The instance set, with its password (empty when none, or sealed on another phone). */
    val instance: StateFlow<Pair<InstanceHarvest.Instance, String>?> = _instance.asStateFlow()

    @Synchronized
    fun save(i: InstanceHarvest.Instance, password: String) {
        require(i.valid()) { "Adresse invalide" }
        val blob = if (password.isEmpty()) "" else Base64.encodeToString(sealer.seal(password.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        file.writeTextAtomically(JSONObject().put("kind", i.kind.name).put("url", i.base).put("user", i.user).put("secret", blob).toString())
        _instance.value = i.copy(url = i.base) to password
    }

    @Synchronized
    fun remove() {
        file.delete()
        _instance.value = null
    }

    private fun load(): Pair<InstanceHarvest.Instance, String>? = runCatching {
        if (!file.isFile) return null
        val o = JSONObject(file.readText())
        val i = InstanceHarvest.Instance(InstanceHarvest.Kind.valueOf(o.getString("kind")), o.getString("url"), o.optString("user"))
        // sealed on another phone (restored backup): the instance stays, its password is asked again
        val secret = runCatching {
            o.optString("secret").takeIf { it.isNotEmpty() }?.let { String(sealer.open(Base64.decode(it, Base64.NO_WRAP)), Charsets.UTF_8) }
        }.getOrNull().orEmpty()
        i to secret
    }.getOrElse {
        Journal.w("Index", "instance.json illisible : ${it.javaClass.simpleName}")
        null
    }
}
