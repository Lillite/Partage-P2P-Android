package fr.lillite.partage.irc

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.core.security.SealedFile
import fr.lillite.partage.ed2k.SecretSealer
import java.io.File

/**
 * LF-22: the IRC announce sources, in one file sealed by the phone's keystore: the definitions,
 * servers and filters, and with them the secrets (passkeys, NickServ and server passwords), so
 * none of it is in the settings file or in a backup in clear. A file that no longer opens (a new
 * keystore key after a restore) starts again empty; the sources are added again from their files.
 */
class IrcAnnounceStore(private val file: File, private val sealer: SecretSealer) {
    private val feeds = LinkedHashMap<String, IrcFeed>()
    private var loaded = false
    private val sealed = SealedFile(file, "IRC")

    @Synchronized fun feeds(): List<IrcFeed> {
        load()
        return feeds.values.toList()
    }

    @Synchronized fun feed(id: String): IrcFeed? {
        load()
        return feeds[id]
    }

    @Synchronized fun save(feed: IrcFeed) {
        load()
        val before = feeds.put(feed.id, feed)
        orUndo(feed.id, before) { write() }
    }

    @Synchronized fun remove(id: String) {
        load()
        val before = feeds.remove(id) ?: return
        orUndo(id, before) { write { feeds.remove(id) } }
    }

    /** A change that could not be written is undone: what the screen shows is what the next start will find. */
    private fun orUndo(id: String, before: IrcFeed?, write: () -> Unit) {
        runCatching(write).onFailure { if (before == null) feeds.remove(id) else feeds[id] = before }.getOrThrow()
    }

    /** Whether the file was read, at the first call or after an error. */
    private fun load(): Boolean {
        val first = !loaded
        loaded = true
        // a file that did not open is tried again each time, until something is written
        val list = (if (first) sealed.read(::list) else sealed.retry(::list)) ?: return false
        list.forEach { e -> runCatching { decode(e) }.getOrNull()?.let { feeds.putIfAbsent(it.id, it) } }
        return true
    }

    private fun list(raw: ByteArray): List<*> = Bencode.decode(sealer.open(raw)) as List<*>

    /** [again]: the change, for what is read again at the last moment. */
    private fun write(again: () -> Unit = {}) {
        sealed.replace({ load().also { if (it) again() } }) { sealer.seal(Bencode.encode(feeds.values.map(::encode))) }
    }

    companion object {
        private const val SEP = "\n"

        // UTF-8 everywhere: [name, value] pairs, never bencode keys (read back as ISO-8859-1)
        internal fun encode(f: IrcFeed): List<List<ByteArray>> {
            val m = linkedMapOf(
                "id" to f.id, "on" to f.enabled.toString(), "def" to f.definition, "host" to f.host, "port" to f.port.toString(),
                "tls" to f.tls.toString(), "nick" to f.nick, "ns" to f.nickServPassword, "sp" to f.serverPassword,
                "ch" to f.channels.joinToString(SEP), "an" to f.announcers.joinToString(SEP), "pf" to f.perform.joinToString(SEP),
                "match" to f.match, "except" to f.except, "cats" to f.categories, "min" to f.minSizeMb?.toString().orEmpty(),
                "max" to f.maxSizeMb?.toString().orEmpty(), "auto" to f.autoAdd.toString(), "paused" to f.startPaused.toString(),
                "cat" to f.category,
            )
            f.options.forEach { (k, v) -> m["o:$k"] = v }
            return m.map { (k, v) -> listOf(k.toByteArray(), v.toByteArray()) }
        }

        internal fun decode(e: Any?): IrcFeed? {
            val m = (e as? List<*>).orEmpty().mapNotNull { p ->
                val l = p as? List<*>
                val k = l?.getOrNull(0) as? ByteArray
                val v = l?.getOrNull(1) as? ByteArray
                if (k != null && v != null) k.toString(Charsets.UTF_8) to v.toString(Charsets.UTF_8) else null
            }.toMap()
            val id = m["id"]?.ifEmpty { null } ?: return null
            fun lines(k: String) = m[k].orEmpty().split(SEP).filter { it.isNotEmpty() }
            return IrcFeed(
                id = id,
                enabled = m["on"] == "true",
                definition = m["def"].orEmpty(),
                host = m["host"].orEmpty(),
                port = m["port"]?.toIntOrNull() ?: DEFAULT_PORT,
                tls = m["tls"] != "false",
                nick = m["nick"].orEmpty(),
                nickServPassword = m["ns"].orEmpty(),
                serverPassword = m["sp"].orEmpty(),
                channels = lines("ch"),
                announcers = lines("an"),
                perform = lines("pf"),
                options = m.filterKeys { it.startsWith("o:") }.mapKeys { it.key.removePrefix("o:") },
                match = m["match"].orEmpty(),
                except = m["except"].orEmpty(),
                categories = m["cats"].orEmpty(),
                minSizeMb = m["min"]?.toLongOrNull(),
                maxSizeMb = m["max"]?.toLongOrNull(),
                autoAdd = m["auto"] != "false",
                startPaused = m["paused"] == "true",
                category = m["cat"].orEmpty(),
            )
        }

        private const val DEFAULT_PORT = 6697
    }
}
