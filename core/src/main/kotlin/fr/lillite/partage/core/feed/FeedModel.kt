package fr.lillite.partage.core.feed

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.normalize
import kotlinx.serialization.Serializable

/**
 * The networks a feed can bring items from (cahier Flux, architecture multi-réseaux). Each one
 * plugs into the Flux through a [FeedConnector]; Usenet, DDL and IRC come with their own
 * chantiers, without a new screen.
 */
@Serializable
enum class FeedNetwork(val label: String) {
    TORRENT("Torrent"),
    ED2K("eMule"),
    USENET("Usenet"),
    DDL("DDL"),
    IRC("IRC"),
}

/** One place an item was seen: a feed, a connected site, the live feed (FX-1: three feeds, one item). */
@Serializable
data class FeedSeen(
    val sourceId: String,
    val sourceName: String,
    val at: Long,
    /** The item's page or link on that source, when it differs. */
    val link: String? = null,
)

/**
 * An item of the Flux, common to every network (FX-1, FX-9): what arrived, where from, and what
 * the user did with it. [key] identifies the release across sources so it shows once.
 */
@Serializable
data class FeedItem(
    val key: String,
    val network: FeedNetwork,
    val title: String,
    /** Bytes, -1 when the source does not say. */
    val size: Long = -1,
    /** When the source published it (ms since 1970), or when it was received. */
    val published: Long,
    /** When the app first received it. */
    val received: Long = published,
    val category: String = "",
    val description: String = "",
    /** The release's page on the site. */
    val page: String? = null,
    val magnet: String? = null,
    val torrentUrl: String? = null,
    /** BitTorrent info-hash (hex, lower case). */
    val infoHash: String? = null,
    val ed2k: String? = null,
    val nzbUrl: String? = null,
    /** Other links (DDL hosts, XDCC packs…). */
    val links: List<String> = emptyList(),
    val seeders: Int = -1,
    val peers: Int = -1,
    /** Free attributes (Torznab/Newznab: imdb, tvdbid, grabs, freeleech…). */
    val attrs: Map<String, String> = emptyMap(),
    val seen: List<FeedSeen> = emptyList(),
    val read: Boolean = false,
    val favorite: Boolean = false,
    /** « À voir plus tard » (FX-7). */
    val later: Boolean = false,
    /** Masked by the user (FX-10): out of every list unless asked. */
    val hidden: Boolean = false,
    /** RS-43: files of the torrent once its metadata is known (BEP 9 or the local DHT index), -1 before. */
    val files: Int = -1,
    /** RS-43: when the app last counted its sources on the public trackers and the DHT (0: never). */
    val countedAt: Long = 0,
    /** RS-43: when the app last asked peers for its metadata (BEP 9), whatever the answer (0: never). */
    val metaTriedAt: Long = 0,
    /**
     * RS-43: never counted nor asked to peers: it came from a source that keeps its hashes private
     * (a site with an account, a source flagged not countable, I2P), or its metadata showed a private
     * torrent. Sticky: a later public copy of the same release does not clear it.
     */
    val noCount: Boolean = false,
    /** Its links were given by a site with an account: downloaded with them only, private from the start. */
    val closed: Boolean = false,
) {
    /**
     * What the search looks in (FX-2): title, category, release group and description. PF-E6:
     * worked out when asked, not kept by each item: with the Flux kept forever, a lazy value per
     * item and its text once searched took tens of megabytes of the app's memory.
     */
    val searchable: String get() = normalize(searchedText)

    /** PF-E6: the text [searchable] is made from, before it is normalized. */
    val searchedText: String get() =
        listOf(title, category, attrs["group"].orEmpty(), description.take(DESCRIPTION_SEARCHED)).joinToString(" ")

    val sourceIds: Set<String> get() = seen.mapTo(LinkedHashSet()) { it.sourceId }

    /** PF-E6: [sourceIds] is empty, without making the set. */
    val noSource: Boolean get() = seen.isEmpty()

    /** PF-E6: some source of [sourceIds] is not in [ids], without making the set. */
    fun hasSourceOutside(ids: Set<String>): Boolean = seen.any { it.sourceId !in ids }

    /** The first source it came from, for the list. */
    val firstSource: String get() = seen.firstOrNull()?.sourceName.orEmpty()

    companion object {
        private const val DESCRIPTION_SEARCHED = 2_000

        /**
         * The release's identity: its info-hash, ed2k hash or NZB link when known, otherwise
         * its normalized title and size, so the same release from two feeds is one item.
         */
        fun keyOf(title: String, size: Long, infoHash: String? = null, ed2k: String? = null, nzbUrl: String? = null): String = when {
            !infoHash.isNullOrBlank() -> "btih:" + infoHash.lowercase()
            !ed2k.isNullOrBlank() -> "ed2k:" + ed2kHash(ed2k)
            !nzbUrl.isNullOrBlank() -> "nzb:$nzbUrl"
            else -> "t:" + normalize(title) + "|" + size
        }

        private fun ed2kHash(link: String): String =
            Regex("ed2k://\\|file\\|[^|]*\\|\\d+\\|([0-9a-fA-F]{32})").find(link)?.groupValues?.get(1)?.lowercase() ?: link
    }
}

/** How the list is sorted (FX-5). */
enum class FeedSort(private val key: String) {
    DATE("feed.sort.date"),
    SIZE("feed.sort.size"),
    SEEDERS("feed.sort.seeders"),
    NAME("feed.sort.name"),
    SOURCE("feed.sort.source"),

    /** RS-43: the whole swarm (sources and clients), the real popularity; the unknown ones last. */
    POPULARITY("feed.sort.popularity"),

    /** RS-43: the smallest first, the unknown sizes last. */
    SIZE_ASC("feed.sort.sizeAsc"),

    /** RS-43: the most files first, the unknown counts last. */
    FILES("feed.sort.files"),
    ;

    /** The words shown for it, in the user's language (CF-62). */
    val label: String get() = Texts.get(key)
}

/** The filters of the list (FX-4), all combinable; empty sets mean « all ». */
@Serializable
data class FeedFilter(
    /** Search text (FX-2): words, "phrase", -excluded, joker*. */
    val text: String = "",
    val networks: Set<FeedNetwork> = emptySet(),
    val sources: Set<String> = emptySet(),
    val categories: Set<String> = emptySet(),
    /** Bytes; 0 = no bound. */
    val minSize: Long = 0,
    val maxSize: Long = 0,
    /** Only items received after this time (ms); 0 = all. */
    val since: Long = 0,
    val unreadOnly: Boolean = false,
    val favoritesOnly: Boolean = false,
    val laterOnly: Boolean = false,
    /** Shows the masked items too. */
    val withHidden: Boolean = false,
) {
    val isEmpty: Boolean get() = this == FeedFilter()
}

/** A filter kept under a name (FX-4 « vues »). */
@Serializable
data class FeedView(val name: String, val filter: FeedFilter, val sort: String = FeedSort.DATE.name)

/**
 * An alert (FX-3, FX-17): a search of the Flux that notifies as soon as a new item matches.
 * It never downloads anything; a rule does that, when the user writes one.
 */
@Serializable
data class FeedAlert(
    val id: Long,
    val name: String,
    val text: String,
    val networks: Set<FeedNetwork> = emptySet(),
    val sources: Set<String> = emptySet(),
    val enabled: Boolean = true,
    val created: Long = 0,
    /** Items found since the user last opened the alert. */
    val fresh: List<String> = emptyList(),
    val lastHit: Long = 0,
) {
    fun filter() = FeedFilter(text = text, networks = networks, sources = sources)
}

/** A folder of feeds (FX-12), in the user's order. */
@Serializable
data class FeedFolder(val name: String, val sources: List<String> = emptyList())

/** These folders and [name], with [sources] put in it: never two folders of one name, nor a feed twice in one (PN-32). */
fun List<FeedFolder>.withFolder(name: String, sources: List<String> = emptyList()): List<FeedFolder> {
    val own = name.trim()
    if (own.isEmpty()) return this
    val at = indexOfFirst { it.name.trim() == own }
    if (at < 0) return this + FeedFolder(own, sources.distinct())
    return mapIndexed { i, f -> if (i == at) f.copy(sources = (f.sources + sources).distinct()) else f }
}
