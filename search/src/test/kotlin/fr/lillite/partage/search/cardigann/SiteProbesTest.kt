package fr.lillite.partage.search.cardigann

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-157, RS-159, RS-164: the robot's weekly probe read by the app. */
class SiteProbesTest {
    private val file = """
        {"version": 1, "date": "2027-01-04", "sites": {
          "vivant": {"vivant": true, "conseille": true, "navigateur": false, "copie": [], "echecs": 0},
          "lent": {"vivant": true, "conseille": false, "navigateur": false, "copie": [], "echecs": 0},
          "copie": {"vivant": true, "conseille": false, "navigateur": false, "copie": ["redirection"], "echecs": 0},
          "bloque-robot": {"vivant": true, "conseille": false, "navigateur": false, "copie": ["sans-liens"], "echecs": 0},
          "installeur": {"vivant": true, "conseille": false, "navigateur": false, "copie": ["programme"], "echecs": 0},
          "mort": {"vivant": false, "conseille": false, "navigateur": false, "copie": [], "echecs": 3},
          "compte": {"vivant": true, "conseille": true, "navigateur": false, "copie": [], "echecs": 0},
          "exprès": {"vivant": true, "conseille": true, "navigateur": false, "copie": [], "echecs": 0},
          "adultes": {"vivant": true, "conseille": true, "navigateur": false, "copie": [], "echecs": 0},
          "v1": {"vivant": true, "conseille": true, "navigateur": false, "copie": [], "echecs": 0},
          "v2": {"vivant": true, "conseille": true, "navigateur": false, "copie": [], "echecs": 0},
          "v3": {"vivant": true, "conseille": true, "navigateur": false, "copie": [], "echecs": 0},
          "v4": {"vivant": true, "conseille": true, "navigateur": false, "copie": [], "echecs": 0},
          "mal": {"vivant": true, "copie": null, "echecs": 0}
        }}
    """.trimIndent()

    private val sites = listOf("vivant", "lent", "copie", "bloque-robot", "installeur", "mort", "ancien", "exprès", "v1")
        .map { CardigannCatalog.Site(it, it) } +
        CardigannCatalog.Site("compte", "compte", type = "semi-private") +
        CardigannCatalog.Site("adultes", "PornoLab")

    private val base = setOf("ancien", "mort", "copie", "bloque-robot", "installeur", "bloque")

    @Test fun rs162TheProbeFileIsRead() {
        val p = SiteProbes.parse(file)
        assertEquals(14, p.size)
        assertEquals(listOf("redirection"), p.getValue("copie").copy)
        assertTrue(p.getValue("vivant").advised)
        // one entry badly written costs that entry only
        assertEquals(emptyList<String>(), p.getValue("mal").copy)
        // another version, or something else: nothing
        assertEquals(emptyMap<String, SiteProbes.Probe>(), SiteProbes.parse(file.replace("\"version\": 1", "\"version\": 9")))
        assertEquals(emptyMap<String, SiteProbes.Probe>(), SiteProbes.parse("<html>"))
    }

    @Test fun rs162AFileWhereMostSitesLookLikeCopiesIsNotBelieved() {
        // a captive portal gives the same page everywhere: « sans-liens » on every site
        val portal = (1..10).joinToString(",") { """"s$it": {"vivant": true, "copie": ["sans-liens"], "echecs": 0}""" }
        assertEquals(emptyMap<String, SiteProbes.Probe>(), SiteProbes.parse("""{"version": 1, "sites": {$portal}}"""))
    }

    @Test fun rs159AdvisedSitesAreOnAndFakeCopiesOff() {
        val p = SiteProbes.parse(file)
        val on = SiteProbes.defaultOn(base, setOf("bloque"), setOf("exprès"), sites, p)
        // advised public sites are added; a site with an account, kept off on purpose, or for adults never
        assertTrue("vivant" in on)
        assertTrue("compte" !in on)
        assertTrue("exprès" !in on)
        assertTrue("adultes" !in on)
        assertTrue("lent" !in on)
        // RS-164: a program to install turns off even a site of the app's own list; a blocked clone always
        assertTrue("installeur" !in on)
        assertTrue("bloque" !in on)
        // a home page without links or a move is usual for a site of the app's own list: it stays on
        assertTrue("copie" in on && "bloque-robot" in on)
        // the app's own sites stay, reached or not (many sites turn the robot's machines away)
        assertTrue("ancien" in on && "mort" in on)
        // no probe read yet: the app's own list as it is
        assertEquals(setOf("ancien", "copie"), SiteProbes.defaultOn(setOf("ancien", "copie"), emptySet(), emptySet(), sites, emptyMap()))
    }

    @Test fun rs164OnlyTheSignsThatCountAreShown() {
        val p = SiteProbes.parse(file)
        assertEquals(emptyList<String>(), SiteProbes.signs("bloque-robot", base, p))
        assertEquals(listOf("programme"), SiteProbes.signs("installeur", base, p))
        assertEquals(listOf("redirection"), SiteProbes.signs("copie", emptySet(), p))
    }

    @Test fun rs157TurnAllOnLeavesTheRiskySitesOff() {
        val p = SiteProbes.parse(file)
        val ids = sites.map { it.id }
        val on = SiteProbes.safeToTurnOn(ids, sites, setOf("exprès"), base, p)
        assertTrue("vivant" in on && "lent" in on && "ancien" in on && "bloque-robot" in on)
        assertFalse("compte" in on)
        assertFalse("exprès" in on)
        assertFalse("adultes" in on)
        assertFalse("installeur" in on)
        // a site outside the app's own list with a sign of a copy
        assertFalse("x" in SiteProbes.safeToTurnOn(listOf("x"), listOf(CardigannCatalog.Site("x", "x")), emptySet(), emptySet(), p + ("x" to SiteProbes.Probe(copy = listOf("redirection")))))
    }

    @Test fun rs159TheAppKeepsOffTheBuiltInSourcesAndRiskySites() {
        // already searched as built-in sources, never twice
        for (id in listOf("thepiratebay", "yts", "internetarchive", "limetorrents", "knaben", "btdigg", "bitsearch")) {
            assertTrue(id, id in CardigannCatalog.CHOSEN_OFF)
        }
        assertTrue("mixtapetorrent" in CardigannCatalog.CHOSEN_OFF && "postman" in CardigannCatalog.CHOSEN_OFF)
        assertTrue(CardigannCatalog.CHOSEN_OFF.none { it in CardigannCatalog.DEFAULT_ON })
        assertTrue(SiteProbes.adult(CardigannCatalog.Site("x", "XXXClub")))
        assertFalse(SiteProbes.adult(CardigannCatalog.Site("x", "Sussex Archive")))
    }
}
