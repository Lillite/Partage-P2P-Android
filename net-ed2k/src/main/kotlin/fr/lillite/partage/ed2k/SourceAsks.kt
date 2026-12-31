package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeBytesAtomically
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer

/**
 * TM-7: which file was asked of which server, and when: a server is never asked by UDP for the
 * sources of the same file twice within [AGAIN] (eMule's SERVERREASKTIME is about 13 min; asking
 * faster looks like flooding and gets banned), across restarts too ([file]).
 */
class SourceAsks(private val file: File?) {
    /** Server ("host:port") → first 8 bytes of the file's hash → when. */
    private val asked = HashMap<String, HashMap<Long, Long>>()

    /** Last packet to each server, and when it was last seen among our TCP servers (it has our files that way). */
    private val packetAt = HashMap<String, Long>()
    private val tcpAt = HashMap<String, Long>()
    private var dirty = false

    /** Another name of the same server (its address, once known): what was asked under one counts for both. */
    var alias: (server: String) -> String? = { null }

    private fun names(server: String) = setOfNotNull(server, alias(server))

    private fun key(hash: ByteArray) = ByteBuffer.wrap(hash).long

    @Synchronized
    fun load(now: Long) {
        val f = file?.takeIf { it.isFile && it.length() < MAX_BYTES } ?: return
        runCatching {
            DataInputStream(ByteArrayInputStream(f.readBytes())).use { d ->
                require(d.readInt() == MAGIC)
                repeat(d.readInt()) {
                    val m = HashMap<Long, Long>()
                    val id = d.readUTF()
                    repeat(d.readInt()) {
                        val k = d.readLong()
                        val at = d.readLong()
                        // a clock set back would silence the servers for long
                        if (at <= now && now - at < AGAIN) m[k] = at
                    }
                    if (m.isNotEmpty()) asked[id] = m
                }
            }
        }.onFailure { Journal.debug(TAG) { "Demandes de sources connues illisibles : ${it.message}" } }
    }

    fun save(now: Long) {
        val f = file ?: return
        val bytes = synchronized(this) {
            prune(now)
            if (!dirty) return
            dirty = false
            val out = ByteArrayOutputStream()
            DataOutputStream(out).use { d ->
                d.writeInt(MAGIC)
                d.writeInt(asked.size)
                for ((id, m) in asked) {
                    d.writeUTF(id)
                    d.writeInt(m.size)
                    for ((k, at) in m) {
                        d.writeLong(k)
                        d.writeLong(at)
                    }
                }
            }
            out.toByteArray()
        }
        if (bytes.size < MAX_BYTES) runCatching { f.writeBytesAtomically(bytes) }.onFailure { Journal.debug(TAG) { "Demandes de sources non enregistrées : ${it.message}" } }
    }

    private fun prune(now: Long) {
        asked.values.forEach { m -> if (m.values.removeIf { now - it >= AGAIN || it > now }) dirty = true }
        asked.values.removeIf { it.isEmpty() }
        packetAt.values.removeIf { now - it >= AGAIN || it > now }
        tcpAt.values.removeIf { now - it >= AGAIN || it > now }
    }

    @Synchronized
    fun loggedIn(server: String, now: Long) { names(server).forEach { tcpAt[it] = now } }

    /** May this server be asked for [hash] now? */
    @Synchronized
    fun due(server: String, hash: ByteArray, now: Long): Boolean = names(server).all { dueAs(it, hash, now) }

    private fun dueAs(server: String, hash: ByteArray, now: Long): Boolean {
        if (now - (tcpAt[server] ?: return dueUdp(server, hash, now)) < AGAIN) return false
        return dueUdp(server, hash, now)
    }

    private fun dueUdp(server: String, hash: ByteArray, now: Long): Boolean {
        val at = asked[server]?.get(key(hash)) ?: return true
        return now - at >= AGAIN || at > now
    }

    /** Time since the last source request to this server is long enough for the first round. */
    @Synchronized
    fun rested(server: String, now: Long): Boolean = names(server).all { n -> packetAt[n]?.let { now - it >= PACKET_GAP || it > now } ?: true }

    @Synchronized
    fun mark(server: String, hashes: List<ByteArray>, now: Long) {
        if (hashes.isEmpty()) return
        for (n in names(server)) {
            val m = asked.getOrPut(n) { HashMap() }
            hashes.forEach { m[key(it)] = now }
            packetAt[n] = now
        }
        dirty = true
    }

    companion object {
        private const val TAG = "eMule serveur"
        private const val MAGIC = 0x534B4131
        private const val MAX_BYTES = 4_000_000
        const val AGAIN = 14 * 60_000L

        /** First round: one packet to the same server in this time. */
        const val PACKET_GAP = 15_000L
    }
}

/**
 * TM-7: the first round of files just added, resumed, or found again at the start: every known
 * server is asked for them at once, [SERVERS] a second, instead of waiting for the usual round,
 * which takes 20 minutes. Bounded in time; the usual pace takes over.
 */
class FirstRound(private val asks: SourceAsks) {
    private var active = emptySet<String>()

    /** Files of the round, by hash (hex), and since when. */
    private val fresh = LinkedHashMap<String, Long>()
    private var next = 0

    class File(val id: String, val hash: ByteArray, val size: Long)

    val waiting: Int get() = fresh.size

    /**
     * Called every second with the files being downloaded: what to ask, and of which server.
     * [servers]: read only when a file waits; [perPacket]: files this server takes in one packet.
     */
    fun step(now: Long, files: List<File>, servers: () -> List<ServerEntry>, perPacket: (ServerEntry) -> Int): List<Pair<ServerEntry, List<File>>> {
        val ids = files.mapTo(HashSet()) { it.id }
        (ids - active).forEach { fresh[it] = now }
        active = ids
        fresh.entries.removeIf { it.key !in ids || now - it.value !in 0 until MAX_TIME }
        if (fresh.isEmpty()) return emptyList()
        val list = servers()
        val wanted = files.filter { it.id in fresh }
        val out = ArrayList<Pair<ServerEntry, List<File>>>()
        val left = HashSet<String>()
        val start = next
        for (i in list.indices) {
            val s = list[(start + i) % list.size]
            val due = wanted.filter { asks.due(s.id, it.hash, now) }
            if (due.isEmpty()) continue
            if (out.size < SERVERS && asks.rested(s.id, now)) {
                val some = due.take(perPacket(s))
                asks.mark(s.id, some.map { it.hash }, now)
                out += s to some
                due.drop(some.size).forEach { left += it.id }
                if (out.size == SERVERS) next = (start + i + 1) % list.size
            } else {
                due.forEach { left += it.id }
            }
        }
        // asked everywhere: the usual round takes them from now on
        if (list.isNotEmpty()) fresh.keys.retainAll(left)
        return out
    }

    companion object {
        const val SERVERS = 4
        const val MAX_TIME = 10 * 60_000L
    }
}
