package fr.lillite.partage

import fr.lillite.partage.ui.Communaute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/** SI-64 : le lien « Communauté » vise la vraie page du site, en français ou en anglais. */
class CommunauteTest {
    @Test
    fun francaisVersLaPageFrancaise() {
        assertEquals("https://lillite.github.io/Partage-P2P-Android/communaute.html", Communaute.adresse(Locale.FRANCE))
        assertEquals("https://lillite.github.io/Partage-P2P-Android/communaute.html", Communaute.adresse(Locale.CANADA_FRENCH))
    }

    @Test
    fun autresLanguesVersLaPageAnglaise() {
        assertEquals("https://lillite.github.io/Partage-P2P-Android/en/communaute.html", Communaute.adresse(Locale.US))
        assertEquals("https://lillite.github.io/Partage-P2P-Android/en/communaute.html", Communaute.adresse(Locale.GERMANY))
    }

    @Test
    fun laRechercheDesReglagesLaTrouve() {
        for (q in listOf("discord", "Discord", "communauté", "COMMUNAUTE", "commu", "contribuer", "forum")) assertTrue(q, Communaute.correspond(q))
        for (q in listOf("", "di", "débit", "port", "eMule")) assertFalse(q, Communaute.correspond(q))
    }

    @Test
    fun memeAdresseQueLeGenerateurDuSite() {
        // site.py publie communaute.html à la racine et sous en/, à l'adresse ADRESSE_DEFAUT.
        val racine = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, ".github/scripts/site.py").isFile }
        val site = File(racine, ".github/scripts/site.py").readText()
        val adresse = Regex("""ADRESSE_DEFAUT = "([^"]+)"""").find(site)!!.groupValues[1]
        assertEquals(adresse.trimEnd('/') + "/", Communaute.SITE)
        assertTrue(site.contains(""""communaute.html""""))
    }
}
