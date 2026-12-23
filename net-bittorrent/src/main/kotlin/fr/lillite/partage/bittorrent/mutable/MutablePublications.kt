package fr.lillite.partage.bittorrent.mutable

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom

/**
 * LF-11: one link this phone publishes. [saltHex] tells it apart from the other links of the same
 * key; [torrentId] is the torrent it points to now. Nothing secret: the key itself stays sealed by the app.
 */
@Serializable
data class MutablePublication(
    val saltHex: String,
    val name: String,
    val torrentId: String,
    /** When it was last put in the DHT (BEP 44 items live about two hours: it is put again before). */
    val publishedAt: Long = 0,
    /** Why the last putting failed, shown on the page; empty when it went out. */
    val problem: String = "",
)

/** LF-11: the links this phone publishes, kept in « mutable-publies.json ». */
class MutablePublications(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = Any()
    private val state = MutableStateFlow(load())
    val list: StateFlow<List<MutablePublication>> = state.asStateFlow()

    private fun load(): List<MutablePublication> = runCatching {
        if (file.isFile) json.decodeFromString<List<MutablePublication>>(file.readText()) else emptyList()
    }.getOrDefault(emptyList())

    private fun save(list: List<MutablePublication>) {
        state.value = list
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(list))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    /** A new publication (its salt drawn here, 8 random bytes), or [saltHex]'s pointed at [torrentId]. */
    fun put(name: String, torrentId: String, saltHex: String? = null): MutablePublication = synchronized(lock) {
        val salt = saltHex ?: Bep44.hex(ByteArray(SALT_SIZE).also { SecureRandom().nextBytes(it) })
        val known = state.value.firstOrNull { it.saltHex == salt }
        val pub = (known ?: MutablePublication(salt, name, torrentId)).copy(name = name.ifBlank { known?.name.orEmpty() }, torrentId = torrentId)
        save(state.value.filterNot { it.saltHex == salt } + pub)
        pub
    }

    /** Noted after a putting: when it went out, or why not. */
    fun done(saltHex: String, problem: String) = synchronized(lock) {
        save(state.value.map { if (it.saltHex == saltHex) it.copy(publishedAt = if (problem.isEmpty()) clock() else it.publishedAt, problem = problem) else it })
    }

    /** Stops publishing [saltHex]: the DHT forgets it within about two hours. */
    fun remove(saltHex: String) = synchronized(lock) { save(state.value.filterNot { it.saltHex == saltHex }) }

    /** The publications to put again: never put, failed, or older than [everyMs]. */
    fun due(everyMs: Long): List<MutablePublication> {
        val now = clock()
        return state.value.filter { it.publishedAt == 0L || it.problem.isNotEmpty() || now - it.publishedAt >= everyMs }
    }

    companion object {
        const val SALT_SIZE = 8
    }
}
