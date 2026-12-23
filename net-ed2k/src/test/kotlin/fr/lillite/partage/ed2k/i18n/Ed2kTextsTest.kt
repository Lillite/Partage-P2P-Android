package fr.lillite.partage.ed2k.i18n

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.ed2k.HealthAction
import fr.lillite.partage.ed2k.KadNote
import fr.lillite.partage.ed2k.PortBlock
import fr.lillite.partage.ed2k.ServerEntry
import fr.lillite.partage.ed2k.ServerTrust
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** CF-62 (LG-11): the eMule module's own table, complete in every language. */
class Ed2kTextsTest {
    private val path = Texts.MODULES.first { "/ed2k/" in it }

    @After fun french() { Texts.locale = Locale.FRANCE }

    @Test
    fun everyLanguageHasEveryKeyWithTheSamePlaceholders() {
        val base = Texts.moduleTable(path, Texts.BASE)
        assertTrue(base.size > 100)
        for (lang in Texts.LANGUAGES - Texts.BASE) {
            val t = Texts.moduleTable(path, lang)
            assertEquals("clés de $lang", base.keys, t.keys)
            for ((k, v) in base) assertEquals("valeurs de $k en $lang", Texts.placeholders(v), Texts.placeholders(t.getValue(k)))
        }
        // every key of the module starts with its prefix, and none is written again in core's table (visible here)
        assertEquals(emptyList<String>(), base.keys.filterNot { it.startsWith("ed2k.") })
        val core = Texts.moduleTable(Texts.MODULES.first { "/core/" in it }, Texts.BASE).keys
        assertEquals(emptySet<String>(), base.keys intersect core)
        // a space at the end of a text is written \u0020 (editors strip trailing spaces)
        for (name in listOf("$path.properties", "${path}_en.properties")) {
            val file = javaClass.getResource(name)!!.readText()
            assertEquals("espace finale non protégée dans $name", emptyList<String>(), file.lines().filter { it.endsWith(" ") })
        }
        // the printf-style gaps (%d, %.1f, %%) that some texts keep for String.format match too
        val printf = Regex("""%[-+0#,(]*\d*(\.\d+)?[a-zA-Z%]""")
        for (lang in Texts.LANGUAGES - Texts.BASE) {
            val t = Texts.moduleTable(path, lang)
            for ((k, v) in base) assertEquals("gabarit % de $k en $lang", printf.findAll(v).map { it.value }.toList(), printf.findAll(t.getValue(k)).map { it.value }.toList())
        }
    }

    /** Lists kept in objects are read again each time: they never stay in the language of their first use. */
    @Test
    fun listsInObjectsFollowTheLanguage() {
        val razorback = ServerEntry("Serveur", "195.245.244.243", 4661)
        assertEquals("Faux", KadNote.RATINGS[1])
        assertEquals("Razorback 2 d'origine, saisi le 21 février 2006", ServerTrust.excluded(razorback))
        Texts.locale = Locale.ENGLISH
        assertEquals("Fake", KadNote.RATINGS[1])
        assertEquals(6, KadNote.RATINGS.size)
        assertEquals("original Razorback 2, seized on 21 February 2006", ServerTrust.excluded(razorback))
        assertEquals("client unreachable", fr.lillite.partage.ed2k.RemoteFiles.State.FAILED.label)
    }

    /** The journal keeps French lines whatever the language (CF-62). */
    @Test
    fun journalTextsStayInFrench() {
        Texts.locale = Locale.ENGLISH
        val m = fr.lillite.partage.core.i18n.Msg("ed2k.community.noAnswer", "20")
        assertEquals("No answer from the client within 20 s", m.text())
        assertEquals("Pas de réponse du client en 20 s", m.french())
        assertEquals("Client injoignable : connexion refusée ou coupée avant d'aboutir", Texts.french("ed2k.community.refused"))
        // the French constant that older code and tests read is the table's text
        assertEquals(fr.lillite.partage.ed2k.Community.LOW_ID_UNREACHABLE, Texts.french("ed2k.community.lowIdUnreachable"))
    }

    @Test
    fun labelsFollowTheLanguage() {
        assertEquals("Tester mon port", HealthAction.TEST_PORTS.label)
        assertEquals("adresse partagée par l'opérateur, CGNAT", PortBlock.CGNAT.cause)
        Texts.locale = Locale.ENGLISH
        assertEquals("Test my port", HealthAction.TEST_PORTS.label)
        assertEquals("address shared by the operator, CGNAT", PortBlock.CGNAT.cause)
    }
}
