package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * OPT-16: keeps the user's box (home router) standing while many peers are called.
 *
 * A box keeps one entry per connection in a table of its own, and the entry of a peer that never
 * answers stays there for minutes. Once the table is full, every *new* connection of the house
 * fails (web pages on the television included) while the ones already open go on, which is why
 * nothing shows it from inside a download.
 *
 * What shows it: DHT nodes never asked before, named by those we know, each a new entry. When
 * most of them fall silent just after many peers were called, the calls stop until they
 * answer again (asked twice, so that a few lost packets are not taken for a full table), and the load that broke the box is remembered as its [Memory.ceiling]. A load the
 * box took without a sign is remembered too ([Memory.proven]): on a network never seen the calls
 * start low and double each time the pings confirm, on a known one they go straight there.
 *
 * The load ([load]) counts what the box sees: the peers connected, and two entries (µTP, then TCP)
 * for each peer called in the last [ENTRY_MS]. Without DHT nothing can be confirmed: calls beyond
 * the ordinary pace stop at [FIRST_CAP].
 *
 * Plain Kotlin, times in milliseconds; not thread-safe, the engine calls it under its lock.
 */
class BoxGuard(memory: Memory = Memory()) {
    /** What is known of the box of one network, kept between two runs. [ceiling] 0 = never seen to give way. */
    @Serializable
    data class Memory(val proven: Int = 0, val ceiling: Int = 0, val at: Long = 0)

    /** What the settings ask for. [hurry]: peers are wanted now for a download and the line has room for more. */
    data class Wanted(val perSecond: Int, val burst: Int, val unanswered: Int, val boost: Int, val hurry: Boolean, val protect: Boolean = true)

    /** What the engine may do until the next step. */
    data class Pace(val perSecond: Int, val unanswered: Int, val boost: Int)

    override fun toString() = "box(charge $load, réponses habituelles ${(normal * 100).toInt()} %, pings $pings${if (doubtSince != 0L) ", doute" else ""}${if (saturated) ", pleine" else ""}, $memory)"

    var memory: Memory = memory
        private set

    private val pings = BoxPings()
    private val table = BoxLoad()
    private var normal = 0.0
    private var before = memory
    private var saturatedAt = 0L
    private var doubtSince = 0L
    private var doubtLoad = 0
    private var nearCeilingSince = 0L

    /** The box gives way: calls are stopped until it answers again. */
    val saturated: Boolean get() = saturatedAt != 0L

    /** Whether the pings can tell anything here (enough known nodes answer). */
    val canary: Boolean get() = normal >= USABLE

    /** Entries our calls take in the box's table now, estimated. */
    val load: Int get() = table.load

    /** Pings to send to new nodes before the next step (every two seconds): each costs the box an entry. */
    val pingsWanted: Int get() = when {
        doubtSince != 0L -> 12
        saturated -> 5
        !canary || calling || raiseDue -> 8
        else -> 0
    }

    /** The ceiling has been used long enough to be tried a little higher, once the pings say that all is well. */
    private var raiseDue = false

    /** Many peers were called these last seconds: the only time when the box needs watching. */
    private val calling: Boolean get() = load >= MIN_LOAD / 2 && table.calledLately >= CALLS_WATCHED

    fun pingSent(id: Long, now: Long) = pings.sent(id, now)

    fun pingAnswered(id: Long) = pings.answered(id)

    /** One step, about every second. [called]: peers called since the session started; [connected]: peers connected now. */
    fun step(now: Long, called: Long, connected: Int, wanted: Wanted): Pace {
        table.measure(now, called, connected)
        pings.forget(now)
        if (!wanted.protect) {
            saturatedAt = 0
            doubtSince = 0
            return Pace(if (wanted.hurry && load < BURST_LOAD) maxOf(wanted.perSecond, wanted.burst) else wanted.perSecond, wanted.unanswered, wanted.boost)
        }
        ageCeiling(now)
        // in doubt, only what was sent since: the calls are stopped, a few pings lost by chance do not come twice
        val answers = pings.rate(now, doubtSince)
        when {
            saturated -> recover(now, answers)
            answers != null -> watch(now, answers)
        }
        return pace(wanted)
    }

    private fun watch(now: Long, answers: Double) {
        val then = table.at(now - WINDOW_TO_MS)
        val silent = canary && answers <= normal * SILENT
        if (silent && (then >= MIN_LOAD || doubtSince != 0L)) {
            if (doubtSince == 0L) {
                doubtSince = now
                doubtLoad = (table.at(now - WINDOW_FROM_MS) + then) / 2
                return
            }
            before = memory
            saturatedAt = now
            doubtSince = 0
            // a box that gives way again never gets more room than after the first time
            val found = minOf((doubtLoad * KEEP).toInt(), if (memory.ceiling > 0) memory.ceiling else Int.MAX_VALUE)
            // it gave way somewhere between the two ends of the window, and never below what it took before
            memory = Memory(proven = 0, ceiling = found.coerceAtLeast(MIN_CEILING), at = memory.at)
            nearCeilingSince = 0
            return
        }
        doubtSince = 0
        // fewer answers under a load may be the box's doing: they are not the new normal
        if (answers < normal * HEALTHY && then >= MIN_LOAD) return
        normal = maxOf(answers, normal * 0.98 + answers * 0.02)
        if (!canary || answers < normal * HEALTHY) return
        val held = if (memory.ceiling > 0) minOf(then, memory.ceiling) else then
        if (held > memory.proven) memory = memory.copy(proven = held)
        raise(now)
    }

    /** The ceiling was a guess: used up for [RAISE_MS] without a sign, it may go up a little. */
    private fun ageCeiling(now: Long) {
        if (memory.ceiling == 0 || saturated || load < memory.ceiling * 0.7) {
            nearCeilingSince = 0
            raiseDue = false
            return
        }
        if (nearCeilingSince == 0L) nearCeilingSince = now
        raiseDue = now - nearCeilingSince >= RAISE_MS
    }

    private fun raise(now: Long) {
        if (!raiseDue) return
        raiseDue = false
        nearCeilingSince = now
        val next = memory.ceiling * 6 / 5
        memory = memory.copy(ceiling = if (next >= MAX_CAP) 0 else next)
    }

    private fun recover(now: Long, answers: Double?) {
        when {
            answers != null && answers >= normal * HEALTHY -> saturatedAt = 0

            // Entries last two minutes at most: still nothing, so it was the Internet access, not the calls.
            now - saturatedAt > GIVE_UP_MS -> {
                saturatedAt = 0
                memory = before
                normal = 0.0
            }
        }
    }

    /** The load allowed now, 0 = no known limit (the pings cannot tell). */
    private fun cap(): Int = when {
        memory.ceiling > 0 -> memory.ceiling
        canary -> (memory.proven * 2 + FIRST_CAP / 2).coerceIn(FIRST_CAP, MAX_CAP + table.connected)
        else -> 0
    }

    private fun pace(w: Wanted): Pace {
        if (saturated || doubtSince != 0L) return Pace(0, 0, 0)
        val cap = cap()
        val room = ((if (cap > 0) cap else maxOf(FIRST_CAP, memory.proven)) - load).coerceAtLeast(0) / ENTRIES_PER_CALL
        // the counters are up to two seconds old: what is given now must last that long
        val perSecond = room / 2
        val fast = if (w.hurry && load < BURST_LOAD) maxOf(w.perSecond, w.burst) else w.perSecond
        if (cap == 0) return Pace(maxOf(w.perSecond, minOf(fast, perSecond)), w.unanswered, w.boost)
        return Pace(minOf(fast, perSecond), minOf(w.unanswered, room), minOf(w.boost, room))
    }

    companion object {
        /** A box forgets a connection never answered after two minutes (Linux's own delay, shorter elsewhere). */
        const val ENTRY_MS = 120_000L
        const val ENTRIES_PER_CALL = 2

        /** Load tried first on a network never seen; the smallest boxes hold about 1,000 entries. */
        const val FIRST_CAP = 800

        /** Never more beside the peers connected, whatever the box takes: what the ordinary pace of 100 per second fills in a minute. */
        const val MAX_CAP = 12_000

        /** Past this load the faster pace of the start gives way to the ordinary one. */
        const val BURST_LOAD = 6_000

        /** Under this load the calls cannot be what broke the line. */
        const val MIN_LOAD = 400
        const val MIN_CEILING = 300

        /** Peers called within [WINDOW_FROM_MS] from which the box is watched. */
        const val CALLS_WATCHED = 30

        /** Share of the load that broke the box kept as its ceiling: the rest of the house needs room too. */
        const val KEEP = 0.6

        /** Pings looked at: sent between these two moments ago. A node that answers later than this is lost. */
        const val WINDOW_FROM_MS = 9_000L
        const val WINDOW_TO_MS = 2_500L
        const val MIN_PINGS = 12

        /** Under this many nodes to ping, more are looked for soon. */
        const val FEW_NODES = 100

        /** Share of the nodes that must answer on a calm line for the pings to mean anything. */
        const val USABLE = 0.4

        /** Shares of the usual answers under which the box is given up for full, and over which it is well. */
        const val SILENT = 0.4
        const val HEALTHY = 0.7
        const val GIVE_UP_MS = 180_000L
        const val RAISE_MS = 600_000L
    }
}

/** The pings sent to new nodes these last seconds, and those answered. */
private class BoxPings {
    private class Ping(val at: Long, var answered: Boolean = false)

    private val all = LinkedHashMap<Long, Ping>()

    fun sent(id: Long, now: Long) {
        all[id] = Ping(now)
    }

    fun answered(id: Long) {
        all[id]?.answered = true
    }

    fun forget(now: Long) {
        all.values.removeAll { now - it.at > BoxGuard.WINDOW_FROM_MS }
    }

    /** Share answered of those sent after [since] and old enough to have been; null with too few of them. */
    fun rate(now: Long, since: Long): Double? {
        val old = all.values.filter { now - it.at >= BoxGuard.WINDOW_TO_MS && it.at > since }
        return if (old.size < BoxGuard.MIN_PINGS) null else old.count { it.answered }.toDouble() / old.size
    }

    override fun toString() = "${all.values.count { it.answered }}/${all.size}"
}

/** What our calls take in the box's table, now and these last seconds. */
private class BoxLoad {
    private val calls = ArrayDeque<Pair<Long, Long>>()
    private val loads = ArrayDeque<Pair<Long, Int>>()

    var load = 0
        private set
    var connected = 0
        private set

    /** Peers called within [BoxGuard.WINDOW_FROM_MS]. */
    var calledLately = 0L
        private set

    fun measure(now: Long, called: Long, connected: Int) {
        this.connected = connected
        if (calls.isNotEmpty() && called < calls.last().second) calls.clear() // a new session counts from 0
        calls.addLast(now to called)
        while (calls.size > 1 && now - calls[1].first >= BoxGuard.ENTRY_MS) calls.removeFirst()
        calledLately = called - (calls.lastOrNull { now - it.first >= BoxGuard.WINDOW_FROM_MS } ?: calls.first()).second
        load = connected + BoxGuard.ENTRIES_PER_CALL * (called - calls.first().second).coerceAtMost(1_000_000).toInt()
        loads.addLast(now to load)
        while (loads.size > 1 && now - loads[1].first >= BoxGuard.WINDOW_FROM_MS) loads.removeFirst()
    }

    fun at(time: Long): Int = loads.lastOrNull { it.first <= time }?.second ?: loads.first().second
}

/** DHT nodes named by others and not asked by us yet, for [BoxGuard]'s pings. Safe from any thread. */
internal class FreshNodes {
    private val waiting = LinkedHashMap<String, DhtNode>()
    private val used = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > 5_000
    }

    val size: Int get() = synchronized(this) { waiting.size }

    /** The newest are kept: a node seen lately is more likely to be there. */
    fun add(nodes: List<DhtNode>): Unit = synchronized(this) {
        nodes.filter { it.port > 0 && ':' !in it.host && it.host !in used }.forEach { waiting[it.host] = it }
        while (waiting.size > MAX) waiting.remove(waiting.keys.first())
    }

    fun take(): DhtNode? = synchronized(this) {
        val key = waiting.keys.lastOrNull() ?: return null
        used[key] = Unit
        waiting.remove(key)
    }

    companion object {
        const val ENOUGH = 150
        const val MAX = 400
    }
}

/** The boxes met ([BoxGuard.Memory]), by network, in a small file; a ceiling is forgotten after [KEEP_DAYS]. */
internal class BoxMemory(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true }
    private val known: MutableMap<String, BoxGuard.Memory> = runCatching { json.decodeFromString<Map<String, BoxGuard.Memory>>(file.readText()) }.getOrDefault(emptyMap()).toMutableMap()

    fun of(network: String?): BoxGuard.Memory {
        val m = known[name(network ?: return BoxGuard.Memory())] ?: return BoxGuard.Memory()
        // the box may have been changed, or was having a bad day
        return if (m.ceiling > 0 && clock() - m.at > KEEP_DAYS * 86_400_000L) BoxGuard.Memory(proven = m.ceiling, at = m.at) else m
    }

    /** Written only when it changes noticeably, at most [MAX_BOXES] networks. */
    fun save(network: String?, m: BoxGuard.Memory) {
        val key = name(network ?: return)
        val old = known[key]
        if (old == null && m == BoxGuard.Memory()) return
        val same = old != null && old.ceiling == m.ceiling && m.proven in old.proven..old.proven * 5 / 4
        if (same) return
        known[key] = m.copy(at = clock())
        while (known.size > MAX_BOXES) known.remove(known.minBy { it.value.at }.key)
        runCatching { file.writeTextAtomically(json.encodeToString(known.toMap())) }
    }

    /** Networks are told apart by a fingerprint: nothing in the file says where the phone was. */
    private fun name(network: String): String =
        MessageDigest.getInstance("SHA-256").digest(network.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    companion object {
        const val KEEP_DAYS = 7
        const val MAX_BOXES = 50
    }
}
