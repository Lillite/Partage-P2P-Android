package fr.lillite.partage.notify

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * LE-47, LE-49: the Telegram bot token and the mail application password, in one file sealed by
 * the Android Keystore ([seal], [open]), never in the settings file. Read back before it replaces
 * the previous file. An unreadable file (Keystore reset) leaves both empty: nothing is sent.
 */
class NotifySecrets(dir: File, private val seal: (ByteArray) -> ByteArray, private val open: (ByteArray) -> ByteArray) {
    @Serializable
    data class State(val telegramToken: String = "", val smtpPassword: String = "") {
        override fun toString(): String = "NotifySecrets.State(***)"
    }

    private val file = File(dir, FILE)
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(read())
    val state: StateFlow<State> = _state

    private fun read(): State = if (!file.isFile) State() else {
        runCatching { json.decodeFromString(State.serializer(), open(file.readBytes()).decodeToString()) }.getOrDefault(State())
    }

    /** null keeps the value already saved (a field left empty on the screen). */
    @Synchronized fun save(telegramToken: String? = null, smtpPassword: String? = null) {
        val next = _state.value.let { it.copy(telegramToken = telegramToken ?: it.telegramToken, smtpPassword = smtpPassword ?: it.smtpPassword) }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(seal(json.encodeToString(State.serializer(), next).encodeToByteArray()))
        check(json.decodeFromString(State.serializer(), open(tmp.readBytes()).decodeToString()) == next) { "secrets relus différents" }
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        _state.value = next
    }

    companion object {
        const val FILE = "notify-secrets.bin"
        const val ALIAS = "partage-notify-secrets"
    }
}
