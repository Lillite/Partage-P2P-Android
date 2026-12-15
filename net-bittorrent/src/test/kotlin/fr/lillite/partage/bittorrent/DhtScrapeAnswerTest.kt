package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-10: a real bencoded scrape answer read through the native bindings (binary strings kept intact). */
class DhtScrapeAnswerTest {
    private fun ben(s: ByteArray) = "${s.size}:".toByteArray() + s

    @Test fun rs10ScrapeAnswerIsReadByteForByte() {
        val id = ByteArray(20) { (0xf0 + it % 16).toByte() } // not valid UTF-8 on purpose
        val node = id + byteArrayOf(192.toByte(), 0, 2, 1) + byteArrayOf(0x1a, 0xe1.toByte())
        val seeds = ByteArray(Bep33.BYTES).also { f -> repeat(25) { Bep33.insert(f, java.net.InetAddress.getByAddress(byteArrayOf(1, 2, 3, it.toByte()))) } }
        val peers = ByteArray(Bep33.BYTES).also { it[0] = 0; it[255] = 0xff.toByte() }
        val msg = "d1:rd4:BFpe".toByteArray() + ben(peers) + "4:BFsd".toByteArray() + ben(seeds) +
            "2:id".toByteArray() + ben(id) + "5:nodes".toByteArray() + ben(node) + "e1:t2:aa1:y1:re".toByteArray()
        val decoded = org.libtorrent4j.BDecodeNode.bdecode(msg) // keeps the buffer the nodes point into
        val a = readScrapeAnswer(decoded.swig())
        assertNotNull(a)
        assertEquals("192.0.2.1", a!!.nodes.single().host)
        assertTrue(a.nodes.single().id!!.contentEquals(id))
        assertTrue(a.seeds!!.contentEquals(seeds))
        assertTrue(a.peers!!.contentEquals(peers))
        assertEquals(25, Bep33.estimate(a.seeds!!))
        assertNotNull(decoded.buffer())
    }

    @Test fun rs10TimeoutErrorAndNodeWithoutPeersAreHandled() {
        assertNull(readScrapeAnswer(org.libtorrent4j.swig.bdecode_node())) // timeout: empty node
        assertNull(readScrapeAnswer(org.libtorrent4j.BDecodeNode.bdecode("d1:eli201e5:Errore1:t2:aa1:y1:ee".toByteArray()).swig()))
        val noPeers = readScrapeAnswer(org.libtorrent4j.BDecodeNode.bdecode("d1:rd2:id20:aaaaaaaaaaaaaaaaaaaae1:t2:aa1:y1:re".toByteArray()).swig())
        assertNotNull(noPeers)
        assertNull(noPeers!!.seeds); assertNull(noPeers.peers)
        assertTrue(noPeers.nodes.isEmpty())
    }
}
