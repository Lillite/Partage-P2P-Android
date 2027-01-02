package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts

/** A network a result or a transfer comes from. */
enum class NetworkId(val label: String) {
    BITTORRENT("BitTorrent"),
    ED2K("eD2k"),
    KAD("Kad"),
}

/**
 * Network-independent identity of a piece of content. Two results with the same
 * identity are the same file seen through different catalogues or networks.
 */
sealed interface ContentId {
    val key: String

    /** BitTorrent v1 info-hash, 40 lowercase hex characters. */
    data class BtInfoHash(val hex: String) : ContentId {
        init { require(HEX40.matches(hex)) { Texts.get("model.badHash") } }
        override val key get() = "btih:$hex"
    }

    /** eD2k MD4 root hash, 32 lowercase hex characters. */
    data class Ed2kHash(val hex: String) : ContentId {
        init { require(HEX32.matches(hex)) { "Empreinte eD2k invalide" } }
        override val key get() = "ed2k:$hex"
    }

    companion object {
        internal val HEX40 = Regex("[0-9a-f]{40}")
        internal val HEX32 = Regex("[0-9a-f]{32}")
    }
}

enum class Category { ALL, VIDEO, AUDIO, DOCUMENT, ARCHIVE, PROGRAM, IMAGE }

data class SearchQuery(
    val text: String,
    val category: Category = Category.ALL,
    val minSize: Long? = null,
    val maxSize: Long? = null,
    val extension: String? = null,
    /** Fewest sources, and fewest complete sources (eMule's filters; 0 = any). */
    val minSources: Int = 0,
    val minComplete: Int = 0,
    /** Audio/video filters, applied to results that carry the metadata (eMule: codec, bitrate, length). */
    val codec: String? = null,
    val minBitrate: Int = 0,
    val minDuration: Int = 0,
    /**
     * The work searched for, when known (from a media database): sites that take these identifiers
     * get them along with the words, which gives far more exact results.
     */
    val ids: WorkIds = WorkIds(),
    /** A season and an episode, for a series (0 = all). */
    val season: Int = 0,
    val episode: Int = 0,
    /** No words: a site's latest uploads (live feed), never typed by the user. */
    val recent: Boolean = false,
    /**
     * Other titles of the same work (other languages, romaji, forms without accents or subtitle…),
     * asked of each source one after the other once the main text has its first page, into the same
     * results (OE-1). Empty for every search typed by hand: nothing changes then.
     */
    val variants: List<String> = emptyList(),
    /**
     * RS-17: whether the work is a series (true) or a film (false), when a media database said so;
     * null for a search typed by hand. Sites with separate series and film searches use it.
     */
    val series: Boolean? = null,
) {
    /** The text with eMule's operators (AND, OR, NOT, quotes, parentheses). */
    val expr: SearchExpr = SearchExpr.parse(text)

    /** True when the text is more than a list of words: results of every network are checked against it. */
    val advanced: Boolean = !isLinkQuery(text) && SearchExpr.isAdvanced(text)

    val terms: List<String> = SearchExpr.positiveTerms(expr).distinct()

    /**
     * The searches for the other titles (OE-1, OE-9): same filters, season and episode as this one, but
     * their own text, no identifiers (the sites that search by number already had them with the main
     * text) and no further titles. [max] counts the other titles only.
     */
    fun variantQueries(max: Int = Int.MAX_VALUE): List<SearchQuery> {
        if (recent || max <= 0) return emptyList()
        // same words, same accents: the same search (accents count, eMule tells « é » from « e »)
        fun key(t: String) = t.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        val seen = HashSet<String>().apply { add(key(text)) }
        return variants.asSequence().map { it.trim() }.filter { it.isNotEmpty() && seen.add(key(it)) }
            .take(max).map { copy(text = it, ids = WorkIds(), variants = emptyList()) }.toList()
    }

    /** The text without operators, for catalogues that only take words (BitTorrent sites…). */
    val plainText: String = if (advanced) terms.joinToString(" ") else text

    init { require(text.isNotBlank() || recent) { Texts.get("model.emptySearch") } }

    companion object {
        /** A site's latest uploads, without words. */
        val RECENT by lazy { SearchQuery("", recent = true) }

        /** A link or a related/hash request rather than words: never matched against titles. */
        fun isLinkQuery(text: String): Boolean = text.trim().let {
            it.startsWith("ed2k:", true) || it.startsWith("related::", true) || it.startsWith("magnet:", true)
        }
    }
}

/** Identifiers of a work in the media databases (empty when unknown). IMDb with its « tt ». */
data class WorkIds(
    val imdb: String? = null,
    val tmdb: Int? = null,
    val tvdb: Int? = null,
    val tvmaze: Int? = null,
    val trakt: Int? = null,
    val douban: String? = null,
    val anilist: Int? = null,
    val mal: Int? = null,
    val anidb: Int? = null,
    val musicbrainz: String? = null,
    val year: Int? = null,
    // OE-40: numbers of the databases added by the OE list
    val simkl: Int? = null,
    val kitsu: Int? = null,
    val mangadex: String? = null,
    val steam: Int? = null,
    val igdb: String? = null,
    val openlibrary: String? = null,
    val itunes: Long? = null,
) {
    val isEmpty: Boolean get() = this == WorkIds()
}

/** Audio/video and community details some networks give with a result (eD2k servers, Kad). */
data class FileMeta(
    val codec: String? = null,
    /** Seconds. */
    val duration: Int = 0,
    /** kbit/s. */
    val bitrate: Int = 0,
    /** Average rating, 1 (fake) to 5 (excellent); 0 when none. */
    val rating: Int = 0,
    /** AICH root (base32) as given by the result, null when not given. */
    val aich: String? = null,
)

/** What the app already knows about a result: shown in colour, as eMule does. */
enum class HitMark(private val labelKey: String) {
    SHARED("hit.mark.shared"),
    DOWNLOADING("hit.mark.downloading"),
    DOWNLOADED("hit.mark.downloaded"),
    FAKE("hit.mark.fake"),
    SUSPECT("hit.mark.suspect"),

    /** RS-63: no source at several readings of its swarm in a row (kept, ranked lower). */
    DEAD("hit.mark.dead"),

    /** Downloaded here before, then deleted (CF-38). */
    DELETED("hit.mark.deleted"),
    ;

    /** In the user's language (CF-62). */
    val label: String get() = Texts.get(labelKey)
}

/** Marks of one merged result and why (shown in the result's detail). */
data class HitCheck(
    val marks: Set<HitMark> = emptySet(),
    val reasons: List<String> = emptyList(),
    /** RS-62, RS-69: plain facts shown in the detail without a warning (versions grouped, first and last seen). */
    val notes: List<String> = emptyList(),
    /** RS-63: why [HitMark.DEAD] is there (no source at the last readings, since when); null when not dead. */
    val dead: String? = null,
) {
    operator fun plus(o: HitCheck) = HitCheck(marks + o.marks, (reasons + o.reasons).distinct(), (notes + o.notes).distinct(), dead ?: o.dead)

    /** RS-63: the same without the dead mark: another report of the same file has sources. */
    fun alive(): HitCheck = if (HitMark.DEAD in marks || dead != null) copy(marks = marks - HitMark.DEAD, dead = null) else this
}

/** Looks at every report of one file (all networks) and says what is known about it. */
fun interface HitInspector {
    fun inspect(links: List<SearchHit>): HitCheck
}

/**
 * One result. [link] is what a transfer engine accepts: a magnet, an ed2k link,
 * or an HTTP(S) URL of a .torrent file.
 */
data class SearchHit(
    val title: String,
    val size: Long,
    val link: String,
    val network: NetworkId,
    val origin: String,
    val id: ContentId? = null,
    val sources: Int = 0,
    val completeSources: Int = 0,
    val pageUrl: String? = null,
    val meta: FileMeta? = null,
    /** When the source says the file was published (epoch milliseconds); null when it does not say (CF-37). */
    val published: Long? = null,
    /**
     * What the source itself knows about the file (RS-61 signs of a fake, RS-63 dead, RS-62 other
     * versions, from the local index's file lists), added to what the merged result shows.
     */
    val check: HitCheck = HitCheck(),
    /**
     * RS-62: results of different hashes that are one content (the versions grouped by the local
     * index) carry the same key and are shown as one result; null: grouped by their hash, as before.
     */
    val groupKey: String? = null,
    /** RS-26, RS-27: a report of the sources counted on the trackers and the DHT, never the link to download first. */
    val counted: Boolean = false,
    /** Given by a source whose hashes stay with it (a site with an account): its link comes before a public copy's. */
    val closed: Boolean = false,
) {
    /** A link that leads to the torrent without the DHT: a .torrent, or a magnet with its trackers. */
    val selfSufficient: Boolean get() = !link.startsWith("magnet:", ignoreCase = true) || namesATracker(link)

    companion object {
        private val TRACKER = Regex("[?&]tr[.=]", RegexOption.IGNORE_CASE)

        fun namesATracker(magnet: String): Boolean = TRACKER.containsMatchIn(magnet)
    }
}

enum class TransferState { QUEUED, METADATA, CHECKING, DOWNLOADING, STALLED, SEEDING, PAUSED, FINISHED, ERROR }

/**
 * Whether the main button of a transfer in this state is « resume » rather than « pause »: one stopped by an
 * error starts again that way, once its cause is gone.
 */
val TransferState.resumable: Boolean
    get() = this == TransferState.PAUSED || this == TransferState.FINISHED || this == TransferState.ERROR

data class TransferInfo(
    val id: String,
    val network: NetworkId,
    val name: String,
    val state: TransferState,
    val totalBytes: Long,
    val doneBytes: Long,
    val downRate: Long,
    val upRate: Long,
    val peers: Int,
    val seeds: Int,
    val etaSeconds: Long?,
    val error: String? = null,
) {
    val progress: Float get() = if (totalBytes <= 0) 0f else (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
}

/** Status line(s) an engine shows on the Networks screen. */
data class EngineStatus(
    val running: Boolean,
    val headline: String,
    val details: List<String> = emptyList(),
)

/**
 * Lower case, accents taken off, every run of other characters than letters and digits one space.
 * PF-E6: a name in plain ASCII (most of them) takes a fast path giving the same text, without
 * the Unicode decomposition and the two expressions: the Flux and the search read hundreds of
 * thousands of names.
 */
fun normalize(s: String): String = asciiNormalized(s)
    ?: java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(MARKS, "")
        .replace(NOT_WORD, " ")
        .trim()

private val MARKS = Regex("\\p{M}+")
private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")

/** [normalize] of a name in plain ASCII, or null when it holds another character. */
private fun asciiNormalized(s: String): String? {
    val out = StringBuilder(s.length)
    var gap = false
    for (c in s) {
        if (c.code >= ASCII_END) return null
        val lower = if (c in 'A'..'Z') c + ('a' - 'A') else c
        if (lower in 'a'..'z' || lower in '0'..'9') {
            if (gap && out.isNotEmpty()) out.append(' ')
            gap = false
            out.append(lower)
        } else {
            gap = true
        }
    }
    return out.toString()
}

private const val ASCII_END = 0x80
