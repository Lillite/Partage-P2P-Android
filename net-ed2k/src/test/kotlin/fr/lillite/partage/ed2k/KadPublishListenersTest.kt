package fr.lillite.partage.ed2k

import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.kad.NodeImpl
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.Kad2PublishNotesReq
import org.dkf.jed2k.protocol.kad.Kad2PublishSourcesReq
import org.dkf.jed2k.protocol.kad.KadId
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import org.dkf.jed2k.protocol.tag.Tag
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetSocketAddress

/** RS-78: the sources and notes other clients publish at our Kad node reach the harvest. */
class KadPublishListenersTest {
    private val file = KadId(Hash.fromString("0123456789abcdef0123456789abcdef"))
    private val from = InetSocketAddress("198.51.100.7", 4672)

    private fun node(t: DhtTracker): NodeImpl =
        DhtTracker::class.java.getDeclaredField("node").apply { isAccessible = true }.get(t) as NodeImpl

    @Test fun aSourcePublishedAtOurNodeGivesItsHashAndSize() {
        val t = DhtTracker(4672, KadId(Hash.fromString("00000000000000000000000000000001")), null)
        val got = mutableListOf<Pair<KadId, Long>>()
        t.publishSourceListener = java.util.function.BiConsumer { id, size -> got += id to size }
        val p = Kad2PublishSourcesReq()
        p.fileId = file
        p.source.info.add(Tag.tag(Tag.TAG_SOURCETYPE, null, 1.toByte()))
        p.source.info.add(Tag.varInt(Tag.TAG_FILESIZE, 734_003_200))
        node(t).process(p, from)
        assertEquals(listOf(file to 734_003_200L), got)
    }

    @Test fun aNotePublishedAtOurNodeGivesItsName() {
        val t = DhtTracker(4672, KadId(Hash.fromString("00000000000000000000000000000001")), null)
        val names = mutableListOf<String?>()
        t.publishNoteListener = java.util.function.BiConsumer { id, note -> if (id == file) names += Ed2kEngine.noteName(note) }
        val p = Kad2PublishNotesReq()
        p.fileId = file
        p.note = KadSearchEntry(KadId(Hash.fromString("00000000000000000000000000000002"))).apply {
            info.add(Tag.tag(Tag.TAG_FILENAME, null, "Concert enregistré.mp3"))
            info.add(Tag.varInt(Tag.TAG_FILESIZE, 4_000_000))
        }
        node(t).process(p, from)
        assertEquals(listOf<String?>("Concert enregistré.mp3"), names)
    }

    @Test fun aFailingListenerDoesNotStopKad() {
        val t = DhtTracker(4672, KadId(Hash.fromString("00000000000000000000000000000001")), null)
        var calls = 0
        t.publishSourceListener = java.util.function.BiConsumer { _, _ ->
            calls++
            error("panne")
        }
        val p = Kad2PublishSourcesReq()
        p.fileId = file
        p.source.info.add(Tag.varInt(Tag.TAG_FILESIZE, 10))
        // the failure stays in the listener: the packet is handled and the next one too
        node(t).process(p, from)
        node(t).process(p, from)
        assertEquals(2, calls)
    }
}
