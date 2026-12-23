package fr.lillite.partage.core

/**
 * RS-26, RS-27: sources counted for the BitTorrent results that came without any (most sites
 * give a magnet only): the public trackers' UDP scrape and the DHT's BEP 33 scrape, asked for a
 * whole page of hashes at once. The search adds what they find to the result, as one more report.
 */
fun interface SourceCounter {
    /** Seeds and peers (seeds included) of the torrents of [hashes] (40 hex characters) that are known. */
    suspend fun count(hashes: List<String>): Map<String, Counted>
}

/** Sources found for one torrent: [peers] counts every peer, seeds included. */
data class Counted(val seeds: Int, val peers: Int)

object SourceCounting {
    /** Hashes asked in one round (one UDP scrape packet: BEP 15 allows 74). */
    const val BATCH = 74

    /** Wait between two rounds: the hashes of a page arrive together. */
    const val ROUND_MS = 1_500L

    /** Hashes counted per search at most: the first pages, the ones read (about 14 rounds). */
    const val MAX_PER_SEARCH = 1_000

    /** Once every source has answered, the counting goes on this long at most (the search shows « finished » then). */
    const val AFTER_END_MS = 60_000L

    /**
     * The hash to count for [hit] from [source], or null. Only a public magnet of a source without
     * account: a hash given by a private tracker or a site with an account never goes to the
     * public trackers nor to the DHT (it would announce a private torrent to everyone).
     */
    fun countable(hit: SearchHit, source: SearchSource, sourceCountable: Boolean = source.countable): String? {
        if (hit.network != NetworkId.BITTORRENT || hit.sources > 0 || !sourceCountable) return null
        val m = Links.parse(hit.link) as? ParsedLink.Magnet
        val hash = m?.infoHash?.takeUnless { PrivateTrackers.isPrivate(false, m.trackers) }
        return hash?.hex
    }

    /** The report that carries the sources found, merged with the result of the same hash ([hex] is its hash). */
    fun report(of: SearchHit, hex: String, c: Counted): SearchHit = SearchHit(
        title = of.title,
        size = of.size,
        // the site's own magnet (name, trackers): this report becomes the best link once it has the most sources
        link = of.link,
        network = NetworkId.BITTORRENT,
        origin = fr.lillite.partage.core.i18n.Texts.get("unified.countedSources"),
        id = ContentId.BtInfoHash(hex),
        sources = c.peers.coerceAtLeast(c.seeds),
        completeSources = c.seeds,
        counted = true,
    )

    /**
     * The hash of [hit] when it came from where it must stay private (a site with an account, an
     * indexer, a private tracker's magnet): that hash is never counted, even if a public site gives it too.
     */
    fun keptPrivate(hit: SearchHit, source: SearchSource, sourceCountable: Boolean = source.countable): String? {
        val hex = (hit.id as? ContentId.BtInfoHash)?.hex ?: (Links.parse(hit.link) as? ParsedLink.Magnet)?.infoHash?.hex
        if (hex == null || hit.network != NetworkId.BITTORRENT) return null
        val m = Links.parse(hit.link) as? ParsedLink.Magnet
        return hex.takeIf { !sourceCountable || (m != null && PrivateTrackers.isPrivate(false, m.trackers)) }
    }

    /** A search asks for counting only when one of its sources may give countable results. */
    fun worthCounting(sources: List<SearchSource>, notCountable: Set<String> = emptySet()): Boolean =
        sources.any { it.network == NetworkId.BITTORRENT && it.countable && it.name !in notCountable }
}
