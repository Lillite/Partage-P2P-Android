package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.chat.Attachment
import fr.lillite.partage.core.chat.ChatCodec
import fr.lillite.partage.core.chat.MessageIds
import fr.lillite.partage.core.chat.MessageState
import fr.lillite.partage.core.chat.Outbox
import fr.lillite.partage.core.chat.SpamLearner
import fr.lillite.partage.core.chat.SpamTraps
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Msg
import fr.lillite.partage.core.i18n.Texts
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
    /** Group chosen by the user (CF-23), empty: none. */
    val group: String = "",
    /** Shown first (CF-23). */
    val favorite: Boolean = false,
    /** Our own name for this friend (CF-23), empty: its nickname. */
    val alias: String = "",
    /** A notification when this friend connects (CF-21). */
    val notifyOnline: Boolean = false,
    /** Its shared files are asked again now and then, new ones are announced (CF-22). */
    val watchFiles: Boolean = false,
) {
    val key: String get() = userHash ?: "$host:$port"
    /** The name to show: ours, or its nickname. */
    val shown: String get() = alias.ifBlank { name }
    /** Seen in the last [ONLINE_WINDOW] (CF-20). */
    fun online(now: Long): Boolean = lastSeen > 0 && now - lastSeen < ONLINE_WINDOW

    companion object { const val ONLINE_WINDOW = 15 * 60_000L }
}

/**
 * One message. [time] is when it was written (ours) or arrived (theirs); [sentAt] is the
 * sender's own clock (the "heure d'envoi" shown under a message from another Partage P2P).
 * [id] is 0 for a message of a plain eMule client (no receipts possible).
 */
data class ChatMessage(
    val incoming: Boolean,
    val text: String,
    val time: Long,
    val id: Long = 0,
    /** Ours: QUEUED → SENT → RECEIVED → READ (or FAILED). Theirs: RECEIVED, then READ once we read it. */
    val state: MessageState = if (incoming) MessageState.RECEIVED else MessageState.SENT,
    val attachments: List<Attachment> = emptyList(),
    val sentAt: Long = time,
    /** Who wrote it, in a room (several senders). */
    val from: String = "",
    /** Sent by the app itself (away answer): it does not mean the user knows that person (ED-94). */
    val auto: Boolean = false,
)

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
    /** The key its writer proved to own, empty when none (ED-94). */
    val writerKey: String = "",
)

/** A conversation with one client (ED-67), or a room of the directory (CF-30). */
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
    /** The other side is Partage P2P: receipts, attachments, send time. */
    val partage: Boolean = false,
    /** A room of the directory ([key] = "salon:" + its name). */
    val room: Boolean = false,
) {
    /** The user wrote to that person: an answer the app sent by itself does not count (ED-94). */
    val answered: Boolean get() = messages.any { !it.incoming && !it.auto }
}

/** Files another client shows us (ED-66). */
data class RemoteFiles(
    val key: String,
    val name: String,
    val state: State,
    val files: List<RemoteFile> = emptyList(),
    /** Where a request in progress is (VF-14). */
    val phase: Phase = Phase.CONNECTING,
    /** When the request started, for the time shown while it waits (VF-14). */
    val askedAt: Long = 0,
    /** When the list shown was received (VF-13: a list kept in memory shows its age). */
    val receivedAt: Long = 0,
    /** Why the request failed (VF-4 to VF-7), or why the list is partial (VF-8). */
    val reason: String? = null,
    /** The list shown comes from memory while a fresh one is asked (VF-13). */
    val refreshing: Boolean = false,
    /** Entries of the answer that could not be read (VF-8). */
    val unreadable: Int = 0,
    /** Where the request went, to ask again (VF-15). */
    val host: String = "",
    val port: Int = 0,
    /** The client could not be reached (refused, silent, low ID): screens test this, never [reason], which is translated (CF-62). */
    val unreachable: Boolean = false,
) {
    enum class State(private val labelKey: String) {
        ASKING("ed2k.remoteFiles.asking"), DENIED("ed2k.remoteFiles.denied"), DONE("ed2k.remoteFiles.done"), FAILED("ed2k.remoteFiles.failed"),
        ;

        val label: String get() = Texts.get(labelKey)
    }

    enum class Phase(private val labelKey: String) {
        CONNECTING("ed2k.remoteFiles.connecting"), ASKED("ed2k.remoteFiles.asked"),
        ;

        val label: String get() = Texts.get(labelKey)
    }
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
    /** Tell another Partage P2P when we read its messages (CF-3). Received is always told. */
    val readReceipts: Boolean = true,
    /** The filter learns from "spam" / "not spam" (CF-12). */
    val learning: Boolean = true,
    /** Disguised letters, short links, waves of the same text… (CF-13). */
    val traps: Boolean = true,
    /** Days a held message stays in the Spam folder (CF-16), 0: kept until deleted. */
    val spamDays: Int = 30,
    /** Users reported by several directory members are held at their first message (CF-19). */
    val sharedSpamList: Boolean = false,
    /** Automatic answer while away (CF-10), sent at most once every 12 h to each person. */
    val away: Boolean = false,
    val awayText: String = "",
    /** Attachments from friends and trusted senders download on their own. */
    val autoAttachments: Boolean = true,
    /** Friends are tried now and then to know who is online (CF-20). */
    val probeFriends: Boolean = true,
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

    private val store = ChatStore(File(dataDir, "conversations.tsv"))
    private val _chats = MutableStateFlow(store.load())
    val conversations: StateFlow<List<Conversation>> = _chats.asStateFlow()

    private val _browse = MutableStateFlow<RemoteFiles?>(null)
    /** The last shared-files listing asked for. */
    val browse: StateFlow<RemoteFiles?> = _browse.asStateFlow()

    private val comments = java.util.concurrent.ConcurrentHashMap<String, MutableMap<String, FileComment>>()

    /** Messages filtered as spam this session (counted from several connection threads). */
    private val blockedCount = java.util.concurrent.atomic.AtomicInteger()
    val spamBlocked: Int get() = blockedCount.get()

    private val spamFile = File(dataDir, "spam.tsv")
    private val _spam = MutableStateFlow(loadSpam())
    /** The Spam folder: held messages, newest first (kept between launches, 300 at most). */
    val spam: StateFlow<List<SpamMessage>> = _spam.asStateFlow()

    private val trustedFile = File(dataDir, "confiance.txt")
    /** Senders the user marked "not spam": no filter, no captcha, even with "friends only". */
    private val trusted: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply {
        runCatching { if (trustedFile.isFile) trustedFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it) } }
    }
    private val _trustedList = MutableStateFlow(trusted.toSet())
    /** The trusted senders, for the screen that edits the lists (CF-15). */
    val trustedList: StateFlow<Set<String>> = _trustedList.asStateFlow()

    private val blockedFile = File(dataDir, "bloques.txt")
    private val _blocked = MutableStateFlow(readSet(blockedFile))
    /** Blocked senders (CF-8): their messages go to the Spam folder; file exchanges go on. */
    val blocked: StateFlow<Set<String>> = _blocked.asStateFlow()

    /** Files shared with some people only: attachments, files for friends (CF-25). */
    val privateFiles = PrivateFiles(File(dataDir, PrivateFiles.NAME))

    private val outbox = Outbox(File(dataDir, "envois.tsv"), now)

    /** The check of who the other side really is, set by the engine (ED-94). */
    @Volatile var identity: Ed2kIdentity? = null
    /** Where we know each contact (ED-94). */
    val contacts = KnownContacts({ _friends.value }, { _chats.value }, { outbox.all() }, { members() }, { u -> privateFiles.names(u) })

    /** The real address of a client, null when unknown: our own links (IPv6, NAT traversal) show ours. Set by the engine. */
    @Volatile var addressOf: (PeerConnection) -> java.net.InetAddress? = { it.socketAddress()?.address }
    private fun ipOf(c: PeerConnection): String? = addressOf(c)?.hostAddress

    private fun settled(c: PeerConnection, action: () -> Unit) = identity?.whenSettled(c, action) ?: action()
    private fun proven(c: PeerConnection): Boolean? = identity.let { if (it == null) true else it.proven(c) }
    private fun certain(u: String): Boolean = identity.let { it == null || it.keys?.has(u) == true }
    private fun doubtful(c: PeerConnection): Boolean = identity?.doubtful(c) == true

    /** Who may get our files with a limited audience, for the uploads (ED-94). */
    fun uploadGate() = UploadGate(
        access = { c, md4 ->
            when {
                !privateFiles.isPrivate(md4) -> true
                !privateFiles.mayGet(md4, user(c), ::isFriend) -> false
                else -> proven(c)
            }
        },
        byUser = { u, md4 -> privateFiles.mayGet(md4, u, ::isFriend) },
        restricted = privateFiles::isPrivate,
        later = { c, again -> settled(c) { if (!c.isClosed) again() } },
    )
    private val learner = SpamLearner(File(dataDir, "filtre-appris.tsv"))
    private val waves = SpamTraps.Waves(now)

    private val statsFile = File(dataDir, "spam-stats.tsv")
    private val _spamStats = MutableStateFlow(loadStats())
    /** Held messages by reason, and the user's corrections (CF-18), all time. */
    val spamStats: StateFlow<Map<String, Int>> = _spamStats.asStateFlow()

    /** Users reported by several directory members (CF-19), set by the engine. */
    @Volatile var reportedByMembers: Set<String> = emptySet()
    /** Directory members, set by the engine: rooms and new addresses of contacts. */
    @Volatile var members: () -> List<DirectoryEntry> = { emptyList() }
    /** Rooms we joined (CF-30), set by the engine from the directory settings. */
    @Volatile var rooms: Set<String> = emptySet()

    /** Called for each message that got through (notification by the app). */
    @Volatile var onMessage: (Conversation, String) -> Unit = { _, _ -> }
    /** A friend with [Friend.notifyOnline] just connected (CF-21). */
    @Volatile var onFriendOnline: (Friend) -> Unit = {}
    /** A watched friend shares new files (CF-22). */
    @Volatile var onFriendFiles: (Friend, List<RemoteFile>) -> Unit = { _, _ -> }
    /** An attachment to fetch (CF-26 and messages): the engine starts the download. */
    @Volatile var onAttachment: (conversation: Conversation, attachment: Attachment, auto: Boolean) -> Unit = { _, _, _ -> }

    /** Packets waiting for a connection to a client, by "ip:port" (session thread only). */
    private val pending = HashMap<String, MutableList<RawPacket>>()
    /** The same packets, by the client's user hash: sent if it connects to us from elsewhere (VF-11). */
    private val pendingByUser = HashMap<String, MutableList<RawPacket>>()
    /** Outbox messages waiting for a connection, by "ip:port" (session thread only). */
    private val pendingIds = HashMap<String, MutableSet<Long>>()
    /**
     * Messages written to another Partage P2P and not yet acknowledged, with the connection
     * they went on (session thread only). They stay in the outbox until its receipt: if that
     * connection closes first, they go back to « en attente » and are sent again (#109).
     * Read by [tick] on the engine thread too.
     */
    private val inFlight = java.util.concurrent.ConcurrentHashMap<Long, Pair<PeerConnection, Long>>()

    /** On its way on an open connection, for less than a retry delay: no second copy yet (#109). */
    private fun onItsWay(id: Long): Boolean =
        inFlight[id]?.let { (c, at) -> !c.isClosed && now() - at < fr.lillite.partage.core.chat.Outbox.FIRST_RETRY } == true
    private val recent = HashMap<String, ArrayDeque<Long>>()
    /** Partage P2P clients seen this session (their Hello carries our version tag). */
    private val partageUsers = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val awayAnswered = HashMap<String, Long>()
    /** Silent list requests of watched friends, by user key. */
    private val watchAsked = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val watchFile = File(dataDir, "fichiers-amis.tsv")
    private val watched: MutableMap<String, Set<String>> = loadWatched()

    /** Captchas we sent, by user hash: the text expected, the message held back, tries. */
    private class Challenge(var text: String, var held: String, var tries: Int, var id: Long = 0, var sentAt: Long = 0, var attachments: List<Attachment> = emptyList())
    private val challenges = HashMap<String, Challenge>()
    /** Strangers who solved our captcha or got our notice (session only, like eMule). */
    private val passed = HashSet<String>()
    private val noticed = HashSet<String>()

    init {
        // Messages that were on their way when the app stopped: the outbox tries them again.
        val waiting = outbox.all().map { it.id }.toSet()
        if (_chats.value.any { c -> c.messages.any { !it.incoming && it.state == MessageState.QUEUED && it.id !in waiting } }) {
            _chats.update { l -> l.map { c -> c.copy(messages = c.messages.map { if (!it.incoming && it.state == MessageState.QUEUED && it.id !in waiting) it.copy(state = MessageState.FAILED) else it }) } }
        }
        // sent but never acknowledged before the stop: waiting again, the outbox sends it once more (#109)
        fun unacked(m: ChatMessage) = !m.incoming && m.state == MessageState.SENT && m.id in waiting
        if (_chats.value.any { c -> !c.room && c.messages.any(::unacked) }) {
            _chats.update { l -> l.map { c -> if (c.room) c else c.copy(messages = c.messages.map { if (unacked(it)) it.copy(state = MessageState.QUEUED) else it }) } }
        }
    }

    // ---- friends ----

    /** A backup was put back: its friends, not those of before. */
    @Synchronized fun reloadFriends() { _friends.value = loadFriends() }

    private fun loadFriends(): List<Friend> = runCatching {
        if (!friendsFile.isFile) return emptyList()
        fr.lillite.partage.core.security.PrivateStore.readLines(friendsFile).mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 3) return@mapNotNull null
            Friend(p[0], p[1], p[2].toIntOrNull() ?: return@mapNotNull null, p.getOrNull(3)?.ifBlank { null },
                p.getOrNull(4) == "1", p.getOrNull(5)?.toLongOrNull() ?: 0, p.getOrNull(6)?.toLongOrNull() ?: 0,
                group = p.getOrNull(7).orEmpty(), favorite = p.getOrNull(8) == "1", alias = p.getOrNull(9).orEmpty(),
                notifyOnline = p.getOrNull(10) == "1", watchFiles = p.getOrNull(11) == "1")
        }
    }.getOrElse { Journal.w(TAG, "amis.txt illisible : ${it.message}"); emptyList() }

    /**
     * The list is changed and written under the lock: a friend met on the network (the session's thread) and one
     * added or edited on the screen at the same moment are both kept.
     */
    @Synchronized private fun changeFriends(change: (List<Friend>) -> List<Friend>) {
        val before = _friends.value
        val list = change(before)
        if (list === before) return
        _friends.value = list
        runCatching {
            fr.lillite.partage.core.security.PrivateStore.writeText(friendsFile, list.joinToString("") {
                listOf(it.name.replace('\t', ' '), it.host, it.port, it.userHash.orEmpty(), if (it.friendSlot) "1" else "0", it.lastSeen, it.added,
                    it.group.replace('\t', ' '), if (it.favorite) "1" else "0", it.alias.replace('\t', ' '), if (it.notifyOnline) "1" else "0", if (it.watchFiles) "1" else "0",
                ).joinToString("\t") + "\n"
            })
        }.onFailure { Journal.w(TAG, "Amis non enregistrés : ${it.message}") }
    }

    fun addFriend(name: String, host: String, port: Int, userHash: String? = null) {
        require(port in 1..65535) { "Port invalide" }
        // a friend made of the person who wrote to us keeps the key it wrote with
        if (userHash != null) {
            val wrote = _chats.value.any { c -> c.key == userHash && c.host == host && c.messages.any { it.incoming } }
            if (wrote) identity?.keys?.answered(userHash) else identity?.keys?.forget(userHash, all = false)
        }
        changeFriends { l ->
            val known = l.any { (userHash != null && it.userHash == userHash) || (it.host == host && it.port == port) }
            if (known) l else l + Friend(name.ifBlank { "$host:$port" }.take(100), host.trim(), port, userHash, added = now())
        }
    }

    fun removeFriend(key: String) {
        val hash = _friends.value.firstOrNull { it.key == key }?.userHash
        changeFriends { l -> l.filterNot { it.key == key } }
        if (hash != null && _chats.value.none { it.key == hash }) identity?.keys?.forget(hash, all = true)
    }
    fun setFriendSlot(key: String, on: Boolean) = changeFriends { l -> l.map { if (it.key == key) it.copy(friendSlot = on) else it } }

    /** Group, favourite, our name for it, alerts (CF-21 to CF-23). */
    fun editFriend(key: String, f: (Friend) -> Friend) = changeFriends { l ->
        l.map {
            if (it.key == key) f(it).copy(name = it.name, host = it.host, port = it.port, userHash = it.userHash).let { n -> n.copy(group = n.group.take(40), alias = n.alias.take(60)) } else it
        }
    }

    fun friendOf(userHash: String?, ip: String?, port: Int): Friend? =
        _friends.value.firstOrNull { (userHash != null && it.userHash == userHash) || (it.userHash == null && it.host == ip && it.port == port) }

    /** True when [userHash] is a friend with a friend slot (asked by the upload queue). */
    fun hasFriendSlot(userHash: String): Boolean = _friends.value.any { it.friendSlot && it.userHash == userHash }

    fun isFriend(userHash: String): Boolean = _friends.value.any { it.userHash == userHash }

    // ---- client events ----

    override fun onHelloDone(c: PeerConnection) {
        val u = user(c)
        if (Ed2kLinks.isPartage(c)) partageUsers.add(u)
        val ip = c.socketAddress()?.address?.hostAddress
        // what we wanted to tell this client once connected
        val key = "${ip ?: return}:${c.getEndpoint().port}"
        // Partage-only frames (chat, receipts) never reach a plain eMule, whatever a directory entry claimed;
        // what waited for this user hash goes too, each packet once (VF-11)
        flushPending(c, key, u)
        settled(c) { if (!c.isClosed) deliverWaiting(c, key) }
    }

    /**
     * Messages waiting for this client: by address, and by user hash wherever it connects from
     * now, once it has proven it is that user (ED-94).
     */
    private fun deliverWaiting(c: PeerConnection, key: String) {
        val u = user(c)
        val proven = proven(c) == true
        val ids = pendingIds.remove(key).orEmpty() + if (proven) outbox.of(u).map { it.id } else emptyList()
        ids.forEach { id -> outbox.all().firstOrNull { it.id == id && mayDeliver(c, it) }?.let { deliver(c, it) } }
        // read receipts we owe it
        if (proven && partage(c)) (readsWaiting.remove(u).orEmpty() + owedReads(u)).distinct().takeLast(200).takeIf { it.isNotEmpty() }?.let { c.send(chat(ChatCodec.receipt(ChatCodec.KIND_READ, it))) }
        seen(c)
    }

    /** A message for a user goes to that user only; one written to an address, to who answers there. */
    private fun mayDeliver(c: PeerConnection, i: Outbox.Item): Boolean =
        if (isUserHash(i.contact)) i.contact == user(c) && proven(c) == true
        else contacts.same(i.host, ipOf(c))

    /** Sends what waited for this client, by address and by user hash, each packet once (VF-11). */
    private fun flushPending(c: PeerConnection, key: String, u: String) {
        val byAddress = pending.remove(key).orEmpty()
        val byUser = pendingByUser.remove(u).orEmpty()
        val out = java.util.IdentityHashMap<RawPacket, Boolean>()
        (byAddress + byUser).forEach { out[it] = true }
        if (byUser.isNotEmpty()) pending.values.forEach { l -> l.removeAll { it in out } }
        if (byAddress.isNotEmpty()) pendingByUser.values.forEach { l -> l.removeAll { it in out } }
        out.keys.forEach {
            if (mayReceive(c, it)) {
                // a list asked for on this connection may be up to 2 MB, a stray one may not (VF-1)
                if (isListRequest(it)) c.expectingList = true
                c.send(it)
                if (isListRequest(it)) listAsked(c)
            } else {
                Journal.debug(TAG) { "Message Partage P2P non envoyé : ce client n'est pas Partage P2P" }
            }
        }
    }

    /** A friend shows up: learn its user hash and nickname. */
    private fun seen(c: PeerConnection) {
        if (doubtful(c)) return
        val u = user(c)
        val ip = ipOf(c)
        val port = c.remotePoint().port
        friendOf(u, ip, port)?.takeUnless { identity?.unsure(c) == true }?.let { f ->
            val name = c.remoteName()?.takeIf { it.isNotBlank() } ?: f.name
            val t = now()
            if (f.userHash != u || f.name != name || t - f.lastSeen > 60_000) {
                val wasOnline = f.online(t)
                changeFriends { l -> l.map { if (it.key == f.key) it.copy(userHash = u, name = name, lastSeen = t) else it } }
                if (!wasOnline && f.notifyOnline) runCatching { onFriendOnline(f.copy(userHash = u, name = name, lastSeen = t)) }
            }
        }
        // a contact we write to may have moved: later tries go to where it is now
        // a link gives no address to dial
        if (ip != null && ip == c.socketAddress()?.address?.hostAddress && proven(c) == true) moved(u, ip, port)
    }

    /** [u] is now at this address: what waits for it, and its conversation, follow. */
    private fun moved(u: String, ip: String, port: Int) {
        outbox.readdress(u, ip, port)
        // an address nobody confirmed (the directory's) is good for a try, never kept as the contact's own
        if (!certain(u)) return
        if (_chats.value.none { it.key == u && (it.host != ip || it.port != port) }) return
        _chats.update { l -> l.map { if (it.key == u) it.copy(host = ip, port = port) else it } }
        saveChats()
    }

    override fun onPacket(c: PeerConnection, protocol: Byte, opcode: Byte, payload: ByteArray) {
        runCatching {
            if (protocol == EDONKEY && (opcode == OP_MESSAGE || opcode == OP_ASKSHAREDFILES)) seen(c)
            when {
                protocol == EDONKEY && opcode == OP_MESSAGE -> settled(c) { onChat(c, payload) }
                protocol == EDONKEY && opcode == OP_ASKSHAREDFILES -> settled(c) { if (!c.isClosed) answerShared(c) }
                protocol == EDONKEY && opcode == OP_ASKSHAREDFILESANSWER -> onSharedList(c, payload)
                protocol == EDONKEY && opcode == OP_ASKSHAREDDENIEDANS -> onSharedDenied(c)
                protocol == EMULE && opcode == OP_FILEDESC -> onComment(c, payload)
                protocol == EMULE && opcode == OP_CHATCAPTCHAREQ -> onCaptchaRequest(c, payload)
                protocol == EMULE && opcode == OP_CHATCAPTCHARES -> onCaptchaResult(c, payload)
                protocol == EMULE && opcode == OP_PPCHAT -> if (partage(c)) settled(c) { onPartageChat(c, payload) }
            }
        }.onFailure { Journal.debug(TAG) { "Paquet communautaire illisible (${opcode.toInt() and 0xFF}) : ${it.message}" } }
    }

    // ---- messages (ED-67) ----

    private fun onChat(c: PeerConnection, p: ByteArray) {
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        val len = b.short.toInt() and 0xFFFF
        val raw = String(p, 2, minOf(len, p.size - 2), Charsets.UTF_8).take(MAX_MESSAGE).trim()
        if (raw.isEmpty()) return
        incoming(c, raw, 0, now(), emptyList())
    }

    /** A message between two Partage P2P (CF-3): id, send time, attachments, receipts, rooms. */
    private fun onPartageChat(c: PeerConnection, p: ByteArray) {
        val f = ChatCodec.decode(p) ?: return
        when (f.kind) {
            ChatCodec.KIND_MESSAGE -> {
                // received, whatever the filters do with it: the sender stops retrying
                c.send(chat(ChatCodec.receipt(ChatCodec.KIND_RECEIVED, listOf(f.id))))
                val text = f.text.take(ChatCodec.MAX_TEXT_BYTES).trim()
                if (text.isEmpty() && f.attachments.isEmpty()) return
                if (f.room.isNotEmpty()) onRoomMessage(c, f.room, f.id, f.sentAt, text, f.attachments)
                else incoming(c, text, f.id, f.sentAt, f.attachments)
            }
            ChatCodec.KIND_RECEIVED -> advance(user(c), f.ids, MessageState.RECEIVED)
            ChatCodec.KIND_READ -> advance(user(c), f.ids, MessageState.READ)
        }
    }

    /** The filters, then the conversation: every incoming message goes this way. */
    private fun incoming(c: PeerConnection, raw: String, id: Long, sentAt: Long, attachments: List<Attachment>) {
        val cfg = config
        val u = user(c)
        val ip = ipOf(c) ?: "?"
        // somebody who only names a friend, or a person we answered, is a stranger (ED-94)
        val doubtful = doubtful(c)
        val friend = friendOf(u, ip, c.remotePoint().port).takeUnless { doubtful }
        // A directory member may write to the other members: that is what the directory is for.
        val member = cfg.directoryMember && Ed2kLinks.isPartage(c)
        val name = c.remoteName()?.takeIf { it.isNotBlank() } ?: friend?.name ?: ip
        val port = c.remotePoint().port
        // a message we already have (sent again because our receipt got lost)
        if (id != 0L && _chats.value.any { cv -> cv.key == u && cv.messages.any { it.id == id && it.incoming } }) return
        val shown = raw + attachmentNote(attachments)
        // Blocked comes first: even a trusted sender or a friend, since the user chose it.
        if (u in _blocked.value || "$ip:$port" in _blocked.value) { holdFrom(c, name, ip, port, shown, REASON_BLOCKED); return }
        val trust = u in trusted && !doubtful
        if (!cfg.messages) { holdFrom(c, name, ip, port, shown, "Messages coupés dans les réglages"); return }
        if (cfg.friendsOnly && friend == null && !member && !trust) { holdFrom(c, name, ip, port, shown, "Pas un ami (réglage « amis seulement »)"); return }
        val known = _chats.value.firstOrNull { it.key == u }.takeUnless { doubtful }
        var text = raw
        var mid = id; var at = sentAt; var atts = attachments
        val answered = known?.answered == true || (u in passed && !doubtful)
        val stranger = friend == null && !trust
        if (stranger && cfg.captcha && !answered) {
            val got = captchaGate(c, u, text, name, ip, port, id, sentAt, attachments) ?: return
            text = got.held; mid = got.id; at = got.sentAt; atts = got.attachments
        }
        if (stranger) {
            val reason = filterReason(u, name, text, known, cfg)
            if (reason != null) {
                holdFrom(c, name, ip, port, text + attachmentNote(atts), reason)
                Journal.i(TAG, "Message indésirable mis dans le dossier Spam : ${Journal.hidden(c.remoteName() ?: ip)}")
                return
            }
        }
        val msg = ChatMessage(true, text, now(), id = mid, sentAt = if (mid != 0L) at else now(), attachments = atts)
        var conv: Conversation? = null
        _chats.update { l ->
            val old = l.firstOrNull { it.key == u }
            // a link may give no address, or one we cannot dial: the last good one stays
            val dialled = '.' in ip
            val next = (old ?: Conversation(u, name, if (dialled) ip else "?", port)).let {
                val follow = !doubtful && dialled && (it.host == ip || certain(u) || !it.answered)
                val moved = if (follow) it.copy(name = name, host = ip, port = port) else it
                moved.copy(partage = it.partage || partage(c), messages = (it.messages + msg).takeLast(MAX_HISTORY), unread = it.unread + 1)
            }
            conv = next
            listOf(next) + l.filterNot { it.key == u }
        }
        if (!doubtful) identity?.provedKey(c)?.let { identity?.keys?.heard(u, it) }
        saveChats()
        conv?.let { cv ->
            onMessage(cv, text.ifEmpty { atts.joinToString { it.name } })
            atts.forEach { a -> onAttachment(cv, a, cfg.autoAttachments && (friend != null || trust) && proven(c) == true) }
            answerAway(cv, friend != null || trust)
        }
    }

    /** Every reason to hold a stranger's message, in the order a person would think of them. */
    private fun filterReason(u: String, name: String, text: String, known: Conversation?, cfg: CommunityConfig): String? {
        if (cfg.sharedSpamList && u in reportedByMembers) return "Signalé comme spammeur par plusieurs membres de l'annuaire"
        if (!cfg.spamFilter) return null
        if (known?.answered == true) return null // we talk with them
        if (cfg.traps) {
            SpamTraps.disguised(text)?.let { return it }
            SpamTraps.shortLink(text)?.let { return it }
            SpamTraps.rawAddress(text)?.let { return it }
            waves.check(u, name, text)?.let { return it }
        }
        if (isSpam(u, text, known, cfg)) return spamReason(text, cfg)
        if (cfg.learning) learner.score(text)?.takeIf { it >= SpamLearner.THRESHOLD }?.let { return "Le filtre appris le juge indésirable (${(it * 100).toInt()} %)" }
        return null
    }

    private fun attachmentNote(a: List<Attachment>) = if (a.isEmpty()) "" else "\n[pièces jointes : " + a.joinToString { "${it.name} (${fr.lillite.partage.core.Format.size(it.size)})" } + "]"

    /** The away answer (CF-10): once every 12 h to each person, never to a held message. */
    private fun answerAway(c: Conversation, close: Boolean) {
        val cfg = config
        if (!cfg.away || cfg.awayText.isBlank() || c.room) return
        val t = now()
        val last = awayAnswered[c.key] ?: 0
        if (t - last < 12 * 3600_000L) return
        awayAnswered[c.key] = t
        if (awayAnswered.size > 1_000) awayAnswered.clear()
        Journal.debug(TAG) { "Réponse d'absence envoyée à ${Journal.hidden(c.name)} (${if (close) "proche" else "inconnu"})" }
        sendMessage(c.host, c.port, c.name, cfg.awayText.trim(), c.key, auto = true)
    }

    /**
     * eMule's captcha for a stranger's first message: held back while he gets a picture to
     * type back; the right answer releases it. A client without captchas gets eMule's notice
     * once. Returns the message to show, or null while it is held or refused.
     */
    private fun captchaGate(c: PeerConnection, u: String, text: String, name: String, ip: String, port: Int, id: Long, sentAt: Long, atts: List<Attachment>): Challenge? {
        val ch = challenges[u]
        if (ch != null) {
            if (Captcha.solves(text, ch.text)) {
                challenges.remove(u); passed.add(u)
                c.send(RawPacket(EMULE, OP_CHATCAPTCHARES, byteArrayOf(0)))
                Journal.i(TAG, "Captcha résolu par ${Journal.hidden(c.remoteName() ?: u)} : message montré")
                // What waited for the captcha leaves the Spam folder: it is shown in the conversation.
                _spam.update { l -> l.filterNot { it.key == u && it.reason == REASON_CAPTCHA_WAIT && it.text.startsWith(ch.held) } }
                saveSpam()
                return ch
            }
            challenges.remove(u)
            c.send(RawPacket(EMULE, OP_CHATCAPTCHARES, byteArrayOf(if (ch.tries < 3) 1 else 2)))
            holdFrom(c, name, ip, port, text, "Mauvaise réponse au captcha")
            return null // its next message gets a new captcha, up to 3 in all (tries)
        }
        if (!c.remote().supportsCaptcha()) {
            if (noticed.add(u)) c.send(RawPacket(EDONKEY, OP_MESSAGE, message(CAPTCHA_NOTICE)))
            holdFrom(c, name, ip, port, text + attachmentNote(atts), "Son logiciel ne sait pas répondre au captcha")
            return null
        }
        val n = tries[u] ?: 0
        if (n >= 3) { holdFrom(c, name, ip, port, text + attachmentNote(atts), "Trois captchas ratés"); return null }
        if (tries.size > 2_000) tries.clear()
        val t = Captcha.newText()
        challenges[u] = Challenge(t, text, n + 1, id, sentAt, atts)
        tries[u] = n + 1
        if (challenges.size > 500) challenges.remove(challenges.keys.first())
        c.send(RawPacket(EMULE, OP_CHATCAPTCHAREQ, byteArrayOf(0) + Captcha.image(t)))
        holdFrom(c, name, ip, port, text + attachmentNote(atts), REASON_CAPTCHA_WAIT)
        Journal.debug(TAG) { "Captcha envoyé à ${Journal.hidden(c.remoteName() ?: u)}" }
        return null
    }
    private val tries = HashMap<String, Int>()

    /** The texts of the captchas waiting for an answer (tests). */
    internal fun captchaTexts(): List<String> = challenges.values.map { it.text }

    /** A captcha a client wants before it shows the message we sent it. */
    private fun onCaptchaRequest(c: PeerConnection, p: ByteArray) {
        val u = user(c)
        val conv = _chats.value.firstOrNull { it.key == u || (it.host == ipOf(c) && it.port == c.remotePoint().port) }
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
        if (known?.answered == true) return false // we talk with them
        val t = if (cfg.traps) SpamTraps.fold(text) else text.lowercase()
        if (LINK.containsMatchIn(t)) return true
        if (SdcDlp.isSpam(text)) return true // known leecher-mod adverts (SDC lists)
        if ((SPAM_WORDS + cfg.spamWords.map { it.lowercase().trim() }).any { it.length >= 3 && t.contains(it) }) return true
        val q = recent.getOrPut(u) { ArrayDeque() }
        val time = now()
        q.addLast(time); while (q.isNotEmpty() && time - q.first() > 60_000) q.removeFirst()
        if (recent.size > 2_000) recent.clear()
        return q.size > 3
    }

    /** Sends [text] to a client; connects to it first when needed. */
    fun sendMessage(host: String, port: Int, name: String, text: String, to: String? = null, auto: Boolean = false) = send(host, port, name, text, emptyList(), to, auto)

    /**
     * Sends a message with its attachments (already hashed and shared with this contact by the
     * engine). It goes through the outbox: written on disk first, then tried until the contact
     * is there (CF-4). [to]: the conversation, when known: two contacts may show the same address.
     * Returns the message id.
     */
    fun send(host: String, port: Int, name: String, text: String, attachments: List<Attachment>, to: String? = null, auto: Boolean = false): Long {
        val body = text.trim().take(if (attachments.isEmpty()) MAX_MESSAGE else ChatCodec.MAX_TEXT_BYTES)
        if (body.isEmpty() && attachments.isEmpty()) return 0
        val key = to?.takeIf(::isUserHash) ?: userKey(host, port)
        if (!auto) answering(key, host, port)
        val id = MessageIds.next()
        val t = now()
        _chats.update { l ->
            val old = l.firstOrNull { it.key == key } ?: l.firstOrNull { !isUserHash(it.key) && it.host == host && it.port == port }
            val next = (old ?: Conversation(key, name, host, port)).let {
                it.copy(host = host, port = port, messages = (it.messages + ChatMessage(false, body, t, id = id, state = MessageState.QUEUED, attachments = attachments, auto = auto)).takeLast(MAX_HISTORY), unread = 0)
            }
            listOf(next) + l.filterNot { it === old }
        }
        saveChats()
        val item = Outbox.Item(id, key, host, port, body, attachments, created = t)
        outbox.add(item)
        attempt(item)
        return id
    }

    /** The user answers the person who wrote; writing to that user elsewhere is another matter (ED-94). */
    private fun answering(key: String, host: String, port: Int) {
        val keys = identity?.keys ?: return
        val here = _chats.value.firstOrNull { it.key == key && it.host == host && it.port == port }
        if (here == null) keys.forget(key, all = false) else if (here.messages.any { it.incoming }) keys.answered(key)
    }

    /** Sends again a message that failed (CF-3). */
    fun resend(key: String, id: Long) {
        val c = _chats.value.firstOrNull { it.key == key } ?: return
        val m = c.messages.firstOrNull { it.id == id && !it.incoming } ?: return
        setState(key, listOf(id), MessageState.QUEUED, force = true)
        val item = Outbox.Item(id, key, c.host, c.port, m.text, m.attachments, room = if (c.room) c.key.removePrefix(ROOM) else "", created = now())
        outbox.add(item)
        if (c.room) roomAttempt(item) else attempt(item)
    }

    /** One try to deliver [i]: now if connected, else at its next connection. */
    private fun attempt(i: Outbox.Item) {
        val s = session() ?: return
        val addr = runCatching { InetSocketAddress(i.host, i.port) }.getOrNull()?.takeIf { it.address is java.net.Inet4Address }
        if (addr != null) contacts.remember(i.host, addr.address)
        val hash = i.contact.takeIf(::isUserHash)?.let { runCatching { org.dkf.jed2k.protocol.Hash.fromString(it.uppercase()) }.getOrNull() }
        s.post {
            val point = addr?.let { Endpoint.fromInet(it) }
            val live = hash?.let { s.findLivePeer(null, it) }?.takeIf { proven(it) == true }
                ?: point?.let { s.findPeerConnection(it) }?.takeIf { !it.isClosed && it.remote().handshake }
            if (live != null) {
                settled(live) { if (!live.isClosed && mayDeliver(live, i)) deliver(live, i) }
            } else if (point != null) {
                pendingIds.getOrPut("${addr.address.hostAddress}:${i.port}") { HashSet() }.add(i.id)
                if (pendingIds.size > 200) pendingIds.remove(pendingIds.keys.first())
                s.connectForUpload(point)
            }
        }
    }

    /** Writes [i] on [c]: our private message to another Partage P2P, eMule's message otherwise. */
    private fun deliver(c: PeerConnection, i: Outbox.Item) {
        // a Partage P2P acknowledges each message: it stays in the outbox until then (#109)
        val acked = partage(c) && i.room.isEmpty()
        if (acked) {
            if (outbox.all().none { it.id == i.id }) return // acknowledged meanwhile
            if (onItsWay(i.id)) return // already on its way on an open connection
            inFlight[i.id] = c to now()
        } else if (outbox.remove(i.id) == null) {
            return // already gone (sent by another path)
        }
        // whoever gets the message may fetch its attachments (private files)
        if (i.attachments.isNotEmpty()) user(c).let { u -> i.attachments.forEach { privateFiles.allow(it.hash, listOf(u)) } }
        if (partage(c)) {
            c.send(chat(ChatCodec.message(i.id, i.created, i.text, i.attachments, i.room)))
        } else {
            // a plain eMule client: attachments become ed2k links it can open
            val links = i.attachments.joinToString("") { "\n" + fr.lillite.partage.core.Links.ed2kLink(it.name, it.size, it.hash) }
            c.send(RawPacket(EDONKEY, OP_MESSAGE, message((i.text + links).take(MAX_MESSAGE * 4))))
        }
        if (i.room.isEmpty()) setState(i.contact, listOf(i.id), MessageState.SENT)
        else setState(ROOM + i.room, listOf(i.id), MessageState.SENT)
        if (partage(c)) _chats.update { l -> l.map { if (it.key == i.contact && !it.partage) it.copy(partage = true) else it } }
    }

    /** Receipts from the other side: states only move forward. */
    private fun advance(u: String, ids: List<Long>, to: MessageState) {
        if (ids.isEmpty()) return
        // its receipt also proves it has the message: no more tries
        ids.forEach { outbox.remove(it); inFlight.remove(it) }
        _chats.update { l -> l.map { c -> if (c.messages.none { !it.incoming && it.id in ids }) c else c.copy(messages = c.messages.map { m -> if (!m.incoming && m.id in ids && m.state.before(to)) m.copy(state = to) else m }) } }
        saveChats()
        Journal.debug(TAG) { "${ids.size} message(s) ${to.label} chez $u" }
    }

    private fun setState(key: String, ids: List<Long>, to: MessageState, force: Boolean = false) {
        _chats.update { l -> l.map { c -> if (c.key != key) c else c.copy(messages = c.messages.map { m -> if (!m.incoming && m.id in ids && (force || m.state.before(to) || m.state == MessageState.QUEUED)) m.copy(state = to) else m }) } }
        saveChats()
    }

    /** Incoming messages read but not yet told to the sender. */
    private fun owedReads(u: String): List<Long> {
        if (!config.readReceipts) return emptyList()
        val c = _chats.value.firstOrNull { it.key == u && !it.room } ?: return emptyList()
        if (c.unread > 0) return emptyList()
        return c.messages.filter { it.incoming && it.id != 0L && it.state == MessageState.RECEIVED }.map { it.id }.takeLast(200)
    }

    fun markRead(key: String) {
        val c = _chats.value.firstOrNull { it.key == key } ?: return
        val unreadIds = if (config.readReceipts && c.partage && !c.room) c.messages.filter { it.incoming && it.id != 0L && it.state == MessageState.RECEIVED }.map { it.id } else emptyList()
        _chats.update { l -> l.map { if (it.key == key) it.copy(unread = 0, messages = it.messages.map { m -> if (m.incoming && m.id in unreadIds) m.copy(state = MessageState.READ) else m }) else it } }
        saveChats()
        if (unreadIds.isNotEmpty()) sendReads(c, unreadIds)
    }

    /** Read receipts not sent yet, by user hash (session thread only). */
    private val readsWaiting = HashMap<String, List<Long>>()

    /** Told to the person who wrote, once it is proven to be that one (ED-94). */
    private fun sendReads(conv: Conversation, ids: List<Long>) {
        val s = session() ?: return
        val point = runCatching { Endpoint.fromInet(InetSocketAddress(conv.host, conv.port)) }.getOrNull()
        val hash = runCatching { org.dkf.jed2k.protocol.Hash.fromString(conv.key.uppercase()) }.getOrNull()
        s.post {
            if (readsWaiting.size > 200) readsWaiting.clear()
            readsWaiting[conv.key] = readsWaiting[conv.key].orEmpty() + ids
            val live = s.findLivePeer(point, hash)
            if (live != null) settled(live) { if (!live.isClosed) deliverWaiting(live, "") } else if (point != null) s.connectForUpload(point)
        }
    }

    fun forget(key: String) {
        identity?.keys?.forget(key, all = !isFriend(key))
        _chats.update { l -> l.filterNot { it.key == key } }
        outbox.removeContact(key)
        saveChats()
    }

    /** Messages of all conversations containing [query] (CF-7), newest first. */
    fun searchMessages(query: String): List<Pair<Conversation, ChatMessage>> {
        val q = SpamLearner.plain(query.trim())
        if (q.length < 2) return emptyList()
        return _chats.value.flatMap { c -> c.messages.filter { m -> SpamLearner.plain(m.text).contains(q) || m.attachments.any { SpamLearner.plain(it.name).contains(q) } }.map { c to it } }
            .sortedByDescending { it.second.time }.take(500)
    }

    /** A conversation as plain text, to share or keep (CF-7). */
    fun export(key: String, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val c = _chats.value.firstOrNull { it.key == key } ?: return ""
        val fmt = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(zone)
        return buildString {
            append("Conversation avec ").append(c.name).append('\n').append('\n')
            c.messages.forEach { m ->
                append(fmt.format(java.time.Instant.ofEpochMilli(if (m.incoming) m.sentAt else m.time))).append(" - ")
                append(if (m.incoming) m.from.ifBlank { c.name } else "Moi").append(" : ").append(m.text)
                m.attachments.forEach { append("\n    pièce jointe : ").append(it.name).append(" (").append(fr.lillite.partage.core.Format.size(it.size)).append(')') }
                append('\n')
            }
        }
    }

    // ---- block, trust, mark as spam (CF-8, CF-11, CF-15) ----

    /** Blocks [key]: its messages go to the Spam folder, file exchanges go on; no longer trusted. */
    fun block(key: String) {
        if (trusted.remove(key)) saveTrusted()
        _blocked.update { it + key }
        writeSet(blockedFile, _blocked.value)
    }

    fun unblock(key: String) { _blocked.update { it - key }; writeSet(blockedFile, _blocked.value) }

    fun setTrusted(key: String, on: Boolean) {
        if (on) { trusted.add(key); passed.add(key); unblock(key) } else trusted.remove(key)
        saveTrusted()
    }

    /**
     * "This is spam" on a conversation that got through (CF-11): its incoming messages go to the
     * Spam folder, the filter learns them, the sender is blocked.
     */
    fun markSpam(key: String) {
        val c = _chats.value.firstOrNull { it.key == key } ?: return
        val writer = identity?.keys?.of(key).orEmpty()
        c.messages.filter { it.incoming }.forEach { m ->
            hold(key, c.name, c.host, c.port, m.text + attachmentNote(m.attachments), REASON_MARKED, at = m.time, writer = writer)
            if (config.learning) learner.learn(m.text, true)
        }
        count(STAT_MARKED)
        forget(key)
        block(key)
    }

    // ---- Spam folder ----

    /** The user vouches for whoever wrote [m]: the key it was signed with, if any (ED-94). */
    private fun vouch(m: SpamMessage) {
        if (m.writerKey.isNotEmpty()) identity?.keys?.confirm(m.key, m.writerKey)
    }

    private fun holdFrom(c: PeerConnection, name: String, ip: String, port: Int, text: String, reason: String) =
        hold(user(c), name, ip, port, text, reason, writer = identity?.provedKey(c).orEmpty())

    private fun hold(u: String, name: String, ip: String, port: Int, text: String, reason: String, at: Long = now(), writer: String = "") {
        // The message is in the Spam folder, and on disk, before it is counted: whoever sees the
        // count (the screen, a test) finds the message there (#194).
        _spam.update { l ->
            // the time tells two messages of one sender apart, on the screen and to delete one
            var time = at
            while (l.any { it.key == u && it.time == time }) time++
            (listOf(SpamMessage(u, name, ip, port, text, time, reason, writer)) + l).take(MAX_SPAM)
        }
        saveSpam()
        if (reason != REASON_CAPTCHA_WAIT) {
            blockedCount.incrementAndGet()
            count(reason)
        }
    }

    /** Why the spam filter held [text], in words. */
    private fun spamReason(text: String, cfg: CommunityConfig): String {
        val t = if (cfg.traps) SpamTraps.fold(text) else text.lowercase()
        if (LINK.containsMatchIn(t)) return "Contient un lien (inconnu à qui tu n'as pas répondu)"
        if (SdcDlp.isSpam(text)) return "Publicité connue d'un mod de profiteur (listes SDC)"
        val word = (SPAM_WORDS + cfg.spamWords.map { it.lowercase().trim() }).firstOrNull { it.length >= 3 && t.contains(it) }
        if (word != null) return "Contient « $word »"
        return "Plus de 3 messages en une minute"
    }

    /** The held message meant: the one the user chose, else the newest of [key]. */
    private fun heldOne(key: String, of: SpamMessage?): SpamMessage? = of ?: _spam.value.filter { it.key == key }.maxByOrNull { it.time }

    /**
     * Held messages of the person who wrote [m] join its conversation; somebody else may have written
     * under the same user hash, and stays in the folder (ED-94).
     */
    private fun release(m: SpamMessage) {
        fun same(o: SpamMessage) = o.key == m.key && if (m.writerKey.isEmpty()) o.writerKey.isEmpty() && o.host == m.host else o.writerKey == m.writerKey
        val held = _spam.value.filter(::same).sortedBy { it.time }
        if (held.isEmpty()) return
        _spam.update { l -> l.filterNot(::same) }
        saveSpam()
        _chats.update { l ->
            val old = l.firstOrNull { it.key == m.key }
            val msgs = held.map { ChatMessage(true, it.text, it.time) }
            val next = (old ?: Conversation(m.key, m.name, if ('.' in m.host) m.host else "?", m.port)).let { it.copy(messages = (it.messages + msgs).sortedBy { x -> x.time }.takeLast(MAX_HISTORY)) }
            listOf(next) + l.filterNot { it.key == m.key }
        }
        saveChats()
        if (config.learning) held.forEach { learner.learn(it.text, false) }
    }

    /** "Not spam": the sender is trusted from now on and its messages join its conversation. */
    fun notSpam(key: String, of: SpamMessage? = null) {
        val m = heldOne(key, of)
        if (m != null) vouch(m)
        trusted.add(key)
        passed.add(key)
        unblock(key)
        saveTrusted()
        count(STAT_NOT_SPAM)
        if (m != null) release(m)
    }

    /** Answers a held message: it joins the conversation, and our answer goes out. */
    fun replyToSpam(key: String, text: String, of: SpamMessage? = null) {
        val m = heldOne(key, of) ?: return
        vouch(m)
        release(m)
        count(STAT_NOT_SPAM)
        sendMessage(if ('.' in m.host) m.host else "?", m.port, m.name, text, key)
    }

    fun deleteSpam(key: String, time: Long) { _spam.update { l -> l.filterNot { it.key == key && it.time == time } }; saveSpam() }
    fun clearSpam() { _spam.value = emptyList(); saveSpam() }
    fun isTrusted(key: String): Boolean = key in trusted

    /** Words the learned filter has seen (CF-12): spam and good messages. */
    fun learnedCounts(): Pair<Int, Int> = learner.spamMessages to learner.hamMessages
    fun resetLearning() = learner.reset()

    private fun count(reason: String) {
        val k = statKey(reason)
        _spamStats.update { it + (k to ((it[k] ?: 0) + 1)) }
        // Once per held message, on the network thread: no fsync, like spam.tsv beside it.
        runCatching { statsFile.writeTextAtomically(_spamStats.value.entries.joinToString("") { "${it.key.replace('\t', ' ')}\t${it.value}\n" }, sync = false) }
    }

    /** The statistic of a reason; the traps' reasons follow the language, their statistic does not. */
    private fun statKey(reason: String): String = SpamTraps.statOf(reason) ?: when {
        reason == STAT_NOT_SPAM || reason == STAT_MARKED -> reason
        reason.startsWith("Contient un lien") -> "Lien d'un inconnu"
        reason.startsWith("Contient «") -> "Mot interdit"
        reason.startsWith("Lettres déguisées") || reason.startsWith("Caractères invisibles") -> "Lettres déguisées"
        reason.startsWith("Même message") -> "Vague de spam"
        reason.startsWith("Pseudo changé") -> "Pseudo changeant"
        reason.startsWith("Le filtre appris") -> "Filtre appris"
        reason.startsWith("Adresse IP") -> "Adresse IP dans le texte"
        reason.startsWith("Lien raccourci") -> "Lien raccourci"
        else -> reason
    }

    private fun loadStats(): Map<String, Int> = runCatching {
        if (!statsFile.isFile) return@runCatching emptyMap()
        statsFile.readLines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to (it[1].toIntOrNull() ?: 0) } }.toMap()
    }.getOrDefault(emptyMap())

    private fun loadSpam(): List<SpamMessage> = runCatching {
        if (!spamFile.isFile) return@runCatching emptyList()
        spamFile.readLines().mapNotNull { l ->
            val p = l.split('\t')
            if (p.size < 7) return@mapNotNull null
            SpamMessage(p[0], unesc(p[1]), p[2], p[3].toIntOrNull() ?: return@mapNotNull null, unesc(p[4]), p[5].toLongOrNull() ?: 0, unesc(p[6]), p.getOrNull(7).orEmpty())
        }.take(MAX_SPAM)
    }.getOrDefault(emptyList())

    @Synchronized private fun saveSpam() {
        runCatching {
            spamFile.writeTextAtomically(_spam.value.joinToString("") { listOf(it.key, esc(it.name), it.host, it.port, esc(it.text), it.time, esc(it.reason), it.writerKey).joinToString("\t", postfix = "\n") })
        }
    }

    private fun saveTrusted() {
        _trustedList.value = trusted.toSet()
        runCatching { trustedFile.writeTextAtomically(trusted.joinToString("\n", postfix = "\n")) }
    }

    private fun saveChats() = store.saveSoon { _chats.value }

    /** Writes the conversations now (the engine stops). */
    fun save() = store.saveNow(_chats.value)

    private fun esc(s: String) = fr.lillite.partage.core.chat.TextEscape.esc(s)
    private fun unesc(s: String) = fr.lillite.partage.core.chat.TextEscape.unesc(s)

    private fun readSet(f: File): Set<String> = runCatching { if (f.isFile) f.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet() else emptySet() }.getOrDefault(emptySet())
    private fun writeSet(f: File, s: Set<String>) = runCatching { f.writeTextAtomically(s.joinToString("\n", postfix = "\n")) }

    private fun userKey(host: String, port: Int) =
        _friends.value.firstOrNull { it.host == host && it.port == port }?.userHash
            ?: _chats.value.firstOrNull { it.host == host && it.port == port && !it.room }?.key
            ?: members().firstOrNull { it.host == host && it.port == port }?.userHash
            ?: "$host:$port"

    // ---- every few seconds ----

    private var lastProbe = 0L
    private var lastWatch = 0L

    /** Retries the outbox, purges old spam, probes friends, asks watched friends' lists. */
    fun tick() {
        val t = now()
        // contacts that moved: the directory knows where they are now
        val byHash = members().associateBy { it.userHash }
        outbox.all().forEach { i -> byHash[i.contact]?.let { m -> if (m.host != i.host || m.port != i.port) outbox.readdress(i.contact, m.host, m.port) } }
        // a message on its way on an open connection waits for its receipt, not for a new try (#109)
        outbox.due().filterNot { onItsWay(it.id) }.forEach { i -> outbox.tried(i.id); if (i.room.isEmpty()) attempt(i) else roomAttempt(i) }
        outbox.expired(GIVE_UP).forEach { i -> setState(if (i.room.isEmpty()) i.contact else ROOM + i.room, listOf(i.id), MessageState.FAILED, force = true) }
        val days = config.spamDays
        if (days > 0) {
            val limit = t - days * 86_400_000L
            if (_spam.value.any { it.time < limit && it.reason != REASON_CAPTCHA_WAIT }) { _spam.update { l -> l.filterNot { it.time < limit && it.reason != REASON_CAPTCHA_WAIT } }; saveSpam() }
        }
        if (config.probeFriends && t - lastProbe > PROBE_EVERY) {
            lastProbe = t
            _friends.value.filter { !it.online(t) && it.port in 1..65535 }.take(30).forEach { f -> runCatching { connect(f.host, f.port) } }
        }
        if (t - lastWatch > WATCH_EVERY) {
            lastWatch = t
            _friends.value.filter { it.watchFiles }.take(20).forEach { f ->
                watchAsked[f.key] = t
                runCatching { toClient(f.host, f.port, RawPacket(EDONKEY, OP_ASKSHAREDFILES, ByteArray(0))) }
            }
        }
    }

    private fun connect(host: String, port: Int) {
        val s = session() ?: return
        val addr = InetSocketAddress(host, port)
        if (addr.address == null) return
        contacts.remember(host, addr.address)
        s.post {
            val point = Endpoint.fromInet(addr)
            if (s.findPeerConnection(point)?.isClosed == false) return@post
            s.connectForUpload(point)
        }
    }

    // ---- rooms of the directory (CF-30) ----

    /** The conversation of room [name] (created when joined). */
    fun roomKey(name: String) = ROOM + Directory.word(name)

    /** Posts in a room: to every member of the directory who joined it. */
    fun sendToRoom(room: String, text: String, attachments: List<Attachment> = emptyList()): Long {
        val r = Directory.word(room)
        val body = text.trim().take(ChatCodec.MAX_TEXT_BYTES)
        if (r.length < 2 || (body.isEmpty() && attachments.isEmpty())) return 0
        val key = ROOM + r
        val id = MessageIds.next()
        val t = now()
        _chats.update { l ->
            val old = l.firstOrNull { it.key == key }
            val next = (old ?: Conversation(key, "Salon $r", "", 0, partage = true, room = true)).let {
                it.copy(messages = (it.messages + ChatMessage(false, body, t, id = id, state = MessageState.QUEUED, attachments = attachments)).takeLast(MAX_HISTORY), unread = 0)
            }
            listOf(next) + l.filterNot { it === old }
        }
        saveChats()
        val item = Outbox.Item(id, key, "", 0, body, attachments, room = r, created = t)
        roomAttempt(item)
        return id
    }

    /** A room message goes to each member once (no outbox per member: rooms are live talk). */
    private fun roomAttempt(i: Outbox.Item) {
        val list = members().filter { i.room in it.rooms && !it.firewalled }.take(MAX_ROOM_FANOUT)
        if (list.isEmpty()) { setState(ROOM + i.room, listOf(i.id), MessageState.FAILED, force = true); return }
        val frame = chat(ChatCodec.message(i.id, i.created, i.text, i.attachments, i.room))
        i.attachments.forEach { at -> privateFiles.allow(at.hash, list.map { it.userHash }) }
        list.forEach { m -> runCatching { toClient(m.host, m.port, frame) } }
        setState(ROOM + i.room, listOf(i.id), MessageState.SENT)
    }

    private fun onRoomMessage(c: PeerConnection, room: String, id: Long, sentAt: Long, text: String, atts: List<Attachment>) {
        val r = Directory.word(room)
        if (r !in rooms) return
        val u = user(c)
        val name = c.remoteName()?.takeIf { it.isNotBlank() } ?: ipOf(c) ?: "?"
        if (u in _blocked.value) return
        val cfg = config
        if (cfg.spamFilter && cfg.traps && u !in trusted && friendOf(u, null, 0) == null) {
            val reason = SpamTraps.disguised(text) ?: SpamTraps.shortLink(text) ?: waves.check(u, name, text)
                ?: (if (cfg.learning) learner.score(text)?.takeIf { it >= SpamLearner.THRESHOLD }?.let { "Filtre appris" } else null)
                ?: (if (cfg.sharedSpamList && u in reportedByMembers) "Signalé par plusieurs membres" else null)
            if (reason != null) { Journal.debug(TAG) { "Message de salon ignoré ($reason)" }; return }
        }
        val key = ROOM + r
        if (_chats.value.any { cv -> cv.key == key && cv.messages.any { it.id == id && it.incoming } }) return
        val msg = ChatMessage(true, text, now(), id = id, sentAt = sentAt, attachments = atts, from = name)
        var conv: Conversation? = null
        _chats.update { l ->
            val old = l.firstOrNull { it.key == key }
            val next = (old ?: Conversation(key, "Salon $r", "", 0, partage = true, room = true)).let { it.copy(messages = (it.messages + msg).takeLast(MAX_HISTORY), unread = it.unread + 1) }
            conv = next
            listOf(next) + l.filterNot { it.key == key }
        }
        saveChats()
        conv?.let { cv -> onMessage(cv, "$name : " + text.ifEmpty { atts.joinToString { it.name } }) }
    }

    // ---- shared files (ED-66) ----

    /** A list request in progress (VF-4 to VF-11). */
    private class BrowseRequest(
        val key: String, val name: String, val host: String, val port: Int, val ip: String,
        val userHash: String?, val askedAt: Long,
        /** Resolved once in [askShared]: the timers and callbacks never ask the DNS again. */
        val point: Endpoint? = null, val lowId: Boolean = false,
    ) {
        /** The packet this request queued, taken back when the request ends (session thread). */
        @Volatile var packet: RawPacket? = null

        @Volatile var conn: PeerConnection? = null

        @Volatile var connectedAt = 0L

        @Volatile var cryptTried = false

        /** The window was closed: the answer only goes to memory (VF-13). */
        @Volatile var dismissed = false

        @Volatile var finished = false
    }

    @Volatile private var request: BrowseRequest? = null
    /** The delays of VF-4 and VF-5 (shorter in tests). */
    @Volatile internal var connectWait = CONNECT_WAIT
    @Volatile internal var answerWait = ANSWER_WAIT

    /** Lists received lately, by user key (VF-13): 20 at most, 30 min each. */
    private val listCache = object : LinkedHashMap<String, RemoteFiles>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RemoteFiles>?) = size > MAX_CACHED_LISTS
    }

    /** Keeps a list, then drops the oldest ones past [MAX_CACHED_FILES] files in all (VF-13). */
    private fun remember(r: RemoteFiles) = synchronized(listCache) {
        listCache[r.key] = r
        var total = listCache.values.sumOf { it.files.size }
        val it = listCache.entries.iterator()
        while (total > MAX_CACHED_FILES && listCache.size > 1 && it.hasNext()) {
            val e = it.next()
            if (e.key == r.key) continue
            total -= e.value.files.size
            it.remove()
        }
    }

    private fun cached(key: String): RemoteFiles? = synchronized(listCache) {
        listCache[key]?.takeIf { now() - it.receivedAt <= LIST_CACHE_MS } ?: run { listCache.remove(key); null }
    }

    /**
     * Asks a client for the list of its shared files; the answer lands in [browse]. A list
     * received in the last 30 min shows at once while a fresh one is asked (VF-13). The request
     * goes over a connection already open with the client, whichever side opened it (VF-10),
     * waits for the client under its user hash too (VF-11), and always ends: received, refused,
     * or failed with its reason (VF-4 to VF-7).
     */
    fun askShared(host: String, port: Int, name: String, userHash: String? = null) {
        val hash = userHash?.lowercase()?.takeIf { isUserHash(it) }
        val key = hash ?: userKey(host, port)
        val known = hash ?: key.takeIf { isUserHash(it) }
        val t = now()
        val old = cached(key)
        val h = host.trim()
        val addr = if (port in 1..65535) runCatching { InetSocketAddress(h, port) }.getOrNull()?.takeIf { it.address != null } else null
        val point = addr?.let { Endpoint.fromInet(it) }
        val ip = addr?.address?.hostAddress.orEmpty()
        val r = BrowseRequest(key, name, h, port, ip, known, t, point, point != null && org.dkf.jed2k.Utils.isLowId(point.ip))
        request?.let { prev ->
            prev.finished = true
            prev.conn?.expectingList = false
            drop(prev)
        }
        request = r
        _browse.value = RemoteFiles(
            key, name, RemoteFiles.State.ASKING, old?.files.orEmpty(), RemoteFiles.Phase.CONNECTING, t,
            receivedAt = old?.receivedAt ?: 0, refreshing = old != null, unreadable = old?.unreadable ?: 0, host = h, port = port,
        )
        startBrowse(r)
    }

    /** Sends the request of [askShared], or says at once why it cannot leave (VF-7). */
    private fun startBrowse(r: BrowseRequest) {
        val s = session() ?: return fail(r, Msg("ed2k.community.notStarted"))
        if (r.port !in 1..65535) return fail(r, Msg("ed2k.community.badPort", r.port.toString()))
        val point = r.point ?: return fail(r, Msg("ed2k.community.noAddress", r.host))
        val packet = RawPacket(EDONKEY, OP_ASKSHAREDFILES, ByteArray(0))
        r.packet = packet
        val hashObj = r.userHash?.let { runCatching { org.dkf.jed2k.protocol.Hash.fromString(it) }.getOrNull() }
        s.post { if (request === r && !r.finished) sendBrowse(s, r, point, packet, hashObj) }
    }

    /** On the session thread: over the open connection (VF-10), else queued and dialled (VF-11). */
    private fun sendBrowse(s: Session, r: BrowseRequest, point: Endpoint, packet: RawPacket, hashObj: org.dkf.jed2k.protocol.Hash?) {
        val live = s.findLivePeer(point, hashObj)
        if (live != null) {
            Journal.debug(TAG) { "Liste de fichiers demandée sur la connexion déjà ouverte avec ${Journal.hidden(live.remoteName() ?: r.ip)}" }
            live.expectingList = true
            live.send(packet)
            listAsked(live)
            return
        }
        val known = r.userHash
        // a low ID cannot be dialled: the request waits for the client to reach us (VF-11)
        if (r.lowId && known == null) return fail(r, Msg("ed2k.community.lowIdUnreachable"), unreachable = true)
        if (known != null) pendingByUser.getOrPut(known) { ArrayList() }.add(packet)
        if (!r.lowId) {
            pending.getOrPut("${r.ip}:${r.port}") { ArrayList() }.add(packet)
            if (pending.size > 50) pending.remove(pending.keys.first())
            Journal.debug(TAG) { "Liste de fichiers : connexion à ${r.ip}:${r.port}" }
            s.connectForUpload(point)
        }
        if (pendingByUser.size > 50) pendingByUser.remove(pendingByUser.keys.first())
    }

    /** Takes back what an ended request still had waiting for a connection (no stray list request later). */
    private fun drop(r: BrowseRequest) {
        val p = r.packet ?: return
        r.packet = null
        val s = session() ?: return
        s.post {
            listOf(pending, pendingByUser).forEach { m ->
                m.values.forEach { l -> l.removeAll { it === p } }
                m.entries.removeAll { it.value.isEmpty() }
            }
        }
    }

    /** eMule stops: a request in progress ends with that reason (VF-4). */
    fun stopBrowse() { request?.let { fail(it, Msg("ed2k.community.stopped")) } }

    /** Asks again where the last request went (VF-15). */
    fun retryBrowse() {
        val b = _browse.value ?: return
        if (b.host.isEmpty()) return
        askShared(b.host, b.port, b.name, b.key.takeIf { isUserHash(it) })
    }

    /** The window closes: a list still on its way goes to memory only (VF-13). */
    fun clearBrowse() {
        request?.dismissed = true
        _browse.value = null
    }

    /** Our request went out on [c] (session thread). */
    private fun listAsked(c: PeerConnection) {
        val r = request ?: return
        if (r.finished || !sameClient(r, c)) return
        r.packet = null // sent: nothing left to take back
        r.conn = c
        r.connectedAt = now()
        if (!r.dismissed) _browse.update { b -> if (b != null && b.key == r.key && b.state == RemoteFiles.State.ASKING) b.copy(phase = RemoteFiles.Phase.ASKED) else b }
    }

    private fun sameClient(r: BrowseRequest, c: PeerConnection): Boolean {
        if (r.conn === c) return true
        if (r.userHash != null && c.remote().handshake && user(c) == r.userHash) return true
        // the address we dialled may be one [ipOf] does not vouch for: a client on this very device
        val asked = r.ip.ifEmpty { r.host }
        if (asked != ipOf(c) && asked != c.socketAddress()?.address?.hostAddress) return false
        return c.remotePoint().port == r.port || (c.hasEndpoint() && c.getEndpoint().port == r.port)
    }

    /** Ends [r] with [why]: shown in the user's language, written to the journal in French (CF-62). */
    private fun fail(r: BrowseRequest, why: Msg, unreachable: Boolean = false) {
        if (r.finished || request !== r) return
        val reason = why.text()
        r.finished = true
        // the connection no longer waits for a list: back to the 190 KB limit (VF-1)
        r.conn?.expectingList = false
        drop(r)
        Journal.i(TAG, "Liste de fichiers de ${Journal.hidden(r.name)} : ${why.french()}")
        if (!r.dismissed) _browse.update { b ->
            if (b != null && b.key == r.key && b.state == RemoteFiles.State.ASKING) b.copy(state = RemoteFiles.State.FAILED, reason = reason, refreshing = false, unreachable = unreachable) else b
        }
    }

    /** Ends a request that waits too long (VF-4, VF-5); the engine calls it every second. */
    fun browseTick() {
        val r = request ?: return
        if (r.finished) return
        if (session() == null) return fail(r, Msg("ed2k.community.stopped"))
        val t = now()
        // bytes still coming in (a large list on a slow link): the wait goes on, up to 4 times (VF-5)
        val quiet = r.conn?.millisSinceReceive() ?: Long.MAX_VALUE
        when {
            r.connectedAt == 0L && t - r.askedAt > connectWait ->
                fail(r, if (r.lowId) Msg("ed2k.community.lowIdUnreachable") else Msg("ed2k.community.noConnection", (connectWait / 1000).toString()), unreachable = true)

            r.connectedAt > 0L && t - r.connectedAt > answerWait && (quiet >= minOf(QUIET_WAIT, answerWait) || t - r.connectedAt > 4 * answerWait) ->
                fail(r, Msg("ed2k.community.noAnswer", ((t - r.connectedAt) / 1000).toString()))
        }
    }

    /** A connection closes (VF-6): the one the request waited on, or the attempt to reach it. */
    override fun onDisconnect(c: PeerConnection) {
        requeue(c)
        val r = request?.takeIf { !it.finished } ?: return
        when {
            r.conn === c -> fail(r, Msg("ed2k.community.cutByClient"))
            !isOurAttempt(r, c) -> Unit
            session() == null -> fail(r, Msg("ed2k.community.stopped"))
            !retryEncrypted(r, c) -> fail(r, Msg("ed2k.community.refused"), unreachable = true)
        }
    }

    /**
     * [c] closed before the receipt of what we wrote on it: those messages go back to « en
     * attente » and leave again at the next connection (#109). Written on a connection the
     * other side had already closed, they would otherwise stay « envoyé » and never arrive.
     */
    private fun requeue(c: PeerConnection) {
        val lost = inFlight.filterValues { it.first === c }.keys
        if (lost.isEmpty()) return
        lost.forEach { id -> inFlight.computeIfPresent(id) { _, v -> v.takeIf { it.first !== c } } }
        val waiting = outbox.all().filter { it.id in lost }.map { it.id }.toSet()
        if (waiting.isEmpty()) return
        Journal.debug(TAG) { "${waiting.size} message(s) sans accusé sur une connexion fermée : de nouveau en attente" }
        backToWaiting(waiting)
    }

    /** Only « envoyé » goes back to « en attente »: a receipt or a failure is never undone (#109). */
    private fun backToWaiting(ids: Set<Long>) {
        _chats.update { l ->
            l.map { c ->
                if (c.messages.none { !it.incoming && it.id in ids && it.state == MessageState.SENT }) c
                else c.copy(messages = c.messages.map { m -> if (!m.incoming && m.id in ids && m.state == MessageState.SENT) m.copy(state = MessageState.QUEUED) else m })
            }
        }
        saveChats()
    }

    /** [c] is the connection we opened to reach the client of [r], closed before it answered. */
    private fun isOurAttempt(r: BrowseRequest, c: PeerConnection): Boolean {
        val point = r.point
        return r.connectedAt == 0L && c.hasEndpoint() && point != null && point.compareTo(c.getEndpoint()) == 0
    }

    /** Some clients only take encrypted connections: one more try, encrypted, when we know its hash (VF-12). */
    private fun retryEncrypted(r: BrowseRequest, c: PeerConnection): Boolean {
        if (r.cryptTried || c.isObfuscated) return false
        val s = session()
        val point = r.point
        val hash = r.userHash?.let { runCatching { org.dkf.jed2k.protocol.Hash.fromString(it) }.getOrNull() }
        // no packet left: the request ended meanwhile (its packets were taken back), nothing to send again
        val p = r.packet ?: return false
        if (s == null || point == null || hash == null) return false
        r.cryptTried = true
        Journal.debug(TAG) { "Liste de fichiers : nouvel essai chiffré vers ${r.host}:${r.port}" }
        val l = pending.getOrPut("${r.ip}:${r.port}") { ArrayList() }
        if (l.none { it === p }) l.add(p)
        s.post { s.connectForUpload(point, hash.getValue()) }
        return true
    }

    private fun onSharedDenied(c: PeerConnection) {
        c.expectingList = false
        val r = request ?: return
        if (r.finished || !sameClient(r, c)) return
        r.finished = true
        drop(r)
        Journal.i(TAG, "Liste de fichiers refusée par ${Journal.hidden(c.remoteName() ?: r.name)}")
        if (!r.dismissed) _browse.update { b -> if (b != null && b.key == r.key) b.copy(state = RemoteFiles.State.DENIED, refreshing = false) else b }
    }

    /** Reads an answer entry by entry: one unreadable entry keeps the ones before it (VF-8). */
    internal fun parseSharedList(p: ByteArray): Pair<List<RemoteFile>, Int> {
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        if (b.remaining() < 4) return emptyList<RemoteFile>() to 0
        val count = b.int
        val n = count.coerceIn(0, MAX_LISTED)
        val out = ArrayList<RemoteFile>(minOf(n, 1024))
        var read = 0
        while (read < n) {
            val e = org.dkf.jed2k.protocol.server.SharedFileEntry()
            if (runCatching { e.get(b) }.isFailure) break
            read++
            val name = runCatching { e.fileName }.getOrNull()
            // a name of the protection filter is never shown, even in a list the user asked for
            if (!name.isNullOrEmpty() && !fr.lillite.partage.core.Classifier.isBanned(name)) {
                out += RemoteFile(fr.lillite.partage.core.Links.safeName(name), runCatching { e.fileSize }.getOrDefault(0L), e.hash.getValue().joinToString("") { "%02x".format(it) })
            }
        }
        return out to (n - read).coerceAtLeast(0)
    }

    private fun onSharedList(c: PeerConnection, p: ByteArray) {
        c.expectingList = false
        val (out, unreadable) = parseSharedList(p)
        val count = if (p.size >= 4) ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN).int else 0
        val u = user(c)
        val sorted = out.sortedBy { it.name.lowercase() }
        // a watched friend's list (CF-22): what is new since last time
        val ip = ipOf(c)
        val friend = friendOf(u, ip, c.remotePoint().port)
        // asked under its address while its user hash was still unknown: the key changed since (CF-22)
        if (friend != null && (watchAsked.remove(friend.key) ?: watchAsked.remove("${friend.host}:${friend.port}")) != null) {
            val before = watched[friend.key]
            val now = sorted.map { it.md4 }.toSet()
            watched[friend.key] = now
            saveWatched()
            if (before != null) sorted.filter { it.md4 !in before }.takeIf { it.isNotEmpty() }?.let { runCatching { onFriendFiles(friend, it) } }
        }
        // only the list we asked for is shown: another client's answer does not replace it (VF-9)
        val r = request ?: return
        if (!sameClient(r, c)) return
        r.finished = true
        drop(r)
        val t = now()
        val notes = listOfNotNull(
            Msg("ed2k.community.listCapped", MAX_LISTED.toString(), count.toString()).takeIf { count > MAX_LISTED },
            Msg("ed2k.community.listPartial", unreadable.toString()).takeIf { unreadable > 0 },
        )
        val reason = notes.joinToString(" ; ") { it.text() }.ifEmpty { null }
        val got = RemoteFiles(
            r.key, c.remoteName()?.takeIf { it.isNotBlank() } ?: r.name, RemoteFiles.State.DONE, sorted,
            RemoteFiles.Phase.ASKED, r.askedAt, receivedAt = t, reason = reason, unreadable = unreadable, host = r.host, port = r.port,
        )
        remember(got)
        Journal.i(TAG, "Liste de ${sorted.size} fichier(s) reçue de ${Journal.hidden(got.name)} en ${t - r.askedAt} ms (${p.size} octets)" + notes.joinToString("") { " ; " + it.french() })
        if (!r.dismissed) _browse.value = got
    }

    private fun loadWatched(): MutableMap<String, Set<String>> = java.util.concurrent.ConcurrentHashMap<String, Set<String>>().apply {
        runCatching { if (watchFile.isFile) watchFile.readLines().forEach { l -> val p = l.split('\t'); if (p.size == 2) put(p[0], p[1].split(',').filter { it.length == 32 }.toSet()) } }
    }

    private fun saveWatched() = runCatching { watchFile.writeTextAtomically(watched.entries.joinToString("") { "${it.key}\t${it.value.joinToString(",")}\n" }) }

    private fun answerShared(c: PeerConnection) {
        val u = user(c)
        val ip = ipOf(c)
        val friend = friendOf(u, ip, c.remotePoint().port) != null && proven(c) == true
        val allowed = when (config.showShared) {
            2 -> true
            1 -> friend
            else -> false
        } || (config.directoryOpen && Ed2kLinks.isPartage(c))
        if (!allowed) { c.send(RawPacket(EDONKEY, OP_ASKSHAREDDENIEDANS, ByteArray(0))); return }
        // files for some people only are listed to them alone (CF-25, attachments)
        val gate = uploadGate()
        val files = shared().filter { gate.access(c, it.known.md4Hex) == true }.take(MAX_LISTED)
        val parts = files.map { listEntry(it) }
        val fit = fitList(parts)
        if (fit.size < parts.size) Journal.w(TAG, "Liste limitée à ${fit.size} fichier(s) sur ${parts.size} : au-delà, eMule refuserait le paquet")
        val body = ByteBuffer.allocate(4 + fit.sumOf { it.size }).order(ByteOrder.LITTLE_ENDIAN)
        body.putInt(fit.size); fit.forEach { body.put(it) }
        c.send(RawPacket(EDONKEY, OP_ASKSHAREDFILESANSWER, body.array()))
        Journal.i(TAG, "Liste de ${fit.size} fichier(s) partagé(s) envoyée à ${Journal.hidden(c.remoteName() ?: ip)}")
    }

    /** One entry of our list: hash, our address, name and size tags (as eMule sends them). */
    private fun listEntry(f: SharedEntry): ByteArray {
        val k = f.known
        val name = k.name.toByteArray(Charsets.UTF_8).let { if (it.size > 0xFFFF) it.copyOf(0xFFFF) else it }
        val large = k.size > 0xFFFFFFFFL
        val tagBytes = (1 + 2 + 1 + 2 + name.size) + (1 + 2 + 1 + 4) + if (large) (1 + 2 + 1 + 4) else 0
        return buf(16 + 4 + 2 + 4 + tagBytes) {
            put(hexBytes(k.md4Hex)).putInt(ourId()).putShort(ourPort().toShort()).putInt(if (large) 3 else 2)
            put(TAGTYPE_STRING).putShort(1).put(FT_FILENAME).putShort(name.size.toShort()).put(name)
            put(TAGTYPE_UINT32).putShort(1).put(FT_FILESIZE).putInt((k.size and 0xFFFFFFFFL).toInt())
            if (large) put(TAGTYPE_UINT32).putShort(1).put(FT_FILESIZE_HI).putInt((k.size ushr 32).toInt())
        }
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
        val who = c.remoteName()?.takeIf { it.isNotBlank() } ?: ipOf(c) ?: "?"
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
        contacts.remember(host, addr.address)
        s.post {
            val point = Endpoint.fromInet(addr)
            // already talking to it: send now (a second connection would not be opened)
            val live = s.findPeerConnection(point)?.takeIf { !it.isClosed && it.remote().handshake }
            if (live != null) {
                if (mayReceive(live, packet)) {
                    if (isListRequest(packet)) live.expectingList = true
                    live.send(packet)
                }
                return@post
            }
            pending.getOrPut("$ip:$port") { ArrayList() }.add(packet)
            if (pending.size > 50) pending.remove(pending.keys.first())
            s.connectForUpload(point)
        }
    }

    private fun chat(body: ByteArray) = RawPacket(EMULE, OP_PPCHAT, body)

    private fun isListRequest(p: RawPacket) = p.key.protocol == EDONKEY && p.key.packet == OP_ASKSHAREDFILES

    private fun isUserHash(s: String) = s.length == 32 && s.all { it in '0'..'9' || it in 'a'..'f' }

    /** Our private opcodes (OP_PPCHAT) go only to a client whose Hello proved it runs Partage P2P. */
    private fun mayReceive(c: PeerConnection, packet: RawPacket): Boolean =
        !isPrivate(packet) || partage(c)

    private fun partage(c: PeerConnection) = Ed2kLinks.isPartage(c)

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
        /** Messages kept per conversation (all of them, up to this guard against memory use). */
        const val MAX_HISTORY = 5_000
        /** Our private opcode for messages between Partage P2P (0xE7 is the shared index, 0x8E is ICS). */
        const val OP_PPCHAT = 0xE8.toByte()

        /** The entries that fit in one list packet: eMule and aMule refuse one over 2,000,000 bytes (VF-3). */
        internal fun fitList(parts: List<ByteArray>, max: Int = PeerConnection.MAX_LIST_PACKET): List<ByteArray> {
            var total = 4
            return parts.takeWhile { total += it.size; total <= max }
        }

        /** True for a frame only Partage P2P understands (never sent to a plain eMule or aMule). */
        fun isPrivate(packet: RawPacket): Boolean = packet.key.protocol == EMULE && packet.key.packet == OP_PPCHAT
        const val ROOM = "salon:"
        const val REASON_BLOCKED = "Expéditeur bloqué par toi"
        const val REASON_MARKED = "Marqué comme spam par toi"
        const val STAT_NOT_SPAM = "Corrigé : pas un spam"
        const val STAT_MARKED = "Corrigé : c'est un spam"
        /** An unanswered message is tried for 30 days, then marked failed (it can be sent again). */
        const val GIVE_UP = 30L * 86_400_000L
        const val PROBE_EVERY = 10 * 60_000L
        const val WATCH_EVERY = 6 * 3600_000L
        const val MAX_ROOM_FANOUT = 200
        const val MAX_LISTED = 5_000
        /** A list request without connection ends after this (VF-4). */
        const val CONNECT_WAIT = 30_000L
        /** Connected, no answer: ends after this, enough for 2 MB at 25 KB/s (VF-5). */
        const val ANSWER_WAIT = 90_000L
        /** Lists kept in memory (VF-13). */
        const val MAX_CACHED_LISTS = 20
        /** Files kept in memory across those lists (VF-13). */
        const val MAX_CACHED_FILES = 20_000
        /** No byte for this long after the answer delay: the client has stopped (VF-5). */
        const val QUIET_WAIT = 15_000L
        const val LIST_CACHE_MS = 30 * 60_000L
        const val LOW_ID_UNREACHABLE = "ID basse : ce client n'est joignable que s'il se connecte à toi (par exemple quand il télécharge chez toi)"
        const val MAX_COMMENT_BYTES = 512
        private val LINK = fr.lillite.partage.core.chat.SpamWords.LINK
        private val SPAM_WORDS = fr.lillite.partage.core.chat.SpamWords.BUILT_IN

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
