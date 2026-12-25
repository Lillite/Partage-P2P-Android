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

    @Test
    fun l9EntreeTraduiteMemesTextesFrancais() {
        // Réglages montre les ressources ; CommunauteLienTest (émulateur en français) cherche TITRE et RESUME
        fun textes(dossier: String): Map<String, String> {
            val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File("src/main/res/$dossier/strings_grands_ecrans.xml"))
            val n = doc.getElementsByTagName("string")
            return (0 until n.length).associate { n.item(it).attributes.getNamedItem("name").nodeValue to n.item(it).textContent }
        }
        val fr = textes("values")
        assertEquals(Communaute.TITRE, fr["ge_communaute_titre"])
        assertEquals(Communaute.RESUME, fr["ge_communaute_resume"])
        assertEquals(Communaute.ECHEC, fr["ge_communaute_echec"])
        assertEquals("Community", textes("values-en")["ge_communaute_titre"])
        val reglages = File("src/main/kotlin/fr/lillite/partage/ui/SettingsScreen.kt").readText()
        assertTrue(reglages.contains("Entry(appText(R.string.ge_communaute_titre), appText(R.string.ge_communaute_resume))"))
    }
}
