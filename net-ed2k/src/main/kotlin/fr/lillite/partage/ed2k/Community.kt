package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.dkf.jed2k.ClientExtension
import org.dkf.jed2k.PeerConnection
import org.dkf.jed2k.Session
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.RawPacket
import java.io.File
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One friend (ED-66): found again by its user hash, or by its address until we know the hash. */
data class Friend(
    val name: String,
    val host: String,
    val port: Int,
    val userHash: String? = null,
    /** A slot always open for this friend, outside the queue (eMule's friend slot). */
    val friendSlot: Boolean = false,
    val lastSeen: Long = 0,
    val added: Long = 0,
) {
    val key: String get() = userHash ?: "$host:$port"
}

data class ChatMessage(val incoming: Boolean, val text: String, val time: Long)

/**
 * A message the filters held back: never thrown away in silence, kept in the Spam folder where
 * the user can read it, answer it, or say it is not spam (the sender is then trusted).
 */
data class SpamMessage(
    val key: String,
    val name: String,
    val host: String,
    val port: Int,
    val text: String,
    val time: Long,
    /** Why it was held, shown under the message. */
    val reason: String,
)

/** A conversation with one client (ED-67). */
data class Conversation(
    val key: String,
    val name: String,
    val host: String,
    val port: Int,
    val messages: List<ChatMessage> = emptyList(),
    val unread: Int = 0,
    /** A captcha this client asks us to solve before it shows our message (1-bit BMP). */
    val captcha: ByteArray? = null,
    /** Where our captcha answer stands, shown under the conversation. */
    val captchaNote: String? = null,
)

/** Files another client shows us (ED-66). */
data class RemoteFiles(val key: String, val name: String, val state: State, val files: List<RemoteFile> = emptyList()) {
    enum class State(val label: String) { ASKING("demande en cours"), DENIED("refusé par le client"), DONE("reçu"), FAILED("client injoignable") }
}

data class RemoteFile(val name: String, val size: Long, val md4: String)

/** A rating and comment another client gave a file we download (ED-68). */
data class FileComment(val client: String, val rating: Int, val comment: String, val time: Long)

/** Settings of the community features (Réglages › eMule › Communauté). */
data class CommunityConfig(
    /** Who may list our shared files: 0 nobody, 1 friends (default), 2 everybody. */
    val showShared: Int = 1,
    val messages: Boolean = true,
    /** Drop a stranger's first messages when they look like spam (links, keywords, floods). */
    val spamFilter: Boolean = true,
    val spamWords: List<String> = emptyList(),
    /** Messages from friends only. */
    val friendsOnly: Boolean = false,
    /** A stranger's first message is shown only once he typed back a captcha (eMule 0.49+). */
    val captcha: Boolean = true,
    /** Our directory profile opens our file list to other Partage P2P users. */
    val directoryOpen: Boolean = false,
    /** We are in the directory: other Partage P2P users may write to us even with "friends only". */
    val directoryMember: Boolean = false,
)

/**
 * The community side of eMule: friends (with their friend slot), messages between clients
 * with a spam filter, browsing the files a client shows, and the comments clients send with
 * the files we download. Packets the protocol library does not know arrive here.
 */
class Community(
    private val dataDir: File,
    private val shared: () -> List<SharedEntry>,
    private val session: () -> Session?,
    private val ourId: () -> Int,
    private val ourPort: () -> Int,
    private val now: () -> Long = System::currentTimeMillis,
) : ClientExtension {
    @Volatile var config = CommunityConfig()

    private val friendsFile = File(dataDir, "amis.txt")
    private val _friends = MutableStateFlow(loadFriends())
    val friends: StateFlow<List<Friend>> = _friends.asStateFlow()

    private val _chats = MutableStateFlow<List<Conversation>>(emptyList())
    val conversations: StateFlow<List<Conversation>> = _chats.asStateFlow()

    private val _browse = MutableStateFlow<RemoteFiles?>(null)
    /** The last shared-files listing asked for. */
    val browse: StateFlow<RemoteFiles?> = _browse.asStateFlow()

    private val comments = java.util.concurrent.ConcurrentHashMap<String, MutableMap<String, FileComment>>()

    /** Messages filtered as spam this session. */
    @Volatile var spamBlocked = 0
        private set

    private val spamFile = File(dataDir, "spam.tsv")
    private val _spam = MutableStateFlow(loadSpam())
    /** The Spam folder: held messages, newest first (kept between launches, 300 at most). */
    val spam: StateFlow<List<SpamMessage>> = _spam.asStateFlow()

    private val trustedFile = File(dataDir, "confiance.txt")
    /** Senders the user marked "not spam": no filter, no captcha, even with "friends only". */
    private val trusted: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply {
        runCatching { if (trustedFile.isFile) trustedFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it) } }
    }

    /** Called for each message that got through (notification by the app). */
    @Volatile var onMessage: (Conversation, String) -> Unit = { _, _ -> }

    /** Packets waiting for a connection to a client, by "ip:port" (session thread only). */
    private val pending = HashMap<String, MutableList<RawPacket>>()
    private val recent = HashMap<String, ArrayDeque<Long>>()

    /** Captchas we sent, by user hash: the text expected, the message held back, tries. */
    private class Challenge(var text: String, var held: String, var tries: Int)
    private val challenges = HashMap<String, Challenge>()
    /** Strangers who solved our captcha or got our notice (session only, like eMule). */
    private val passed = HashSet<String>()
    private val noticed = HashSet<String>()

    // ---- friends ----

    private fun loadFriends(): List<Friend> = runCatching {
        if (!friendsFile.isFile) return emptyList()
        friendsFile.readLines().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 3) return@mapNotNull null
            Friend(p[0], p[1], p[2].toIntOrNull() ?: return@mapNotNull null, p.getOrNull(3)?.ifBlank { null },
                p.getOrNull(4) == "1", p.getOrNull(5)?.toLongOrNull() ?: 0, p.getOrNull(6)?.toLongOrNull() ?: 0)
        }
    }.getOrElse { Journal.w(TAG, "amis.txt illisible : ${it.message}"); emptyList() }

    @Synchronized private fun saveFriends(list: List<Friend>) {
        _friends.value = list
        runCatching {
            friendsFile.parentFile?.mkdirs()
            val tmp = File(dataDir, "amis.txt.tmp")
            tmp.writeText(list.joinToString("") {
                listOf(it.name.replace('\t', ' '), it.host, it.port, it.userHash.orEmpty(), if (it.friendSlot) "1" else "0", it.lastSeen, it.added).joinToString("\t") + "\n"
            })
            if (!tmp.renameTo(friendsFile)) { friendsFile.delete(); tmp.renameTo(friendsFile) }
        }.onFailure { Journal.w(TAG, "Amis non enregistrés : ${it.message}") }
    }

    fun addFriend(name: String, host: String, port: Int, userHash: String? = null) {
        require(port in 1..65535) { "Port invalide" }
        val l = _friends.value
        if (l.any { (userHash != null && it.userHash == userHash) || (it.host == host && it.port == port) }) return
        saveFriends(l + Friend(name.ifBlank { "$host:$port" }.take(100), host.trim(), port, userHash, added = now()))
    }

    fun removeFriend(key: String) = saveFriends(_friends.value.filterNot { it.key == key })
    fun setFriendSlot(key: String, on: Boolean) = saveFriends(_friends.value.map { if (it.key == key) it.copy(friendSlot = on) else it })

    fun friendOf(userHash: String?, ip: String?, port: Int): Friend? =
        _friends.value.firstOrNull { (userHash != null && it.userHash == userHash) || (it.userHash == null && it.host == ip && it.port == port) }

    /** True when [userHash] is a friend with a friend slot (asked by the upload queue). */
    fun hasFriendSlot(userHash: String): Boolean = _friends.value.any { it.friendSlot && it.userHash == userHash }

    // ---- client events ----

    override fun onHelloDone(c: PeerConnection) {
        seen(c)
        val ip = c.socketAddress()?.address?.hostAddress
        // what we wanted to tell this client once connected
        val key = "${ip ?: return}:${c.getEndpoint().port}"
        pending.remove(key)?.forEach { c.send(it) }
    }

    /** A friend shows up: learn its user hash and nickname. */
    private fun seen(c: PeerConnection) {
        val u = user(c)
        val ip = c.socketAddress()?.address?.hostAddress
        val port = c.remotePoint().port
        friendOf(u, ip, port)?.let { f ->
            val name = c.remoteName()?.takeIf { it.isNotBlank() } ?: f.name
            if (f.userHash != u || f.name != name || now() - f.lastSeen > 60_000) {
                saveFriends(_friends.value.map { if (it === f) it.copy(userHash = u, name = name, lastSeen = now()) else it })
            }
        }
    }

    override fun onPacket(c: PeerConnection, protocol: Byte, opcode: Byte, payload: ByteArray) {
        runCatching {
            if (protocol == EDONKEY && (opcode == OP_MESSAGE || opcode == OP_ASKSHAREDFILES)) seen(c)
            when {
                protocol == EDONKEY && opcode == OP_MESSAGE -> onChat(c, payload)
                protocol == EDONKEY && opcode == OP_ASKSHAREDFILES -> answerShared(c)
                protocol == EDONKEY && opcode == OP_ASKSHAREDFILESANSWER -> onSharedList(c, payload)
                protocol == EDONKEY && opcode == OP_ASKSHAREDDENIEDANS -> _browse.update { b -> if (b?.state == RemoteFiles.State.ASKING) b.copy(state = RemoteFiles.State.DENIED) else b }
                protocol == EMULE && opcode == OP_FILEDESC -> onComment(c, payload)
                protocol == EMULE && opcode == OP_CHATCAPTCHAREQ -> onCaptchaRequest(c, payload)
                protocol == EMULE && opcode == OP_CHATCAPTCHARES -> onCaptchaResult(c, payload)
            }
        }.onFailure { Journal.debug(TAG) { "Paquet communautaire illisible (${opcode.toInt() and 0xFF}) : ${it.message}" } }
    }

    // ---- messages (ED-67) ----

    private fun onChat(c: PeerConnection, p: ByteArray) {
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        val len = b.short.toInt() and 0xFFFF
        val raw = String(p, 2, minOf(len, p.size - 2), Charsets.UTF_8).take(MAX_MESSAGE).trim()
        if (raw.isEmpty()) return
        val cfg = config
        val u = user(c)
        val ip = c.socketAddress()?.address?.hostAddress ?: "?"
        val friend = friendOf(u, ip, c.remotePoint().port)
        // A directory member may write to the other members: that is what the directory is for.
        val member = cfg.directoryMember && c.remote().named.containsKey(Ed2kLinks.TAG_VERSION)
        val name = c.remoteName()?.takeIf { it.isNotBlank() } ?: friend?.name ?: ip
        val port = c.remotePoint().port
        val trust = u in trusted
        if (!cfg.messages) { hold(u, name, ip, port, raw, "Messages coupés dans les réglages"); return }
        if (cfg.friendsOnly && friend == null && !member && !trust) { hold(u, name, ip, port, raw, "Pas un ami (réglage « amis seulement »)"); return }
        val known = _chats.value.firstOrNull { it.key == u }
        var text = raw
        if (friend == null && !trust && cfg.captcha && u !in passed && known?.messages?.none { !it.incoming } != false) {
            text = captchaGate(c, u, text, name, ip, port) ?: return
        }
        if (friend == null && !trust && cfg.spamFilter && isSpam(u, text, known, cfg)) {
            hold(u, name, ip, port, text, spamReason(text, cfg))
            Journal.i(TAG, "Message indésirable mis dans le dossier Spam : ${c.remoteName() ?: ip}")
            return
        }
        val msg = ChatMessage(true, text, now())
        var conv: Conversation? = null
        _chats.update { l ->
            val old = l.firstOrNull { it.key == u }
            val next = (old ?: Conversation(u, name, ip, port)).let { it.copy(name = name, messages = (it.messages + msg).takeLast(MAX_HISTORY), unread = it.unread + 1) }
            conv = next
            listOf(next) + l.filterNot { it.key == u }
        }
        conv?.let { onMessage(it, text) }
    }

    /**
     * eMule's captcha for a stranger's first message: held back while he gets a picture to
     * type back; the right answer releases it. A client without captchas gets eMule's notice
     * once. Returns the message to show, or null while it is held or refused.
     */
    private fun captchaGate(c: PeerConnection, u: String, text: String, name: String, ip: String, port: Int): String? {
        val ch = challenges[u]
        if (ch != null) {
            if (Captcha.solves(text, ch.text)) {
                challenges.remove(u); passed.add(u)
                c.send(RawPacket(EMULE, OP_CHATCAPTCHARES, byteArrayOf(0)))
                Journal.i(TAG, "Captcha résolu par ${c.remoteName() ?: u} : message montré")
                // What waited for the captcha leaves the Spam folder: it is shown in the conversation.
                _spam.update { l -> l.filterNot { it.key == u && it.reason == REASON_CAPTCHA_WAIT && it.text == ch.held } }
                saveSpam()
                return ch.held
            }
            challenges.remove(u)
            c.send(RawPacket(EMULE, OP_CHATCAPTCHARES, byteArrayOf(if (ch.tries < 3) 1 else 2)))
            hold(u, name, ip, port, text, "Mauvaise réponse au captcha")
            return null // its next message gets a new captcha, up to 3 in all (tries)
        }
        if (!c.remote().supportsCaptcha()) {
            if (noticed.add(u)) c.send(RawPacket(EDONKEY, OP_MESSAGE, message(CAPTCHA_NOTICE)))
            hold(u, name, ip, port, text, "Son logiciel ne sait pas répondre au captcha")
            return null
        }
        val n = tries[u] ?: 0
        if (n >= 3) { hold(u, name, ip, port, text, "Trois captchas ratés"); return null }
        if (tries.size > 2_000) tries.clear()
        val t = Captcha.newText()
        challenges[u] = Challenge(t, text, n + 1)
        tries[u] = n + 1
        if (challenges.size > 500) challenges.remove(challenges.keys.first())
        c.send(RawPacket(EMULE, OP_CHATCAPTCHAREQ, byteArrayOf(0) + Captcha.image(t)))
        hold(u, name, ip, port, text, REASON_CAPTCHA_WAIT)
        Journal.debug(TAG) { "Captcha envoyé à ${c.remoteName() ?: u}" }
        return null
    }
    private val tries = HashMap<String, Int>()

    /** The texts of the captchas waiting for an answer (tests). */
    internal fun captchaTexts(): List<String> = challenges.values.map { it.text }

    /** A captcha a client wants before it shows the message we sent it. */
    private fun onCaptchaRequest(c: PeerConnection, p: ByteArray) {
        val u = user(c)
        val conv = _chats.value.firstOrNull { it.key == u || (it.host == c.socketAddress()?.address?.hostAddress && it.port == c.remotePoint().port) }
        // only after we wrote to it ourselves, as eMule
        if (conv == null || conv.messages.none { !it.incoming } || p.isEmpty()) return
        if (p[0].toInt() != 0) { Journal.debug(TAG) { "Captcha avec étiquettes ignoré" }; return }
        val img = p.copyOfRange(1, p.size)
        if (!Captcha.acceptable(img)) { Journal.debug(TAG) { "Captcha refusé (taille ${img.size})" }; return }
        _chats.update { l -> l.map { if (it === conv) it.copy(key = u, captcha = img, captchaNote = "Recopie les caractères de l'image pour que ${it.name} voie ton message", unread = it.unread + 1) else it } }
        onMessage(_chats.value.first { it.key == u }, "Captcha à résoudre")
    }

    private fun onCaptchaResult(c: PeerConnection, p: ByteArray) {
        val u = user(c)
        val note = when (p.firstOrNull()?.toInt()) {
            0 -> "Captcha réussi : ton message est arrivé"
            1 -> "Réponse fausse : renvoie ton message pour avoir un nouveau captcha"
            else -> "Trop d'essais : ce client refuse tes messages pour cette session"
        }
        _chats.update { l -> l.map { if (it.key == u) it.copy(captcha = null, captchaNote = note) else it } }
    }

    /** Our answer to the captcha of conversation [key] (sent as a plain message, as eMule does). */
    fun answerCaptcha(key: String, answer: String) {
        val conv = _chats.value.firstOrNull { it.key == key } ?: return
        val a = answer.trim()
        if (a.isEmpty()) return
        _chats.update { l -> l.map { if (it.key == key) it.copy(captcha = null, captchaNote = "Réponse envoyée…") else it } }
        toClient(conv.host, conv.port, RawPacket(EDONKEY, OP_MESSAGE, message(a)))
    }

    private fun message(text: String): ByteArray {
        val body = text.toByteArray(Charsets.UTF_8)
        return buf(2 + body.size) { putShort(body.size.toShort()).put(body) }
    }

    /** A stranger's message we did not answer yet: links, banned words, or a flood. */
    private fun isSpam(u: String, text: String, known: Conversation?, cfg: CommunityConfig): Boolean {
        if (known?.messages?.any { !it.incoming } == true) return false // we talk with them
        val t = text.lowercase()
        if (LINK.containsMatchIn(t)) return true
        if ((SPAM_WORDS + cfg.spamWords.map { it.lowercase().trim() }).any { it.length >= 3 && t.contains(it) }) return true
        val q = recent.getOrPut(u) { ArrayDeque() }
        val time = now()
        q.addLast(time); while (q.isNotEmpty() && time - q.first() > 60_000) q.removeFirst()
        if (recent.size > 2_000) recent.clear()
        return q.size > 3
    }

    /** Sends [text] to a client; connects to it first when needed. */
    fun sendMessage(host: String, port: Int, name: String, text: String) {
        val body = text.trim().take(MAX_MESSAGE).toByteArray(Charsets.UTF_8)
        if (body.isEmpty()) return
        val packet = RawPacket(EDONKEY, OP_MESSAGE, buf(2 + body.size) { putShort(body.size.toShort()).put(body) })
        val key = userKey(host, port)
        _chats.update { l ->
            val old = l.firstOrNull { it.key == key || (it.host == host && it.port == port) }
            val next = (old ?: Conversation(key, name, host, port)).let { it.copy(messages = (it.messages + ChatMessage(false, text.trim(), now())).takeLast(MAX_HISTORY), unread = 0) }
            listOf(next) + l.filterNot { it === old }
        }
        toClient(host, port, packet)
    }

    fun markRead(key: String) = _chats.update { l -> l.map { if (it.key == key) it.copy(unread = 0) else it } }
    fun forget(key: String) = _chats.update { l -> l.filterNot { it.key == key } }

    // ---- Spam folder ----

    private fun hold(u: String, name: String, ip: String, port: Int, text: String, reason: String) {
        if (reason != REASON_CAPTCHA_WAIT) spamBlocked++
        _spam.update { l -> (listOf(SpamMessage(u, name, ip, port, text, now(), reason)) + l).take(MAX_SPAM) }
        saveSpam()
    }

    /** Why the spam filter held [text], in words. */
    private fun spamReason(text: String, cfg: CommunityConfig): String {
        val t = text.lowercase()
        if (LINK.containsMatchIn(t)) return "Contient un lien (inconnu à qui tu n'as pas répondu)"
        val word = (SPAM_WORDS + cfg.spamWords.map { it.lowercase().trim() }).firstOrNull { it.length >= 3 && t.contains(it) }
        if (word != null) return "Contient « $word »"
        return "Plus de 3 messages en une minute"
    }

    /** Moves the held messages of [key] into its conversation (oldest first). */
    private fun release(key: String): SpamMessage? {
        val held = _spam.value.filter { it.key == key }.sortedBy { it.time }
        if (held.isEmpty()) return null
        _spam.update { l -> l.filterNot { it.key == key } }
        saveSpam()
        val last = held.last()
        _chats.update { l ->
            val old = l.firstOrNull { it.key == key }
            val msgs = held.map { ChatMessage(true, it.text, it.time) }
            val next = (old ?: Conversation(key, last.name, last.host, last.port)).let { it.copy(messages = (it.messages + msgs).sortedBy { m -> m.time }.takeLast(MAX_HISTORY)) }
            listOf(next) + l.filterNot { it.key == key }
        }
        return last
    }

    /** "Not spam": the sender is trusted from now on and its messages join its conversation. */
    fun notSpam(key: String) {
        trusted.add(key)
        passed.add(key)
        runCatching { trustedFile.writeText(trusted.joinToString("\n", postfix = "\n")) }
        release(key)
    }

    /** Answers a held message: it joins the conversation, and our answer goes out. */
    fun replyToSpam(key: String, text: String) {
        val m = release(key) ?: return
        sendMessage(m.host, m.port, m.name, text)
    }

    fun deleteSpam(key: String, time: Long) { _spam.update { l -> l.filterNot { it.key == key && it.time == time } }; saveSpam() }
    fun clearSpam() { _spam.value = emptyList(); saveSpam() }
    fun isTrusted(key: String): Boolean = key in trusted

    private fun loadSpam(): List<SpamMessage> = runCatching {
        if (!spamFile.isFile) return@runCatching emptyList()
        spamFile.readLines().mapNotNull { l ->
            val p = l.split('\t')
            if (p.size < 7) return@mapNotNull null
            SpamMessage(p[0], unesc(p[1]), p[2], p[3].toIntOrNull() ?: return@mapNotNull null, unesc(p[4]), p[5].toLongOrNull() ?: 0, unesc(p[6]))
        }.take(MAX_SPAM)
    }.getOrDefault(emptyList())

    @Synchronized private fun saveSpam() {
        runCatching {
            val tmp = File(dataDir, "spam.tsv.tmp")
            tmp.writeText(_spam.value.joinToString("") { "${it.key}\t${esc(it.name)}\t${it.host}\t${it.port}\t${esc(it.text)}\t${it.time}\t${esc(it.reason)}\n" })
            if (!tmp.renameTo(spamFile)) { spamFile.delete(); tmp.renameTo(spamFile) }
        }
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "")
    private fun unesc(s: String): String {
        val b = StringBuilder(); var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) { b.append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; else -> s[i + 1] }); i += 2 } else { b.append(c); i++ }
        }
        return b.toString()
    }

    private fun userKey(host: String, port: Int) =
        _friends.value.firstOrNull { it.host == host && it.port == port }?.userHash
            ?: _chats.value.firstOrNull { it.host == host && it.port == port }?.key
            ?: "$host:$port"

    // ---- shared files (ED-66) ----

    /** Asks a client for the list of its shared files; the answer lands in [browse]. */
    fun askShared(host: String, port: Int, name: String) {
        _browse.value = RemoteFiles(userKey(host, port), name, RemoteFiles.State.ASKING)
        toClient(host, port, RawPacket(EDONKEY, OP_ASKSHAREDFILES, ByteArray(0)))
    }

    fun clearBrowse() { _browse.value = null }

    private fun onSharedList(c: PeerConnection, p: ByteArray) {
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        val n = b.int.coerceIn(0, MAX_LISTED)
        val out = ArrayList<RemoteFile>(n)
        repeat(n) {
            val e = org.dkf.jed2k.protocol.server.SharedFileEntry()
            e.get(b)
            val name = e.fileName ?: return@repeat
            out += RemoteFile(fr.lillite.partage.core.Links.safeName(name), e.fileSize, e.hash.getValue().joinToString("") { "%02x".format(it) })
        }
        _browse.value = RemoteFiles(user(c), c.remoteName() ?: _browse.value?.name ?: "?", RemoteFiles.State.DONE, out.sortedBy { it.name.lowercase() })
    }

    private fun answerShared(c: PeerConnection) {
        val u = user(c)
        val ip = c.socketAddress()?.address?.hostAddress
        val allowed = when (config.showShared) {
            2 -> true
            1 -> friendOf(u, ip, c.remotePoint().port) != null
            else -> false
        } || (config.directoryOpen && c.remote().named.containsKey(Ed2kLinks.TAG_VERSION))
        if (!allowed) { c.send(RawPacket(EDONKEY, OP_ASKSHAREDDENIEDANS, ByteArray(0))); return }
        val files = shared().take(MAX_LISTED)
        val parts = files.map { f ->
            val k = f.known
            val name = k.name.toByteArray(Charsets.UTF_8).let { if (it.size > 0xFFFF) it.copyOf(0xFFFF) else it }
            val large = k.size > 0xFFFFFFFFL
            val tagBytes = (1 + 2 + 1 + 2 + name.size) + (1 + 2 + 1 + 4) + if (large) (1 + 2 + 1 + 4) else 0
            buf(16 + 4 + 2 + 4 + tagBytes) {
                put(hexBytes(k.md4Hex)).putInt(ourId()).putShort(ourPort().toShort()).putInt(if (large) 3 else 2)
                put(TAGTYPE_STRING).putShort(1).put(FT_FILENAME).putShort(name.size.toShort()).put(name)
                put(TAGTYPE_UINT32).putShort(1).put(FT_FILESIZE).putInt((k.size and 0xFFFFFFFFL).toInt())
                if (large) put(TAGTYPE_UINT32).putShort(1).put(FT_FILESIZE_HI).putInt((k.size ushr 32).toInt())
            }
        }
        val body = ByteBuffer.allocate(4 + parts.sumOf { it.size }).order(ByteOrder.LITTLE_ENDIAN)
        body.putInt(parts.size); parts.forEach { body.put(it) }
        c.send(RawPacket(EDONKEY, OP_ASKSHAREDFILESANSWER, body.array()))
        Journal.i(TAG, "Liste de ${parts.size} fichier(s) partagé(s) envoyée à ${c.remoteName() ?: ip}")
    }

    // ---- comments (ED-68) ----

    private fun onComment(c: PeerConnection, p: ByteArray) {
        val t = c.downloadTransfer() ?: return
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        val rating = (b.get().toInt() and 0xFF).coerceIn(0, 5)
        val len = if (b.remaining() >= 4) b.int else 0
        val text = if (len > 0 && len <= b.remaining()) String(p, b.position(), minOf(len, MAX_COMMENT_BYTES), Charsets.UTF_8).trim() else ""
        if (rating == 0 && text.isEmpty()) return
        val md4 = t.hash.getValue().joinToString("") { "%02x".format(it) }
        val who = c.remoteName()?.takeIf { it.isNotBlank() } ?: c.socketAddress()?.address?.hostAddress ?: "?"
        val m = comments.getOrPut(md4) { java.util.concurrent.ConcurrentHashMap() }
        if (m.size < 200) m[user(c)] = FileComment(who, rating, KadNote.fixUtf8(text), now())
    }

    /** Ratings and comments received from the sources of a download. */
    fun commentsFor(md4Hex: String): List<FileComment> = comments[md4Hex.lowercase()]?.values?.sortedByDescending { it.time }.orEmpty()

    // ---- plumbing ----

    private fun toClient(host: String, port: Int, packet: RawPacket) {
        val s = session() ?: error("eMule n'est pas démarré")
        val addr = InetSocketAddress(host, port)
        val ip = addr.address?.hostAddress ?: error("Adresse introuvable : $host")
        s.post {
            val point = Endpoint.fromInet(addr)
            // already talking to it: send now (a second connection would not be opened)
            val live = s.findPeerConnection(point)?.takeIf { !it.isClosed && it.remote().handshake }
            if (live != null) { live.send(packet); return@post }
            pending.getOrPut("$ip:$port") { ArrayList() }.add(packet)
            if (pending.size > 50) pending.remove(pending.keys.first())
            s.connectForUpload(point)
        }
    }

    private fun user(c: PeerConnection) = c.remote().userHash.getValue().joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "eMule client"
        const val EDONKEY = 0xE3.toByte()
        const val EMULE = 0xC5.toByte()
        const val MAX_SPAM = 300
        const val REASON_CAPTCHA_WAIT = "En attente de sa réponse au captcha"
        const val OP_ASKSHAREDFILES = 0x4A.toByte()
        const val OP_ASKSHAREDFILESANSWER = 0x4B.toByte()
        const val OP_MESSAGE = 0x4E.toByte()
        const val OP_ASKSHAREDDENIEDANS = 0x61.toByte()
        const val OP_FILEDESC = 0x61.toByte()
        const val OP_CHATCAPTCHAREQ = 0xA5.toByte()
        const val OP_CHATCAPTCHARES = 0xA6.toByte()
        /** eMule's notice to a client without captchas (always in English, never shown as a chat). */
        const val CAPTCHA_NOTICE = "In order to avoid spam messages, this user requires you to solve a captcha before you can send a message to him. However your client does not supports captchas, so you will not be able to chat with this user."
        private const val TAGTYPE_STRING = 0x02.toByte()
        private const val TAGTYPE_UINT32 = 0x03.toByte()
        private const val FT_FILENAME = 0x01.toByte()
        private const val FT_FILESIZE = 0x02.toByte()
        private const val FT_FILESIZE_HI = 0x3A.toByte()
        const val MAX_MESSAGE = 450
        const val MAX_HISTORY = 200
        const val MAX_LISTED = 5_000
        const val MAX_COMMENT_BYTES = 512
        private val LINK = Regex("(https?://|www\\.|\\.(com|net|org|ru|cn|info|biz|xyz)\\b|ed2k://)")
        private val SPAM_WORDS = listOf("casino", "viagra", "crypto", "bitcoin", "porn", "xxx", "free download", "gagnez", "visit ")

        /** eMule's OP_FILEDESC body: rating, then the comment with a 32-bit length. */
        fun fileDesc(rating: Int, comment: String): ByteArray {
            val c = comment.toByteArray(Charsets.UTF_8).let { if (it.size > MAX_COMMENT_BYTES) it.copyOf(MAX_COMMENT_BYTES) else it }
            return buf(1 + 4 + c.size) { put(rating.coerceIn(0, 5).toByte()).putInt(c.size).put(c) }
        }

        private fun hexBytes(hex: String) = ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

        private fun buf(size: Int, f: ByteBuffer.() -> Unit): ByteArray =
            ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(f).array()
    }
}
