package fr.lillite.partage.ed2k

import org.dkf.jed2k.Time
import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.kad.IndexedImpl
import org.dkf.jed2k.kad.KadSearchExpr
import org.dkf.jed2k.kad.NodeImpl
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.Kad2PublishSourcesReq
import org.dkf.jed2k.protocol.kad.Kad2SearchKeysReq
import org.dkf.jed2k.protocol.kad.Kad2SearchRes
import org.dkf.jed2k.protocol.kad.KadId
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import org.dkf.jed2k.protocol.tag.Tag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What strangers send to our Kad node neither fills its memory, nor lies about addresses, nor stops it. */
class KadStrangersTest {
    private val from = InetSocketAddress("198.51.100.7", 4672)
    private val file = KadId(Hash.random(false))

    private fun tracker() = DhtTracker(4672, KadId(Hash.random(false)), null)

    private fun <T> field(owner: Any, name: String): T {
        @Suppress("UNCHECKED_CAST")
        return owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as T
    }

    private fun node(t: DhtTracker): NodeImpl = field(t, "node")

    private fun keywordFiles(idx: IndexedImpl): Int = field(idx, "totalKeywordFiles")

    private fun entry(name: String, vararg tags: Tag) = KadSearchEntry(KadId(Hash.random(false))).apply {
        info.add(Tag.tag(Tag.TAG_FILENAME, null, name))
        info.add(Tag.varInt(Tag.TAG_FILESIZE, 1_000))
        tags.forEach { info.add(it) }
    }

    @Test fun whatIsNotPublishedAgainLeavesTheIndex() {
        val idx = IndexedImpl()
        val now = Time.hours(100)
        val word = KadId(Hash.random(false))
        idx.addKeyword(word, entry("ancien"), now - Time.hours(25))
        idx.addKeyword(KadId(Hash.random(false)), entry("récent"), now - Time.hours(23))
        idx.addSource(file, entry("source"), now - Time.hours(6))
        idx.addNote(file, entry("note"), now - Time.hours(25))
        assertEquals(3, idx.clean(now))
        assertEquals(1, keywordFiles(idx))
        assertEquals(0, idx.totalSources)
        assertEquals(0, idx.totalNotes)
        assertNull(idx.getFileByHash(word))
        assertEquals(0, idx.clean(now))
    }

    @Test fun theNodeCleansItsIndexByItself() {
        val n = node(tracker())
        val idx = field<IndexedImpl>(n, "index")
        idx.addNote(file, entry("note"), Time.currentTime() - Time.hours(25))
        n.javaClass.getDeclaredField("lastIndexClean").apply { isAccessible = true }.setLong(n, Time.currentTime() - Time.hours(1))
        n.tick()
        assertEquals(0, idx.totalNotes)
    }

    @Test fun anOversizedEntryIsRefused() {
        val idx = IndexedImpl()
        val big = Tag.tag(Tag.TAG_DESCRIPTION, null, "x".repeat(5_000))
        val word = KadId(Hash.random(false))
        idx.addKeyword(word, entry("a", big), 1)
        idx.addSource(file, entry("a", big), 1)
        idx.addNote(file, entry("a", big), 1)
        idx.addKeyword(word, entry("a", *Array(100) { Tag.varInt(it.toByte(), 1) }), 1)
        assertEquals(0, keywordFiles(idx) + idx.totalSources + idx.totalNotes)
        // the longest file name eMule publishes, in an alphabet of three octets a letter, stays welcome
        idx.addKeyword(word, entry("語".repeat(255)), 1)
        assertEquals(1, keywordFiles(idx))
    }

    @Test fun aPublisherCannotGiveAnotherAddressThanItsOwn() {
        val t = tracker()
        val p = Kad2PublishSourcesReq()
        p.fileId = file
        p.source.info.add(Tag.tag(Tag.TAG_SOURCETYPE, null, 1.toByte()))
        p.source.info.add(Tag.tag(Tag.TAG_SOURCEPORT, null, 4662.toShort()))
        p.source.info.add(Tag.tag(Tag.TAG_SOURCEIP, null, 0x01020304))
        p.source.info.add(Tag.varInt(Tag.TAG_FILESIZE, 10))
        node(t).process(p, from)
        val kept = field<IndexedImpl>(node(t), "index").getSourceByHash(file).single().entry.info.filter { it.id == Tag.TAG_SOURCEIP }
        assertEquals("une seule adresse", 1, kept.size)
        assertTrue("pas celle que l'éditeur a écrite", kept.single().asLongValue() != 0x01020304L)
    }

    @Test fun anAnswerHasAtMostThreeHundredResults() {
        val t = tracker()
        val idx = field<IndexedImpl>(node(t), "index")
        repeat(1_000) { idx.addKeyword(file, entry("fichier $it"), Time.currentTime()) }
        val req = Kad2SearchKeysReq()
        req.target = file
        // a write under way: what is sent waits in the queue
        val queue = java.util.LinkedList<Any>(listOf("en cours"))
        mapOf("outgoingOrder" to queue, "outgoingAddresses" to java.util.LinkedList<Any>(), "outgoingCrypt" to java.util.LinkedList<Any>())
            .forEach { (name, list) -> t.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(t, list) }
        node(t).process(req, from)
        val answers = queue.filterIsInstance<Kad2SearchRes>()
        assertEquals(300, answers.sumOf { it.results.size })
    }

    @Test fun anEndlessExpressionIsRefused() {
        fun expression(terms: Int) = ByteArrayOutputStream().apply {
            // AND of an « a » and of the rest, in a balanced tree: never deep
            fun write(n: Int) {
                if (n == 1) {
                    write(byteArrayOf(1, 1, 0, 'a'.code.toByte()))
                } else {
                    write(byteArrayOf(0, 0))
                    write(n / 2)
                    write(n - n / 2)
                }
            }
            write(terms)
        }.toByteArray()
        assertNotNull(KadSearchExpr.parse(expression(60)))
        assertNull(KadSearchExpr.parse(expression(1_000)))
    }

    @Test fun anEmptyTagDoesNotLoseThePacket() {
        // a source whose first tag is an empty binary object: read, measured (the reader does it) and kept
        val tag = ByteBuffer.wrap(byteArrayOf(Tag.TAGTYPE_BSOB, 1, 0, 0x55, 0)).order(ByteOrder.LITTLE_ENDIAN)
        val read = Tag().apply { get(tag) }
        assertTrue(read.bytesCount() > 0)
        assertNotNull(read.toString())
    }

    @Test fun aFailingCommandDoesNotStopKad() {
        val t = tracker()
        val commands = field<java.util.Queue<Runnable>>(t, "commands")
        val done = mutableListOf<Int>()
        commands.add(Runnable { error("panne") })
        commands.add(Runnable { throw StackOverflowError() })
        commands.add(Runnable { done += 1 })
        val guarded = t.javaClass.getDeclaredMethod("guarded", Runnable::class.java).apply { isAccessible = true }
        while (commands.isNotEmpty()) guarded.invoke(t, commands.poll())
        assertEquals(listOf(1), done)
    }

    @Test fun rememberedFirewallRequestsAreBounded() {
        val n = node(tracker())
        val m = n.javaClass.getDeclaredMethod("firewallRequestFrom", Int::class.java, Long::class.java).apply { isAccessible = true }
        repeat(10_000) { m.invoke(n, it, 1L) }
        assertEquals(4096, field<Map<Int, Long>>(n, "firewallRequestAt").size)
    }
}
