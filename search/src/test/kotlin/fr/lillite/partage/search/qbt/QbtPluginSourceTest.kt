package fr.lillite.partage.search.qbt

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.python.contrat.ResultLine
import fr.lillite.partage.search.SearchDownloads
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** LD-39: an installed plugin as a search source of the app. */
class QbtPluginSourceTest {
    private fun plugin(downloads: Boolean = false, categories: List<String> = listOf("all", "music", "movies")) = QbtPlugin(
        file = "exemple.py", name = "Exemple", site = "https://exemple.test", categories = categories, downloads = downloads,
        sha256 = "0".repeat(64), size = 10, origin = QbtOrigin.FILE,
    )

    private class Fake(val lines: List<String>) : QbtRunner {
        val asked = ArrayList<Pair<String, String>>()
        var downloaded: String? = null
        override suspend fun search(plugin: QbtPlugin, code: String, words: String, category: String, hit: (ResultLine) -> Unit) {
            asked += words to category
            lines.mapNotNull { ResultLine.parse(it) }.forEach(hit)
        }
        override suspend fun download(plugin: QbtPlugin, code: String, url: String): SearchDownloads.Result {
            downloaded = url
            return SearchDownloads.Result.Torrent(byteArrayOf(1, 2, 3))
        }
    }

    private val hash = "a".repeat(40)

    @Test fun resultsBecomeHits() = runTest {
        val fake = Fake(listOf(
            "magnet:?xt=urn:btih:$hash&dn=x|Le%20film|1073741824|10|5|https://exemple.test|https://exemple.test/t/1|1767225600",
            "https://exemple.test/2.torrent|Deux|-1|0|0|https://exemple.test",
            "ftp://exemple.test/3|Refus%C3%A9|1|1|1|https://exemple.test",
        ))
        val hits = QbtPluginSource(plugin(), "code", fake).search(SearchQuery("le film", Category.AUDIO)).toList()
        assertEquals(listOf("le film" to "music"), fake.asked)
        assertEquals(2, hits.size)
        val h = hits[0]
        assertEquals("Le film", h.title)
        assertEquals(1_073_741_824L, h.size)
        assertEquals(hash, h.id?.let { (it as fr.lillite.partage.core.ContentId.BtInfoHash).hex })
        assertEquals(15, h.sources)
        assertEquals(10, h.completeSources)
        assertEquals("https://exemple.test/t/1", h.pageUrl)
        assertEquals(1_767_225_600_000L, h.published)
        assertEquals("Exemple", h.origin)
        assertEquals(0L, hits[1].size)
        assertNull(hits[1].id)
    }

    @Test fun categoriesFollowWhatThePluginSupports() {
        assertEquals("music", QbtCategories.of(Category.AUDIO, listOf("all", "music")))
        assertEquals("all", QbtCategories.of(Category.PROGRAM, listOf("all", "music")))
        assertEquals("all", QbtCategories.of(Category.VIDEO, listOf("all", "movies", "tv")))
        assertEquals("books", QbtCategories.of(Category.DOCUMENT, listOf("all", "books")))
        assertEquals("pictures", QbtCategories.of(Category.IMAGE, listOf("pictures")))
    }

    @Test fun noLatestUploadsNorLinks() = runTest {
        val fake = Fake(emptyList())
        val source = QbtPluginSource(plugin(), "code", fake)
        assertTrue(source.search(SearchQuery.RECENT).toList().isEmpty())
        assertTrue(source.search(SearchQuery("magnet:?xt=urn:btih:$hash")).toList().isEmpty())
        assertTrue(fake.asked.isEmpty())
    }

    @Test fun ownDownloadsGoThroughThePlugin() = runTest {
        val fake = Fake(listOf("https://exemple.test/dl/9|Neuf|1|1|1|https://exemple.test"))
        val hits = QbtPluginSource(plugin(downloads = true), "code", fake).search(SearchQuery("neuf")).toList()
        val link = hits.single().link
        assertTrue(SearchDownloads.handles(link))
        val got = SearchDownloads.resolve(link) as SearchDownloads.Result.Torrent
        assertArrayEquals(byteArrayOf(1, 2, 3), got.bytes)
        assertEquals(link, fake.downloaded)
    }

    @Test fun codeChecks() {
        val ok = QbtCode.check("exemple.py", listOf("#VERSION: 1.0", "class exemple(object):", "    pass").joinToString("\n").toByteArray())
        assertTrue(ok is QbtCode.Verdict.Ok)
        assertEquals("1.0", (ok as QbtCode.Verdict.Ok).header.version)
        assertEquals(64, ok.sha256.length)
        fun reason(file: String, bytes: ByteArray) = (QbtCode.check(file, bytes) as QbtCode.Verdict.Refused).reason
        assertEquals(QbtCode.Reason.NAME, reason("../x.py", "class x: pass".toByteArray()))
        assertEquals(QbtCode.Reason.EMPTY, reason("x.py", ByteArray(0)))
        assertEquals(QbtCode.Reason.TOO_BIG, reason("x.py", ByteArray(600 * 1024) { 'a'.code.toByte() }))
        assertEquals(QbtCode.Reason.NOT_TEXT, reason("x.py", byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0)))
        assertEquals(QbtCode.Reason.NO_CLASS, reason("x.py", "class autre: pass".toByteArray()))
    }

    // LD-39 relecture : liens en HTTP vers Internet passés en HTTPS, liens locaux écartés sans permission
    @Test fun linksTheAppCanOpen() = runTest {
        val lines = listOf(
            "http://exemple.test/1.torrent|Un|1|1|1|https://exemple.test|http://exemple.test/d/1",
            "http://192.168.1.5:9117/2.torrent|Deux|1|1|1|https://exemple.test",
            "http://127.1/3.torrent|Trois|1|1|1|https://exemple.test",
        )
        val hits = QbtPluginSource(plugin(), "code", Fake(lines)).search(SearchQuery("x", Category.ALL)).toList()
        assertEquals(listOf("https://exemple.test/1.torrent"), hits.map { it.link })
        assertEquals("https://exemple.test/d/1", hits[0].pageUrl)
        val allowed = QbtPluginSource(plugin().copy(localNetwork = true), "code", Fake(lines)).search(SearchQuery("x", Category.ALL)).toList()
        assertEquals(listOf("https://exemple.test/1.torrent", "http://192.168.1.5:9117/2.torrent", "http://127.1/3.torrent"), allowed.map { it.link })
    }
}
