package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.SearchHit

/**
 * RS-139: the files the harvest has already seen, to tell how many FRESH files a word brought.
 * A fixed table of 64-bit keys (2 MB for 262 144 slots), never more memory; when three quarters
 * are taken it forgets everything and starts again (a file seen again is then counted fresh once).
 */
class SeenHashes(slotsPow2: Int = DEFAULT_SLOTS) {
    private val slots = Integer.highestOneBit(slotsPow2.coerceAtLeast(MIN_SLOTS))
    private val mask = slots - 1
    private val table = LongArray(slots)
    private var used = 0

    /** True when [hit] had not been seen (it is now). */
    fun add(hit: SearchHit): Boolean = add(keyOf(hit))

    @Synchronized
    fun add(key: Long): Boolean {
        val k = if (key == 0L) 1L else key
        var i = slotOf(k)
        while (table[i] != 0L) {
            if (table[i] == k) return false
            i = (i + 1) and mask
        }
        if (used >= slots / 4 * 3) {
            table.fill(0L)
            used = 0
            i = slotOf(k)
        }
        table[i] = k
        used++
        return true
    }

    @get:Synchronized val size: Int get() = used

    private fun slotOf(k: Long): Int = (k xor (k ushr SPREAD)).toInt() and mask

    companion object {
        const val DEFAULT_SLOTS = 1 shl 18
        private const val MIN_SLOTS = 16
        private const val SPREAD = 29
        private const val HEX_KEY = 16

        /** The two halves of the eD2k hash mixed into 64 bits, or a hash of the link for a hit without one. */
        fun keyOf(hit: SearchHit): Long {
            val hex = (hit.id as? ContentId.Ed2kHash)?.hex
            val hi = hex?.take(HEX_KEY)?.toULongOrNull(HEX_KEY)?.toLong()
            val lo = hex?.drop(HEX_KEY)?.toULongOrNull(HEX_KEY)?.toLong()
            return if (hi != null && lo != null) hi * MIX xor lo else hit.link.hashCode().toLong() shl Int.SIZE_BITS or hit.size
        }

        /** An odd constant (golden ratio), so two hashes that differ in one half never meet. */
        private const val MIX = -0x61c8864680b583ebL
    }
}

/**
 * RS-140, RS-149: the servers of the UDP harvest round. Only the chosen ones (every server when none
 * is chosen); a server silent [SILENT_ROUNDS] rounds in a row leaves the round for [REST_MS] (silence
 * may mean « nothing for these words »: 5 different words in a row without one answer is a server
 * that does not answer UDP searches, or no longer does).
 */
class HarvestRound(
    private val clock: () -> Long = System::currentTimeMillis,
    private val gapMs: Long = HarvestPace.UDP_GAP_MS,
) {
    private val silent = HashMap<String, Int>()
    private val restUntil = HashMap<String, Long>()
    private val askedAt = HashMap<String, Long>()

    /**
     * The servers of [all] this round asks, in their order: the [chosen] ones (all when empty), not
     * resting, and none asked less than [gapMs] ago (the 3 min of each server, whatever the lane did).
     */
    @Synchronized
    fun targets(all: List<String>, chosen: Set<String>): List<String> {
        val now = clock()
        restUntil.entries.removeIf { it.value <= now }
        askedAt.entries.removeIf { now - it.value >= gapMs }
        return all.filter { (chosen.isEmpty() || it in chosen) && it !in restUntil && it !in askedAt }
    }

    /** The round went out to [ids] now. */
    @Synchronized
    fun sent(ids: Collection<String>) {
        val now = clock()
        ids.forEach { askedAt[it] = now }
    }

    /** The round asked [asked]; [answered] are those that sent at least one answer. The servers set aside now. */
    @Synchronized
    fun answered(asked: Collection<String>, answered: Set<String>): List<String> {
        val aside = ArrayList<String>()
        for (id in asked) {
            if (id in answered) {
                silent.remove(id)
                continue
            }
            val n = (silent[id] ?: 0) + 1
            if (n < SILENT_ROUNDS) {
                silent[id] = n
            } else {
                silent.remove(id)
                restUntil[id] = clock() + REST_MS
                aside += id
                Journal.i("eMule moisson", "Serveur $id muet à $SILENT_ROUNDS rondes de moisson de suite : laissé de côté 24 h")
            }
        }
        return aside
    }

    /** Servers left out of the round now. */
    @get:Synchronized val resting: Int get() = restUntil.count { it.value > clock() }

    companion object {
        const val SILENT_ROUNDS = 5
        const val REST_MS = 24 * 3_600_000L

        /** RS-149: the chosen servers still in [known]; empty (every server) when none of them is. */
        fun effective(known: Collection<String>, chosen: Set<String>): Set<String> =
            if (chosen.isEmpty()) chosen else chosen.filterTo(LinkedHashSet()) { it in known }
    }
}

/**
 * RS-150: what each server brought the harvest (UDP rounds and TCP searches): its files in the last
 * hour and in all, the part of them that was new, and its last refusal. Bounded: [MAX_SERVERS] servers.
 */
class ServerYields(private val clock: () -> Long) {
    /** Why a server is out of the harvest. */
    enum class Refusal {
        /** Silent [HarvestRound.SILENT_ROUNDS] rounds in a row: out of the round for a day. */
        SILENT,

        /** It kept a search of the harvest unanswered: no TCP harvest on it until the next start. */
        MUTE,

        /** It complained ([Row.detail] holds its message): the server harvest stops until the next start. */
        MESSAGE,

        /** Lost just after a harvest search: the server harvest stops until the next start. */
        LOST,
    }

    /** One server: [lastHour] and [total] files, [fresh] of them new, [refusal] the last one (at [refusedAt], [detail] its message). */
    data class Row(
        val server: String,
        val lastHour: Int,
        val total: Long,
        val fresh: Long,
        val refusal: Refusal?,
        val refusedAt: Long,
        val detail: String? = null,
    ) {
        /** The part of its files that was new, 0 to 1. */
        val freshShare: Double get() = if (total == 0L) 0.0 else fresh.toDouble() / total
    }

    private class Tally {
        var total = 0L
        var fresh = 0L
        val recent = ArrayDeque<Pair<Long, Int>>()
        var refusal: Refusal? = null
        var refusedAt = 0L
        var detail: String? = null
    }

    private val by = LinkedHashMap<String, Tally>()

    /** [server] answered with [files] files, [fresh] of them new. */
    @Synchronized
    fun answered(server: String, files: Int, fresh: Int) {
        val t = tallyOf(server)
        t.total += files
        t.fresh += fresh
        t.recent.addLast(clock() to files)
        // answering again with files: its refusal is over
        if (files > 0) {
            t.refusal = null
            t.detail = null
        }
        trim(t)
    }

    /** [server] refused the harvest (or was set aside) for [why], [detail] its message. */
    @Synchronized
    fun refused(server: String, why: Refusal, detail: String? = null) {
        val t = tallyOf(server)
        t.refusal = why
        t.refusedAt = clock()
        t.detail = detail
    }

    /** Every server, the most productive in the last hour first. */
    @Synchronized
    fun rows(): List<Row> = by.map { (id, t) ->
        trim(t)
        Row(id, t.recent.sumOf { it.second }, t.total, t.fresh, t.refusal, t.refusedAt, t.detail)
    }.sortedWith(compareByDescending<Row> { it.lastHour }.thenByDescending { it.total })

    private fun tallyOf(server: String): Tally {
        val t = by.remove(server) ?: Tally()
        // the latest heard last: the oldest go first past the bound
        by[server] = t
        if (by.size > MAX_SERVERS) by.remove(by.keys.first())
        return t
    }

    private fun trim(t: Tally) {
        val since = clock() - HOUR_MS
        while (t.recent.firstOrNull()?.let { it.first < since } == true) t.recent.removeFirst()
    }

    companion object {
        const val MAX_SERVERS = 2_000
        private const val HOUR_MS = 3_600_000L
    }
}

/** RS-139: the words found in names (the DHT index, the Flux, the works searched), the most frequent first. */
object HarvestText {
    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")

    /** Longer than this is a hash or a glued name, not a word anyone types. */
    private const val MAX_CHARS = 30
    private const val YEAR_CHARS = 4
    private const val FIRST_YEAR = 1900
    private const val LAST_YEAR = 2099

    /** Words that are in every name and find nothing in particular (several languages). */
    val STOP = setOf(
        "the", "and", "for", "with", "from", "you", "your", "are", "was", "not", "all", "this", "that", "who", "what", "how", "why",
        "les", "des", "une", "pour", "avec", "dans", "par", "sur", "aux", "est", "qui", "que", "pas", "son", "ses", "mes", "tes",
        "del", "los", "las", "con", "por", "para", "una", "uno", "der", "die", "das", "und", "ein", "eine", "mit", "von", "den", "dem",
        "che", "per", "non", "gli", "della", "delle", "www", "com", "net", "org", "http", "https", "html", "torrent", "download",
    )

    /** Kept as a harvest word: 3 bytes at least, not a stop word, digits only for a year. */
    fun keep(w: String): Boolean {
        if (w.toByteArray(Charsets.UTF_8).size < HarvestWords.MIN_BYTES || w.length > MAX_CHARS || w in STOP) return false
        if (w.all { it.isDigit() }) return w.length == YEAR_CHARS && w.toInt() in FIRST_YEAR..LAST_YEAR
        return true
    }

    /** The [limit] words found in the most [names] (each name counted once per word). */
    fun wordsOf(names: List<String>, limit: Int = NAME_WORDS): List<String> {
        val counts = HashMap<String, Int>()
        for (n in names) n.lowercase().split(SPLIT).filter(::keep).toSet().forEach { counts.merge(it, 1, Int::plus) }
        return counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(limit).map { it.key }
    }

    const val NAME_WORDS = 300
}
