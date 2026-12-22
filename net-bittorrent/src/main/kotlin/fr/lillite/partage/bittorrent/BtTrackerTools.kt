package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.Serializable

// Lot 3b, trackers (LD-1 to LD-7). Pure pieces: the engine gives them what libtorrent says and
// applies what they decide. A private torrent never gets a tracker from here (LD-36).

/** LD-1: how the trackers of one torrent are doing, worst first. */
enum class TrackerHealth(private val labelKey: String) {
    NONE("bt.btTrackerTools.aucunTracker"),
    ERROR("bt.btTrackerTools.trackerErreur"),
    NONE_WORKING("bt.btTrackerTools.aucunTrackerMarche"),
    WARNING("bt.trackerHealth.warning.label"),
    OK("bt.trackerHealth.ok.label"),
    ;
    val label: String get() = Texts.get(labelKey)

    companion object {
        /**
         * ERROR: at least one tracker failed its last announce. NONE_WORKING: none answered yet
         * (or all failed). WARNING: a tracker answered with a message (« warning message »).
         */
        fun of(rows: List<TrackerRow>): TrackerHealth = when {
            rows.isEmpty() -> NONE
            rows.none { it.working } && rows.all { it.fails > 0 } -> NONE_WORKING
            rows.none { it.working || it.updating } -> NONE_WORKING
            rows.any { it.fails > 0 && !it.working } -> ERROR
            rows.any { it.working && it.message.isNotBlank() } -> WARNING
            else -> OK
        }
    }
}

/** LD-1: a filter of the torrent list by the state of the trackers, or by one tracker host. */
@Serializable
data class TrackerFilter(
    val kind: Kind = Kind.ALL,
    /** For [Kind.HOST]: the host (« tracker.example.org »), compared without case. */
    val host: String = "",
) {
    enum class Kind(private val labelKey: String) {
        ALL("bt.btOverview.tous"),
        ERROR("bt.btTrackerTools.trackerErreur"),
        WARNING("bt.kind.warning.label"),
        NONE_WORKING("bt.btTrackerTools.aucunTrackerMarche"),
        HOST("bt.btTrackerTools.trackerPrecis"),
        ;

        val label: String get() = Texts.get(labelKey)
    }

    fun matches(t: BtTorrent, health: TrackerHealth?): Boolean = when (kind) {
        Kind.ALL -> true

        Kind.ERROR -> health == TrackerHealth.ERROR

        Kind.WARNING -> health == TrackerHealth.WARNING

        // a torrent without any tracker has none that works either
        Kind.NONE_WORKING -> health == TrackerHealth.NONE_WORKING || health == TrackerHealth.NONE

        Kind.HOST -> t.trackerHosts.any { it.equals(host.trim(), ignoreCase = true) }
    }

    companion object {
        /** Count of torrents behind each filter, hosts included, for the chips (LD-1). */
        fun counts(all: List<BtTorrent>, health: Map<String, TrackerHealth>): Map<TrackerFilter, Int> {
            val out = LinkedHashMap<TrackerFilter, Int>()
            for (k in Kind.entries.filter { it != Kind.HOST }) {
                val f = TrackerFilter(k)
                out[f] = all.count { f.matches(it, health[it.id]) }
            }
            all.flatMap { it.trackerHosts }.map { it.lowercase() }.groupingBy { it }.eachCount().toSortedMap()
                .forEach { (h, n) -> out[TrackerFilter(Kind.HOST, h)] = n }
            return out
        }
    }
}

/** LD-2: what each tracker says of the swarm (BEP 48 scrape and announce replies). */
data class TrackerCounts(val complete: Int, val incomplete: Int, val downloaded: Int) {
    companion object {
        /** -1 = unknown in libtorrent: the best known value per field. */
        fun of(values: List<TrackerCounts>): TrackerCounts? {
            val known = values.filter { it.complete >= 0 || it.incomplete >= 0 || it.downloaded >= 0 }
            if (known.isEmpty()) return null
            return TrackerCounts(
                known.maxOf { it.complete }, known.maxOf { it.incomplete }, known.maxOf { it.downloaded },
            )
        }
    }
}

/** LD-3: replace a tracker address (or only its host) everywhere. */
object TrackerReplace {
    /**
     * The new list of [urls] with [from] replaced by [to]. [from] is a whole address, or a host
     * alone (then the scheme, port, path and passkey of each address stay). Null: nothing to change.
     */
    fun apply(urls: List<String>, from: String, to: String): List<String>? {
        val f = from.trim()
        val t = to.trim()
        if (f.isEmpty() || t.isEmpty() || f == t) return null
        val hostOnly = "://" !in f
        var changed = false
        val out = urls.map { u ->
            val n = if (hostOnly) replaceHost(u, f, t) else if (u.trim() == f) t else u
            if (n != u) changed = true
            n
        }
        return if (changed) out.distinct() else null
    }

    private fun replaceHost(url: String, from: String, to: String): String {
        val m = HOST.find(url) ?: return url
        val host = m.groupValues[2]
        if (!host.equals(from, ignoreCase = true)) return url
        return url.replaceRange(m.groups[2]!!.range, to)
    }

    /**
     * A private torrent is touched only when the old address is already its own (a passkey or
     * address change of its tracker); [mayTouch] says whether [torrentUrls] may change at all.
     */
    fun mayTouch(isPrivate: Boolean, torrentUrls: List<String>, from: String): Boolean = !isPrivate || touches(torrentUrls, from)

    /** One of [urls] is [from] (a whole address, or an address on the host [from]). */
    fun touches(urls: List<String>, from: String): Boolean {
        val f = from.trim()
        if (f.isEmpty()) return false
        return if ("://" in f) urls.any { it.trim() == f } else urls.any { TrackerRule.hostOf(it) == f.lowercase() }
    }

    private val HOST = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*://)(?:[^@/]*@)?([^:/?#]+)")
}

/** LD-5: trackers the app added that the daily catalogue now refuses (dead or harmful). */
object TrackerPrune {
    /**
     * Among [added] (added by the app to one torrent, never its own trackers), those to take off:
     * refused by the catalogue. The torrent's own trackers are never in [added].
     */
    fun dead(added: Collection<String>, ownOfTorrent: Collection<String>, refused: (String) -> Boolean): List<String> =
        added.filter { it !in ownOfTorrent && refused(it) }
}

/** LD-6: settings for every torrent of one tracker host, applied at the add and on demand. */
@Serializable
data class TrackerRule(
    /** Host of the tracker, « tracker.example.org » (a sub-domain matches too). */
    val host: String,
    val downloadLimit: Int = 0,
    val uploadLimit: Int = 0,
    val ratio: Float? = null,
    val seedMinutes: Int? = null,
    val category: String = "",
    val tags: Set<String> = emptySet(),
    val endAction: EndAction? = null,
) {
    fun matches(hosts: Collection<String>): Boolean {
        val h = host.trim().lowercase().removePrefix(".")
        if (h.isEmpty()) return false
        return hosts.any { x -> x.lowercase().let { it == h || it.endsWith(".$h") } }
    }

    /** The add choices with this rule's values where the add screen and the add rules left them empty. */
    fun applyTo(o: AddOptions): AddOptions = o.copy(
        downloadLimit = if (o.downloadLimit == 0) downloadLimit else o.downloadLimit,
        uploadLimit = if (o.uploadLimit == 0) uploadLimit else o.uploadLimit,
        ratioTarget = o.ratioTarget ?: ratio,
        seedMinutes = o.seedMinutes ?: seedMinutes,
        category = o.category.ifBlank { category },
        tags = o.tags + tags,
        endAction = o.endAction ?: endAction,
    )

    companion object {
        /** The first rule that matches one of the torrent's tracker hosts. */
        fun first(rules: List<TrackerRule>, hosts: Collection<String>): TrackerRule? = rules.firstOrNull { it.matches(hosts) }

        /** Host of a tracker address, lower case. */
        fun hostOf(url: String): String? = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://(?:[^@/]*@)?([^:/?#]+)")
            .find(url.trim())?.groupValues?.get(1)?.lowercase()
    }
}

/** LD-7: a torrent replaced by a newer version (tracker message or RSS feed). */
object Superseded {
    private val MESSAGES = listOf(
        "unregistered", "not registered", "torrent not found", "trumped", "replaced", "deleted",
        "dupe", "duplicate", "nuked", "torrent has been removed", "infohash not found",
    )

    /** A tracker message meaning the torrent is no longer the right one. */
    fun byTracker(message: String): Boolean {
        val m = message.lowercase()
        return MESSAGES.any { it in m }
    }

    /**
     * An RSS item that is a newer version of [name]: same title once versions, tags and
     * separators are taken off, and a higher « v2 », « REPACK », « PROPER » or later date.
     */
    fun byFeed(name: String, item: String): Boolean {
        if (name.equals(item, ignoreCase = true)) return false
        val a = base(name)
        val b = base(item)
        if (a.isEmpty() || a != b) return false
        return rank(item) > rank(name)
    }

    /**
     * The newest feed item for each name of [names] (several thousand items: each title is
     * cleaned once, then looked up by its base).
     */
    fun newerOf(names: List<String>, items: List<String>): Map<String, String> {
        val byBase = items.distinct().groupBy { base(it) }
        val out = HashMap<String, String>()
        for (n in names) {
            val a = base(n)
            if (a.isEmpty()) continue
            val r = rank(n)
            byBase[a]?.filter { !it.equals(n, ignoreCase = true) && rank(it) > r }?.maxByOrNull { rank(it) }?.let { out[n] = it }
        }
        return out
    }

    private val VERSION_TAGS = Regex("""\b(v\d+|repack\d*|proper|real|rerip|\d{4}[.-]\d{2}[.-]\d{2})\b""")
    private val BRACKETS = Regex("""\[[^]]*]|\([^)]*\)""")
    private val SEPARATORS = Regex("[._\\-]+")
    private val SPACES = Regex("""\s+""")
    private val VERSION = Regex("""\bv(\d+)\b""")
    private val TAGS = listOf("repack", "proper", "real", "rerip").map { Regex("""\b$it\d*\b""") }

    private fun base(s: String): String = s.lowercase()
        .replace(VERSION_TAGS, " ")
        .replace(BRACKETS, " ")
        .replace(SEPARATORS, " ")
        .replace(SPACES, " ").trim()

    private fun rank(s: String): Int {
        val l = s.lowercase()
        val v = VERSION.find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        return v * 10 + TAGS.count { it.containsMatchIn(l) }
    }
}
