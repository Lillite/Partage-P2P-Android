package fr.lillite.partage.ui

import fr.lillite.partage.automation.Backups
import fr.lillite.partage.nav.PageRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** RS-72 and RS-71: the Index page is declared, reachable from BitTorrent › Outils, and the backup copies the index consistently. */
class IndexPageTest {
    @Test fun rs72ThePageIsDeclaredAndReachable() {
        val page = PageRegistry.resolve(INDEX_PAGE)!!
        assertEquals("Index des torrents", page.title)
        assertEquals(PageRegistry.Place(PageRegistry.Host.BITTORRENT, "Outils"), page.target)
        assertEquals(page.title, pageTitle(INDEX_PAGE))
        assertTrue(BT_TOOLS.any { it.page == INDEX_PAGE })
        assertEquals(INDEX_PAGE, PAGES.single { it.first == "Index des torrents" }.second)
    }

    @Test fun rs71TheExportFileNameFollowsTheStore() {
        assertEquals("index-torrents.db", exportName("SQLite FTS5"))
        assertEquals("index-torrents.csv", exportName("mémoire"))
        assertEquals("index-torrents.csv", exportName(""))
    }

    @Test fun rs71TheBackupNeverCopiesTheLiveIndexFiles() {
        listOf("bittorrent/dht-index.db", "bittorrent/dht-index.db-wal", "bittorrent/dht-index.db-shm", "bittorrent/dht-index.db-journal")
            .forEach { assertTrue(it, Backups.INDEX_FILES.matches(it)) }
        // the memory index and the list of our own torrents are saved as before
        listOf("bittorrent/dht-index.jsonl", "bittorrent/dht-index-propres.txt", "autre/dht-index.db")
            .forEach { assertFalse(it, Backups.INDEX_FILES.matches(it)) }
        assertEquals("index/index-torrents.db.gz", Backups.INDEX_PART)
    }

    @Test fun rs72EveryTextOfThePageIsTranslated() {
        val source = listOf(File("src/main/kotlin/fr/lillite/partage/ui/IndexScreen.kt"), File("app/src/main/kotlin/fr/lillite/partage/ui/IndexScreen.kt")).first { it.isFile }.readText()
        val used = Regex("""R\.(?:string|plurals)\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
        assertTrue(used.size > 30)
        listOf("values", "values-en").forEach { folder ->
            val xml = listOf(File("src/main/res/$folder/strings.xml"), File("app/src/main/res/$folder/strings.xml")).first { it.isFile }.readText()
            used.forEach { assertTrue("$folder : $it", xml.contains("name=\"$it\"")) }
        }
    }
}
