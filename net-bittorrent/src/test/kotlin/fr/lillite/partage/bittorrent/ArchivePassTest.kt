package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.ArchiveHarvest
import fr.lillite.partage.core.index.ArchiveState
import fr.lillite.partage.core.index.ImportHistory
import fr.lillite.partage.core.index.ImportSpace
import fr.lillite.partage.core.index.SqliteTorrentStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-101: a pass of the harvest into a real index, with a fake Internet Archive. */
class ArchivePassTest {
    private val dir: File = Files.createTempDirectory("iap").toFile()
    private val index = DhtIndex(File(dir, "i.jsonl"), disk = SqliteTorrentStore.open(File(dir, "i.db")))
    private val state = ArchiveState(File(dir, "s.json"))
    private val history = ImportHistory(File(dir, "h.jsonl"))
    private var calls = 0

    /** Each collection: two pages of one item each. */
    private fun archive(url: String): String {
        calls++
        val c = Regex("collection%3A([A-Za-z0-9_]+)").find(url)!!.groupValues[1]
        if (c == "panne") error("HTTP 500")
        val second = "cursor=" in url
        val n = (c.hashCode().toLong() and 0xffff) * 10 + if (second) 1 else 0
        val item = """{"identifier":"$c$n","btih":"${"%040x".format(n)}","title":"Item $c $n"}"""
        return if (second) """{"items":[$item]}""" else """{"items":[$item],"cursor":"suite"}"""
    }

    private fun pass(collections: List<String>, space: ImportSpace? = null, metered: () -> Boolean = { false }) =
        ArchivePass(index, state, history).run(collections, ::archive, ImportPause.NEVER, {}, space, metered, sleep = {})

    @Test fun rs101APassEntersEveryPageWithItsTorrentAndTellsIt() {
        assertEquals(4, pass(listOf("feature_films", "etree")))
        assertEquals(listOf(ArchiveHarvest.ORIGIN), index.origins().map { it.name })
        val h = "%040x".format(("etree".hashCode().toLong() and 0xffff) * 10)
        assertTrue(index.linksOf(listOf(h)).getValue(h).endsWith("_archive.torrent"))
        assertEquals(4, history.read().single().added)
        // the next pass: the same items again, nothing new, nothing told
        assertEquals(0, pass(listOf("feature_films", "etree")))
        assertEquals(1, history.read().size)
    }

    @Test fun rs101AHarvestedResultDownloadsFromTheItemsOwnTorrent() {
        pass(listOf("etree"))
        val found = index.search(fr.lillite.partage.core.index.IndexQuery("Item etree"), 10, 0)
        val links = index.linksOf(found.map { it.hash })
        val hits = found.flatMap { e -> e.toHits("Index DHT local", { links[it] }) }
        assertEquals(2, hits.size)
        hits.forEach { h ->
            assertTrue(h.link, h.link.startsWith("https://archive.org/download/") && h.link.endsWith("_archive.torrent"))
            assertTrue("l'empreinte reste connue", h.id != null)
        }
    }

    @Test fun rs101AFailingCollectionLetsTheNextOnesGoOnThenIsThrown() {
        val failure = runCatching { pass(listOf("panne", "etree")) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty(), failure?.message.orEmpty().contains("500"))
        assertEquals("etree moissonnée quand même", 2, index.size)
    }

    @Test fun rs101NoRoomEndsThePassAtItsPageAndTellsIt() {
        var full = false
        val space = ImportSpace({ if (full) 0 else Long.MAX_VALUE / 4 }, { 1L shl 40 })
        val pages = mutableListOf<Int>()
        val added = ArchivePass(index, state, history).run(listOf("etree", "feature_films"), { u ->
            archive(u).also {
                pages += 1
                full = true
            }
        }, ImportPause.NEVER, {}, space, { false }, sleep = {})
        assertEquals(1, added)
        assertEquals("une page, puis plus de place : rien demandé de plus", 1, pages.size)
        assertTrue(history.read().single().stoppedForSpace)
        assertEquals("reprend à sa page", "suite", state.of("etree").cursor)
    }

    @Test fun rs101TheWifiLostEndsThePassWithItsReason() {
        var metered = false
        val failure = runCatching {
            ArchivePass(index, state, history).run(listOf("etree"), { u ->
                archive(u).also { metered = true }
            }, ImportPause.NEVER, {}, null, { metered }, sleep = {})
        }.exceptionOrNull()
        assertEquals(ArchivePass.WIFI, failure?.message)
        assertEquals(1, calls)
        assertEquals("suite", state.of("etree").cursor)
    }
}
