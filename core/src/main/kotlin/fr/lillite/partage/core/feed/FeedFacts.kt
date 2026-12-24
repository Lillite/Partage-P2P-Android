package fr.lillite.partage.core.feed

import fr.lillite.partage.core.Counted
import fr.lillite.partage.core.NAME_ONLY_MARK

/**
 * RS-43: what the enrichment writes into a Flux entry (its sources, its metadata), how complete the
 * Flux is, and the sorts by what it learnt.
 */
object FeedFacts {
    /** [item] with the sources counted (seeders, and the other clients in [FeedItem.peers]). */
    fun withCount(item: FeedItem, c: Counted?, now: Long): FeedItem {
        if (c == null || (c.seeds <= 0 && c.peers <= 0)) return item.copy(countedAt = now)
        // only entries without a count from their feed are counted: the new count replaces ours
        val all = c.peers.coerceAtLeast(c.seeds)
        return item.copy(seeders = c.seeds, peers = all - c.seeds, countedAt = now)
    }

    /** [item] with what its metadata says; a private torrent is marked, never asked again. */
    fun withMeta(item: FeedItem, m: FeedMeta?, now: Long): FeedItem = when {
        m == null -> item.copy(metaTriedAt = now)

        m.isPrivate -> item.copy(metaTriedAt = now, noCount = true)

        else -> item.copy(
            metaTriedAt = now,
            files = m.files,
            size = if (item.size > 0) item.size else m.size,
            title = if (item.title.endsWith(NAME_ONLY_MARK) && m.name.isNotBlank()) m.name else item.title,
        )
    }

    /** RS-43 measure: the entries whose sources, size and file list are all known. */
    fun complete(i: FeedItem): Boolean = i.seeders >= 0 && i.size > 0 && i.files > 0

    /** The share of complete entries among the Flux's torrents (the masked ones left out). */
    fun completeness(items: List<FeedItem>): Completeness {
        val bt = items.filter { it.network == FeedNetwork.TORRENT && !it.hidden }
        return Completeness(
            total = bt.size,
            withSources = bt.count { it.seeders >= 0 },
            withSize = bt.count { it.size > 0 },
            withFiles = bt.count { it.files > 0 },
            complete = bt.count(::complete),
        )
    }

    /** RS-43 sorts: the unknown values always last. */
    fun comparator(sort: FeedSort): Comparator<FeedItem> = when (sort) {
        FeedSort.POPULARITY -> compareByDescending<FeedItem> { swarm(it) }.thenByDescending { it.seeders }.thenByDescending { it.published }
        FeedSort.SIZE_ASC -> compareBy<FeedItem> { if (it.size > 0) it.size else Long.MAX_VALUE }.thenByDescending { it.published }
        FeedSort.FILES -> compareByDescending<FeedItem> { it.files }.thenByDescending { it.published }
        else -> compareByDescending { it.published }
    }

    /** Every client of the swarm, -1 when nobody counted it. */
    fun swarm(i: FeedItem): Int = if (i.seeders < 0 && i.peers < 0) -1 else i.seeders.coerceAtLeast(0) + i.peers.coerceAtLeast(0)
}

/** RS-43 measure: how many torrents of the Flux have their sources, size and files known. */
data class Completeness(val total: Int, val withSources: Int, val withSize: Int, val withFiles: Int, val complete: Int) {
    /** Percent of [total], 0 for an empty Flux. */
    fun percent(n: Int): Int = if (total == 0) 0 else n * 100 / total
}
