package fr.lillite.partage.core.net

import java.io.DataInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketOption
import java.net.StandardSocketOptions
import java.nio.channels.NetworkChannel
import java.nio.channels.SocketChannel

/**
 * TM-11: several sockets of this app on one TCP port. A listening socket marked with [allow] lets
 * [open] start connections from its own port. Marked only once it is bound, so that a port taken by
 * another of our listeners is still refused. The option exists on Linux and Android 13 or later.
 */
object SharedPort {
    private val option: SocketOption<Boolean>? by lazy {
        runCatching {
            SocketChannel.open().use { c ->
                @Suppress("UNCHECKED_CAST") // by name: the constant itself is unknown to older Androids
                c.supportedOptions().firstOrNull { it.name() == "SO_REUSEPORT" } as SocketOption<Boolean>?
            }
        }.getOrNull()
    }

    val supported: Boolean get() = option != null

    /** Lets connections start from the port of [listener], bound already. False when the system cannot. */
    fun allow(listener: NetworkChannel): Boolean {
        val o = option ?: return false
        return runCatching { listener.setOption(o, true) }.isSuccess
    }

    /** A socket on [port] (of [bind], null: any address), not connected yet. */
    fun open(bind: InetAddress?, port: Int): SocketChannel {
        val o = option ?: throw IOException("SO_REUSEPORT")
        val c = SocketChannel.open()
        try {
            c.setOption(StandardSocketOptions.SO_REUSEADDR, true)
            c.setOption(o, true)
            // closed at once: the same server can be asked again from the same port
            c.setOption(StandardSocketOptions.SO_LINGER, 0)
            return c.bind(if (bind != null) InetSocketAddress(bind, port) else InetSocketAddress(port))
        } catch (e: IOException) {
            c.close()
            throw e
        }
    }
}

/** A connection to a STUN server over TCP (RFC 8489, 6.2.2), from the listening port. */
private class StunLink(val server: InetSocketAddress, private val channel: SocketChannel, timeoutMs: Int) : AutoCloseable {
    private val input: DataInputStream

    init {
        try {
            channel.socket().connect(server, timeoutMs)
            channel.socket().soTimeout = timeoutMs
            input = DataInputStream(channel.socket().getInputStream())
        } catch (e: IOException) {
            channel.close()
            throw e
        }
    }

    /** Asks which public address and port the server sees; throws when it no longer answers. */
    fun ask(): InetSocketAddress {
        val tx = ByteArray(12).also { random.nextBytes(it) }
        channel.socket().getOutputStream().write(Stun.request(tx))
        val head = ByteArray(Stun.HEADER).also { input.readFully(it) }
        val length = ((head[2].toInt() and 0xFF) shl 8) or (head[3].toInt() and 0xFF)
        if (!Stun.isStun(head, head.size) || length > MAX_BODY) throw IOException("STUN")
        val all = head.copyOf(Stun.HEADER + length).also { input.readFully(it, Stun.HEADER, length) }
        return Stun.parse(all, all.size, tx) ?: throw IOException("STUN")
    }

    override fun close() { runCatching { channel.close() } }

    private companion object {
        const val MAX_BODY = 2_048
        val random = java.security.SecureRandom()
    }
}

/** Where the opening of a port without the box stands. */
sealed interface OutsideState {
    /** Nothing to do: the port is open already, or the opening is off. */
    data object Idle : OutsideState

    data object Trying : OutsideState

    /** Open from the Internet on [port], since [since] (wall clock, ms). */
    data class Open(val port: Int, val since: Long) : OutsideState

    data class Failed(val why: OutsideFailure) : OutsideState
}

/**
 * What the opening of a port without the box goes through, the same for every network of the app:
 * the STUN servers over TCP, and [test], the outside test (null when it has no answer) of a port,
 * asked from an address of ours (null: any), at the public address expected (null: whichever it is).
 */
class OutsideWays(
    val servers: List<String> = OutsidePort.STUN_TCP,
    val times: OutsidePort.Times = OutsidePort.Times(),
    /** Left to the box to open the port by itself, before a network that hears nothing of it has it tested. */
    val settleMs: Long = 45_000,
    val test: (Int, InetAddress?, InetAddress?) -> Boolean?,
)

enum class OutsideFailure {
    /** This Android cannot share the listening port. */
    NOT_SUPPORTED,

    /** Fewer than two STUN servers answered. */
    NO_SERVER,

    /** The operator gives another public port to each destination. */
    SYMMETRIC,

    /** The phone has its own public address: only a firewall stands in the way. */
    FIREWALL,

    /** The public port is known, but nobody gets in through it. */
    FILTERED,

    /** The outside test service did not answer. */
    NO_TEST,

    /** It was open, then lost. */
    LOST,
}

/**
 * TM-11: opens the TCP port of one network (« eMule », « BitTorrent ») where no box can: on mobile
 * data, or behind two boxes. As openMule does: from the listening port itself, two connections to
 * two STUN servers tell which public port the operator gave; the same one for both means that
 * others may come in by it. It is tested from the outside, and only then announced. The two
 * connections stay open, for as long as they last the operator keeps the port.
 *
 * One daemon thread while it is on; nothing is done on the caller's thread.
 */
@Suppress("TooManyFunctions") // one thread's work, step by step
class OutsidePort(
    private val owner: String,
    private val how: How,
    private val log: (String) -> Unit = {},
    private val times: Times = Times(),
) {
    /** What the network and the app provide. */
    interface How {
        /** The TCP port listened on now, null while the network does not run. */
        fun localPort(): Int?

        /** Address the network is bound to (a VPN's), null for any. */
        fun bind(): InetAddress? = null

        /** The port is already reached from the Internet: true, false, or null when nobody knows. */
        fun reachable(): Boolean?

        /** STUN servers over TCP, « host:port ». */
        fun servers(): List<String> = STUN_TCP

        /** The addresses of the phone. */
        fun ours(): Set<InetAddress> = emptySet()

        /** Whether [public] is reached from the outside; null without an answer. */
        fun test(public: InetSocketAddress): Boolean?
    }

    class Times(
        val connectMs: Int = 8_000,
        val keepMs: Long = 20_000,
        /** Between two tries to connect again to a server. */
        val reconnectMs: Long = 5_000,
        /** Without any server for this long, the port is taken for lost. */
        val lostMs: Long = 60_000,
        val testAgainMs: Long = 120_000,
        /** After a failure on the same network. */
        val retryMs: Long = 6 * 3_600_000L,
        /** After an open port was lost (another address, both servers gone), [LOST_TRIES] times in a row at most. */
        val againMs: Long = 60_000,
        /** The port is unknown (null) or open: looked at again after this. */
        val lookMs: Long = 60_000,
        /** An open port is tested again from time to time: what no longer lets anyone in is not kept. */
        val recheckMs: Long = 2 * 3_600_000L,
    )

    @Volatile var state: OutsideState = OutsideState.Idle
        private set

    /** The public port to announce, null: the listening port. Read by the network at its own pace. */
    val port: Int? get() = (state as? OutsideState.Open)?.port

    /** Times the port was opened since the start, and how long it stayed so (ms), for the diagnostic. */
    @Volatile var opened = 0
        private set

    @Volatile private var openBefore = 0L

    val openMs: Long get() = openBefore + ((state as? OutsideState.Open)?.let { System.currentTimeMillis() - it.since } ?: 0L).coerceAtLeast(0)

    private var worker: Thread? = null

    /** Opened on this network already: « reachable » then speaks of this opening, not of another way in. */
    @Volatile private var openedHere = false

    /** Lost in a row, without staying open for [Times.recheckMs] in between. */
    private var lost = 0

    /** For the diagnostic, with the connections that came in meanwhile. No address in it. */
    fun report(incoming: Long): String {
        val now = when (val s = state) {
            OutsideState.Idle -> "sans objet (port déjà ouvert, ou pas encore jugé fermé)"
            OutsideState.Trying -> "essai en cours"
            is OutsideState.Open -> "ouvert (${s.port})"
            is OutsideState.Failed -> "impossible (${s.why})"
        }
        return "port public sans la box : $now ; ouvert $opened fois, ${openMs / 60_000} min, $incoming connexions entrantes"
    }

    val running: Boolean @Synchronized get() = worker != null

    @Synchronized
    fun start() {
        if (worker != null) return
        worker = Thread({ work(Thread.currentThread()) }, "port-exterieur-$owner").apply {
            isDaemon = true
            start()
        }
    }

    /** Closes the connections (an interrupted channel closes by itself); the listening port is announced again. */
    @Synchronized
    fun stop() {
        val w = worker ?: return
        worker = null
        w.interrupt()
        openedHere = false
        lost = 0
        leave(OutsideState.Idle)
    }

    /** Another network: what was open is gone, and what failed may work. */
    @Synchronized
    fun networkChanged() {
        if (worker == null) return
        stop()
        start()
    }

    @Synchronized private fun current(me: Thread) = worker === me

    /** Sets the state for [me] only: a thread already replaced changes nothing. */
    @Synchronized
    private fun become(me: Thread, s: OutsideState): Boolean {
        if (worker !== me) return false
        leave(s)
        return true
    }

    private fun leave(s: OutsideState) {
        val before = state
        if (before is OutsideState.Open) openBefore += (System.currentTimeMillis() - before.since).coerceAtLeast(0)
        state = s
        if (s is OutsideState.Open) {
            opened++
            openedHere = true
        }
    }

    private fun work(me: Thread) {
        try {
            while (current(me)) Thread.sleep(round(me))
        } catch (_: InterruptedException) {
            // stopped
        }
    }

    /** One look at the port, and the opening when it is closed; returns the wait before the next one. */
    private fun round(me: Thread): Long {
        val local = how.localPort()
        if (local == null || NetGuard.why() != null) return times.lookMs
        if (!SharedPort.supported) {
            become(me, OutsideState.Failed(OutsideFailure.NOT_SUPPORTED))
            return times.retryMs
        }
        if (!openedHere && how.reachable() != false) return times.lookMs
        val held = ArrayList<StunLink>()
        val why = try {
            become(me, OutsideState.Trying)
            open(me, local, held)
        } catch (e: IOException) {
            log("$owner : port public perdu (${e.message})")
            OutsideFailure.LOST
        } finally {
            held.forEach { it.close() }
        }
        if (become(me, OutsideState.Failed(why))) log("$owner : pas de port public sans la box ($why)")
        return if (why == OutsideFailure.LOST && ++lost <= LOST_TRIES) times.againMs else times.retryMs
    }

    /** Returns only when it failed or the port was lost; [held] are the connections to close then. */
    private fun open(me: Thread, local: Int, held: MutableList<StunLink>): OutsideFailure {
        val servers = resolve()
        val seen = ArrayList<InetSocketAddress>()
        for (s in servers) {
            if (seen.size == 2) break
            connect(s, local)?.let { l ->
                held += l
                runCatching { l.ask() }.onSuccess { seen += it }.onFailure {
                    held -= l
                    l.close()
                }
            }
        }
        if (seen.size < 2) return OutsideFailure.NO_SERVER
        val public = seen[0]
        return when {
            public.address in how.ours() -> OutsideFailure.FIREWALL
            seen[0] != seen[1] -> OutsideFailure.SYMMETRIC
            else -> test(public, held) ?: hold(me, local, public, servers, held)
        }
    }

    /** Null when the port is open. */
    private fun test(public: InetSocketAddress, held: MutableList<StunLink>): OutsideFailure? {
        repeat(TESTS) { i ->
            when (testBeside(public, held)) {
                true -> return null
                false -> return OutsideFailure.FILTERED
                null -> if (i < TESTS - 1) keep(public, held, times.testAgainMs) { false }
            }
        }
        return OutsideFailure.NO_TEST
    }

    /** The test may wait its turn for minutes: it runs beside, and the connections are kept alive meanwhile. */
    private fun testBeside(public: InetSocketAddress, held: MutableList<StunLink>): Boolean? {
        val t = java.util.concurrent.FutureTask { how.test(public) }
        val runner = Thread(t, "port-exterieur-test").apply {
            isDaemon = true
            start()
        }
        try {
            keep(public, held, TEST_MAX_MS) { t.isDone }
            return if (t.isDone) runCatching { t.get() }.getOrNull() else null
        } finally {
            runner.interrupt()
        }
    }

    private fun keep(public: InetSocketAddress, held: MutableList<StunLink>, ms: Long, done: () -> Boolean) {
        val until = System.nanoTime() + ms * 1_000_000
        var next = System.nanoTime() + times.keepMs * 1_000_000
        while (!done() && System.nanoTime() < until) {
            Thread.sleep(minOf(times.keepMs, STEP_MS))
            if (System.nanoTime() >= next) {
                next += times.keepMs * 1_000_000
                if (!pulse(public, held) || held.isEmpty()) throw IOException("STUN")
            }
        }
    }

    /** Asks each server again, and lets go of those that no longer answer. False when the public port changed. */
    private fun pulse(public: InetSocketAddress, held: MutableList<StunLink>): Boolean {
        var same = true
        for (l in held.toList()) {
            val now = runCatching { l.ask() }.getOrNull()
            if (now == null) {
                held -= l
                l.close()
            } else if (now != public) same = false
        }
        return same
    }

    @Suppress("ReturnCount") // each reason to give the port up
    private fun hold(me: Thread, local: Int, public: InetSocketAddress, servers: List<InetSocketAddress>, held: MutableList<StunLink>): OutsideFailure {
        if (!become(me, OutsideState.Open(public.port, System.currentTimeMillis()))) return OutsideFailure.LOST
        log("$owner : port public ${public.port} ouvert sans la box (port local $local)")
        var alive = System.nanoTime()
        var tested = alive
        var next = 0
        while (current(me)) {
            Thread.sleep(if (held.size < 2) times.reconnectMs else beat())
            if (how.localPort() != local || NetGuard.why() != null) return OutsideFailure.LOST
            if (!pulse(public, held)) return OutsideFailure.LOST
            // the connection that is left keeps the public port while the other is made again
            if (held.size < 2) {
                val s = servers[next++ % servers.size]
                if (held.none { it.server == s }) connect(s, local)?.let { held += it }
            }
            val time = System.nanoTime()
            if (held.isNotEmpty()) alive = time
            if (time - alive > times.lostMs * 1_000_000) return OutsideFailure.LOST
            if (time - tested > times.recheckMs * 1_000_000) {
                tested = time
                lost = 0
                if (testBeside(public, held) == false) return OutsideFailure.FILTERED
            }
        }
        return OutsideFailure.LOST
    }

    /** Every network's messages leave together, so that the radio wakes up once for all. */
    private fun beat(): Long = times.keepMs - System.currentTimeMillis() % times.keepMs

    private fun connect(server: InetSocketAddress, local: Int): StunLink? = runCatching {
        NetGuard.check()
        StunLink(server, SharedPort.open(how.bind(), local), times.connectMs)
    }.onFailure { if (it is InterruptedException) throw it }.getOrNull()

    /** One IPv4 address per server, in a random order: they share the load of every phone. */
    private fun resolve(): List<InetSocketAddress> = how.servers().shuffled().mapNotNull { s ->
        runCatching {
            val i = s.lastIndexOf(':')
            val a = InetAddress.getAllByName(s.substring(0, i)).first { it is Inet4Address }
            InetSocketAddress(a, s.substring(i + 1).toInt())
        }.getOrNull()
    }.distinct()

    companion object {
        /** The addresses of this phone, on every interface. */
        fun ownAddresses(): Set<InetAddress> = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }.toSet()
        }.getOrDefault(emptySet())

        /** Public STUN servers that answer over TCP (the ones openMule uses). */
        val STUN_TCP = listOf("turn.cloudflare.com:3478", "stunserver2025.stunprotocol.org:3478", "stun.antisip.com:3478", "stun.voipia.net:3478")
        private const val TESTS = 3
        private const val TEST_MAX_MS = 300_000L
        private const val STEP_MS = 250L
        private const val LOST_TRIES = 2
    }
}
