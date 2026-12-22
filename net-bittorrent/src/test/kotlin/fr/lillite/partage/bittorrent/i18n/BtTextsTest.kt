package fr.lillite.partage.bittorrent.i18n

import fr.lillite.partage.bittorrent.BtCounters
import fr.lillite.partage.bittorrent.BtSettingsCatalog
import fr.lillite.partage.bittorrent.PeerFlags
import fr.lillite.partage.bittorrent.SettingItem
import fr.lillite.partage.core.i18n.Texts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** CF-62 (LG-11): the BitTorrent module's own table, complete in every language. */
class BtTextsTest {
    private val path = Texts.MODULES.first { "/bittorrent/" in it }

    /** The settings catalogue keeps its French in the code (read by reglages.py): only the other languages list it. */
    private fun catalogue(k: String) = (k.startsWith("bt.setting.") && k.count { it == '.' } >= 3) || k.startsWith("bt.section.") || k.startsWith("bt.unit.")

    @After fun french() { Texts.locale = Locale.FRANCE }

    @Test
    fun everyLanguageHasEveryKeyWithTheSamePlaceholders() {
        val base = Texts.moduleTable(path, Texts.BASE)
        assertTrue(base.size > 100)
        assertEquals(emptyList<String>(), base.keys.filter { catalogue(it) })
        for (lang in Texts.LANGUAGES - Texts.BASE) {
            val t = Texts.moduleTable(path, lang)
            assertEquals("clés de $lang", base.keys, t.keys.filterNot { catalogue(it) }.toSet())
            for ((k, v) in base) assertEquals("valeurs de $k en $lang", Texts.placeholders(v), Texts.placeholders(t.getValue(k)))
            // the printf-style gaps (%d, %.3f, %%) that some texts keep for String.format match too
            val printf = Regex("""%[-+0#,(]*\d*(\.\d+)?[a-zA-Z%]""")
            for ((k, v) in base) assertEquals("gabarit % de $k en $lang", printf.findAll(v).map { it.value }.toList(), printf.findAll(t.getValue(k)).map { it.value }.toList())
        }
        assertEquals(emptyList<String>(), base.keys.filterNot { it.startsWith("bt.") })
        val core = Texts.moduleTable(Texts.MODULES.first { "/core/" in it }, Texts.BASE).keys
        assertEquals(emptySet<String>(), base.keys intersect core)
        for (name in listOf("$path.properties", "${path}_en.properties")) {
            val file = javaClass.getResource(name)!!.readText()
            assertEquals("espace finale non protégée dans $name", emptyList<String>(), file.lines().filter { it.endsWith(" ") })
        }
    }

    @Test
    fun everySettingHasItsTranslation() {
        // read in French: the help, choices and units written in the code
        Texts.locale = Locale.FRANCE
        for (lang in Texts.LANGUAGES - Texts.BASE) {
            val t = Texts.moduleTable(path, lang)
            val missing = BtSettingsCatalog.items.flatMap { s ->
                val keys = mutableListOf("bt.setting.${s.key}.label")
                if (s.help.isNotEmpty()) keys += "bt.setting.${s.key}.help"
                if (s is SettingItem.Choice) keys += s.options.indices.map { "bt.setting.${s.key}.option.$it" }
                if (s is SettingItem.Number && s.unit.isNotEmpty()) keys += "bt.unit.${s.unit}"
                keys
            }.filterNot { it in t } + SettingItem.Section.entries.flatMap { listOf("bt.section.${it.name.lowercase()}.title", "bt.section.${it.name.lowercase()}.summary") }.filterNot { it in t }
            assertEquals("traductions manquantes en $lang", emptyList<String>(), missing)
            // nothing stale: every catalogue key of the table belongs to a setting that still exists
            val known = BtSettingsCatalog.items.map { it.key }.toSet()
            assertEquals(emptyList<String>(), t.keys.filter { it.startsWith("bt.setting.") && it.count { c -> c == '.' } >= 3 && it.split('.')[2] !in known })
        }
    }

    @Test
    fun theCatalogueFollowsTheLanguage() {
        val port = BtSettingsCatalog.items.first { it.key == "listenPort" }
        val enc = BtSettingsCatalog.items.first { it.key == "encryption" } as SettingItem.Choice
        assertEquals("Port d'écoute", port.label)
        assertEquals("Désactivé", enc.options[0])
        assertEquals("Connexion", SettingItem.Section.CONNECTION.title)
        Texts.locale = Locale.ENGLISH
        assertEquals("Listening port", port.label)
        assertEquals(listOf("Off", "Preferred", "Mandatory"), enc.options)
        assertEquals("Connection", SettingItem.Section.CONNECTION.title)
        assertEquals("KiB/s", (BtSettingsCatalog.items.first { it.key == "downloadLimit" } as SettingItem.Number).unit)
        assertEquals(listOf(port), BtSettingsCatalog.search("listening port"))
    }

    /** Lists kept in objects are read again each time: they never stay in the language of their first use. */
    @Test
    fun listsInObjectsFollowTheLanguage() {
        assertEquals("Pairs", BtCounters.groups.first().title)
        assertEquals("réception en cours (le pair nous envoie)", PeerFlags.legend.first { it.first == "D" }.second)
        Texts.locale = Locale.ENGLISH
        assertEquals("Peers", BtCounters.groups.first().title)
        assertEquals("Connected peers", BtCounters.groups.first().counters.first().label)
        assertEquals("receiving (the peer is sending to us)", PeerFlags.legend.first { it.first == "D" }.second)
    }
}
