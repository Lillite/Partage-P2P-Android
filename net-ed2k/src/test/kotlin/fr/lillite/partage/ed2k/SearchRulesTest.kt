package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.FakeCheck
import fr.lillite.partage.core.FileMeta
import fr.lillite.partage.core.HitMark
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Step 7 rules: hash and related searches, Kad keyword choice with operators, fake signs. */
class SearchRulesTest {
    private val md4 = "31d6cfe0d16ae931b73c59d7e0c089c0"

    @Test fun recognisesHashesAndLinks() {
        assertEquals(Ed2kEngine.Companion.HashTarget(md4, null, null), Ed2kEngine.hashTarget(md4.uppercase()))
        assertEquals(md4, Ed2kEngine.hashTarget("ed2k:$md4")?.md4)
        val t = Ed2kEngine.hashTarget("ed2k://|file|Été.mkv|1234|$md4|/")
        assertNotNull(t); assertEquals("Été.mkv", t!!.name); assertEquals(1234L, t.size)
        assertNull(Ed2kEngine.hashTarget("le grand voyage"))
        assertNull(Ed2kEngine.hashTarget(md4 + "0"))
    }

    @Test fun relatedSearchBuildsTheServerRequest() {
        val q = SearchQuery(Ed2kEngine.relatedQuery(md4))
        assertTrue(Ed2kEngine.isRelated(q.text))
        assertFalse(q.advanced)
        assertNotNull(Ed2kEngine.serverRequest(q))
    }

    @Test fun serverRequestTakesAllFilters() {
        val q = SearchQuery("(voyage OR trip) NOT cam \"grand bleu\"", Category.VIDEO, minSize = 10, maxSize = 1000,
            extension = "mkv", minSources = 3, minComplete = 1, codec = "h264", minBitrate = 128, minDuration = 600)
        assertNotNull(Ed2kEngine.serverRequest(q))
        // Kad: one keyword every result holds, here from the quoted phrase
        assertTrue(Ed2kEngine.kadQuery(q)!!.keyword in setOf("grand", "bleu"))
        assertTrue(Ed2kEngine.kadMatches(q, "Trip.Le.Grand.Bleu.mkv", 500))
        assertFalse(Ed2kEngine.kadMatches(q, "Trip.Le.Grand.Bleu.CAM.mkv", 500))
        assertFalse(Ed2kEngine.kadMatches(q, "Trip.Grand.mkv", 500))
    }

    private fun hit(name: String, size: Long, meta: FileMeta? = null) =
        SearchHit(name, size, "ed2k://|file|$name|$size|$md4|/", NetworkId.ED2K, "test", ContentId.Ed2kHash(md4), meta = meta)

    @Test fun spotsFakes() {
        assertTrue(FakeCheck.inspect(listOf(hit("Film.2024.1080p.avi.exe", 900_000_000))).marks.contains(HitMark.SUSPECT))
        assertTrue(FakeCheck.inspect(listOf(hit("Film.2024.1080p.mkv", 40_000))).reasons.isNotEmpty())
        assertTrue(FakeCheck.inspect(listOf(hit("Film.mkv", 700_000_000), hit("Film.exe", 700_000_000), hit("Film.mp3", 700_000_000))).reasons.isNotEmpty())
        assertTrue(FakeCheck.inspect(listOf(hit("a.mkv", 700_000_000, FileMeta(aich = "A")), hit("a.mkv", 700_000_000, FileMeta(aich = "B")))).reasons.isNotEmpty())
        assertTrue(FakeCheck.inspect(listOf(hit("a.mkv", 700_000_000, FileMeta(rating = 1)))).reasons.isNotEmpty())
        assertTrue(FakeCheck.inspect(listOf(hit("Film.2024.1080p.mkv", 700_000_000, FileMeta(rating = 5)))).reasons.isEmpty())
    }

    @Test fun fakeListImportsAndPersists() {
        val dir = kotlin.io.path.createTempDirectory("fakes").toFile()
        val f = java.io.File(dir, "fakes.txt")
        val l = FakeList(f)
        val text = """
            ed2k://|file|Faux%20film.avi|734003200|0123456789ABCDEF0123456789ABCDEF|/
            FEDCBA9876543210FEDCBA9876543210,123456,Autre faux.mkv,x
            aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            pas une empreinte 1234
        """.trimIndent()
        assertEquals(3, l.import(text))
        assertEquals(0, l.import(text))
        val again = FakeList(f)
        assertTrue(again.contains("0123456789abcdef0123456789abcdef"))
        assertEquals("Faux film.avi", again.list().first { it.md4.startsWith("0123") }.name)
        assertEquals(123456L, again.list().first { it.md4.startsWith("fedc") }.size)
        again.remove("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
        assertFalse(FakeList(f).contains("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"))
        dir.deleteTree()
    }
}
