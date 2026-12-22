package fr.lillite.partage.python.contrat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** LD-39: what the app and the Python extension read from each other. */
class PythonContractTest {
    @Test fun aFullResultLine() {
        val r = ResultLine.parse("magnet:?xt=urn:btih:abc|Debian%2013%20%C3%A9t%C3%A9|1073741824|42|7|https://site.example|https://site.example/t/1|1767225600\n")!!
        assertEquals("magnet:?xt=urn:btih:abc", r.link)
        assertEquals("Debian 13 été", r.name)
        assertEquals(1_073_741_824L, r.size)
        assertEquals(42, r.seeds)
        assertEquals(7, r.leech)
        assertEquals("https://site.example", r.engineUrl)
        assertEquals("https://site.example/t/1", r.descLink)
        assertEquals(1_767_225_600L, r.pubDate)
    }

    @Test fun olderPluginsAndUnknownValues() {
        val old = ResultLine.parse("https://site.example/1.torrent|Nom|-1|-1|x|https://site.example")!!
        assertEquals(-1L, old.size)
        assertEquals(0, old.seeds)
        assertEquals(0, old.leech)
        assertNull(old.descLink)
        assertNull(old.pubDate)
        assertNull(ResultLine.parse("https://site.example/1.torrent|Nom|-1|1|1|https://site.example||-1")!!.pubDate)
        assertNull(ResultLine.parse("pas un résultat"))
        assertNull(ResultLine.parse("|Nom|1|1|1|https://site.example"))
        assertNull(ResultLine.parse("magnet:?x|%20|1|1|1|https://site.example"))
    }

    @Test fun pluginFileNames() {
        assertTrue(PythonContract.validFile("piratebay.py"))
        assertTrue(PythonContract.validFile("site_97d.py"))
        assertFalse(PythonContract.validFile("../piege.py"))
        assertFalse(PythonContract.validFile("deux.points.py"))
        assertFalse(PythonContract.validFile("9site.py"))
        assertFalse(PythonContract.validFile("site.txt"))
        assertFalse(PythonContract.validFile("helpers.py"))
        assertFalse(PythonContract.validFile("novaprinter.py"))
    }

    @Test fun headerOfAPlugin() {
        val h = PluginHeader.of(listOf("#VERSION: 2.14", "# AUTHORS: Une Personne (une@example.org)", "", "class site: pass").joinToString("\n"))
        assertEquals("2.14", h.version)
        assertEquals("Une Personne (une@example.org)", h.authors)
        assertEquals(PluginHeader(null, null), PluginHeader.of("class site: pass"))
    }

    @Test fun versionsCompare() {
        assertTrue(PluginVersions.newer("1.10", "1.9"))
        assertTrue(PluginVersions.newer("2.0", "1.99"))
        assertTrue(PluginVersions.newer("1.2.1", "1.2"))
        assertFalse(PluginVersions.newer("1.2", "1.2"))
        assertFalse(PluginVersions.newer("1.2", "1.2.1"))
        assertTrue(PluginVersions.newer("1.0", null))
        assertFalse(PluginVersions.newer(null, "1.0"))
    }

    @Test fun categoriesAreQbittorrents() {
        assertEquals(listOf("all", "anime", "books", "games", "movies", "music", "pictures", "software", "tv"), PythonContract.CATEGORIES)
    }
}
