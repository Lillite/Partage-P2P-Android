package fr.lillite.partage.webui

import fr.lillite.partage.bittorrent.web.ApiKey
import fr.lillite.partage.bittorrent.web.WebAccess
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The web interface's secrets (LE-5, LE-8): the full and guest passwords and the API keys, in one
 * file sealed by the Android Keystore ([seal], [open]), never in the settings file. A settings file
 * of an older version still holding the passwords in clear is read once ([migrate]), and its fields
 * are emptied only when the sealed file was read back the same.
 */
class WebUiSecrets(dir: File, private val seal: (ByteArray) -> ByteArray, private val open: (ByteArray) -> ByteArray) {
    @Serializable
    data class Key(val secret: String, val full: Boolean, val label: String = "", val created: Long = 0, val fromApi: Boolean = false)

    @Serializable
    data class State(val password: String = "", val guest: String = "", val keys: List<Key> = emptyList())

    private val file = File(dir, "webui-secrets.bin")
    private val json = Json { ignoreUnknownKeys = true }

    /** Read failed (Keystore reset, file damaged): the interface stays closed rather than open without its password. */
    @Volatile var unreadable: Boolean = false
        private set

    // after unreadable, which read() sets
    private val _state = MutableStateFlow(read())

    /** Changes at each save: the screen and the server follow it. */
    val state: StateFlow<State> = _state

    private fun read(): State = if (!file.isFile) {
        State()
    } else {
        runCatching { json.decodeFromString(State.serializer(), open(file.readBytes()).decodeToString()) }
            .onFailure { unreadable = true }
            .getOrDefault(State())
    }

    @Synchronized private fun save(next: State) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(seal(json.encodeToString(State.serializer(), next).encodeToByteArray()))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        unreadable = false
        _state.value = next
    }

    /** Same rules as the server ([WebAccess]): 8 characters, the guest's different from the full one. */
    @Synchronized fun setPasswords(password: String, guest: String) {
        require(password.length >= WebAccess.MIN_PASSWORD) { "Mot de passe de 8 caractères minimum" }
        require(guest.isEmpty() || (guest.length >= WebAccess.MIN_PASSWORD && guest != password)) { "Mot de passe invité : 8 caractères minimum, différent de l'autre" }
        save(_state.value.copy(password = password, guest = guest))
    }

    /** LE-5: a new key (32 random bytes), returned to be shown once. */
    @Synchronized fun newKey(full: Boolean, label: String, now: Long = System.currentTimeMillis(), fromApi: Boolean = false): String {
        val secret = WebAccess.newKey()
        save(_state.value.copy(keys = _state.value.keys + Key(secret, full, label, now, fromApi)))
        return secret
    }

    @Synchronized fun removeKey(secret: String) = save(_state.value.copy(keys = _state.value.keys.filter { it.secret != secret }))

    /** app/rotateAPIKey: the key a client asked for replaces the one it asked for before. */
    @Synchronized fun rotateApiKey(now: Long = System.currentTimeMillis()): String {
        save(_state.value.copy(keys = _state.value.keys.filter { !it.fromApi }))
        return newKey(full = true, label = "app/rotateAPIKey", now = now, fromApi = true)
    }

    /** app/deleteAPIKey: removes only the key that app/rotateAPIKey made. */
    @Synchronized fun deleteApiKey() = save(_state.value.copy(keys = _state.value.keys.filter { !it.fromApi }))

    fun apiKeys(): List<ApiKey> = _state.value.keys.map { ApiKey(it.secret, it.full) }

    /**
     * LE-8: passwords of an older settings file. Returns true when they are now sealed and read back
     * the same, so that the caller may empty the clear fields; false keeps them (nothing is lost).
     */
    @Synchronized fun migrate(password: String, guest: String): Boolean {
        if (password.isEmpty() && guest.isEmpty()) return true
        // the clear fields are emptied once sealed: a clear value seen again was written after, so it wins
        val validGuest = guest.takeIf { it.length >= WebAccess.MIN_PASSWORD && it != password }.orEmpty()
        val validPassword = password.takeIf { it.length >= WebAccess.MIN_PASSWORD } ?: _state.value.password
        return runCatching {
            save(_state.value.copy(password = validPassword, guest = validGuest))
            val back = json.decodeFromString(State.serializer(), open(file.readBytes()).decodeToString())
            back.password == validPassword && back.guest == validGuest
        }.getOrDefault(false)
    }
}
