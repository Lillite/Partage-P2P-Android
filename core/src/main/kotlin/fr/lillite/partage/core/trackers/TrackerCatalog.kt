package fr.lillite.partage.core.trackers

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What we know of one tracker. Nothing is ever deleted: a tracker that comes back is used again. */
@Serializable
enum class TrackerState {
    /** Answered our test honestly (valid reply, no peer for a random torrent). */
    ALIVE,
    /** Not tested by us yet: used only if a checked list currently carries it. */
    UNTESTED,
    /** Did not answer our last test. Retested every day for 30 days, then every week, forever. */
    DEAD,
    /** Gave peers for a torrent that does not exist: it invents peers. Never used. */
    FAKE_PEERS,
    /** Refuses torrents not registered on its own site: kept on its own torrents only. */
    REGISTERED_ONLY,
    /** Answered with a web page, an advert or a redirection to another site. */
    PARKED,
    /** Its name points to a private, local or reserved address. */
    LOCAL_ADDRESS,
    /** Its DNS says BitTorrent is refused on this name (BEP 34). */
    BEP34_DENY,
    /** Harmful according to a blacklist (fake seeds, flagged by antivirus software). */
    HARMFUL,
    /** Its operator asked to be left out, or retired it. Always respected. */
    OPT_OUT,
    /** Another spelling of [TrackerEntry.aliasOf]: one server is never announced to twice. */
    ALIAS,
}

@Serializable
data class TrackerEntry(
    val url: String,
    val family: TrackerFamily,
    /** Ids of the [TrackerSources] that list it today. */
    val sources: List<String> = emptyList(),
    /** Found in a torrent or a magnet seen by the app, or sent by a peer (BEP 28). */
    val harvested: Boolean = false,
    /** Epoch seconds. */
    val firstSeen: Long = 0,
    val lastTested: Long = 0,
    val lastAlive: Long = 0,
    /** Our last results, newest last: « o » answered, « x » did not (30 at most). */
    val history: String = "",
    /** Reply time of the last successful test, in milliseconds (0 = unknown). */
    val latencyMs: Int = 0,
    val state: TrackerState = TrackerState.UNTESTED,
    /** Why it is not used, in French, for the screen (blacklist reason or test result). */
    val reason: String? = null,
    val aliasOf: String? = null,
    /** Which address families answered our test (null = not tested on that family). */
    val ipv4: Boolean? = null,
    val ipv6: Boolean? = null,
    /** Addresses the name resolved to at the last test (to find two names for one server). */
    val ips: List<String> = emptyList(),
) {
    val key: String get() = TrackerUrl.parse(url)?.key ?: url

    /** Share of our recent tests it answered, 0 to 1 (unknown: 0.5). */
    val uptime: Double get() = if (history.isEmpty()) 0.5 else history.count { it == 'o' }.toDouble() / history.length

    /** Listed today by a list whose author checks the trackers. */
    val listedByVerifiedSource: Boolean
        get() = sources.any { TrackerSources.byId(it)?.kind == TrackerSources.Kind.VERIFIED }

    /**
     * May be added to a public torrent. A tracker our robot could not reach is still used while a
     * checked list carries it: the robot runs in a US data centre, and some trackers refuse those.
     */
    val usable: Boolean
        get() = when (state) {
            TrackerState.ALIVE -> true
            TrackerState.UNTESTED, TrackerState.DEAD -> listedByVerifiedSource
            else -> false
        }

    /** Ranking: our uptime first, then the number of lists that carry it, then the reply time. */
    val score: Double
        get() {
            val lat = if (latencyMs <= 0) 500 else latencyMs.coerceAtMost(5_000)
            val alive = if (state == TrackerState.ALIVE) 20.0 else 0.0
            return uptime * 100 + alive + sources.size.coerceAtMost(15) * 2 - lat / 100.0
        }
}

@Serializable
data class SourceStatus(
    val id: String,
    val ok: Boolean,
    val count: Int = 0,
    /** The address that answered (a mirror when the first failed). */
    val from: String? = null,
    val error: String? = null,
)

@Serializable
data class TrackerCatalog(
    val version: Int = VERSION,
    /** Epoch seconds. */
    val generatedAt: Long = 0,
    /** « robot » (our GitHub robot), « telephone » (built on the phone from the lists), « apk ». */
    val origin: String = "robot",
    val sources: List<SourceStatus> = emptyList(),
    val entries: List<TrackerEntry> = emptyList(),
) {
    val usable: List<TrackerEntry> get() = entries.filter { it.usable }

    fun toJson(): String = json.encodeToString(serializer(), this)

    /**
     * What the phones download (about a fifth of the full file): the usable trackers, and those
     * that must be refused when the app meets them in a torrent (harmful, invented peers,
     * registered-only, operator opt-out…). The robot's own memory (history, addresses, untested
     * raw candidates, dead entries no list carries) stays in the full catalogue.
     */
    fun forApp(): TrackerCatalog = copy(
        origin = origin,
        entries = entries.filter { it.usable || it.state in REFUSED }.map { it.copy(history = it.history.takeLast(10), ips = emptyList(), firstSeen = 0, lastTested = 0) },
    )

    /** One address per line, best first: the usable trackers, for people and other clients. */
    fun toText(): String = usable.sortedByDescending { it.score }.joinToString("\n") { it.url } + "\n"

    companion object {
        const val VERSION = 1
        /** States the app must recognise to refuse a tracker found in a torrent or sent by a peer. */
        val REFUSED = setOf(
            TrackerState.FAKE_PEERS, TrackerState.HARMFUL, TrackerState.OPT_OUT, TrackerState.REGISTERED_ONLY,
            TrackerState.PARKED, TrackerState.LOCAL_ADDRESS, TrackerState.BEP34_DENY,
        )
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; prettyPrint = false }

        fun fromJson(text: String): TrackerCatalog? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()
            ?.takeIf { it.version <= VERSION }
    }
}
