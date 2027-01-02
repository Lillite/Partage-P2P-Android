package fr.lillite.partage.core.feed

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.FeedOrigin
import fr.lillite.partage.core.LiveFeed
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.i18n.Texts

/**
 * FX-26: the live feed (what our DHT and Kad nodes come across, the sites' latest uploads) in
 * the Flux, for the origins the user turned on only ([FeedSettings.liveOrigins], none by
 * default: the DHT alone brings thousands of names an hour). Nothing is asked to any site here:
 * the live feed keeps its own rhythms and care rules.
 */
class LiveFeedConnector(
    private val live: LiveFeed,
    private val origins: () -> Set<String>,
    /** When each origin was turned on: what the live feed saw before stays out. */
    private val since: () -> Map<String, Long> = { emptyMap() },
    /**
     * RS-43: names of the sources whose hashes are never counted (a site flagged not countable, one
     * reached over I2P): their items are marked [FeedItem.noCount] as they enter the Flux.
     */
    private val notCountable: () -> Set<String> = { emptySet() },
) : FeedConnector {
    override val network = FeedNetwork.TORRENT

    override fun sources(): List<FeedSourceInfo> {
        val on = origins()
        val counts = live.items.value.groupingBy { it.origin }.eachCount()
        return FeedOrigin.entries.filter { it.name in on }.map { o ->
            FeedSourceInfo(id = sourceId(o), name = Texts.get("live.connector", o.label), network = networkOf(o), account = o == FeedOrigin.ACCOUNTS, itemCount = counts[o] ?: 0)
        }
    }

    override fun latest(): List<FeedItem> {
        val on = origins()
        if (on.isEmpty()) return emptyList()
        val from = since()
        val shut = notCountable()
        return live.items.value.filter { it.origin.name in on && it.at >= (from[it.origin.name] ?: 0) }.map { toItem(it, shut) }
    }

    companion object {
        fun sourceId(o: FeedOrigin): String = "direct:${o.name}"

        private fun networkOf(o: FeedOrigin): FeedNetwork = if (o == FeedOrigin.KAD || o == FeedOrigin.ED2K) FeedNetwork.ED2K else FeedNetwork.TORRENT

        fun toItem(i: fr.lillite.partage.core.FeedItem, notCountable: Set<String> = emptySet()): FeedItem {
            val h = i.hit
            val btih = (h.id as? ContentId.BtInfoHash)?.hex
            val ed2k = (h.id as? ContentId.Ed2kHash)?.hex
            val network = if (h.network == NetworkId.BITTORRENT) FeedNetwork.TORRENT else FeedNetwork.ED2K
            return FeedItem(
                key = FeedItem.keyOf(h.title, h.size, infoHash = btih, ed2k = ed2k),
                network = network,
                title = h.title,
                size = h.size,
                published = h.published ?: i.at,
                page = h.pageUrl,
                magnet = h.link.takeIf { it.startsWith("magnet:") },
                torrentUrl = h.link.takeIf { it.startsWith("https://") || it.startsWith("http://") },
                infoHash = btih,
                ed2k = h.link.takeIf { it.startsWith("ed2k://") },
                seeders = h.sources.takeIf { it > 0 } ?: -1,
                // RS-43: a site with an account, a source that keeps its hashes private, a private tracker's magnet
                noCount = i.origin == FeedOrigin.ACCOUNTS || h.origin in notCountable || FeedEnrich.privateMagnet(h.link),
                closed = h.closed,
                seen = listOf(FeedSeen(sourceId(i.origin), Texts.get("live.connector", i.origin.label), i.at, h.pageUrl)),
            )
        }
    }
}
