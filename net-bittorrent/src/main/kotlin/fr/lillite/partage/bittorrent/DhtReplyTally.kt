package fr.lillite.partage.bittorrent

/**
 * DG-35: the answers of the DHT, which come by the hundred per minute and used to push every other line out
 * of the log. The first of each torrent is written as it is, then one line per torrent and per [periodMs]
 * gives how many came and how many peers they carried: nothing is lost but the repetition.
 */
internal class DhtReplyTally(private val periodMs: Long = 30_000, private val clock: () -> Long = System::currentTimeMillis) {
    class Summary(val torrent: String, val replies: Int, val peers: Int, val seconds: Long)

    private class Open(val since: Long) {
        var replies = 0
        var peers = 0
    }

    private val open = LinkedHashMap<String, Open>()

    /** One more answer for [torrent]; true when it is the first of its period, to write in full. */
    @Synchronized fun add(torrent: String, peers: Int): Boolean {
        val o = open[torrent]
        if (o == null) {
            open[torrent] = Open(clock())
            return true
        }
        o.replies++
        o.peers += peers
        return false
    }

    /** The periods that are over; a torrent without any further answer leaves no line. */
    @Synchronized fun due(): List<Summary> {
        val now = clock()
        val over = open.filterValues { now - it.since >= periodMs }
        open -= over.keys
        return over.filterValues { it.replies > 0 }.map { (id, o) -> Summary(id, o.replies, o.peers, (now - o.since) / 1000) }
    }
}
