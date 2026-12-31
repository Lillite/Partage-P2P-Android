package fr.lillite.partage.core.chat

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.DamagedFiles
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File

/**
 * Messages waiting for their contact, kept on disk so that a restart loses nothing. Nothing is
 * thrown away while the contact may come back: the delay between two tries grows from
 * [FIRST_RETRY] to [MAX_RETRY], and an item gives up only after [giveUpAfter] (the caller marks
 * it FAILED, the user can send it again).
 */
class Outbox(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    data class Item(
        val id: Long,
        /** Conversation key (user hash, or "ip:port" for a client never identified). */
        val contact: String,
        val host: String,
        val port: Int,
        val text: String,
        val attachments: List<Attachment> = emptyList(),
        val room: String = "",
        val created: Long,
        val tries: Int = 0,
        val nextAt: Long = 0,
    )

    private val items = LinkedHashMap<Long, Item>()

    init { load() }

    @Synchronized fun add(i: Item) {
        items[i.id] = i
        if (items.size > MAX_ITEMS) items.remove(items.keys.first())
        save()
    }

    @Synchronized fun all(): List<Item> = items.values.toList()

    /** Items to try now. */
    @Synchronized fun due(): List<Item> { val t = now(); return items.values.filter { it.nextAt <= t } }

    /** Items for one contact (it just connected: everything goes now). */
    @Synchronized fun of(contact: String, host: String? = null, port: Int = 0): List<Item> =
        items.values.filter { it.contact == contact || (host != null && it.host == host && it.port == port) }

    /** A try that did not reach the contact: next one later. */
    @Synchronized fun tried(id: Long) {
        val i = items[id] ?: return
        val n = i.tries + 1
        val delay = (FIRST_RETRY shl minOf(n - 1, 10)).coerceAtMost(MAX_RETRY)
        items[id] = i.copy(tries = n, nextAt = now() + delay)
        save()
    }

    /** The contact moved: later tries go to its new address. */
    @Synchronized fun readdress(contact: String, host: String, port: Int) {
        var changed = false
        items.replaceAll { _, i -> if (i.contact == contact && (i.host != host || i.port != port)) { changed = true; i.copy(host = host, port = port, nextAt = 0) } else i }
        if (changed) save()
    }

    @Synchronized fun remove(id: Long): Item? = items.remove(id)?.also { save() }

    @Synchronized fun removeContact(contact: String) { if (items.values.removeIf { it.contact == contact }) save() }

    /** Items older than [giveUpAfter]: taken out and returned (marked FAILED by the caller). */
    @Synchronized fun expired(giveUpAfter: Long): List<Item> {
        val t = now()
        val gone = items.values.filter { t - it.created > giveUpAfter }
        if (gone.isNotEmpty()) { gone.forEach { items.remove(it.id) }; save() }
        return gone
    }

    private fun load() {
        runCatching {
            if (!file.isFile) return
            var read = 0
            val lines = file.readLines().filter { it.isNotBlank() }
            lines.forEach { l ->
                val p = l.split('\t')
                if (p.size < 9) return@forEach
                val i = Item(
                    id = p[0].toLongOrNull() ?: return@forEach, contact = p[1], host = p[2], port = p[3].toIntOrNull() ?: return@forEach,
                    text = TextEscape.unesc(p[4]), attachments = AttachmentText.decode(p[5]), room = TextEscape.unesc(p[6]),
                    created = p[7].toLongOrNull() ?: 0, tries = p[8].toIntOrNull() ?: 0, nextAt = 0,
                )
                items[i.id] = i
                read++
            }
            if (read < lines.size) DamagedFiles.copy(file)
        }.onFailure { Journal.w(TAG, "${file.name} illisible : ${it.message}") }
    }

    private fun save() {
        runCatching {
            file.writeTextAtomically(items.values.joinToString("") {
                listOf(it.id, it.contact, it.host, it.port, TextEscape.esc(it.text), AttachmentText.encode(it.attachments), TextEscape.esc(it.room), it.created, it.tries).joinToString("\t") + "\n"
            })
        }.onFailure { Journal.w(TAG, "${file.name} non enregistré : ${it.message}") }
    }

    companion object {
        const val FIRST_RETRY = 60_000L
        const val MAX_RETRY = 30 * 60_000L
        const val MAX_ITEMS = 2_000
        private const val TAG = "Messages"
    }
}

/** Tab-separated files: tabs, new lines and backslashes escaped. */
object TextEscape {
    fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "")
    fun unesc(s: String): String {
        val b = StringBuilder(); var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) { b.append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; else -> s[i + 1] }); i += 2 } else { b.append(c); i++ }
        }
        return b.toString()
    }
}

/**
 * Attachments in one tab-separated field: "hash|size|mime|name" joined by "/" (names escaped). The
 * type holds a "/" of its own (image/png): only the one after a name separates two attachments.
 */
object AttachmentText {
    private val ONE = Regex("""(?:^|/)([^|/]*)\|(\d+)\|([^|]*)\|([^|/]*)(?=/|$)""")

    fun encode(l: List<Attachment>): String = l.joinToString("/") { "${it.hash}|${it.size}|${it.mime}|${enc(it.name)}" }
    fun decode(s: String): List<Attachment> = ONE.findAll(s).mapNotNull { m ->
        val (hash, size, mime, name) = m.destructured
        runCatching { Attachment(dec(name), size.toLong(), hash, mime) }.getOrNull()
    }.toList()

    // The overloads taking a Charset only exist from Android 13.
    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = java.net.URLDecoder.decode(s, "UTF-8")
}
