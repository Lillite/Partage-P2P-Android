package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.dkf.jed2k.ClientExtension
import org.dkf.jed2k.PeerConnection
import java.io.File

/** Clients of one software family, and the data exchanged with them. */
data class SoftwareTraffic(val software: String, val clients: Int, val uploaded: Long, val downloaded: Long)

/** A client met this session (eMule's "Clients connus" list). */
data class MetClient(
    /** User hash in hex, or "ip:port" for a client that never told it. */
    val key: String,
    val name: String,
    val software: String?,
    val host: String,
    val port: Int,
    val firstSeen: Long,
    val lastSeen: Long,
    /** Name of the file we were downloading from it, if any. */
    val downloadFile: String? = null,
    val connected: Boolean = false,
    /** Hello exchanges this session. */
    val visits: Int = 1,
)

/**
 * Every client met this session, and the private notes we keep on some of them (lot 1 of the
 * mods inventory: eMule's client list plus the notes of the "client notes" mods).
 *
 * The list lives in memory only, like eMule's. It keeps at most [MAX] clients: beyond that the
 * oldest disconnected ones go, so that a long session cannot fill the phone's memory. Notes are
 * kept in notes-clients.tsv ("key\tnote"), and a note keeps its client in the list across restarts.
 */
@Suppress("TooManyFunctions") // one list, its notes and the callbacks that feed it
class MetClients(dataDir: File, private val now: () -> Long = System::currentTimeMillis) : ClientExtension {
    private val notesFile = File(dataDir, "notes-clients.tsv")
    private val map = LinkedHashMap<String, MetClient>()
    private val _clients = MutableStateFlow<List<MetClient>>(emptyList())
    val clients: StateFlow<List<MetClient>> = _clients.asStateFlow()
    private val _notes = MutableStateFlow(loadNotes())
    val notes: StateFlow<Map<String, String>> = _notes.asStateFlow()
    @Volatile private var lastPublish = 0L
    @Volatile private var dirty = false

    override fun onHelloDone(c: PeerConnection) {
        runCatching {
            val ip = c.socketAddress()?.address?.hostAddress ?: return
            val hash = c.userHash()?.let { h -> h.getValue().joinToString("") { "%02x".format(it) } }
            val port = c.remotePoint().port.takeIf { it > 0 } ?: c.getEndpoint().port
            val key = hash ?: "$ip:$port"
            val t = now()
            synchronized(map) {
                val old = map.remove(key)
                map[key] = MetClient(
                    key = key,
                    name = c.remoteName()?.takeIf { it.isNotBlank() } ?: old?.name ?: "",
                    software = c.software() ?: old?.software,
                    host = ip, port = port,
                    firstSeen = old?.firstSeen ?: t, lastSeen = t,
                    downloadFile = c.downloadTransfer()?.let { tr -> runCatching { tr.getFile()?.name }.getOrNull() } ?: old?.downloadFile,
                    connected = true,
                    visits = (old?.visits ?: 0) + 1,
                )
                trim()
            }
            publish()
        }.onFailure { Journal.debug(TAG) { "Client non noté : ${it.message}" } }
    }

    override fun onDisconnect(c: PeerConnection) {
        val ip = c.socketAddress()?.address?.hostAddress ?: return
        val hash = c.userHash()?.let { h -> h.getValue().joinToString("") { "%02x".format(it) } }
        synchronized(map) {
            val key = hash ?: map.values.firstOrNull { it.host == ip && it.connected }?.key ?: return
            val old = map[key] ?: return
            if (old.connected) map[key] = old.copy(connected = false, lastSeen = now())
        }
        publish()
    }

    /** Saves a private note ([text] blank removes it). Notes never leave the phone. */
    fun setNote(key: String, text: String) {
        val clean = text.replace('\t', ' ').replace('\n', ' ').trim().take(MAX_NOTE)
        _notes.value = if (clean.isEmpty()) _notes.value - key else _notes.value + (key to clean)
        saveNotes()
    }

    fun noteFor(userHash: String?, host: String?, port: Int): String? =
        (userHash?.let { _notes.value[it] }) ?: host?.let { _notes.value["$it:$port"] }

    fun find(userHash: String?, host: String?, port: Int): MetClient? = synchronized(map) {
        userHash?.let { map[it] } ?: map.values.firstOrNull { it.host == host && it.port == port }
    }

    fun clear() {
        synchronized(map) { map.entries.removeAll { !it.value.connected } }
        publish(force = true)
    }

    /** Drops the oldest disconnected clients beyond [MAX] (a client with a note stays). */
    private fun trim() {
        if (map.size <= MAX) return
        val it = map.entries.iterator()
        while (map.size > MAX && it.hasNext()) {
            val e = it.next()
            if (!e.value.connected && e.key !in _notes.value) it.remove()
        }
    }

    /** At most twice a second: hundreds of connections a minute must not redraw the screen each time. */
    private fun publish(force: Boolean = false) {
        val t = now()
        if (!force && t - lastPublish < 500) { dirty = true; return }
        lastPublish = t
        dirty = false
        _clients.value = synchronized(map) { map.values.reversed() }
    }

    /** Called each second by the engine: shows what [publish] held back. */
    fun tick() { if (dirty) publish(force = true) }

    /** A backup was put back. */
    fun reloadNotes() { _notes.value = loadNotes() }

    private fun loadNotes(): Map<String, String> = runCatching {
        if (!notesFile.exists()) emptyMap() else notesFile.readLines().mapNotNull { l ->
            val i = l.indexOf('\t')
            if (i <= 0) null else l.substring(0, i) to l.substring(i + 1)
        }.toMap()
    }.getOrElse { emptyMap() }

    private fun saveNotes() = runCatching {
        notesFile.writeTextAtomically(_notes.value.entries.joinToString("") { "${it.key}\t${it.value}\n" })
    }.onFailure { Journal.w(TAG, "Notes des clients non enregistrées : ${it.message}") }

    companion object {
        const val MAX = 3000
        const val MAX_NOTE = 500
        private const val TAG = "eMule client"
    }
}
