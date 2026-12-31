package fr.lillite.partage.search

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.search.FluxRecommandes.Site
import fr.lillite.partage.search.cardigann.CardigannCatalog
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Cahier DG-18, DG-19 et DG-21 : les flux prêts à l'emploi. */
class FluxRecommandesTest {
    private val sites = listOf(
        Site("linuxtracker", "LinuxTracker", false),
        Site("academictorrents", "Academic Torrents", false),
        Site("nyaasi", "Nyaa.si", false),
        Site("eztv", "EZTV", false),
        Site("tracker-prive", "Un tracker à compte", true),
        Site("torrent9", "Clone piégé", false),
        Site("site-inconnu", "Site inconnu", false),
        Site("desactive", "Pas activé", false),
    )
    private val enabled = setOf("linuxtracker", "academictorrents", "nyaasi", "eztv", "tracker-prive", "torrent9", "site-inconnu")

    @Test fun catalogKeepsOnlyEnabledPublicSitesNeverBlockedOnes() {
        val c = FluxRecommandes.catalog(sites, enabled, internetArchive = true)
        val ids = c.map { it.id }
        assertFalse("site à compte", "tracker-prive" in ids)
        assertFalse("site bloqué", "torrent9" in ids)
        assertFalse("site désactivé", "desactive" in ids)
        assertTrue(ids.containsAll(listOf("linuxtracker", "academictorrents", "nyaasi", "eztv", "site-inconnu", FluxRecommandes.ARCHIVE)))
        assertEquals("identifiants uniques", ids.size, ids.toSet().size)
    }

    @Test fun catalogFeedsAreSiteFeedsSortedByTheme() {
        val c = FluxRecommandes.catalog(sites, enabled, internetArchive = true)
        assertTrue(c.all { it.url == RssAutomation.SITE + it.id })
        assertEquals(c.sortedBy { it.theme.ordinal }.map { it.theme }, c.map { it.theme })
        assertEquals(FluxRecommandes.Theme.FREE, c.first().theme)
        assertEquals(FluxRecommandes.Theme.GENERAL, c.first { it.id == "site-inconnu" }.theme)
        assertEquals(FluxRecommandes.Theme.ANIME, c.first { it.id == "nyaasi" }.theme)
    }

    @Test fun internetArchiveOnlyWhenEnabled() {
        assertFalse(FluxRecommandes.catalog(sites, enabled, internetArchive = false).any { it.id == FluxRecommandes.ARCHIVE })
    }

    @Test fun freeFeedsAreTheFreeContentOnes() {
        val free = FluxRecommandes.freeOf(FluxRecommandes.catalog(sites, enabled, internetArchive = true)).map { it.id }.toSet()
        assertEquals(setOf("linuxtracker", "academictorrents", FluxRecommandes.ARCHIVE), free)
    }

    @Test fun everyFreeSiteIsAPublicSiteOnByDefault() {
        // the free feeds rely on sites the search already asks: on by default, public, never blocked
        FluxRecommandes.FREE.filter { it != FluxRecommandes.ARCHIVE }.forEach { id ->
            assertTrue(id, id in CardigannCatalog.DEFAULT_ON)
            assertFalse(id, id in CardigannCatalog.BLOCKED)
        }
    }

    @Test fun firstRunAddsTheFreeFeedsWhenThereIsNone() {
        val c = FluxRecommandes.catalog(sites, enabled, internetArchive = true)
        assertEquals(3, FluxRecommandes.firstRun(0, emptyList(), c).size)
    }

    @Test fun freeSitesAreOfferedBeforeTheSiteListIsDownloaded() {
        // installation neuve : la liste des sites est vide, les sites libres activés sont quand même ajoutés
        val c = FluxRecommandes.catalog(emptyList(), CardigannCatalog.DEFAULT_ON, internetArchive = true)
        assertEquals(setOf("linuxtracker", "academictorrents", FluxRecommandes.ARCHIVE), FluxRecommandes.firstRun(0, emptyList(), c).map { it.id }.toSet())
    }

    @Test fun firstRunAddsNothingWhenTheUserHasFeeds() {
        val c = FluxRecommandes.catalog(sites, enabled, internetArchive = true)
        assertTrue(FluxRecommandes.firstRun(0, listOf("https://exemple.test/rss"), c).isEmpty())
    }

    @Test fun firstRunHappensOnlyOnce() {
        val c = FluxRecommandes.catalog(sites, enabled, internetArchive = true)
        assertTrue("un flux retiré n'est jamais réajouté", FluxRecommandes.firstRun(FluxRecommandes.REV, emptyList(), c).isEmpty())
    }

    @Test fun aSiteFeedIsAddedAsPublicAndReadThroughTheSite() = runBlocking {
        val dir = Files.createTempDirectory("flux").toFile()
        val rss = RssAutomation(File(dir, "rss.json"))
        val e = FluxRecommandes.catalog(sites, enabled, internetArchive = false).first { it.id == "linuxtracker" }
        val f = rss.addFeed(e.url, e.name)
        assertEquals("site:linuxtracker", f.url)
        assertFalse(rss.isPrivate(f))
        var asked: String? = null
        rss.refresh(siteRecent = { id -> asked = id; emptyList() })
        assertEquals("linuxtracker", asked)
        dir.deleteTree()
        Unit
    }
}
