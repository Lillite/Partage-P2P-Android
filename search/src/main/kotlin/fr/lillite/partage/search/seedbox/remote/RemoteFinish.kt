package fr.lillite.partage.search.seedbox.remote

/**
 * LE-45: which torrents of a remote client became whole since the last look. The first look only
 * learns what is there (a torrent already whole is never announced), a torrent that leaves and
 * comes back is learnt again, and a torrent that goes back under 100 % (a recheck) may be announced
 * again once whole.
 */
class RemoteFinish {
    private var known: Map<String, Boolean>? = null

    /** The torrents of [now] that are whole and were not at the previous look. */
    @Synchronized
    fun update(now: List<RemoteTorrent>): List<RemoteTorrent> {
        val before = known
        known = now.associate { it.hash to it.complete }
        if (before == null) return emptyList()
        return now.filter { it.complete && before[it.hash] == false }
    }

    /** Forgets everything: the next look learns again (another client, the option turned off then on). */
    @Synchronized
    fun reset() {
        known = null
    }
}
