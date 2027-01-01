package org.dkf.jed2k

import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

/** ED-90: a source that says over UDP that its queue is full did answer; it is saved for the next run. */
class FullQueueAnswerTest {
    @Test fun aFullQueueIsAnAnswer() {
        val at = Endpoint(InetSocketAddress("11.13.0.7", 4662))
        val source = Peer(at)
        val entry = QueuedSources.Entry(Hash.EMULE).apply {
            endpoint = at
            udpPort = 4672
            peer = source
        }
        val queued = QueuedSources(null)

        // onRanking wants a live connection: the entry is put in place directly
        @Suppress("UNCHECKED_CAST")
        val entries = QueuedSources::class.java.getDeclaredField("entries").apply { isAccessible = true }.get(queued) as MutableMap<Hash, QueuedSources.Entry>
        entries[Hash.EMULE] = entry
        val before = System.currentTimeMillis()
        assertTrue(queued.onUdp(QueuedSources.OP_QUEUEFULL, ByteArray(0), InetSocketAddress("11.13.0.7", 4672)))
        assertTrue(source.queueFull)
        assertTrue("date de la réponse : ${source.lastSeen}", source.lastSeen in before..System.currentTimeMillis())
        assertEquals("répondu dans cette séance", true, source.answered)
    }
}
