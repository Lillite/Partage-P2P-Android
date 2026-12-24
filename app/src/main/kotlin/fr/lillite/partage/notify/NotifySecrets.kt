package fr.lillite.partage.notify

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * LE-47, LE-49: the Telegram bot token and the mail application password, in one file sealed by
 * the Android Keystore ([seal], [open]), never in the settings file. Read back before it replaces
 * the previous file. An unreadable file (Keystore reset) leaves both empty: nothing is sent, nothing
 * is saved over it until the user erases it ([reset], « Effacer les secrets illisibles »).
 */
class NotifySecrets(dir: File, private val seal: (ByteArray) -> ByteArray, private val open: (ByteArray) -> ByteArray) {
    @Serializable
    data class State(val telegramToken: String = "", val smtpPassword: String = "") {
        override fun toString(): String = "NotifySecrets.State(***)"
    }

    private val file = File(dir, FILE)
    private val json = Json { ignoreUnknownKeys = true }

    // null: the file is there but could not be opened now (a Keystore hiccup): nothing is saved
    // over it then, or the other secret would be lost
    private fun readOrNull(): State? = if (!file.isFile) State() else {
        runCatching { json.decodeFromString(State.serializer(), open(file.readBytes()).decodeToString()) }.getOrNull()
    }

    @Volatile private var readable = false
    private val _state = MutableStateFlow(readOrNull()?.also { readable = true } ?: State())
    val state: StateFlow<State> = _state

    /** The file is there and could not be opened, even on a new try: only [reset] gets out of it. */
    @Synchronized fun unreadable(): Boolean {
        if (!file.isFile || readable) return false
        val again = readOrNull() ?: return true
        _state.value = again
        readable = true
        return false
    }

    /** Erases the sealed file (its key is lost): both secrets are to be given again. */
    @Synchronized fun reset() {
        file.delete()
        readable = true
        _state.value = State()
    }

    /** null keeps the value already saved (a field left empty on the screen). */
    @Synchronized fun save(telegramToken: String? = null, smtpPassword: String? = null) {
        val base = if (readable) _state.value else checkNotNull(readOrNull()) { "notify-secrets.bin : $UNREADABLE" }.also { readable = true }
        val next = base.copy(telegramToken = telegramToken ?: base.telegramToken, smtpPassword = smtpPassword ?: base.smtpPassword)
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        var done = false
        try {
            tmp.writeBytes(seal(json.encodeToString(State.serializer(), next).encodeToByteArray()))
            check(json.decodeFromString(State.serializer(), open(tmp.readBytes()).decodeToString()) == next) { "notify-secrets.bin : $UNREADABLE" }
            if (!tmp.renameTo(file)) {
                file.delete()
                check(tmp.renameTo(file)) { "notify-secrets.bin : $UNREADABLE" }
            }
            done = true
        } finally {
            if (!done) tmp.delete()
        }
        _state.value = next
    }

    companion object {
        const val FILE = "notify-secrets.bin"
        const val ALIAS = "partage-notify-secrets"
        private const val UNREADABLE = "scellé illisible (sealed file unreadable)"
    }
}
