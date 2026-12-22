package fr.lillite.partage.bittorrent.i2p

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Schedules the announces to the udp://name.i2p trackers of each torrent: started, then every
 * interval the tracker gives (at least 5 minutes, like libtorrent's min_announce_interval),
 * completed once when the download ends, stopped when the torrent goes away. Failures wait
 * 5 minutes, doubled up to an hour. The status of each tracker is shown in the tracker list.
 */
class I2pUdpTrackers(
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** A torrent with at least one I2P UDP tracker. */
    data class Torrent(
        val id: String,
        val infoHash: ByteArray,
        val urls: List<String>,
        val downloaded: Long,
        val uploaded: Long,
        val left: Long,
        val seeding: Boolean,
    )

    data class Status(
        val working: Boolean,
        val updating: Boolean,
        val message: String,
        val fails: Int,
        val nextAnnounceIn: Long,
        val peers: Int,
        val seeders: Int,
        val leechers: Int,
    )

    private class Entry(val host: String, val port: Int) {
        @Volatile var nextAt = 0L
        @Volatile var running = false
        @Volatile var started = false
        @Volatile var completedSent = false
        @Volatile var fails = 0
        @Volatile var working = false
        @Volatile var message = ""
        @Volatile var peers = 0
        @Volatile var seeders = 0
        @Volatile var leechers = 0
    }

    private val entries = ConcurrentHashMap<String, ConcurrentHashMap<String, Entry>>()
    private val infoHashes = ConcurrentHashMap<String, ByteArray>()

    /** Status per tracker URL, for the tracker list of [id]. */
    fun status(id: String): Map<String, Status> {
        val now = clock()
        return entries[id]?.mapValues { (_, e) ->
            Status(e.working, e.running, e.message, e.fails, ((e.nextAt - now) / 1000).coerceAtLeast(0), e.peers, e.seeders, e.leechers)
        }.orEmpty()
    }

    /**
     * One scheduling round. [tracker] is null while the router has not opened the tracker
     * subsessions: nothing is sent, the torrents are only remembered.
     */
    fun tick(tracker: I2pUdpTracker?, torrents: List<Torrent>, peerId: ByteArray, addPeer: (String, ByteArray) -> Unit) {
        val now = clock()
        val seen = HashSet<String>()
        for (t in torrents) {
            val skip = I2pUdpTracker.httpHosts(t.urls)
            val urls = t.urls.mapNotNull { u -> I2pUdpTracker.parseUrl(u)?.takeIf { it.first !in skip }?.let { u to it } }
            if (urls.isEmpty()) continue
            seen += t.id
            infoHashes[t.id] = t.infoHash
            val map = entries.getOrPut(t.id) { ConcurrentHashMap() }
            map.keys.retainAll(urls.map { it.first }.toSet())
            for ((url, hp) in urls) {
                val e = map.getOrPut(url) { Entry(hp.first, hp.second) }
                if (tracker == null || e.running) continue
                val event = when {
                    !e.started -> I2pUdpTracker.Event.STARTED
                    t.seeding && !e.completedSent && t.downloaded > 0 -> I2pUdpTracker.Event.COMPLETED
                    else -> I2pUdpTracker.Event.NONE
                }
                // a completed download is told at once, unless the tracker is failing
                if (now < e.nextAt && !(event == I2pUdpTracker.Event.COMPLETED && e.fails == 0)) continue
                e.running = true
                val req = I2pUdpTracker.Request(t.infoHash, peerId, t.downloaded, t.left, t.uploaded, event)
                scope.launch {
                    try {
                        when (val r = tracker.announce(e.host, e.port, req)) {
                            is I2pUdpTracker.Result.Peers -> {
                                e.started = true
                                if (t.seeding) e.completedSent = true
                                e.fails = 0
                                e.working = true
                                e.message = ""
                                e.peers = r.peers.size; e.seeders = r.seeders; e.leechers = r.leechers
                                e.nextAt = clock() + r.interval.coerceIn(MIN_INTERVAL_S, MAX_INTERVAL_S) * 1000L
                                r.peers.forEach { addPeer(t.id, it) }
                            }
                            is I2pUdpTracker.Result.Error -> failed(e, r.message)
                            I2pUdpTracker.Result.Timeout -> failed(e, Texts.get("bt.i2pUdpTrackers.reponse"))
                        }
                    } catch (x: Exception) {
                        Journal.e(TAG, "Tracker UDP I2P ${e.host} : annonce impossible", x)
                        failed(e, x.message ?: Texts.get("bt.i2pUdpTrackers.erreur"))
                    } finally {
                        e.running = false
                    }
                }
            }
        }
        // gone or paused: tell the trackers, once, without waiting for the answer
        for (id in entries.keys - seen) {
            val map = entries.remove(id) ?: continue
            val ih = infoHashes.remove(id) ?: continue
            if (tracker == null) continue
            for (e in map.values.filter { it.started }) {
                scope.launch {
                    runCatching {
                        tracker.announce(e.host, e.port, I2pUdpTracker.Request(ih, peerId, 0, 0, 0, I2pUdpTracker.Event.STOPPED), listOf(15_000L))
                    }
                }
            }
        }
    }

    private fun failed(e: Entry, message: String) {
        e.fails++
        e.working = false
        e.message = message
        val wait = (FIRST_RETRY_S shl (e.fails - 1).coerceAtMost(4)).coerceAtMost(MAX_RETRY_S)
        e.nextAt = clock() + wait * 1000L
    }

    companion object {
        private const val TAG = "I2pUdpTracker"
        const val MIN_INTERVAL_S = 300
        const val MAX_INTERVAL_S = 6 * 3600
        const val FIRST_RETRY_S = 300L
        const val MAX_RETRY_S = 3600L
    }
}
