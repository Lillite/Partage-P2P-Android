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
    /** RS-147: the name of an eD2k server (« host:port »), null when the list does not know it. */
    private val serverName: (String) -> String? = { null },
    /** RS-148: the items of each server (by its source id) the Flux holds; the live feed's own when none is given. */
    private val serverCounts: () -> Map<String, Int> = { live.via.counts().mapKeys { serverSourceId(it.key) } },
) : FeedConnector {
    override val network = FeedNetwork.TORRENT

    override fun sources(): List<FeedSourceInfo> {
        val on = origins()
        val items = live.items.value
        val counts = items.groupingBy { it.origin }.eachCount()
        val origins = FeedOrigin.entries.filter { it.name in on }.map { o ->
            FeedSourceInfo(id = sourceId(o), name = Texts.get("live.connector", o.label), network = networkOf(o), account = o == FeedOrigin.ACCOUNTS, itemCount = counts[o] ?: 0)
        }
        if (FeedOrigin.ED2K.name !in on) return origins
        // RS-148: each server that gave files, a part of the eD2k origin (for the filters)
        val parent = sourceId(FeedOrigin.ED2K)
        val mark = parent + SERVER_MARK
        return origins + serverCounts().entries.filter { it.key.startsWith(mark) }.sortedByDescending { it.value }.map { (id, n) ->
            val s = id.removePrefix(mark)
            FeedSourceInfo(id = id, name = serverLabel(s, serverName(s)), network = FeedNetwork.ED2K, itemCount = n, parent = parent)
        }
    }

    override fun latest(): List<FeedItem> {
        val on = origins()
        if (on.isEmpty()) return emptyList()
        val from = since()
        val shut = notCountable()
        // RS-147: a file first seen on Kad that a server gave too names that server (while the servers are on)
        val servers = FeedOrigin.ED2K.name in on
        return live.items.value.filter { it.origin.name in on && it.at >= (from[it.origin.name] ?: 0) }.map { i ->
            toItem(i, shut, if (servers) live.via.of(i) else emptyMap(), serverName)
        }
    }

    companion object {
        fun sourceId(o: FeedOrigin): String = "direct:${o.name}"

        /** RS-147, RS-148: what parts the id of a server from the id of its origin. */
        const val SERVER_MARK = "/"

        /** RS-148: the source id of one eD2k server (« host:port »), a part of the eD2k origin. */
        fun serverSourceId(server: String): String = sourceId(FeedOrigin.ED2K) + SERVER_MARK + server

        /** RS-148: the origin a server's source id is a part of, null for any other source. */
        fun parentOf(id: String): String? = sourceId(FeedOrigin.ED2K).takeIf { id.startsWith(it + SERVER_MARK) }

        /** RS-147: « eD2k server Name (host:port) », or its address alone when its name is not known. */
        fun serverLabel(server: String, name: String?): String = Texts.get("live.server", if (name.isNullOrBlank()) server else "$name ($server)")

        private fun networkOf(o: FeedOrigin): FeedNetwork = if (o == FeedOrigin.KAD || o == FeedOrigin.ED2K) FeedNetwork.ED2K else FeedNetwork.TORRENT

        /**
         * [i] as an item of the Flux; RS-147: seen too on each server of [via] (when each one first
         * gave it), named by [serverName].
         */
        fun toItem(
            i: fr.lillite.partage.core.FeedItem,
            notCountable: Set<String> = emptySet(),
            via: Map<String, Long> = emptyMap(),
            serverName: (String) -> String? = { null },
        ): FeedItem {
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
                seen = listOf(FeedSeen(sourceId(i.origin), Texts.get("live.connector", i.origin.label), i.at, h.pageUrl)) +
                    via.map { (s, at) -> FeedSeen(serverSourceId(s), serverLabel(s, serverName(s)), at) },
            )
        }
    }
}
