package fr.lillite.partage.bittorrent.vuze.i2p

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.i2p.I2pAddr
import fr.lillite.partage.bittorrent.i2p.SamPrimarySession
import fr.lillite.partage.bittorrent.vuze.VuzeContact
import fr.lillite.partage.bittorrent.vuze.VuzeDht
import fr.lillite.partage.bittorrent.vuze.chat.VuzeChat
import fr.lillite.partage.core.BackgroundErrors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.Closeable
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * LF-19: BiglyBT's anonymous chat rooms (the « I2P » network of its chat), on a destination of our
 * own on the I2P router: the destination of the phone's BitTorrent over I2P is never the chat's, so
 * that nothing ties a room to the torrents. Its private key and the room identities are kept by
 * [identities] (the app seals them with the keystore); a room on I2P never shares the identity of
 * the room of the same name on the public network.
 *
 * [start] returns at once; the session opens on its own thread (a minute or two while the router
 * builds its tunnels) and is opened again after a failure, until [close].
 */
@Suppress("TooManyFunctions") // one owner for the session, its node, its chat and their saved state
class VuzeI2pChat(
    private val identities: VuzeChat.Identities,
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val opener: (String?) -> SamPrimarySession,
) : Closeable {
    enum class State { STARTING, RUNNING, FAILED, STOPPED }

    data class Status(val state: State, val nodes: Int, val error: String?)

    @Volatile private var session: SamPrimarySession? = null

    @Volatile private var node: VuzeI2pNode? = null

    @Volatile private var chat: VuzeChat? = null

    @Volatile private var state = State.STARTING

    @Volatile private var error: String? = null

    @Volatile private var closed = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("BitTorrent"))
    private val lock = Object()

    /** Called with a room's name when a message arrives in it. */
    @Volatile var onMessage: (String) -> Unit = {}

    /** Called once the chat runs (rooms can be opened again then). */
    @Volatile var onReady: (VuzeChat) -> Unit = {}

    private val worker = Thread({ run() }, "chat-biglybt-i2p").apply { isDaemon = true }

    fun start() {
        if (!worker.isAlive && !closed) worker.start()
    }

    /** The chat once the session runs, or null. */
    fun chat(): VuzeChat? = chat

    fun status(): Status = Status(if (closed) State.STOPPED else state, node?.table?.size() ?: 0, error)

    private fun run() {
        var wait = RETRY_MS
        while (!closed) {
            // what an earlier try left open (a join that failed after the session opened) never holds the session's name
            if (session != null) drop("nouvel essai")
            val ok = runCatching { openOnce() }.onFailure {
                state = State.FAILED
                error = it.message
                log("Chat BiglyBT anonyme : ${it.message}")
            }.isSuccess
            if (ok) {
                wait = RETRY_MS
                maintain()
            }
            if (closed) break
            sleep(wait)
            wait = (wait * 2).coerceAtMost(MAX_RETRY_MS)
        }
    }

    /** The session, with the saved key; a key the router refuses gives way to a new destination (said in the log). */
    private fun openSession(key: String?): SamPrimarySession {
        if (key == null) return opener(null)
        return try {
            opener(key)
        } catch (e: IllegalArgumentException) {
            log("Chat BiglyBT anonyme : clé de destination gardée illisible (${e.message}), nouvelle destination")
            opener(null)
        } catch (e: java.io.IOException) {
            if (e.message?.contains("INVALID_KEY") != true) throw e
            log("Chat BiglyBT anonyme : clé de destination refusée par le routeur, nouvelle destination")
            opener(null)
        }
    }

    private fun openOnce() {
        val saved = identities.load(STATE_KEY)?.let { runCatching { Bencode.decode(it) as? Map<*, *> }.getOrNull() }
        val s = openSession((saved?.get("k") as? ByteArray)?.toString(Charsets.US_ASCII))
        val nid = saved?.get("n") as? ByteArray
        val contacts = (saved?.get("c") as? List<*>).orEmpty().mapNotNull { m -> contactWithDest(m) }
        var built: VuzeI2pNode? = null
        // anything failing before the chat is published closes what was opened: the session's name stays free
        val (n, dht, c) = runCatching {
            val node = VuzeI2pNode(s.link, s.destination, VuzeI2pNode.CHAT_PORT, nid, clock).also { built = it }
            s.link.receive(scope, { d, p, data -> node.onRepliable(d, p, data) }, { data -> node.onRaw(data) }, { })
            val d = VuzeDht(node)
            Triple(node, d, VuzeChat(d, Scoped(identities), clock, log, anonymous = true))
        }.onFailure {
            built?.close()
            s.close()
        }.getOrThrow()
        c.onMessage = { room -> onMessage(room) }
        synchronized(lock) {
            if (closed) {
                c.close()
                n.close()
                s.close()
                return
            }
            session = s
            node = n
            chat = c
        }
        // at once, even during a join: closing the node answers its waiting requests, the join ends quickly
        s.onClosed = { if (!closed && session === s) drop("session I2P fermée par le routeur") }
        if (!s.isOpen) s.onClosed()
        save(s, n)
        if (session !== s) return
        state = State.RUNNING
        error = null
        // a short prefix only: the journal can leave the phone in a bug report, never the anonymous address with it
        log("Chat BiglyBT anonyme : destination ${I2pAddr.b32(requireNotNull(I2pAddr.hashOf(s.destination))).take(LOGGED_CHARS)}… prête")
        runCatching { onReady(c) }
        join(n, dht, contacts)
    }

    /** While the session lives: joins again when few nodes are known, saves the table now and then. */
    private fun maintain() {
        var lastSave = clock()
        var lastTick = clock()
        while (!closed) {
            // a session the router closed is seen within seconds: the rooms come back on a new one
            sleep(CHECK_MS)
            val s = session ?: return
            val n = node ?: return
            if (!s.isOpen) {
                drop("session I2P fermée par le routeur")
                return
            }
            if (clock() - lastTick < TICK_MS) continue
            lastTick = clock()
            if (n.table.size() < ENOUGH_NODES) runCatching { join(n, VuzeDht(n), emptyList()) }
            if (clock() - lastSave >= SAVE_MS) {
                save(s, n)
                lastSave = clock()
            }
        }
    }

    /** AZ pings to the saved contacts and BiglyBT's bootstrap node, then the I2P DHT's own find_node if few answered. */
    private fun join(n: VuzeI2pNode, dht: VuzeDht, saved: List<VuzeContact>) {
        val seeds = n.seeds(saved + n.table.all())
        dht.joinContacts(seeds)
        if (n.table.size() >= ENOUGH_NODES || closed) return
        val found = seeds.take(MAX_ASKED).map { n.findNodes(it) }.flatMap { f ->
            runCatching { f.get(n.timeoutMs + 1_000, TimeUnit.MILLISECONDS) }.getOrDefault(emptyList())
        }.distinctBy { it.address }.take(MAX_FOUND)
        if (found.isNotEmpty()) dht.joinContacts(found)
    }

    private fun save(s: SamPrimarySession, n: VuzeI2pNode) {
        val contacts = n.table.all().take(MAX_SAVED).map { c ->
            VuzeAz.encodeContact(c) + (c.i2p?.dest?.let { mapOf("d" to it) } ?: emptyMap())
        }
        runCatching { identities.save(STATE_KEY, Bencode.encode(mapOf("k" to s.privateKey, "n" to n.nid, "c" to contacts))) }
    }

    private fun contactWithDest(m: Any?): VuzeContact? {
        val c = VuzeAz.contact(m) ?: return null
        val d = ((m as Map<*, *>)["d"] as? ByteArray)?.toString(Charsets.US_ASCII)
        if (d != null && I2pAddr.hashOf(d)?.let(VuzeAz::hex) == c.i2p?.hash) c.i2p?.dest = d
        return c
    }

    private fun drop(why: String) {
        synchronized(lock) {
            chat?.let { runCatching { it.close() } }
            node?.let { runCatching { it.close() } }
            session?.let { runCatching { it.close() } }
            chat = null
            node = null
            session = null
        }
        state = State.FAILED
        error = why
        log("Chat BiglyBT anonyme : $why")
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    override fun close() {
        closed = true
        synchronized(lock) {
            val s = session
            val n = node
            if (s != null && n != null) save(s, n)
        }
        drop("arrêté")
        state = State.STOPPED
        scope.cancel()
        worker.interrupt()
    }

    /** The anonymous rooms' identities, kept apart from the public rooms' of the same name. */
    private class Scoped(private val base: VuzeChat.Identities) : VuzeChat.Identities {
        override fun load(room: String): ByteArray? = base.load(ROOM_PREFIX + room)

        override fun save(room: String, identity: ByteArray) = base.save(ROOM_PREFIX + room, identity)
    }

    companion object {
        /** The SAM session's name (its subsessions add « m », « q » and « r »). */
        const val SESSION_ID = "ppchat"

        /** Where the destination's key, our NID and the table are kept, among the identities. */
        const val STATE_KEY = "\u0000i2p-etat\u0000destination"
        const val ROOM_PREFIX = "\u0000i2p\u0000"

        /**
         * The session on this phone's router (SAM's TCP port, and its UDP port one below, as I2pDhtService);
         * [tunnels]: the I2CP options of the tunnels, those the user chose for I2P.
         */
        fun opener(samHost: InetAddress, samPort: Int, tunnels: String = SamPrimarySession.DEFAULT_TUNNELS): (String?) -> SamPrimarySession = { key ->
            SamPrimarySession.open(samHost, samPort, samPort - 1, SESSION_ID, VuzeI2pNode.CHAT_PORT, key, tunnels)
        }

        /** The key a room of the anonymous network is kept under among the rooms joined (its name with [ROOM_PREFIX]). */
        fun anonymousRoom(name: String): String = ROOM_PREFIX + name

        fun isAnonymous(key: String): Boolean = key.startsWith(ROOM_PREFIX)

        /** The room's name as BiglyBT knows it, from a key of the rooms joined. */
        fun nameOf(key: String): String = key.removePrefix(ROOM_PREFIX)

        private const val TICK_MS = 60_000L
        private const val CHECK_MS = 2_000L
        private const val LOGGED_CHARS = 6
        private const val SAVE_MS = 10 * 60_000L
        private const val RETRY_MS = 30_000L
        private const val MAX_RETRY_MS = 10 * 60_000L
        private const val ENOUGH_NODES = 8
        private const val MAX_ASKED = 8
        private const val MAX_FOUND = 32
        private const val MAX_SAVED = 64
    }
}
