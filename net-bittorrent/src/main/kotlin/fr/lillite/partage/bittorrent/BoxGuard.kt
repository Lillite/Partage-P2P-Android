package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import kotlin.math.sqrt

/**
 * OPT-16: keeps the user's box (home router) standing while many peers are called.
 *
 * A box keeps one entry per connection in a table of its own, and the entry of a peer that never
 * answers stays there for minutes. Once the table is full, every *new* connection of the house
 * fails (web pages on the television included) while the ones already open go on, which is why
 * nothing shows it from inside a download.
 *
 * That difference is what is looked for. DHT nodes never asked before are asked: each is a new
 * entry. When most of them fall silent just after many peers were called, the calls stop and the
 * nodes that answered a moment ago ([BoxWitnesses]), whose entries are still there, are asked again:
 * if they answer, the table is full; if they are silent too, the line is cut and the box is not to
 * blame. The load that broke the box is remembered as its [Memory.ceiling], and a load it took
 * without a sign as [Memory.proven]: on a network never seen the calls start low and double each
 * time the pings confirm, on a known one they go straight there.
 *
 * The load ([load]) counts what the box sees: the peers connected, and two entries (µTP, then TCP)
 * for each peer called in the last [ENTRY_MS]. Without DHT nothing can be confirmed: calls beyond
 * the ordinary pace stop at [FIRST_CAP].
 *
 * Plain Kotlin, times in milliseconds; not thread-safe, the engine calls it under its lock.
 */
class BoxGuard(memory: Memory = Memory()) {
    /** What is known of the box of one network, kept between two runs. [ceiling] 0 = never seen to give way; [top]: the most tried on it. */
    @Serializable
    data class Memory(val proven: Int = 0, val ceiling: Int = 0, val at: Long = 0, val top: Int = MAX_CAP)

    /**
     * What the settings ask for. [hurry]: peers are wanted now for a download and the line has room for
     * more; [dht]: its nodes can be asked; [utpWaitMs]: how long a peer has to answer over µTP;
     * [answerMs]: how long the DHT nodes of this line take to answer, null when unknown.
     */
    data class Wanted(
        val perSecond: Int,
        val burst: Int,
        val boost: Int,
        val hurry: Boolean,
        val protect: Boolean = true,
        val dht: Boolean = true,
        val utpWaitMs: Int = BtSettings.UTP_CONNECT_MS,
        val answerMs: Int? = null,
    )

    /** What the engine may do until the next step. */
    data class Pace(val perSecond: Int, val boost: Int)

    override fun toString() = "box(charge $load, $nodes" +
        "${if (doubtSince != 0L) ", doute" else ""}${if (saturated) ", pleine" else ""}, $memory)"

    var memory: Memory = memory
        private set

    /** What the nodes asked say of the line. */
    val nodes = BoxAnswers()
    private val table = BoxLoad()

    /** Loads that went well in this session, and when: the last seconds before a silence were already too much. */
    private val wentWell = ArrayDeque<Pair<Long, Int>>()

    /** Time spent wanting answers with nobody left to ask. */
    private var deafMs = 0L
    private var steppedAt = 0L
    private var before = memory
    private var saturatedAt = 0L
    private var doubtSince = 0L

    /** When the doubt began, however many times it was looked into again. */
    private var doubtFrom = 0L
    private var doubtLoad = 0
    private var nearLimitSince = 0L

    /** The box gives way: calls are stopped until it answers again. */
    val saturated: Boolean get() = saturatedAt != 0L

    /** Whether the pings can tell anything here (enough known nodes answer). */
    val canary: Boolean get() = nodes.canary

    /** Entries our calls take in the box's table now, estimated. */
    val load: Int get() = table.load

    /** Pings to send to new nodes for the next [seconds], until the next step: each costs the box an entry. */
    fun pings(seconds: Int): Int {
        val perTwoSeconds = when {
            doubtSince != 0L -> 12
            saturated -> 5
            !canary -> if (nodes.resting) 0 else 8
            climbing -> QUICK_PINGS * 2
            calling || raiseDue -> 8
            else -> 0
        }
        return (perTwoSeconds * seconds + 1) / 2
    }

    /** Nodes that answered lately to ask again for the next [seconds]: only to tell a full table from a cut line. */
    fun witnesses(seconds: Int): Int = if (doubtSince != 0L) 3 * seconds else 0

    /** OPT-21: more is being tried than the box has ever shown it takes, so its answer is wanted at once. */
    private val climbing: Boolean get() = calling && memory.ceiling == 0 && load > memory.proven

    /** The limit has been used long enough to be tried a little higher, once the pings say that all is well. */
    private var raiseDue = false

    /** Many peers were called these last seconds: the only time when the box needs watching. */
    private val calling: Boolean get() = load >= MIN_LOAD / 2 && table.calledLately >= CALLS_WATCHED

    /** One step, about every second. [called]: peers called since the session started; [connected]: peers connected now. */
    fun step(now: Long, called: Long, connected: Int, wanted: Wanted): Pace {
        table.measure(now, called, connected)
        nodes.forget(now)
        if (!wanted.protect) {
            saturatedAt = 0
            endDoubt()
            return paceNow(now, wanted)
        }
        ageLimit(now)
        // in doubt, only what was sent since: the calls are stopped, a few pings lost by chance do not come twice
        val answers = nodes.fresh.count(now, doubtSince)
        if (answers != null) deafMs = 0 else if (pings(1) > 0 && steppedAt != 0L) deafMs += now - steppedAt
        steppedAt = now
        // nobody to ask: what was usual says nothing any more, the ordinary pace is back
        if (!wanted.dht || deafMs > DEAF_MS) nodes.forgetUsual()
        if (!wanted.dht) endDoubt()
        when {
            saturated -> recover(now, answers)
            doubtSince != 0L -> settle(now, answers)
            else -> {
                if (answers != null) watch(now, answers)
                if (doubtSince == 0L) proveSoon(now, wanted.utpWaitMs + UTP_TICK_MS)
            }
        }
        return paceNow(now, wanted)
    }

    /** The pace for [wanted] from what the last [step] saw: nothing new is learnt, however often it is asked. */
    fun paceNow(now: Long, wanted: Wanted): Pace = when {
        !wanted.protect -> Pace(if (wanted.hurry && load < BURST_LOAD) maxOf(wanted.perSecond, wanted.burst) else wanted.perSecond, wanted.boost)
        silentWhileClimbing(now, wanted.answerMs) -> Pace(0, 0)
        else -> pace(wanted)
    }

    /**
     * OPT-21: the last new nodes asked are silent while more than ever is being tried. Too few of them
     * to give a verdict, enough to wait for the next answers before calling anyone else. A line that answers late is given
     * its time, up to that of the verdict.
     */
    private fun silentWhileClimbing(now: Long, answerMs: Int?): Boolean {
        if (!canary || !climbing) return false
        val last = nodes.fresh.last(now, if (answerMs == null) WINDOW_TO_MS else (1_000L + answerMs * 2).coerceIn(DOUBTFUL_MS, WINDOW_TO_MS)) ?: return false
        return last.count.share <= nodes.usual * SILENT
    }

    private fun watch(now: Long, answers: BoxPings.Count) {
        val then = table.at(now - WINDOW_TO_MS)
        if (then >= MIN_LOAD && nodes.silent(answers)) {
            doubtSince = now
            doubtFrom = now
            doubtLoad = (table.at(now - WINDOW_FROM_MS) + then) / 2
            return
        }
        nodes.learn(answers.share, loaded = then >= MIN_LOAD)
        if (!canary || answers.share < nodes.usual * HEALTHY) return
        val held = if (memory.ceiling > 0) minOf(then, memory.ceiling) else then
        wentWell.addLast(now to then)
        while (wentWell.size > 1 && now - wentWell[1].first >= WINDOW_MS) wentWell.removeFirst()
        if (held > memory.proven) memory = memory.copy(proven = held)
        raise(now)
    }

    /**
     * OPT-21: a new node that answers is an entry the box has just taken. The last [QUICK_PINGS] are
     * enough to prove the load of that moment, without waiting for the whole window that a silence
     * needs: on a network never seen, the calls double in two seconds instead of five.
     */
    private fun proveSoon(now: Long, secondEntryMs: Long) {
        if (!canary || memory.ceiling > 0) return
        val last = nodes.fresh.last(now, QUICK_MS) ?: return
        if (last.count.share < nodes.usual * QUICK_HEALTHY) return
        val held = table.takenAt(last.since, secondEntryMs)
        if (held > memory.proven) memory = memory.copy(proven = held)
    }

    /** The calls are stopped: is the table full, is the line cut, or was it nothing? */
    private fun settle(now: Long, answers: BoxPings.Count?) {
        val known = nodes.known.count(now, doubtSince, MIN_WITNESSES)
        when {
            answers != null && answers.all >= SURE_PINGS && !nodes.silent(answers) -> endDoubt()

            // no node left to ask (DHT turned off, network lost): nothing can be told, the calls go on
            known == null -> if (now - doubtSince > DOUBT_MS) endDoubt()

            known.share >= WITNESSES -> when {
                answers != null && answers.all >= SURE_PINGS -> full(now)
                now - doubtSince > DOUBT_MS -> endDoubt()
            }

            // cut for good: the usual number of answers is learnt again when the line is back
            now - doubtFrom > GIVE_UP_MS -> {
                endDoubt()
                nodes.forgetUsual()
            }

            // the line is cut: the same question again until the nodes answer
            else -> doubtSince = now
        }
    }

    private fun endDoubt() {
        doubtSince = 0
        doubtFrom = 0
    }

    private fun full(now: Long) {
        before = memory
        saturatedAt = now
        // the load may have doubled within the window: the last one that went well for sure is closer to what broke it
        val sure = wentWell.lastOrNull { doubtFrom - it.first >= WINDOW_MS } ?: wentWell.firstOrNull()
        val broke = if (sure != null) minOf(doubtLoad, sure.second) else doubtLoad
        // a box that gives way again never gets more room than after the first time
        val found = minOf((broke * KEEP).toInt(), if (memory.ceiling > 0) memory.ceiling else Int.MAX_VALUE)
        memory = Memory(proven = 0, ceiling = found.coerceAtLeast(MIN_CEILING), at = memory.at)
        nearLimitSince = 0
        wentWell.clear()
        endDoubt()
    }

    /** The limit in force, its ceiling or the most tried so far, was a guess: used up for [RAISE_MS] without a sign, it may go up a little. */
    private fun ageLimit(now: Long) {
        val used = if (memory.ceiling > 0) load >= memory.ceiling * 0.7 else canary && load - table.connected >= memory.top * 0.7
        if (saturated || doubtSince != 0L || !used) {
            nearLimitSince = 0
            raiseDue = false
            return
        }
        if (nearLimitSince == 0L) nearLimitSince = now
        raiseDue = now - nearLimitSince >= RAISE_MS
    }

    private fun raise(now: Long) {
        if (!raiseDue) return
        raiseDue = false
        nearLimitSince = now
        val next = (if (memory.ceiling > 0) memory.ceiling else memory.top) * 6 / 5
        memory = when {
            memory.ceiling == 0 -> memory.copy(top = next.coerceAtMost(HIGHEST_CAP))
            next >= MAX_CAP -> memory.copy(ceiling = 0)
            else -> memory.copy(ceiling = next)
        }
    }

    private fun recover(now: Long, answers: BoxPings.Count?) {
        when {
            answers != null && answers.share >= nodes.usual * HEALTHY -> saturatedAt = 0

            // Entries last two minutes at most: still nothing, so it was the Internet access, not the calls.
            now - saturatedAt > GIVE_UP_MS -> {
                saturatedAt = 0
                memory = before
                nodes.forgetUsual()
            }
        }
    }

    /** The load allowed now, 0 = no known limit (the pings cannot tell). */
    private fun cap(): Int = when {
        memory.ceiling > 0 -> memory.ceiling
        canary -> (memory.proven * 2 + FIRST_CAP / 2).coerceIn(FIRST_CAP, memory.top + table.connected)
        else -> 0
    }

    private fun pace(w: Wanted): Pace {
        if (saturated || doubtSince != 0L) return Pace(0, 0)
        val cap = cap()
        val room = ((if (cap > 0) cap else maxOf(FIRST_CAP, memory.proven)) - load).coerceAtLeast(0) / ENTRIES_PER_CALL
        // the counters are up to two seconds old, and the pace holds until the next step: what is given now must last that long
        val perSecond = room / 3
        val fast = if (w.hurry && load < BURST_LOAD) maxOf(w.perSecond, w.burst) else w.perSecond
        if (cap == 0) return Pace(maxOf(w.perSecond, minOf(fast, perSecond)), w.boost)
        return Pace(minOf(fast, perSecond), minOf(w.boost, room))
    }

    companion object {
        /** A box forgets a connection never answered after two minutes (Linux's own delay, shorter elsewhere). */
        const val ENTRY_MS = 120_000L
        const val ENTRIES_PER_CALL = 2

        /** Load tried first on a network never seen; the smallest boxes hold about 1,000 entries. */
        const val FIRST_CAP = 800

        /** Beside the peers connected, what a box is not asked to take before it has shown for long that all is well. */
        const val MAX_CAP = 12_000

        /** Never more: far beyond what the ordinary pace fills (100 per second, 24,000 entries). */
        const val HIGHEST_CAP = 100_000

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
        const val WINDOW_MS = WINDOW_FROM_MS - WINDOW_TO_MS
        const val MIN_PINGS = 12

        /** Pings that prove a load at once, and the time they are given to answer. */
        const val QUICK_PINGS = 8
        const val QUICK_MS = 900L

        /** So few pings must do better than a whole window ([HEALTHY]): a box that refuses half of the new entries must not pass. */
        const val QUICK_HEALTHY = 0.85

        /** The same pings silent for this long, or longer on a slow line, hold the calls back until others answer. */
        const val DOUBTFUL_MS = 1_500L

        /** libtorrent gives up on µTP a little after the time set. */
        const val UTP_TICK_MS = 600L

        const val FIRST_WINDOWS = 5

        /** Those it takes to be sure that nodes the box does not know are all silent. */
        const val SURE_PINGS = 24

        /** Nodes known to the box that must have been asked, and the share of them that answers when the line is well. */
        const val MIN_WITNESSES = 5
        const val WITNESSES = 0.7

        /** A doubt that nothing can settle ends here. */
        const val DOUBT_MS = 30_000L

        /** Time without anybody to ask after which the pings no longer count. */
        const val DEAF_MS = 60_000L

        /** Pings after which a line where nobody answers is left alone for a while. */
        const val BLIND_PINGS = 120
        const val BLIND_REST_MS = 600_000L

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

/** What the nodes asked say of the line: those the box has never seen, those it knows, and how many usually answer. */
class BoxAnswers {
    /** Nodes never asked before, each a new entry in the box's table. */
    internal val fresh = BoxPings()

    /** Nodes that answered lately, asked again. */
    internal val known = BoxPings()

    /** Share of the new nodes that usually answer. */
    var usual = 0.0
        private set

    /** Windows [usual] was learnt from. */
    private var learnt = 0

    /** Pings sent for nothing: this line answers too few of them, they are only tried again from time to time. */
    private var blind = 0
    private var blindUntil = 0L

    val canary: Boolean get() = usual >= BoxGuard.USABLE
    val resting: Boolean get() = blindUntil != 0L

    override fun toString() = "réponses habituelles ${(usual * 100).toInt()} %, nœuds neufs $fresh, connus $known"

    fun asked(id: Long, now: Long) {
        fresh.sent(id, now)
        if (!canary) blind++
    }

    fun askedAgain(id: Long, now: Long) = known.sent(id, now)

    fun answered(id: Long) {
        fresh.answered(id)
        known.answered(id)
    }

    /** Old pings go; a line where too few nodes answer is not asked for ever, every ping costs an entry. */
    fun forget(now: Long) {
        fresh.forget(now)
        known.forget(now)
        if (canary) blind = 0
        if (resting && now >= blindUntil) {
            blindUntil = 0
            blind = 0
        } else if (!resting && blind >= BoxGuard.BLIND_PINGS) {
            blindUntil = now + BoxGuard.BLIND_REST_MS
        }
    }

    /** Far fewer answers than usual, and too few for it to be chance. */
    internal fun silent(a: BoxPings.Count): Boolean =
        canary && a.share <= usual * BoxGuard.SILENT && a.all * usual - a.answered >= 3.5 * sqrt(a.all * usual * (1 - usual))

    /** Follows the usual share of answers: the first windows count alike, then it goes up quickly and down slowly. */
    fun learn(share: Double, loaded: Boolean) {
        learnt++
        usual += (share - usual) * when {
            learnt <= BoxGuard.FIRST_WINDOWS -> 1.0 / learnt

            // a lucky handful of answers is not the usual
            share > usual -> 0.1

            // fewer answers under a load may be the box's doing: hardly the new usual
            loaded && share < usual * BoxGuard.HEALTHY -> 0.002

            else -> 0.02
        }
    }

    /** The line changed or came back: what is usual on it is learnt again. */
    fun forgetUsual() {
        usual = 0.0
        learnt = 0
    }
}

/** The pings sent these last seconds, and those answered. */
internal class BoxPings {
    private class Ping(val at: Long, var answered: Boolean = false)

    class Count(val answered: Int, val all: Int) {
        val share: Double get() = answered.toDouble() / all
    }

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

    /** Those sent after [since] and old enough to have been answered; null with fewer than [atLeast]. */
    fun count(now: Long, since: Long, atLeast: Int = BoxGuard.MIN_PINGS): Count? {
        val old = all.values.filter { now - it.at >= BoxGuard.WINDOW_TO_MS && it.at > since }
        return if (old.size < atLeast) null else Count(old.count { it.answered }, old.size)
    }

    class Last(val count: Count, val since: Long)

    /** The last [BoxGuard.QUICK_PINGS] sent at least [age] ago, and when the first of them left; null when there are not as many. */
    fun last(now: Long, age: Long): Last? {
        val old = all.values.filter { now - it.at >= age }.takeLast(BoxGuard.QUICK_PINGS)
        return if (old.size < BoxGuard.QUICK_PINGS) null else Last(Count(old.count { it.answered }, old.size), old.first().at)
    }

    override fun toString() = "${all.values.count { it.answered }}/${all.size}"
}

/**
 * The nodes that answered a moment ago: their entries are still in the box's table, so they answer
 * even when it is full. Asking one keeps its entry alive. Safe from any thread.
 */
internal class BoxWitnesses<N> {
    private val asked = LinkedHashMap<Long, N>()

    /** When each was last known to have an entry, the oldest first. */
    private val alive = LinkedHashMap<N, Long>()

    fun asked(id: Long, node: N): Unit = synchronized(this) {
        asked[id] = node
        while (asked.size > ASKED_MAX) asked.remove(asked.keys.first())
    }

    fun answered(id: Long, now: Long): Unit = synchronized(this) { keep(asked.remove(id) ?: return, now) }

    /** The [n] left alone the longest among those still in the table. */
    fun take(n: Int, now: Long): List<N> = synchronized(this) {
        alive.values.removeAll { now - it > ENTRY_KEPT_MS }
        alive.keys.take(n).onEach { keep(it, now) }
    }

    fun clear(): Unit = synchronized(this) {
        asked.clear()
        alive.clear()
    }

    private fun keep(node: N, now: Long) {
        alive.remove(node)
        alive[node] = now
        while (alive.size > MAX) alive.remove(alive.keys.first())
    }

    companion object {
        const val MAX = 30
        const val ASKED_MAX = 400

        /** The shortest time a box keeps a UDP exchange that has been answered. */
        const val ENTRY_KEPT_MS = 25_000L
    }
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

    /** What was really in the table at [time]: a peer's second entry, over TCP, only comes [secondEntryMs] after the first. */
    fun takenAt(time: Long, secondEntryMs: Long): Int {
        val second = calls.lastOrNull { it.first <= time - secondEntryMs }?.second ?: calls.first().second
        val first = calls.lastOrNull { it.first <= time }?.second ?: calls.first().second
        return (first + second - 2 * calls.first().second).coerceIn(0, 2_000_000).toInt()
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
        val same = old != null && old.ceiling == m.ceiling && old.top == m.top && m.proven in old.proven..old.proven * 5 / 4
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
