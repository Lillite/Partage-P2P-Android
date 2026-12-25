package fr.lillite.partage.bittorrent.mutable

import fr.lillite.partage.core.feed.FeedConnector
import fr.lillite.partage.core.feed.FeedItem
import fr.lillite.partage.core.feed.FeedMutable
import fr.lillite.partage.core.feed.FeedMutableLink
import fr.lillite.partage.core.feed.FeedNetwork
import fr.lillite.partage.core.feed.FeedSourceInfo

/**
 * RS-24: the BEP 46 links in the Flux. Two kinds, one source per link:
 * - the links followed in BitTorrent › Outils › Torrents mutables ([MutableFeeds.subscriptions],
 *   the one subscription the app keeps: their torrents download there, by each link's choice);
 * - the links read in the Flux only ([links]): each version is an item, nothing is downloaded.
 * A link in both shows once, as followed. Nothing is read here: [MutableFeedReader] reads the Flux's
 * links, the engine's own loop reads the followed ones.
 */
class MutableFeedConnector(
    private val feeds: MutableFeeds,
    private val links: () -> List<FeedMutableLink>,
    /** The reading pace of the links (BtSettings.mutableCheckMinutes), for « next reading ». */
    private val minutes: () -> Int = { DEFAULT_MINUTES },
    /** Whether BitTorrent runs: while it is off, no « next reading » is promised. */
    private val running: () -> Boolean = { true },
) : FeedConnector {
    override val network = FeedNetwork.TORRENT

    override fun sources(): List<FeedSourceInfo> {
        val followed = feeds.subscriptions.value
        val pace = minutes() * 60_000L
        val on = running()
        val mine = followed.map { s ->
            FeedSourceInfo(
                id = FeedMutable.sourceId(s.key), name = FeedMutable.nameOf(s.name, s.key), network = network,
                lastRead = s.checkedAt, nextRead = if (on && s.checkedAt > 0) s.checkedAt + pace else 0,
                itemCount = listOf(s.infoHash, s.pending).count { it.isNotEmpty() },
                error = s.problem.ifEmpty { null },
            )
        }
        val keys = followed.mapTo(HashSet()) { it.key }
        return mine + links().filter { it.key !in keys }.map { l ->
            FeedSourceInfo(
                id = FeedMutable.sourceId(l.key), name = FeedMutable.nameOf(l.name, l.key), network = network,
                lastRead = l.checkedAt, nextRead = if (on) l.checkedAt + pace else 0,
                itemCount = if (l.infoHash.isEmpty()) 0 else 1,
                error = l.problem.ifEmpty { null },
            )
        }
    }

    override fun latest(): List<FeedItem> {
        val followed = feeds.subscriptions.value
        val out = ArrayList<FeedItem>()
        for (s in followed) {
            val at = s.checkedAt.takeIf { it > 0 } ?: continue
            if (s.infoHash.isNotEmpty()) out += FeedMutable.item(s.key, s.name, s.magnet, s.infoHash, s.seq, at)
            // the version waiting for the user's choice in BitTorrent (ASK)
            if (s.pending.isNotEmpty()) out += FeedMutable.item(s.key, s.name, s.magnet, s.pending, s.pendingSeq, at)
        }
        val keys = followed.mapTo(HashSet()) { it.key }
        for (l in links()) {
            if (l.key in keys || l.infoHash.isEmpty()) continue
            out += FeedMutable.item(l.key, l.name, l.magnet, l.infoHash, l.seq, l.seenAt.takeIf { it > 0 } ?: l.checkedAt)
        }
        return out
    }

    companion object {
        const val DEFAULT_MINUTES = 30
    }
}

/**
 * RS-24: reads the Flux's own BEP 46 links ([FeedMutableLink]) whose turn came, one at a time
 * (each reading waits on the DHT), at the pace of the followed ones. Never a link also followed in
 * BitTorrent: the engine reads that one already.
 */
class MutableFeedReader(
    private val feeds: MutableFeeds,
    /** Whether BitTorrent runs, asked before each link: a reading while it stops is not a failure. */
    private val running: () -> Boolean = { true },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Reads the links of [links] that are due and gives each new state to [save] as soon as it is
     * read (a long round never loses the first readings). Returns how many gave a new version.
     */
    fun readDue(links: List<FeedMutableLink>, minutes: Int, save: (FeedMutableLink) -> Unit): Int {
        val followed = feeds.subscriptions.value.mapTo(HashSet()) { it.key }
        var fresh = 0
        val due = links.filter { it.key !in followed && it.due(clock(), minutes) }
        for ((l, link) in due.mapNotNull { l -> MutableLink.parse(l.magnet)?.let { l to it } }) {
            val next = readOne(l, link) ?: break
            if (next.seenAt != l.seenAt) fresh++
            save(next)
        }
        return fresh
    }

    /** [l] once read, or null when BitTorrent stopped before or during the reading (nothing noted, read again later). */
    private fun readOne(l: FeedMutableLink, link: MutableLink): FeedMutableLink? {
        if (!running()) return null
        val r = runCatching { feeds.read(link) }.getOrNull()
        if (r == null && !running()) return null
        return l.read(r?.infoHash, r?.seq ?: -1, clock())
    }

    companion object {
        /** The Flux's entry for [magnet], or null when it is not a BEP 46 link. */
        fun linkOf(magnet: String, now: Long): FeedMutableLink? {
            val link = MutableLink.parse(magnet) ?: return null
            return FeedMutableLink(magnet = link.toMagnet(), key = link.key, name = link.name, addedAt = now)
        }
    }
}
