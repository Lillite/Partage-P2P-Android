package fr.lillite.partage.search.media

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.security.SealedFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The keys of the media databases (« tmdb.key », « anidbudp.password »…), kept sealed in one file
 * (the Android Keystore seals it in the app); never in the settings, never in the logs.
 */
class MediaKeys(private val file: File) {
    private var seal: (ByteArray) -> ByteArray = { it }
    private var open: (ByteArray) -> ByteArray = { it }
    private val sealed = SealedFile(file, "Médias")
    private val _keys = MutableStateFlow<Map<String, String>>(emptyMap())
    val keys: StateFlow<Map<String, String>> = _keys.asStateFlow()

    fun init(seal: (ByteArray) -> ByteArray, open: (ByteArray) -> ByteArray) {
        this.seal = seal; this.open = open
        _keys.value = sealed.read(::decode).orEmpty()
    }

    private fun decode(raw: ByteArray): Map<String, String> = Json.decodeFromString(SER, String(open(raw), Charsets.UTF_8))

    operator fun get(key: String): String? = current()[key]?.takeIf { it.isNotBlank() }

    /** Every key, those a passing Keystore error hid at the start included, as soon as they can be read. */
    fun current(): Map<String, String> = synchronized(this) {
        merge(sealed.retrySometimes(::decode))
        _keys.value
    }

    /** Whether [missed], just read, was added to the keys (a key typed since then wins). */
    private fun merge(missed: Map<String, String>?): Boolean {
        if (missed != null) _keys.value = missed + _keys.value
        return missed != null
    }

    /** Blank removes the key. */
    fun set(key: String, value: String?) = synchronized(this) {
        merge(sealed.retry(::decode))
        fun change() { _keys.value = if (value.isNullOrBlank()) _keys.value - key else _keys.value + (key to value.trim()) }
        change()
        runCatching {
            sealed.replace({ merge(sealed.retry(::decode)).also { if (it) change() } }) { seal(Json.encodeToString(SER, _keys.value).toByteArray(Charsets.UTF_8)) }
        }.onFailure { Journal.w("Médias", "Clés non enregistrées : ${it.message}") }
    }

    private companion object {
        val SER = MapSerializer(String.serializer(), String.serializer())
    }
}
