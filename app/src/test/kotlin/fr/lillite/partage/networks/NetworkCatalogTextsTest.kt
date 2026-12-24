package fr.lillite.partage.networks

import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.ProxyType
import fr.lillite.partage.core.i18n.Texts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Lot L3: the catalogue of Réglages › Tous les réseaux in English, the French kept as the reference. */
class NetworkCatalogTextsTest {
    private val en = NetworkCatalogTexts.table("en")

    private fun <T> inEnglish(block: () -> T): T {
        val before = Texts.locale
        Texts.locale = Locale.ENGLISH
        try {
            return block()
        } finally {
            Texts.locale = before
        }
    }

    private val choices = NetworkCatalog.items.flatMap { (it.control as? Control.Pick)?.choices.orEmpty() }

    /** Every item, family and choice has its English, and no key is left over. */
    @Test fun everyTextIsTranslated() {
        val expected = mutableSetOf("value.on", "value.off")
        NetworkCatalog.items.forEach {
            expected += "${it.id}.title"
            expected += "${it.id}.help"
        }
        Family.entries.forEach {
            expected += "family.${it.name}.title"
            expected += "family.${it.name}.summary"
        }
        choices.forEach {
            expected += "choice.${it.value}.label"
            expected += "choice.${it.value}.help"
        }
        val missing = expected - en.keys
        assertTrue("textes anglais manquants : $missing", missing.isEmpty())
        val extra = en.keys.filterNot { it in expected || it.startsWith("info.") }
        assertTrue("clés anglaises sans entrée : $extra", extra.isEmpty())
        for (k in en.keys) assertTrue(k, en.getValue(k).isNotBlank())
    }

    /** In French nothing changes: the page shows the catalogue as written. */
    @Test fun frenchShowsTheCatalogueAsWritten() {
        assertNull(NetworkCatalogTexts.of("bt.title"))
        val s = UserSettings()
        for (item in NetworkCatalog.items) {
            assertEquals(item.title, item.shownTitle)
            assertEquals(item.help, item.shownHelp)
            assertEquals(item.id, item.valueText(s), item.shownValueText(s))
        }
        Family.entries.forEach {
            assertEquals(it.title, it.shownTitle)
            assertEquals(it.summary, it.shownSummary)
        }
        choices.forEach {
            assertEquals(it.label, it.shownLabel)
            assertEquals(it.help, it.shownHelp)
        }
    }

    /** In English the titles, help, switches, choices and counts are English; the reference stays French. */
    @Test fun englishShowsTheTranslation() = inEnglish {
        val s = UserSettings(bt = BtSettings(proxyType = ProxyType.NONE))
        val tcp = NetworkCatalog.item("bt.tcp.in")!!
        assertEquals("Incoming TCP", tcp.shownTitle)
        assertEquals("TCP entrant", tcp.title)
        assertTrue(tcp.shownValueText(s) in setOf("on", "off"))
        assertEquals("none", NetworkCatalog.item("bt.proxy")!!.shownValueText(s))
        assertEquals("Android permission", NetworkCatalog.item("link.local")!!.shownValueText(s))
        assertEquals("Common to all networks", Family.CONNECTION.shownTitle)
        // every count is filled: no {0} left
        NetworkCatalog.items.forEach { assertTrue(it.id, !it.shownValueText(s).contains("{")) }
        // the filter of the page finds the English words as well as the French ones
        assertTrue(NetworkCatalog.filter("incoming").any { it.id == "bt.tcp.in" })
        assertTrue(NetworkCatalog.filter("entrant").any { it.id == "bt.tcp.in" })
    }
}
