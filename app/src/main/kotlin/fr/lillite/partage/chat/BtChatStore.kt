package fr.lillite.partage.chat

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.vuze.chat.ChatPayload
import fr.lillite.partage.bittorrent.vuze.chat.VuzeChat
import fr.lillite.partage.core.security.SealedFile
import fr.lillite.partage.ed2k.SecretSealer
import java.io.File

/**
 * LF-20: what the BiglyBT chat keeps between runs, in one file sealed by the phone's keystore:
 * each room's identity (its signing key, never shown), the nickname chosen in each room, the rooms
 * joined and the blocked authors. Nothing of it in the settings file. A file that no longer opens
 * (a new keystore key after a restore) starts again empty: new identities, nothing else lost.
 */
// one small accessor per kept list (rooms, nicknames, blocked authors), each read and written the same way
@Suppress("TooManyFunctions")
class BtChatStore(private val file: File, private val sealer: SecretSealer) : VuzeChat.Identities {
    private val ids = LinkedHashMap<String, ByteArray>()
    private val nicks = LinkedHashMap<String, String>()
    private val rooms = LinkedHashSet<String>()
    private val blocked = LinkedHashSet<String>()
    private var loaded = false
    private val sealed = SealedFile(file, "BitTorrent")

    /** Rooms whose identity was hidden by an error and is now known, but not given out yet. */
    private val recovered = HashSet<String>()

    @Synchronized override fun load(room: String): ByteArray? = state {
        recovered -= room
        ids[room]
    }

    /** Ignored while an older identity of [room], hidden by an error, waits for the next [load]: it never replaces it. */
    @Synchronized override fun save(room: String, identity: ByteArray) = change { if (room !in recovered) ids[room] = identity }

    /** The nickname used in [room] (its own: nothing links two rooms), empty: BiglyBT shows a name of its key. */
    @Synchronized fun nick(room: String): String = state { nicks[room].orEmpty() }

    @Synchronized fun setNick(room: String, nick: String) = change {
        val n = nick.trim().take(ChatPayload.MAX_NICK)
        if (n.isEmpty()) nicks.remove(room) else nicks[room] = n
    }

    /** The rooms joined, opened again at each start, in the order they were joined. */
    @Synchronized fun rooms(): List<String> = state { rooms.toList() }

    @Synchronized fun join(room: String) = change { rooms += room }

    /** Leaves [room]; its identity stays, so coming back is the same author. */
    @Synchronized fun leave(room: String) = change { rooms -= room }

    @Synchronized fun blocked(): Set<String> = state { blocked.toSet() }

    @Synchronized fun block(author: String) = change { blocked += author }

    @Synchronized fun unblock(author: String) = change { blocked -= author }

    private fun <T> state(get: () -> T): T {
        read()
        return get()
    }

    private fun change(edit: () -> Unit) {
        read()
        edit()
        // what was read again at the last moment gets the change too
        sealed.replace({ read().also { if (it) edit() } }) { sealer.seal(Bencode.encode(content())) }
    }

    /** Whether the file was read, at the first call or after an error. */
    private fun read(): Boolean {
        val first = !loaded
        loaded = true
        // a file that did not open is tried again each time, until something is written
        val m = (if (first) sealed.read(::map) else sealed.retry(::map)) ?: return false
        pairs(m["i"]).forEach { (k, v) ->
            ids[k.utf8()] = v
            if (!first) recovered += k.utf8()
        }
        pairs(m["n"]).forEach { (k, v) -> nicks.putIfAbsent(k.utf8(), v.utf8()) }
        (m["r"] as? List<*>)?.forEach { v -> if (v is ByteArray) rooms += v.utf8() }
        (m["b"] as? List<*>)?.forEach { v -> if (v is ByteArray) blocked += v.utf8() }
        return true
    }

    // room names are UTF-8: kept as [name, value] pairs, never as bencode keys (read back as ISO-8859-1)
    private fun pairs(v: Any?): List<Pair<ByteArray, ByteArray>> = (v as? List<*>).orEmpty().mapNotNull { e ->
        val l = e as? List<*>
        val k = l?.getOrNull(0) as? ByteArray
        val x = l?.getOrNull(1) as? ByteArray
        if (k != null && x != null) k to x else null
    }

    private fun ByteArray.utf8() = toString(Charsets.UTF_8)

    private fun map(raw: ByteArray): Map<*, *> = Bencode.decode(sealer.open(raw)) as Map<*, *>

    private fun content() = mapOf(
        "i" to ids.map { (k, v) -> listOf(k, v) },
        "n" to nicks.map { (k, v) -> listOf(k, v) },
        "r" to rooms.toList(),
        "b" to blocked.toList(),
    )
}
