package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.dkf.jed2k.Peer
import org.dkf.jed2k.PeerInfo
import org.dkf.jed2k.Policy
import org.dkf.jed2k.Transfer
import org.dkf.jed2k.protocol.Endpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files

/** CX-22 and CX-24: eMule asks first the sources that were fast or well placed last time. */
class HistoriqueSourcesTest {
    private fun ep(i: Int) = Endpoint(InetSocketAddress(InetAddress.getByName("10.1.${i / 250}.${1 + i % 250}"), 4662))

    /** Order in which the policy picks the sources (each one is marked tried once picked). */
    private fun order(policy: Policy, n: Int): List<Peer> = (1..n).mapNotNull {
        policy.findConnectCandidate(1_000)?.also { it.lastConnected = 999 }
    }

    private fun sources(n: Int, fast: Int, speed: Long, rank: Map<Int, Int> = emptyMap()): Policy {
        val p = Policy(null)
        for (i in 0 until n) {
            p.addPeer(Peer(ep(i), true, PeerInfo.SAVED.toInt()).apply {
                if (i == fast) knownSpeed = speed
                rank[i]?.let { knownRank = it }
            })
        }
        return p
    }

    @Test fun fastSourceOfLastTimeIsAskedFirst() {
        val fast = 37
        val before = order(sources(50, fast, 0), 50).indexOfFirst { it.endpoint == ep(fast) } + 1
        val list = order(sources(50, fast, 250_000), 50)
        val after = list.indexOfFirst { it.endpoint == ep(fast) } + 1
        println("Mesure CX-24 : source rapide de la dernière fois demandée en position $after (avant : $before sur 50)")
        fr.lillite.partage.core.MeasureLog.note("cx_rang_source_rapide" to after)
        assertEquals(1, after)
        assertTrue(before > 1)
        // no source is left out: all 50 are still asked, each once
        assertEquals(50, list.map { it.endpoint }.toSet().size)
    }

    @Test fun betterQueuePlaceComesNextAndFailuresStillCount() {
        val p = sources(10, fast = -1, speed = 0, rank = mapOf(4 to 120, 7 to 15))
        val list = order(p, 10)
        assertEquals(ep(7), list[0].endpoint)
        assertEquals(ep(4), list[1].endpoint)
        // a source that failed is still asked after the others, whatever its speed last time
        val q = sources(3, fast = 0, speed = 900_000)
        q.findPeer(ep(0))!!.failCount = 2
        assertEquals(ep(0), order(q, 3).last().endpoint)
    }

    @Test fun savedSourcesKeepSpeedAndPlace() {
        val dir = Files.createTempDirectory("sources").toFile()
        try {
            val saver = SourceSaver(dir)
            val now = System.currentTimeMillis()
            saver.save("abc", listOf(Transfer.SourceRecord().apply {
                endpoint = ep(1); cryptOptions = 1; lastSeen = now; knownSpeed = 123_456; knownRank = 42
            }))
            val back = saver.load("abc", 3_600_000, now).single()
            assertEquals(123_456L, back.knownSpeed)
            assertEquals(42, back.knownRank)
            // a file written by an older version (five fields) still loads
            File(dir, "old.src").writeText("10.1.0.2 4662 - 0 $now\n")
            val old = saver.load("old", 3_600_000, now).single()
            assertEquals(0L, old.knownSpeed)
            assertEquals(0, old.knownRank)
        } finally { dir.deleteTree() }
    }
}
