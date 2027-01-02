package fr.lillite.partage.core.index

/** RS-110: one torrent known from several places (the DHT, lists) made into one entry. */
internal object ListMerge {
    /** RS-110: [old] with what the list's [t] knows better. */
    fun merged(old: IndexedTorrent, t: IndexedTorrent): IndexedTorrent {
        // a list that gives the files (magnetico, a .torrent) fills an entry known by its name only;
        // files read once are never replaced by a list
        val name = if (IndexQuality.readableName(t.name) || !IndexQuality.readableName(old.name)) t.name else old.name
        val base = if (old.nameOnly && !t.nameOnly) {
            old.copy(name = name, files = t.files, paths = t.paths, size = t.size.takeIf { it > 0 } ?: old.size, kind = if (name == t.name) t.kind ?: old.kind else old.kind)
        } else {
            old
        }
        return swarmAndDates(base, t)
    }

    private fun swarmAndDates(old: IndexedTorrent, t: IndexedTorrent): IndexedTorrent {
        val named = renamed(old, t)
        val withSwarm = if (fresher(old, t)) swarm(old, t) else old
        return withSwarm.copy(
            name = if (named) t.name else old.name,
            kind = if (named) t.kind ?: old.kind else old.kind,
            size = if (old.nameOnly && old.size <= 0) t.size else old.size,
            published = listOfNotNull(old.published, t.published).minOrNull(),
            seen = maxOf(old.seen, t.seen),
        )
    }

    /** The longest readable name, while the entry has no files. */
    private fun renamed(old: IndexedTorrent, t: IndexedTorrent) =
        old.nameOnly && IndexQuality.readableName(t.name) && (!IndexQuality.readableName(old.name) || t.name.length > old.name.length)

    private fun fresher(old: IndexedTorrent, t: IndexedTorrent): Boolean {
        val at = t.scraped ?: return false
        return old.scraped.let { it == null || at > it }
    }

    /** The list's newer swarm reading; sources heard again end a dead entry. */
    private fun swarm(old: IndexedTorrent, t: IndexedTorrent): IndexedTorrent {
        val alive = t.sources > 0
        return old.copy(
            seeds = t.seeds, peers = t.peers, scraped = t.scraped,
            deadScrapes = if (alive) 0 else old.deadScrapes, deadSince = if (alive) null else old.deadSince,
        )
    }
}
