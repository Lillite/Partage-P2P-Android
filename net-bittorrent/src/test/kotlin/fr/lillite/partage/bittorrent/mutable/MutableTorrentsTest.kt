package fr.lillite.partage.bittorrent.mutable

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** LF-10: following a BEP 46 link, its updates by policy, never an older version. */
class MutableTorrentsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val link = MutableLink(ByteArray(32) { 7 }, "fr".toByteArray(), "Flux")

    private class Host : MutableHost {
        var item: MutableRead? = null
        val list = linkedMapOf<String, String?>() // id -> save path
        val removed = ArrayList<String>()
        override fun read(link: MutableLink) = item
        override suspend fun add(infoHash: String, name: String, savePath: String?): String = infoHash.also { list[it] = savePath ?: "/dl" }
        override fun removeKeepingFiles(id: String) {
            list.remove(id)
            removed += id
        }
        override fun savePathOf(id: String) = list[id]
        override fun inList(id: String) = id in list
    }

    @Test fun aLinkIsFollowedUpdatedAndNeverGoesBack() = runBlocking {
        val host = Host()
        val file = File(tmp.root, "mutable.json")
        val m = MutableTorrents(file, host)
        host.item = MutableRead("a".repeat(40), 1)
        val s = m.subscribe(link)
        assertEquals("a".repeat(40), s.torrentId)
        assertEquals(1L, s.seq)

        // a new version replaces the old one in its folder, its files kept
        host.list["a".repeat(40)] = "/sdcard/Flux"
        host.item = MutableRead("b".repeat(40), 2)
        m.check(link.key)
        assertEquals(listOf("a".repeat(40)), host.removed)
        assertEquals("/sdcard/Flux", host.list["b".repeat(40)])
        assertEquals("b".repeat(40), m.subscriptions.value.single().torrentId)

        // an older sequence number is never applied
        host.item = MutableRead("c".repeat(40), 1)
        m.check(link.key)
        assertFalse("c".repeat(40) in host.list)

        // « ask »: kept waiting, applied when chosen, the old one kept with « keep »
        m.setPolicy(link.key, MutableUpdate.ASK)
        host.item = MutableRead("d".repeat(40), 3)
        m.check(link.key)
        assertEquals("d".repeat(40), m.subscriptions.value.single().pending)
        assertFalse("d".repeat(40) in host.list)
        m.applyPending(link.key, MutableUpdate.KEEP_OLD)
        assertTrue("b".repeat(40) in host.list && "d".repeat(40) in host.list)
        assertEquals("", m.subscriptions.value.single().pending)

        // kept on disk, read back by a new instance; nothing read = the reason is said
        host.item = null
        m.check(link.key)
        val again = MutableTorrents(file, host)
        assertEquals(MutableTorrents.NOTHING, again.subscriptions.value.single().problem)
        assertEquals(3L, again.subscriptions.value.single().seq)
        again.unsubscribe(link.key)
        assertTrue(MutableTorrents(file, host).subscriptions.value.isEmpty())
    }
}
