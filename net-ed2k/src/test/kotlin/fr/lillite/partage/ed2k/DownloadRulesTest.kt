package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import java.io.File
import java.nio.file.Files
import org.dkf.jed2k.Peer
import org.dkf.jed2k.PeerConnection
import org.dkf.jed2k.PiecePicker
import org.dkf.jed2k.Policy
import org.dkf.jed2k.Settings
import org.dkf.jed2k.Transfer
import org.dkf.jed2k.data.PieceBlock
import org.dkf.jed2k.protocol.BitField
import org.dkf.jed2k.protocol.Endpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Part choice, useless sources and the source saver, without network. */
class DownloadRulesTest {
    private fun bits(n: Int, vararg set: Int) = BitField(n).also { b -> set.forEach { b.setBit(it) } }

    private fun firstPiece(p: PiecePicker, remote: BitField?): Int {
        val rq = ArrayList<PieceBlock>()
        p.pickPieces(rq, 1, null, PeerConnection.PeerSpeed.SLOW, remote)
        return rq.firstOrNull()?.pieceIndex ?: -1
    }

    @Test fun picksOnlyPartsTheSourceHas() {
        val p = PiecePicker(5, 10)
        assertEquals(3, firstPiece(p, bits(5, 3)))
        // nothing it has that we need: no request at all
        val q = PiecePicker(5, 10)
        q.restoreHave(1)
        assertFalse(q.hasNeededPieces(bits(5, 1)))
        assertTrue(q.hasNeededPieces(BitField(0))) // empty status = complete source
        assertEquals(-1, firstPiece(q, bits(5, 1)))
    }

    @Test fun rarestFirstThenSequentialAndFirstLast() {
        val p = PiecePicker(6, 10)
        p.addAvailability(bits(6, 0, 1, 2, 3, 5))
        p.addAvailability(bits(6, 0, 1, 2, 3, 4, 5))
        p.addAvailability(bits(6, 0, 1, 2, 3, 5))
        // part 4 is on one source only: eMule takes it first
        assertEquals(4, firstPiece(p, null))

        val s = PiecePicker(6, 10).apply { sequential = true }
        s.addAvailability(bits(6, 5))
        assertEquals(0, firstPiece(s, null))
        assertEquals(1, firstPiece(s, bits(6, 1, 2)))

        val fl = PiecePicker(6, 10).apply { firstLastFirst = true }
        assertEquals(0, firstPiece(fl, null))
        // the first part is taken: the last one comes next
        assertEquals(5, firstPiece(PiecePicker(6, 10).apply { firstLastFirst = true; restoreHave(0) }, null))
    }

    @Test fun dropsUselessSources() {
        val policy = Policy(null)
        val now = 10_000_000L
        val nnp = Peer(Endpoint(0x0100000A, 1), true, 0).apply { noNeededSince = now - 31 * 60_000L }
        val recentNnp = Peer(Endpoint(0x0200000A, 1), true, 0).apply { noNeededSince = now - 5 * 60_000L }
        val full = Peer(Endpoint(0x0300000A, 1), true, 0).apply { queueFull = true }
        val far = Peer(Endpoint(0x0400000A, 1), true, 0).apply { queueRank = 4_000 }
        val good = Peer(Endpoint(0x0500000A, 1), true, 0).apply { queueRank = 10 }
        listOf(nnp, recentNnp, full, far, good).forEach { policy.addPeer(it) }
        val settings = Settings().apply { dropNoNeededMinutes = 30; dropFullQueue = true; dropRankAbove = 3_000 }
        val dropped = policy.dropUseless(now, settings)
        assertEquals(setOf(nnp.endpoint, full.endpoint, far.endpoint), dropped.toSet())
        assertEquals(setOf(recentNnp.endpoint, good.endpoint), policy.map { it.endpoint }.toSet())
    }

    @Test fun sourceSaverKeepsRecentSources() {
        val dir = Files.createTempDirectory("sources").toFile()
        try {
            val saver = SourceSaver(dir)
            val now = System.currentTimeMillis()
            val hash = ByteArray(16) { it.toByte() }
            val recent = Transfer.SourceRecord().apply {
                endpoint = Endpoint(java.net.InetSocketAddress("81.2.3.4", 4662)); userHash = hash; cryptOptions = 3; lastSeen = now - 1_000
            }
            val old = Transfer.SourceRecord().apply {
                endpoint = Endpoint(java.net.InetSocketAddress("81.2.3.5", 4662)); lastSeen = now - 100 * 3_600_000L
            }
            saver.save("abc", listOf(recent, old))
            val back = saver.load("abc", 72 * 3_600_000L, now)
            assertEquals(1, back.size)
            assertEquals(recent.endpoint, back[0].endpoint)
            assertTrue(hash.contentEquals(back[0].userHash))
            assertEquals(3, back[0].cryptOptions)
            // the phone's clock was ahead when it was saved: seven days from now, not from then
            saver.save("abc", listOf(recent.apply { lastSeen = now + 40 * 24 * 3_600_000L }))
            assertEquals(now, saver.load("abc", 72 * 3_600_000L, now).single().lastSeen)
            // a phone started without its date (1970) must not age its sources by fifty years
            saver.save("abc", listOf(recent.apply { lastSeen = now }))
            assertEquals(now, saver.load("abc", 72 * 3_600_000L, 5_000L).single().lastSeen)
            saver.delete("abc")
            assertFalse(File(dir, "abc.src").exists())
        } finally {
            dir.deleteTree()
        }
    }

    @Test fun namesClientSoftware() {
        fun v(compat: Int, major: Int, minor: Int, update: Int) = (compat shl 24) or (major shl 17) or (minor shl 10) or (update shl 7)
        assertEquals("aMule 2.3.3", org.dkf.jed2k.ClientSoftware.describe(v(3, 2, 3, 3), 0x3c, null, null))
        assertEquals("eMule v0.70b", org.dkf.jed2k.ClientSoftware.describe(v(0, 0, 70, 1), 0x3c, null, null))
        assertEquals("eMule v0.50a [Xtreme 8.1]", org.dkf.jed2k.ClientSoftware.describe(v(0, 0, 50, 0), 0x3c, null, "Xtreme 8.1"))
        val oldEmule = ByteArray(16).also { it[5] = 14; it[14] = 111 }
        assertEquals("eMule (ancien)", org.dkf.jed2k.ClientSoftware.describe(-1, 0x3c, oldEmule, null))
        assertEquals("eDonkey v1000", org.dkf.jed2k.ClientSoftware.describe(-1, 1000, ByteArray(16), null))
    }
}
