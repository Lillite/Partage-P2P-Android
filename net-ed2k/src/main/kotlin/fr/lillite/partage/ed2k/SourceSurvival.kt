package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File

/**
 * AE-6: silences that reached [days] days with the source given time to answer ([asked]), and those that
 * ended by an answer ([back]); [minimum]: the app does not ask all of them again itself.
 */
data class SourceAge(val days: Int, val asked: Int, val back: Int, val minimum: Boolean)

/**
 * When a source last answered, by the calendar: jed2k dates its answers by the machine's [running] time,
 * and those read back from a file by the calendar.
 */
internal fun answeredAt(lastSeen: Long, now: Long, running: Long): Long = when {
    lastSeen == 0L || lastSeen > CALENDAR -> lastSeen
    else -> now - (running - lastSeen)
}

/** 2001 in milliseconds: no machine has been running that long. */
private const val CALENDAR = 1_000_000_000_000L

/** A followed source: its last answer, and the ages of the current silence already counted (one bit each). */
private class Source(var lastAnswer: Long, var counted: Int)

/** The files of [SourceSurvival]. */
private class SurvivalFiles(private val dir: File) {
    private val salt: ByteArray by lazy {
        val f = File(dir, SALT)
        val saved = runCatching { f.readBytes() }.getOrNull()?.takeIf { it.size == 16 }
        saved ?: ByteArray(16).also {
            java.security.SecureRandom().nextBytes(it)
            runCatching {
                dir.mkdirs()
                f.writeBytesAtomically(it)
            }
        }
    }

    fun fingerprint(address: String): String {
        val hash = java.security.MessageDigest.getInstance("SHA-256")
        hash.update(salt)
        return hash.digest(address.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }

    fun ids(): List<String> = dir.list().orEmpty().filter { it.endsWith(SUFFIX) }.map { it.removeSuffix(SUFFIX) }

    fun delete(id: String) {
        file(id).delete()
    }

    /** Reads the sources of download [id] in [known], and the answers not counted yet, by age, in [waiting]. */
    fun load(id: String, known: MutableMap<String, Source>, waiting: MutableMap<Int, Int>) {
        lines(file(id)).forEach { p ->
            if (p.firstOrNull() == WAITING) p.drop(1).mapNotNull { it.toIntOrNull() }.chunked(2).filter { it.size == 2 }.associateTo(waiting) { (days, n) -> days to n }
            if (p.size == 3) known[p[0]] = Source(p[1].toLongOrNull() ?: return@forEach, p[2].toIntOrNull() ?: return@forEach)
        }
    }

    fun save(id: String, known: Map<String, Source>, waiting: Map<Int, Int>) = write(file(id)) {
        val first = if (waiting.isEmpty()) "" else waiting.entries.joinToString(" ", "$WAITING ", "\n") { "${it.key} ${it.value}" }
        first + known.entries.joinToString("") { "${it.key} ${it.value.lastAnswer} ${it.value.counted}\n" }
    }

    fun save(totals: Map<Int, IntArray>) = write(File(dir, TOTALS)) { totals.entries.joinToString("") { "${it.key} ${it.value[0]} ${it.value[1]}\n" } }

    fun totals(ages: List<Int>): Map<Int, IntArray> {
        val saved = lines(File(dir, TOTALS)).mapNotNull { p -> p.mapNotNull { it.toIntOrNull() }.takeIf { it.size == 3 } }.associate { it[0] to intArrayOf(it[1], it[2]) }
        return ages.associateWith { saved[it] ?: IntArray(2) }
    }

    private fun write(f: File, text: () -> String) {
        runCatching {
            dir.mkdirs()
            f.writeTextAtomically(text(), sync = false)
        }.onFailure { Journal.w("eMule", "Suivi des sources impossible : ${f.name}", it) }
    }

    private fun file(id: String) = File(dir, id + SUFFIX)

    private fun lines(f: File): List<List<String>> = runCatching { f.readLines() }.getOrDefault(emptyList()).map { it.split(' ') }

    private companion object {
        const val SUFFIX = ".src"
        const val WAITING = "attente"
        const val TOTALS = "totaux.txt"
        const val SALT = "sel"
    }
}

/** What is known of the sources of one download, read once per run of eMule. */
private class Followed {
    val known = LinkedHashMap<String, Source>()

    /** How many silences an answer ended, by the age they had reached, not counted yet; negative age: the silence itself already is. */
    val answersWaiting = HashMap<Int, Int>()
    var ranFor = 0L
        private set
    private var lookedAt = 0L
    private var calendar = 0L

    /** jed2k's date of the last answer of each source it lists, and the fingerprint of its address. */
    private var listed = HashMap<String, Pair<String, Long>>()
    private var openBefore = emptySet<String>()

    /** The download runs, or not ([active]), at [running], [now] by the calendar. */
    fun goesOn(running: Long, now: Long, active: Boolean) {
        val ran = (running - lookedAt).coerceIn(0, LONGEST_STEP)
        val jumped = now - calendar - (running - lookedAt)
        // long asleep, or the clock was set: time to ask the sources again
        ranFor = if (!active || lookedAt == 0L || jumped !in -HOUR..DAY) 0 else ranFor + ran
        lookedAt = if (active) running else 0
        calendar = now
        // answers dated by a clock that was ahead
        known.values.forEach { if (it.lastAnswer > now + DAY) it.lastAnswer = now }
    }

    /**
     * The sources that answered since the last look, by fingerprint, with jed2k's date of the answer. Only a
     * date jed2k changed is one: both clocks drift apart while the phone sleeps.
     */
    fun answers(sources: Map<String, SourceSurvival.Sighting>, fingerprint: (String) -> String): Map<String, Long> {
        val before = listed
        listed = HashMap()
        val fresh = HashMap<String, Long>()
        for ((address, s) in sources) {
            val old = before[address]
            val key = old?.first ?: fingerprint(address)
            listed[address] = key to s.lastSeen
            if (s.lastSeen != 0L && s.lastSeen != old?.second) fresh[key] = s.lastSeen
        }
        return fresh
    }

    /** The sources with a connection open now and at the last look: a dead one is not being tried for that long. */
    fun stillOpen(sources: Map<String, SourceSurvival.Sighting>): Set<String> {
        val open = sources.filterValues { it.connected }.keys.mapNotNullTo(HashSet()) { listed[it]?.first }
        return open.intersect(openBefore).also { openBefore = open }
    }

    companion object {
        /** Longest time between two looks taken as running: past it, the app was asleep. */
        private const val LONGEST_STEP = 600_000L
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
    }
}

/**
 * AE-6: how many eMule sources answer again after a silence of 1, 3, 7, 14 and 30 days, to know whether
 * keeping them longer than a week is worth it. It only watches: which sources are saved and asked again
 * does not change. A source that answered once is followed until [ages] is over, listed by jed2k or not:
 * jed2k soon drops the dead ones, which must count as silent.
 *
 * The app does not ask all of them again itself: jed2k gives up one that failed ten times, and after a
 * restart it only comes back when a server, Kad or the source itself brings it. The figures are a minimum, and said to be one.
 *
 * A silence counts only once the download has run [WAIT] with a network, so that the source could have
 * been asked; an answer that ends a silence before that waits too, or short runs would only count answers.
 *
 * One file per download (a fingerprint of each address, its last answer, the ages already counted), one
 * for the totals. Addresses are not written in clear; the fingerprints stay in the app's own folder.
 */
internal class SourceSurvival(dir: File, private val ages: List<Int> = AGES) {
    /** What jed2k says of a source: its own date of the last answer (0: never), and whether a connection is open. */
    data class Sighting(val lastSeen: Long, val connected: Boolean = false)

    private val files = SurvivalFiles(dir)
    private val totals: Map<Int, IntArray> by lazy { files.totals(ages) }
    private val downloads = HashMap<String, Followed>()

    /**
     * What the sources of download [id] say [now] ([running]: the machine's running time), by address.
     * [active]: not paused, with a network.
     */
    @Synchronized fun look(id: String, sources: Map<String, Sighting>, now: Long, running: Long, active: Boolean) {
        // a phone that has just started without its date
        if (now < CALENDAR) return
        val d = downloads.getOrPut(id) { Followed().also { files.load(id, it.known, it.answersWaiting) } }
        d.goesOn(running, now, active)
        val answers = d.answers(sources, files::fingerprint)
        answers.forEach { (key, said) -> answered(key, answeredAt(said, now, running).coerceAtMost(now), d) }
        // jed2k dates the answers, not the data that follows: an open connection goes on answering
        val talking = d.stillOpen(sources).filter { key -> d.known[key]?.let { now - it.lastAnswer > Followed.HOUR } == true }
        talking.forEach { answered(it, now, d) }
        var changed = answers.isNotEmpty() || talking.isNotEmpty()
        if (d.ranFor >= WAIT) {
            val counted = count(d, now)
            if (counted) files.save(totals)
            val gone = d.known.values.removeIf { now - it.lastAnswer > (ages.last() + 1) * Followed.DAY }
            changed = changed || counted || gone
        }
        if (changed) files.save(id, d.known, d.answersWaiting)
    }

    /** Per age, all downloads together, since the first look. */
    @Synchronized fun ages(): List<SourceAge> = ages.map { d -> totals.getValue(d).let { SourceAge(d, it[0], it[1], minimum = true) } }

    /** Download [id] is over: its sources go, with the answers not counted yet; the totals stay. */
    @Synchronized fun forget(id: String) {
        downloads.remove(id)
        files.delete(id)
    }

    /** Only the downloads [ids] still exist. */
    @Synchronized fun keepOnly(ids: Set<String>) {
        files.ids().filter { it !in ids }.forEach { forget(it) }
    }

    private fun answered(key: String, at: Long, d: Followed) {
        val s = d.known[key]
        if (s == null) {
            // a download with more sources than that is followed on the first ones only
            if (d.known.size < MAX_PER_FILE) d.known[key] = Source(at, 0)
            return
        }
        if (at <= s.lastAnswer) return
        ages.forEachIndexed { i, days ->
            if (at - s.lastAnswer >= days * Followed.DAY) d.answersWaiting.merge(if (s.counted and (1 shl i) != 0) -days else days, 1, Int::plus)
        }
        s.lastAnswer = at
        s.counted = 0
    }

    private fun count(d: Followed, now: Long): Boolean {
        var changed = d.answersWaiting.isNotEmpty()
        for ((days, n) in d.answersWaiting) {
            val t = totals[kotlin.math.abs(days)] ?: continue
            if (days > 0) t[0] += n
            t[1] += n
        }
        d.answersWaiting.clear()
        for (s in d.known.values) {
            ages.forEachIndexed { i, days ->
                if (now - s.lastAnswer < days * Followed.DAY || s.counted and (1 shl i) != 0) return@forEachIndexed
                totals.getValue(days)[0]++
                s.counted = s.counted or (1 shl i)
                changed = true
            }
        }
        return changed
    }

    companion object {
        val AGES = listOf(1, 3, 7, 14, 30)

        /** A download that has run that long with a network has asked every source it keeps. */
        const val WAIT = 2 * Followed.HOUR
        private const val MAX_PER_FILE = 1_000
    }
}
