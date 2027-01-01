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
        var withFiles = true
        override fun hasFiles(id: String) = withFiles
        var up = true
        override fun running() = up

        /** LF-27: what was put again; null while the DHT says nothing. */
        val kept = ArrayList<Long>()
        var dht = true
        override suspend fun keep(link: MutableLink, item: SignedItem): KeepResult? = if (!dht) null else KeepResult(8, 8).also { kept += item.seq }

        /** A hybrid torrent added by its v1 info-hash is known by its v2 one once its files came. */
        val renamed = HashMap<String, String>()
        override fun currentId(id: String): String? = (renamed[id] ?: id).takeIf { inList(it) }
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

        // following again keeps the choice made (no policy given)
        m.subscribe(link)
        assertEquals(MutableUpdate.ASK, m.subscriptions.value.single().policy)

        // kept on disk, read back by a new instance; nothing read = the reason is said
        host.item = null
        m.check(link.key)
        val again = MutableTorrents(file, host)
        assertEquals(MutableTorrents.NOTHING, again.subscriptions.value.single().problem)
        assertEquals(3L, again.subscriptions.value.single().seq)
        again.unsubscribe(link.key)
        assertTrue(MutableTorrents(file, host).subscriptions.value.isEmpty())
    }

    /** A followed link already on version 3, torrent « d » in the list (helper of the tests below). */
    private suspend fun following(host: Host): MutableTorrents {
        val m = MutableTorrents(File(tmp.root, "mutable.json"), host)
        host.item = MutableRead("d".repeat(40), 3)
        m.subscribe(link)
        return m
    }

    @Test fun replacingWaitsForTheFilesAndNeverRemovesTwice() = runBlocking {
        val host = Host()
        val m = following(host)
        // « replace » takes the old one out only once the new version has its files
        m.setPolicy(link.key, MutableUpdate.REPLACE)
        host.withFiles = false
        host.item = MutableRead("e".repeat(40), 4)
        m.check(link.key)
        assertTrue("d".repeat(40) in host.list && "e".repeat(40) in host.list)
        assertEquals("d".repeat(40), m.subscriptions.value.single().replaces)
        host.withFiles = true
        m.settle()
        assertFalse("d".repeat(40) in host.list)
        assertEquals("", m.subscriptions.value.single().replaces)

        // two versions before the first one has its files: the one never complete leaves at once,
        // the torrent the user had is the one replaced, in its folder
        host.withFiles = false
        host.list["e".repeat(40)] = "/sdcard/Serie"
        host.item = MutableRead("7".repeat(40), 10)
        m.check(link.key)
        host.item = MutableRead("8".repeat(40), 11)
        m.check(link.key)
        assertFalse("7".repeat(40) in host.list)
        assertEquals("/sdcard/Serie", host.list["8".repeat(40)])
        assertEquals("e".repeat(40), m.subscriptions.value.single().replaces)
        host.withFiles = true
        m.settle()
        assertFalse("e".repeat(40) in host.list)

        // BitTorrent stopped: nothing is taken for « left the list »
        host.up = false
        m.check(link.key)
        m.settle()
        assertEquals("", m.subscriptions.value.single().problem)
        host.up = true

        // taken out of the list by the user: not put back for the same version, only for a newer one
        host.list.remove("8".repeat(40))
        m.check(link.key)
        assertFalse("8".repeat(40) in host.list)
        assertEquals(MutableTorrents.REMOVED, m.subscriptions.value.single().problem)
        host.item = MutableRead("f".repeat(40), 12)
        m.check(link.key)
        assertTrue("f".repeat(40) in host.list)
    }

    @Test fun theReplacedTorrentIsFoundAfterItsIdChanged() = runBlocking {
        val host = Host()
        val m = following(host)
        m.setPolicy(link.key, MutableUpdate.REPLACE)
        // the first version got its files: libtorrent now names it by its v2 info-hash
        val v2 = "a".repeat(64)
        host.list.remove("d".repeat(40))
        host.list[v2] = "/dl"
        host.renamed["d".repeat(40)] = v2
        m.settle()
        assertEquals(v2, m.subscriptions.value.single().torrentId)
        // the new version comes before its files: the old one waits under its new name, then leaves
        host.withFiles = false
        host.item = MutableRead("e".repeat(40), 4)
        m.check(link.key)
        assertEquals(v2, m.subscriptions.value.single().replaces)
        // the one waiting to leave renamed meanwhile (another check of its files): still found
        val again = "b".repeat(64)
        host.list.remove(v2)
        host.list[again] = "/dl"
        host.renamed[v2] = again
        host.withFiles = true
        m.settle()
        assertFalse(again in host.list)
        assertEquals(listOf(again), host.removed)
        assertEquals("", m.subscriptions.value.single().replaces)
    }

    @Test fun engineErrorsAreSaid() = runBlocking {
        val host = Host()
        // an engine error is said on the page, the reading noted
        val failing = object : MutableHost by host {
            override suspend fun add(infoHash: String, name: String, savePath: String?): String = error("BitTorrent arrêté")
        }
        val m2 = MutableTorrents(File(tmp.root, "m2.json"), failing)
        host.item = MutableRead("9".repeat(40), 1)
        m2.subscribe(link)
        assertEquals("BitTorrent arrêté", m2.subscriptions.value.single().problem)
        assertTrue(m2.subscriptions.value.single().checkedAt > 0)
    }

    @Test fun aFollowedLinkIsKeptAliveEveryHourEvenAfterARestart() = runBlocking {
        val host = Host()
        val file = File(tmp.root, "garde.json")
        var now = 10_000_000L
        val m = MutableTorrents(file, host) { now }
        fun item(seq: Long) = SignedItem(MutableValue.encode(ByteArray(20) { 1 }), seq, ByteArray(64) { 3 })
        host.item = MutableRead("a".repeat(40), 5, item(5))
        m.subscribe(link)
        host.dht = false
        m.keepDue()
        assertEquals("rien d'annoncé sans réponse", 0L, m.subscriptions.value.single().keptAt)
        host.dht = true
        m.keepDue()
        assertTrue("pas de nouvel essai chaque minute", host.kept.isEmpty())
        now += MutableTorrents.KEEP_RETRY_MS + 1
        m.keepDue()
        m.keepDue()
        assertEquals(listOf(5L), host.kept)
        assertEquals(8, m.subscriptions.value.single().keptBy)

        // the publisher gone and the app restarted: the item kept on the phone is put again
        host.item = null
        now += MutableKeeper.EVERY_MS + 1
        val again = MutableTorrents(file, host) { now }
        again.check(link.key)
        again.keepDue()
        assertEquals(listOf(5L, 5L), host.kept)

        // an older item read later never takes its place
        host.item = MutableRead("a".repeat(40), 4, item(4))
        again.check(link.key)
        assertEquals(5L, again.subscriptions.value.single().itemSeq)
    }
}
