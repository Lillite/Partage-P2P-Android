package fr.lillite.partage.bittorrent.vuze.chat

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.vuze.VuzeDht
import fr.lillite.partage.bittorrent.vuze.VuzeTransfer
import java.io.Closeable
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * LF-18 and LF-20: the BiglyBT chat rooms open on one Vuze DHT node. Each room keeps its own
 * identity (uid and ECDSA key, kept by [identities]: nothing links two rooms), and synchronises on
 * the clock of MsgSyncHandler (a tick every 2.5 s). The blocking work (DHT reads, calls) runs on a
 * small pool; a tick that finds it full waits for the next one.
 */
class VuzeChat(
    dht: VuzeDht,
    private val identities: Identities,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    /** LF-19: rooms of BiglyBT's anonymous network (I2P): azmsgsync synchronises them half as often. */
    val anonymous: Boolean = false,
) : Closeable {
    /** Where each room's identity is kept between runs (the app seals it with the phone's keystore). */
    interface Identities {
        fun load(room: String): ByteArray?

        fun save(room: String, identity: ByteArray)
    }

    /** One message of a room, as shown: [author] is a short fingerprint of the signing key (blocking goes by it). */
    data class Line(val id: String, val nick: String, val text: String, val writtenAt: Long, val mine: Boolean, val author: String)

    data class Room(val name: String, val nodes: Int, val live: Int, val messages: Int, val writable: Boolean)

    private val transfer = VuzeTransfer(dht.node)
    private val net = VuzeMsgSyncNet(dht, transfer)
    private val rooms = ConcurrentHashMap<String, MsgSyncRoom>()
    private val ticks = AtomicInteger()

    /** Called (on a pool thread) with a room's name when a message arrives in it. */
    @Volatile var onMessage: (String) -> Unit = {}

    private val pool = ThreadPoolExecutor(WORKERS, WORKERS, 30, TimeUnit.SECONDS, ArrayBlockingQueue(QUEUE)) { r ->
        Thread(r, "chat-biglybt").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    private val ticker = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "chat-biglybt-horloge").apply { isDaemon = true } }.apply {
        scheduleWithFixedDelay({ runCatching { tick() }.onFailure { log("Chat BiglyBT : ${it.message}") } }, MsgSyncRoom.TICK_MS, MsgSyncRoom.TICK_MS, TimeUnit.MILLISECONDS)
    }

    /** Opens the room [name] (its UTF-8 bytes are the room's key, as BiglyBT's); false when it is not a sane name. */
    fun open(name: String): Boolean {
        val key = name.toByteArray(Charsets.UTF_8)
        if (name.isBlank() || key.size > MAX_NAME) return false
        rooms.computeIfAbsent(name) {
            val room = MsgSyncRoom(key, net, identityOf(name), clock) { m -> if (!m.mine) onMessage(name) }
            transfer.register(room.listenKey, { from, _, data -> room.handle(from, data) })
            room
        }
        return true
    }

    /** Leaves the room [name]: nothing more is sent or answered for it. */
    fun close(name: String) {
        rooms.remove(name)?.let { transfer.unregister(it.listenKey) }
    }

    fun isOpen(name: String): Boolean = rooms.containsKey(name)

    /** Sends [text] as [nick] in the room [name] (opened first if needed); null when the room cannot be opened. */
    fun post(name: String, nick: String, text: String): MsgSyncRoom.Sent? {
        if (!open(name)) return null
        val room = rooms[name] ?: return null
        val sent = room.post(ChatPayload(text, nick.take(ChatPayload.MAX_NICK)).encode())
        if (sent == MsgSyncRoom.Sent.SENT) work { room.checkDht() }
        return sent
    }

    /** The messages of the room [name], oldest first; control messages and garbage are left out. */
    fun lines(name: String): List<Line> {
        val room = rooms[name] ?: return emptyList()
        return room.messages().mapNotNull { m ->
            ChatPayload.decode(m.content)?.let { p ->
                Line(hex(m.id), p.nick, p.message, m.writtenAt, m.mine, authorOf(m.node.publicKey))
            }
        }
    }

    fun rooms(): List<Room> = rooms.values.map { Room(it.name, it.nodeCount(), it.liveCount(), it.messages().size, it.writable) }.sortedBy { it.name }

    private fun tick() {
        val n = ticks.incrementAndGet()
        rooms.values.forEach { r -> r.tick(n, anonymous) { job -> work(job) } }
    }

    private fun work(job: () -> Unit): Boolean = try {
        pool.execute { runCatching(job).onFailure { log("Chat BiglyBT : ${it.message}") } }
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    private fun identityOf(room: String): MsgSyncRoom.Identity {
        identities.load(room)?.let(::decodeIdentity)?.let { return it }
        val made = MsgSyncRoom.Identity.create()
        // not written (phone full, key store unavailable): the room still opens
        runCatching { identities.save(room, encodeIdentity(made)) }.onFailure { log("Chat BiglyBT : identité non enregistrée (${it.message})") }
        return made
    }

    override fun close() {
        ticker.shutdownNow()
        pool.shutdownNow()
        rooms.keys.toList().forEach(::close)
        transfer.close()
    }

    companion object {
        /** Longest room name accepted, in UTF-8 bytes. */
        const val MAX_NAME = 1024
        private const val WORKERS = MsgSyncRoom.MAX_CONCURRENT + 1
        private const val QUEUE = 32

        /** BiglyBT's general rooms (BuddyPluginBeta): help and announcements, in English. */
        val GENERAL_ROOMS = listOf("BiglyBT: General: Help", "BiglyBT: General: Announce")

        /**
         * The room of a language, as BiglyBT names it (BuddyPluginUtils: « BiglyBT: Language: » then the
         * language code, its country and its variant joined by « _ », « BiglyBT: Language: fr_FR »).
         */
        fun languageRoom(locale: java.util.Locale) =
            "BiglyBT: Language: " + listOf(locale.language, locale.country, locale.variant).filter { it.isNotEmpty() }.joinToString("_")

        /** The room of a download (BuddyPluginUtils.getChatKey): its name, then its info-hash in upper-case hex. */
        fun downloadRoom(name: String, infoHash: ByteArray) = "$DOWNLOAD_PREFIX$name {${hex(infoHash).uppercase()}}"

        const val DOWNLOAD_PREFIX = "Download: "

        fun encodeIdentity(id: MsgSyncRoom.Identity): ByteArray = Bencode.encode(mapOf("u" to id.uid, "p" to id.keys.publicKey, "k" to id.keys.privateKey))

        fun decodeIdentity(b: ByteArray): MsgSyncRoom.Identity? {
            val m = MsgSyncWire.decodeMap(b) ?: return null
            val uid = MsgSyncWire.bytes(m, "u")?.takeIf { it.size == MsgSyncRoom.UID }
            val pub = MsgSyncWire.bytes(m, "p")?.takeIf(MsgSyncCrypto::validKey)
            val pri = MsgSyncWire.bytes(m, "k")
            return if (uid != null && pub != null && pri != null) MsgSyncRoom.Identity(uid, MsgSyncCrypto.Keys(pub, pri)) else null
        }

        /** A short, stable fingerprint of an author's key (16 hex digits of its SHA-256); « ? » without a key. */
        fun authorOf(publicKey: ByteArray?): String =
            publicKey?.let { hex(MessageDigest.getInstance("SHA-256").digest(it).copyOf(AUTHOR_BYTES)) } ?: "?"

        private const val AUTHOR_BYTES = 8

        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    }
}
