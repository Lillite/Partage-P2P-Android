package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import kotlin.random.Random

/**
 * OPT-6 of the engine study: time to the first data when most known peers are dead.
 * Dead peers are addresses whose SYN gets no answer: a listening socket whose accept queue
 * is full drops new SYNs, so a connection attempt to it waits for the full timeout.
 */
class StartTest {
    private fun blackHole(): Pair<ServerSocket, List<Socket>> {
        val server = ServerSocket(); server.bind(InetSocketAddress("0.0.0.0", TestPorts.free()), 1)
        // Fill the accept queue (backlog + 1 on Linux); nothing is ever accepted.
        val fillers = (0 until 3).mapNotNull { runCatching { Socket().apply { connect(InetSocketAddress("127.0.0.1", server.localPort), 500) } }.getOrNull() }
        return server to fillers
    }

    /**
     * [perTorrent]: the leecher's connection slots for the torrent. Every attempt still waiting for
     * its SYN answer holds one; when the dead peers take them all, the seed waits until one of them
     * times out ([BtSettings.peerConnectTimeout]).
     */
    private fun timeToFirstData(raw: Map<String, String>, dead: Int, perTorrent: Int = BtSettings().connectionsPerTorrent): Long = runBlocking {
        val root = Files.createTempDirectory("start").toFile()
        val (hole, fillers) = blackHole()
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        File(seedDir, "a.bin").writeBytes(Random(3).nextBytes(4 * 1024 * 1024))
        val torrent = TorrentBuilder().path(File(seedDir, "a.bin")).generate().entry().bencode()
        val seedPort = TestPorts.free(); val leechPort = TestPorts.free()
        fun opts(port: Int, r: Map<String, String>) = BtSettings(
            listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
            addWebTorrentTrackers = false, utpOutgoing = false, rawOverrides = r, connectionsPerTorrent = perTorrent,
        )
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, opts(seedPort, emptyMap()))
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl"), opts(leechPort, raw))
        try {
            seeder.start(); leecher.start()
            val id = seeder.addTorrentBytes(torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            // The real seed comes last, behind every dead address.
            val peers = (1..dead).map { "127.0.${1 + it / 250}.${1 + it % 250}:${hole.localPort}" } + "127.0.0.1:${TestPorts.listening(seeder)}"
            val t0 = System.nanoTime()
            leecher.add(Links.parse("magnet:?xt=urn:btih:$id" + peers.joinToString("") { "&x.pe=$it" })!!)
            // on timeout, the leecher's own view: transfer, automation (pauses, limits), bans, its log
            val state = {
                "transfert=" + leecher.transfers.value.filter { it.id == id } + " automatisation=" + leecher.automation.value +
                    " semeur bloqué=" + leecher.isBlocked("127.0.0.1") + " bannis=" + leecher.bannedPeers() +
                    " journal=" + leecher.torrentLog.of(id).map { it.text }
            }
            waitFor(120, state) { leecher.transfers.value.any { it.id == id && it.progress > 0f } }
            (System.nanoTime() - t0) / 1_000_000
        } finally {
            seeder.close()
            leecher.close()
            fillers.forEach { it.close() }
            hole.close()
            root.deleteTree()
        }
    }

    /**
     * Every known peer fits in the torrent's slots and in the start boost, with the default settings:
     * 199 dead peers and the seed = 200 peers = 200 slots = torrent_connect_boost. The test used 200
     * dead peers (201 peers for 200 slots), and 1 run in 5 in CI (10 Dec. 2026) gave the seed no
     * slot: [1004, 1004, 1004, 1005, 11002] ms, the 11 s being 1 s + the 10 s connect timeout of a
     * dead peer then. That case is measured on its own below ([deadPeersBeyondTheSlots]).
     */
    @Test fun firstDataComesQuicklyDespiteDeadPeers() {
        val dead = BtSettings().connectionsPerTorrent - 1
        val before = (1..5).map { timeToFirstData(mapOf("torrent_connect_boost" to "30"), dead) }.sorted()
        val now = (1..5).map { timeToFirstData(emptyMap(), dead) }.sorted()
        println("OPT-6 : premières données après ${before.average().toLong()} ms en moyenne avant ($before), ${now.average().toLong()} ms maintenant ($now)")
        fr.lillite.partage.core.MeasureLog.note("cx_premier_octet_bt_ms" to now.average())
        // Every known peer is tried at once: the seed answers within the first second, every time.
        assertTrue("premières données en ${now.last()} ms au pire ($now)", now.last() < 2500)
        val (usualBefore, usualNow) = missedTicks(before) to missedTicks(now)
        assertTrue("pas plus lent qu'avant ($usualNow s perdues contre $usualBefore)", usualNow <= usualBefore)
    }

    /**
     * Seconds lost in the usual run (the median). libtorrent opens connections on a one-second tick, so a
     * run takes about 20 ms, 1 s, 2 s or 3 s, and 20 ms or 1 s only tells where the first tick fell:
     * neither lost anything. The average took one such lucky run for a slower setting (826 and 1028 ms
     * on 1 Jan. 2027).
     */
    private fun missedTicks(sorted: List<Long>): Long = (sorted[sorted.size / 2] - 500).coerceAtLeast(0) / 1000

    @Test fun aLuckyRunIsNotASlowerSettingButALostSecondIs() {
        assertEquals(missedTicks(listOf(22, 1026, 1027, 1028, 1029)), missedTicks(listOf(1026, 1026, 1027, 1030, 1031)))
        assertEquals(missedTicks(listOf(22, 23, 24, 1028, 1029)), missedTicks(listOf(1026, 1026, 1027, 1030, 1031)))
        assertEquals(1, missedTicks(listOf(1026, 1027, 2027, 2028, 2029)))
        assertEquals(2, missedTicks(listOf(1026, 3008, 3009, 3010, 3010)))
    }

    /**
     * More known peers than slots (210 dead peers and the seed, 200 slots): the dead attempts can
     * hold every slot, so the seed may wait for one connect timeout, then for the pace of the few
     * peers left beyond the boost (11 peers at [BtSettings.connectionsPerSecond], under 0.4 s).
     * This bounds the worst case the test above keeps out of its premise; a run may also find the
     * seed in the first wave (about 1 s), which only shows in the printed runs.
     */
    @Test fun deadPeersBeyondTheSlots() {
        val s = BtSettings()
        val dead = s.connectionsPerTorrent + 10
        val pace = Math.ceil((dead + 1 - s.connectionsPerTorrent).toDouble() / s.connectionsPerSecond).toLong() * 1000
        val bound = s.peerConnectTimeout * 1000L + pace + 2_500
        val runs = (1..3).map { timeToFirstData(emptyMap(), dead) }.sorted()
        println("OPT-6 : $dead pairs morts pour ${s.connectionsPerTorrent} places, premières données après $runs ms (borne $bound ms)")
        assertTrue("premières données en ${runs.last()} ms au pire ($runs)", runs.last() < bound)
    }

    private fun waitFor(seconds: Int, state: () -> String = { "" }, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (condition()) return; Thread.sleep(20) }
        error("Délai dépassé ($seconds s) ${runCatching(state).getOrElse { "état illisible : ${it.message}" }}")
    }
}
