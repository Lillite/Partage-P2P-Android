package fr.lillite.partage.core.i18n

import fr.lillite.partage.core.Format
import fr.lillite.partage.core.chat.SpamTraps
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TextsTest {
    @After fun french() { Texts.locale = Locale.FRANCE }

    @Test
    fun everyLanguageHasEveryKeyWithTheSameValues() {
        val base = Texts.table(Texts.BASE)
        assertTrue(base.isNotEmpty())
        for (lang in Texts.LANGUAGES - Texts.BASE) {
            val t = Texts.table(lang)
            assertEquals("clés de $lang", base.keys, t.keys)
            for ((k, v) in base) assertEquals("valeurs de $k en $lang", Texts.placeholders(v), Texts.placeholders(t.getValue(k)))
        }
    }

    @Test
    fun frenchTextsStayExactlyAsBefore() {
        // texts moved out of the code (L2) render as the literals they replaced: apostrophes, spaces, numbers
        assertEquals("Ouverture du port 4662 TCP impossible · ", Texts.get("net.portmap.failed", 4662, "TCP"))
        assertEquals("Ouverture du port 1234567 TCP impossible · ", Texts.get("net.portmap.failed", 1_234_567L, "TCP"))
        assertTrue(Texts.get("live.status.sites", "x", 5).endsWith("au moins. "))
        assertEquals("Pseudo changé 3 fois en une heure", Texts.get("spam.nickChanges", 3))
        assertEquals("Lettres déguisées (« pаypal » mêle deux alphabets)", Texts.get("spam.mixedScripts", "pаypal"))
        Texts.locale = Locale.ENGLISH
        assertTrue(Texts.get("live.status.sites", "x", 5).endsWith("at least. "))
    }

    @Test
    fun spamStatisticsStayTheSameInEveryLanguage() {
        val fr = listOf(Texts.get("spam.nickChanges", 3), Texts.get("spam.invisible"), Texts.get("spam.shortLink", "bit.ly"))
        Texts.locale = Locale.ENGLISH
        val en = listOf(Texts.get("spam.nickChanges", 3), Texts.get("spam.invisible"), Texts.get("spam.shortLink", "bit.ly"))
        val stats = listOf("Pseudo changeant", "Lettres déguisées", "Lien raccourci")
        assertEquals(stats, en.map { SpamTraps.statOf(it) })
        Texts.locale = Locale.FRANCE
        assertEquals(stats, fr.map { SpamTraps.statOf(it) })
        assertEquals(null, SpamTraps.statOf("Contient « casino »"))
    }

    @Test
    fun eachModuleKeepsItsOwnKeysInEveryLanguage() {
        // each module's file stands alone (a module can be left out of a build): same keys in each language
        for (path in Texts.MODULES) {
            val base = Texts.moduleTable(path, Texts.BASE)
            for (lang in Texts.LANGUAGES - Texts.BASE) assertEquals("clés de $path en $lang", base.keys, Texts.moduleTable(path, lang).keys)
        }
        // and no key is written in two modules (one would hide the other)
        val all = Texts.MODULES.flatMap { Texts.moduleTable(it, Texts.BASE).keys }
        assertEquals("clés en double", all.size, all.toSet().size)
        // core's own file never uses another module's prefix (the other files are not visible from core's tests)
        val core = Texts.moduleTable(Texts.MODULES.first { "/core/" in it }, Texts.BASE).keys
        assertEquals(emptyList<String>(), core.filter { k -> listOf("search.", "ed2k.", "bt.").any { k.startsWith(it) } })
    }

    @Test
    fun followsTheChosenLanguageAndFallsBackToFrench() {
        assertEquals("1,5 Mo", Format.size(1_572_864))
        assertEquals("3 j", Format.eta(3L * 86_400))
        Texts.locale = Locale.ENGLISH
        assertEquals("1.5 MB", Format.size(1_572_864))
        assertEquals("12,345", Format.count(12_345))
        assertEquals("3 d", Format.eta(3L * 86_400))
        assertEquals("1.5 KiB", Format.size(1536, Format.Units.IEC))
        assertEquals("1.5 kB", Format.size(1500, Format.Units.SI))
        assertEquals("12.0 Mbit/s", Format.bits(1_500_000))
        // A language without a table speaks French; an unknown key shows itself rather than nothing.
        Texts.locale = Locale.GERMAN
        assertEquals("Mo", Texts.raw("format.mega"))
        assertEquals("pas.de.texte", Texts.get("pas.de.texte"))
    }

    @Test
    fun aMessageFormatsItsValues() {
        assertEquals("2 h 5 min", Msg("format.hoursMinutes", 2, 5).text())
        // A whole number goes in as written: a port is never « 6 881 ».
        assertEquals("6881 s", Msg("format.seconds", 6881).text())
        assertEquals(setOf(0, 1), Texts.placeholders("{0} et {1,number}"))
    }
}
