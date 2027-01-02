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

    /** IP-1: the I2P catalogue's live SQLite files are never copied either. */
    @Test fun ip1TheBackupNeverCopiesTheLiveI2pCatalogue() {
        listOf("bittorrent/i2p-catalogue/i2p-index.db", "bittorrent/i2p-catalogue/i2p-index.db-wal", "bittorrent/i2p-catalogue/i2p-index.db-shm", "bittorrent/i2p-catalogue/i2p-index.db-journal")
            .forEach { assertTrue(it, Backups.I2P_CATALOGUE_FILES.matches(it)) }
        listOf("bittorrent/i2p-catalogue/scrape/x.txt", "bittorrent/dht-index.db", "autre/i2p-catalogue/i2p-index.db")
            .forEach { assertFalse(it, Backups.I2P_CATALOGUE_FILES.matches(it)) }
        // and the catalogue is not left out by accident: it lives under the engine's own folder
        val engine = listOf(File("../net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/TorrentEngine.kt"), File("net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/TorrentEngine.kt")).first { it.isFile }.readText()
        assertTrue(engine.contains("I2pCatalogue(File(dataDir, \"i2p-catalogue\")"))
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

    @Test fun rs111EveryTextOfTheListsIsTranslated() {
        val source = listOf(File("src/main/kotlin/fr/lillite/partage/ui/ImportedListsSection.kt"), File("app/src/main/kotlin/fr/lillite/partage/ui/ImportedListsSection.kt")).first { it.isFile }.readText()
        val used = Regex("""(?<!android\.)R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
        assertTrue(used.size > 15)
        listOf("values", "values-en").forEach { folder ->
            val res = listOf(File("src/main/res/$folder"), File("app/src/main/res/$folder")).first { it.isDirectory }
            val xml = res.listFiles { f -> f.name.startsWith("strings") }!!.joinToString("") { it.readText() }
            used.forEach { assertTrue("$folder : $it", xml.contains("name=\"$it\"")) }
        }
    }

    @Test fun rs100EveryTextOfThePublicListsIsTranslated() {
        val source = listOf(File("src/main/kotlin/fr/lillite/partage/ui/PublicListsSection.kt"), File("app/src/main/kotlin/fr/lillite/partage/ui/PublicListsSection.kt")).first { it.isFile }.readText()
        val used = Regex("""(?<!android\.)R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
        assertTrue(used.size > 8)
        listOf("values", "values-en").forEach { folder ->
            val res = listOf(File("src/main/res/$folder"), File("app/src/main/res/$folder")).first { it.isDirectory }
            val xml = res.listFiles { f -> f.name.startsWith("strings") }!!.joinToString("") { it.readText() }
            used.forEach { assertTrue("$folder : $it", xml.contains("name=\"$it\"")) }
        }
    }

    @Test fun rs101TheArchiveHarvestIsOnByDefaultOnTheFiveCollectionsAndTranslated() {
        val d = fr.lillite.partage.UserSettings()
        assertEquals(true, d.archiveHarvest)
        assertEquals(listOf("feature_films", "opensource_movies", "etree", "librivoxaudio", "softwarelibrary"), d.archiveCollections)
        val source = listOf(File("src/main/kotlin/fr/lillite/partage/ui/ArchiveHarvestSection.kt"), File("app/src/main/kotlin/fr/lillite/partage/ui/ArchiveHarvestSection.kt")).first { it.isFile }.readText()
        val used = Regex("""(?<!android\.)R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
        listOf("values", "values-en").forEach { folder ->
            val res = listOf(File("src/main/res/$folder"), File("app/src/main/res/$folder")).first { it.isDirectory }
            val xml = res.listFiles { f -> f.name.startsWith("strings") }!!.joinToString("") { it.readText() }
            used.forEach { assertTrue("$it absent de $folder", xml.contains("name=\"$it\"")) }
            assertTrue(xml.contains("name=\"ia_moisson_finie\""))
        }
    }

    @Test fun rs102TheInstanceGivesItsNewTorrentsDailyByDefaultItsScreenTranslatedWithAVerifiedGuide() {
        assertEquals(true, fr.lillite.partage.UserSettings().instanceDaily)
        val source = listOf(File("src/main/kotlin/fr/lillite/partage/ui/InstanceSection.kt"), File("app/src/main/kotlin/fr/lillite/partage/ui/InstanceSection.kt")).first { it.isFile }.readText()
        val used = Regex("""(?<!android\.)R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
        assertTrue(used.contains("instance_ou_bitmagnet") && used.contains("instance_ou_magneticow"))
        listOf("values", "values-en").forEach { folder ->
            val res = listOf(File("src/main/res/$folder"), File("app/src/main/res/$folder")).first { it.isDirectory }
            val xml = res.listFiles { f -> f.name.startsWith("strings") }!!.joinToString("") { it.readText() }
            used.forEach { assertTrue("$it absent de $folder", xml.contains("name=\"$it\"")) }
        }
        // every kind has its official guide (rule: each key screen links to the right page)
        assertEquals(fr.lillite.partage.core.index.InstanceHarvest.Kind.entries.toSet(), INSTANCE_HELP.keys)
        INSTANCE_HELP.values.forEach { assertTrue(it, it.startsWith("https://github.com/")) }
    }

    @Test fun rs104TheEnrichmentAsksTwentyThousandADayByDefaultAndItsScreenIsTranslated() {
        assertEquals(20_000, fr.lillite.partage.UserSettings().enrichPerDay)
        assertTrue(ENRICH_CAPS.contains(20_000) && ENRICH_CAPS.contains(0))
        listOf("values", "values-en").forEach { folder ->
            val res = listOf(File("src/main/res/$folder"), File("app/src/main/res/$folder")).first { it.isDirectory }
            val xml = res.listFiles { f -> f.name.startsWith("strings") }!!.joinToString("") { it.readText() }
            listOf("enrich_titre", "enrich_aide", "enrich_jamais", "enrich_par_jour", "enrich_etat").forEach { assertTrue("$it absent de $folder", xml.contains("name=\"$it\"")) }
        }
    }

    @Test fun rs109TheIndexSizeStaysAutomaticByDefault() {
        assertEquals(0, fr.lillite.partage.UserSettings().indexMaxTorrents)
    }

    @Test fun rs111TheRoomSetByDefaultIsTheOneOfTheImport() {
        val s = fr.lillite.partage.UserSettings()
        assertEquals(fr.lillite.partage.core.index.ImportSpace.MIN_FREE, s.importMinFreeGb.toLong() shl 30)
        assertEquals(fr.lillite.partage.core.index.ImportSpace.PERCENT, s.importFreePercent)
    }
}
