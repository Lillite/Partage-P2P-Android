package fr.lillite.partage.search

import fr.lillite.partage.core.feed.FeedConnector
import fr.lillite.partage.core.feed.FeedEnrich
import fr.lillite.partage.core.feed.FeedItem
import fr.lillite.partage.core.feed.FeedNetwork
import fr.lillite.partage.core.feed.FeedSeen
import fr.lillite.partage.core.feed.FeedSourceInfo
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * The torrent feeds of [RssAutomation] plugged into the Flux (FX-1): its items, read at each
 * feed's own pace with its anti-overload rules, become [FeedItem]s. Nothing is fetched here:
 * the Flux only takes what the feeds already brought.
 */
class RssFeedConnector(private val rss: RssAutomation, private val now: () -> Long = System::currentTimeMillis) : FeedConnector {
    override val network = FeedNetwork.TORRENT

    override fun sources(): List<FeedSourceInfo> {
        val t = now()
        return rss.feeds.map { f ->
            val h = rss.health(f)
            val paused = rss.pausedMinutes(f, t)
            FeedSourceInfo(
                id = f.url, name = f.name, network = network, enabled = f.enabled,
                account = rss.isPrivate(f),
                lastRead = h.lastOk,
                nextRead = if (f.enabled) t + rss.waitMinutes(f, t) * 60_000L else 0,
                lastMillis = h.lastMillis,
                itemCount = rss.items[f.url]?.size ?: h.items,
                error = h.error,
                verifyUrl = h.verifyUrl,
                pausedUntil = if (paused > 0) t + paused * 60_000L else 0,
            )
        }
    }

    override fun latest(): List<FeedItem> {
        val at = now()
        return rss.feeds.flatMap { f ->
            // RS-43: a private feed's hashes are never counted nor asked to peers, even once the feed is gone
            val shut = rss.isPrivate(f)
            distinct(rss.items[f.url].orEmpty().map { it to toItem(f.url, f.name, it, at).let { i -> if (shut) i.copy(noCount = true) else i } }, owners.getOrPut(f.url) { java.util.concurrent.ConcurrentHashMap() })
        }
    }

    /**
     * DG-28: per feed, which GUID owns each usual key, remembered between readings (the first seen,
     * oldest first). Per feed: the same release from two feeds (two GUIDs) stays one item.
     */
    private val owners = java.util.concurrent.ConcurrentHashMap<String, MutableMap<String, String>>()

    companion object {
        /**
         * DG-28: two items of one feed with the same name and size but different GUIDs and no
         * hash (two uploads of the same name) both stay: the second one gets a key from its GUID.
         * The oldest keeps its usual key ([owners] remembers it between readings), so nothing already
         * stored changes when a newer upload of the same name appears.
         */
        fun distinct(list: List<Pair<RssItem, FeedItem>>, owners: MutableMap<String, String> = HashMap()): List<FeedItem> {
            if (owners.size > 100_000) owners.clear()
            // Feeds list the newest first: the oldest upload takes the usual key, and keeps it at the
            // next readings even when a newer one of the same name comes above it.
            val out = list.asReversed().map { (raw, item) ->
                if (item.infoHash != null) return@map item
                val owner = owners.putIfAbsent(item.key, raw.guid)
                if (owner == null || owner == raw.guid) item
                else item.copy(key = item.key + "|g:" + RssAutomation.hashGuid(raw.guid).take(16))
            }
            return out.asReversed()
        }

        fun toItem(sourceId: String, sourceName: String, i: RssItem, at: Long): FeedItem {
            // always the 40-character hex form: a base32 hash of the same torrent is the same item
            val raw = i.infoHash?.takeIf { it.isNotBlank() }
                ?: i.magnet?.let { m -> Regex("(?i)xt=urn:btih:([0-9a-f]{40}|[a-z2-7]{32})").find(m)?.groupValues?.get(1) }
            val hash = raw?.let { fr.lillite.partage.core.Links.btih(it)?.hex ?: it.lowercase() }
            val published = parseDate(i.published) ?: at
            return FeedItem(
                key = FeedItem.keyOf(i.title, i.size, infoHash = hash),
                network = FeedNetwork.TORRENT,
                title = i.title,
                size = i.size,
                published = published,
                page = i.page,
                magnet = i.magnet,
                torrentUrl = i.torrentUrl,
                infoHash = hash,
                seeders = i.seeders,
                peers = i.leechers,
                seen = listOf(FeedSeen(sourceId, sourceName, at, i.page)),
                // RS-43: a private tracker's magnet is never counted nor asked to peers
                noCount = FeedEnrich.privateMagnet(i.magnet),
            )
        }

        /** RSS dates (RFC 1123) and Atom ones (ISO 8601); null when unreadable. */
        fun parseDate(s: String?): Long? {
            val t = s?.trim().orEmpty()
            if (t.isEmpty()) return null
            return runCatching { ZonedDateTime.parse(t, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
                // a wrong day name (« Tue » for a Thursday) is common: the date without it
                ?: runCatching { ZonedDateTime.parse(t.replace(Regex("^\\p{L}+,\\s*"), ""), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { ZonedDateTime.parse(t, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { java.time.Instant.parse(t).toEpochMilli() }.getOrNull()
        }
    }
}
