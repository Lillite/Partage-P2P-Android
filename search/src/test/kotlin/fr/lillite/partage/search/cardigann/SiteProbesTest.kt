package fr.lillite.partage.search.cardigann

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-159, RS-164: the robot's weekly probe read by the app. */
class SiteProbesTest {
    private val file = """
        {"version": 1, "date": "2027-01-04", "sites": {
          "vivant": {"vivant": true, "conseille": true, "navigateur": false, "copie": [], "echecs": 0},
          "lent": {"vivant": true, "conseille": false, "navigateur": false, "copie": [], "echecs": 0},
          "copie": {"vivant": true, "conseille": false, "navigateur": false, "copie": ["redirection"], "echecs": 0},
          "mort": {"vivant": false, "conseille": false, "navigateur": false, "copie": [], "echecs": 3},
          "compte": {"vivant": true, "conseille": true, "navigateur": false, "copie": [], "echecs": 0}
        }}
    """.trimIndent()

    private val sites = listOf("vivant", "lent", "copie", "mort", "ancien").map { CardigannCatalog.Site(it, it) } +
        CardigannCatalog.Site("compte", "compte", type = "semi-private")

    @Test fun rs162TheProbeFileIsRead() {
        val p = SiteProbes.parse(file)
        assertEquals(5, p.size)
        assertEquals(listOf("redirection"), p.getValue("copie").copy)
        assertTrue(p.getValue("vivant").advised)
        // another version, or something else: nothing
        assertEquals(emptyMap<String, SiteProbes.Probe>(), SiteProbes.parse(file.replace("\"version\": 1", "\"version\": 9")))
        assertEquals(emptyMap<String, SiteProbes.Probe>(), SiteProbes.parse("<html>"))
    }

    @Test fun rs159AdvisedSitesAreOnAndFakeCopiesOff() {
        val p = SiteProbes.parse(file)
        val on = SiteProbes.defaultOn(setOf("ancien", "mort", "copie", "bloque"), setOf("bloque"), sites, p)
        // advised public sites are added; a site with an account never
        assertTrue("vivant" in on)
        assertTrue("compte" !in on)
        assertTrue("lent" !in on)
        // RS-164: a fake copy is off, even from the app's own list; a blocked clone always
        assertTrue("copie" !in on)
        assertTrue("bloque" !in on)
        // the app's own sites stay, reached or not (many sites turn the robot's machines away)
        assertTrue("ancien" in on && "mort" in on)
        // no probe read yet: the app's own list as it is
        assertEquals(setOf("ancien", "copie"), SiteProbes.defaultOn(setOf("ancien", "copie"), emptySet(), sites, emptyMap()))
    }
}
