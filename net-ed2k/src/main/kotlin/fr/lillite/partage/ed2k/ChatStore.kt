package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.chat.AttachmentText
import fr.lillite.partage.core.chat.MessageState
import fr.lillite.partage.core.chat.TextEscape
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Conversations on disk (CF-1): nothing is lost when the app closes. One file, written a
 * second after the last change (a burst of messages is one write), atomically (temporary
 * file then rename). Captchas are not kept: they expire with the session.
 *
 * Lines: "C" key, name, host, port, unread, partage flag, room flag; then that conversation's
 * "M" lines: incoming, local time, id, state, sent at, attachments, sender, text, 1 when the app sent it by itself.
 */
class ChatStore(private val file: File) {
    private val exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ed2k-messages").apply { isDaemon = true } }
    private var pending: ScheduledFuture<*>? = null

    fun load(): List<Conversation> = runCatching {
        if (!file.isFile) return emptyList()
        // CF-80: sealed with the phone's key when the user keeps the private data encrypted
        val text = fr.lillite.partage.core.security.PrivateStore.readText(file) ?: return emptyList()
        val out = ArrayList<Conversation>()
        var cur: Conversation? = null
        val msgs = ArrayList<ChatMessage>()
        fun flush() { cur?.let { out += it.copy(messages = msgs.toList()) }; msgs.clear() }
        text.lineSequence().forEach { l ->
            val p = l.split('\t')
            when (p.firstOrNull()) {
                "C" -> {
                    flush()
                    cur = if (p.size < 6) null else Conversation(
                        key = p[1], name = TextEscape.unesc(p[2]), host = p[3], port = p[4].toIntOrNull() ?: 0,
                        unread = p[5].toIntOrNull() ?: 0, partage = p.getOrNull(6) == "1", room = p.getOrNull(7) == "1",
                    )
                }
                "M" -> if (cur != null && p.size >= 9) {
                    val time = p[2].toLongOrNull() ?: return@forEach
                    msgs += ChatMessage(
                        incoming = p[1] == "1", text = TextEscape.unesc(p[8]), time = time, id = p[3].toLongOrNull() ?: 0,
                        state = MessageState.of(p[4]), sentAt = p[5].toLongOrNull() ?: time, attachments = AttachmentText.decode(p[6]),
                        from = TextEscape.unesc(p[7]), auto = p.getOrNull(9) == "1",
                    )
                }
            }
        }
        flush()
        out
    }.getOrElse { Journal.w(TAG, "${file.name} illisible : ${it.message}"); emptyList() }

    /** Writes [list] a second from now (the last call wins). */
    @Synchronized fun saveSoon(list: () -> List<Conversation>) {
        pending?.cancel(false)
        pending = exec.schedule({ write(list()) }, 1, TimeUnit.SECONDS)
    }

    /** Writes now (the engine stops). */
    @Synchronized fun saveNow(list: List<Conversation>) { pending?.cancel(false); write(list) }

    private fun write(list: List<Conversation>) {
        runCatching {
            val w = StringBuilder()
            run {
                list.forEach { c ->
                    w.append("C\t").append(c.key).append('\t').append(TextEscape.esc(c.name)).append('\t').append(c.host).append('\t')
                        .append(c.port.toString()).append('\t').append(c.unread.toString()).append('\t').append(if (c.partage) "1" else "0")
                        .append('\t').append(if (c.room) "1" else "0").append('\n')
                    c.messages.forEach { m ->
                        w.append("M\t").append(if (m.incoming) "1" else "0").append('\t').append(m.time.toString()).append('\t').append(m.id.toString())
                            .append('\t').append(m.state.name).append('\t').append(m.sentAt.toString()).append('\t').append(AttachmentText.encode(m.attachments))
                            .append('\t').append(TextEscape.esc(m.from)).append('\t').append(TextEscape.esc(m.text)).append(if (m.auto) "\t1" else "").append('\n')
                    }
                }
            }
            fr.lillite.partage.core.security.PrivateStore.writeText(file, w.toString())
        }.onFailure { Journal.w(TAG, "Conversations non enregistrées : ${it.message}") }
    }

    private companion object { const val TAG = "eMule client" }
}

/** Files shared with some people only (attachments, files for friends): never published. */
class PrivateFiles(private val file: File) {
    /** md4 → allowed user hashes; [FRIENDS] allows every friend. */
    private val map = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    init {
        runCatching { if (file.isFile) map.putAll(parse(file.readText())) }
    }

    private fun parse(text: String): Map<String, Set<String>> = text.lines().map { it.split('\t') }
        .filter { it.size >= 2 && it[0].length == 32 }
        .associate { p -> p[0].lowercase() to p[1].split(',').filter { it.isNotBlank() }.toSet() }

    /** The marks of a backup join those of now, which win. */
    fun merge(text: String) {
        parse(text).forEach { (md4, users) -> map.putIfAbsent(md4, users) }
        save()
    }

    fun isPrivate(md4: String): Boolean = map.containsKey(md4.lowercase())
    fun allowed(md4: String): Set<String>? = map[md4.lowercase()]
    fun all(): Map<String, Set<String>> = HashMap(map)

    /** Is [userHash] named for at least one file? */
    fun names(userHash: String): Boolean = map.values.any { userHash in it }

    /** [md4] goes to [users] too (added to whoever already had it). */
    fun allow(md4: String, users: Collection<String>) {
        val k = md4.lowercase()
        map[k] = (map[k].orEmpty() + users).toSet()
        save()
    }

    fun setFriendsOnly(md4: String, on: Boolean) {
        val k = md4.lowercase()
        if (on) map[k] = map[k].orEmpty() + FRIENDS else map[k]?.let { val r = it - FRIENDS; if (r.isEmpty()) map.remove(k) else map[k] = r }
        save()
    }

    fun makePublic(md4: String) { map.remove(md4.lowercase()); save() }

    /** May [userHash] (null: unknown) get [md4]? Public files: always. */
    fun mayGet(md4: String, userHash: String?, isFriend: (String) -> Boolean): Boolean {
        val a = map[md4.lowercase()] ?: return true
        if (userHash == null) return false
        return userHash in a || (FRIENDS in a && isFriend(userHash))
    }

    @Synchronized private fun save() = runCatching {
        file.parentFile?.mkdirs()
        file.writeTextAtomically(map.entries.joinToString("") { "${it.key}\t${it.value.joinToString(",")}\n" })
    }

    companion object {
        const val FRIENDS = "amis"
        const val NAME = "fichiers-prives.tsv"
    }
}
