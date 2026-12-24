package fr.lillite.partage

import fr.lillite.partage.core.i18n.Texts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Lot L3: the help and the values of Réglages › eMule in English, the French kept as the reference. */
class EmuleCatalogTextsTest {
    private val en = EmuleCatalogTexts.table("en")

    private fun <T> inEnglish(block: () -> T): T {
        val before = Texts.locale
        Texts.locale = Locale.ENGLISH
        try {
            return block()
        } finally {
            Texts.locale = before
        }
    }

    /** Every entry has its English label and help, every choice and every « 0 » word too, and no key is left over. */
    @Test fun everyEntryIsTranslated() {
        val expected = mutableSetOf<String>()
        for (e in EmuleSettingsCatalog.entries) {
            expected += "${e.key}.label"
            expected += "${e.key}.help"
            e.choices?.indices?.forEach { expected += "${e.key}.choice.$it" }
            if (e.zero != null) expected += "${e.key}.zero"
            if (e.unit.isNotEmpty()) expected += "unit." + e.unit.trim()
        }
        EmuleProfile.entries.forEach {
            expected += "profile.${it.name}.label"
            expected += "profile.${it.name}.help"
        }
        val missing = expected - en.keys
        assertTrue("textes anglais manquants : $missing", missing.isEmpty())
        val extra = en.keys.filterNot { it in expected || it.startsWith("value.") || it.startsWith("reason.") }
        assertTrue("clés anglaises sans entrée : $extra", extra.isEmpty())
        for (k in expected) assertTrue(k, en.getValue(k).isNotBlank())
        // a unit keeps its leading space (written \u0020: a .properties value loses its leading blanks)
        assertTrue(en.filterKeys { it.startsWith("unit.") }.values.all { it.startsWith(" ") })
    }

    /** In French nothing changes: the screens show the catalogue as written. */
    @Test fun frenchShowsTheCatalogueAsWritten() {
        assertNull(EmuleCatalogTexts.of("tcpPort.label"))
        val e = EmuleSettingsCatalog.entry("tcpPort")!!
        assertEquals(e.label, e.shownLabel)
        assertEquals(e.help, e.shownHelp)
        assertEquals("2000", EmuleSettingsCatalog.value("maxConnections", EmuleSettings(maxConnections = 2_000)))
        assertEquals("Activé", EmuleSettingsCatalog.value("portMapping", EmuleSettings(portMapping = true)))
    }

    /** In English the labels, help, choices, « 0 » words, units and switches are English. */
    @Test fun englishShowsTheTranslation() = inEnglish {
        val port = EmuleSettingsCatalog.entry("tcpPort")!!
        assertEquals("TCP port", port.shownLabel)
        assertTrue(port.shownHelp.startsWith("The door"))
        // the reference stays French: reglages.py, the search and the « recommended » list read it
        assertEquals("Port TCP", port.label)
        assertEquals("Picked on first start", EmuleSettingsCatalog.value("tcpPort", EmuleSettings(tcpPort = 0)))
        assertEquals("120 min", EmuleSettingsCatalog.value("portLeaseMinutes", EmuleSettings(portLeaseMinutes = 120)))
        assertEquals("Requested", EmuleSettingsCatalog.value("obfuscation", EmuleSettings(obfuscation = 2)))
        assertEquals("On", EmuleSettingsCatalog.value("portMapping", EmuleSettings(portMapping = true)))
        assertEquals("Off", EmuleSettingsCatalog.value("portMapping", EmuleSettings(portMapping = false)))
        assertEquals(listOf("Off", "Accepted", "Requested", "Required"), EmuleSettingsCatalog.entry("obfuscation")!!.shownChoices)
        // the profiles and the reason of the automatic choice too; the French stays for the journal
        assertEquals("Maximum speed", EmuleProfile.MAX_SPEED.shownLabel)
        assertEquals("Vitesse maximale", EmuleProfile.MAX_SPEED.label)
        val recent = EmuleAuto.choose(DeviceClass(16_384, 8), mobile = false)
        assertEquals("Recent phone on Wi-Fi: everything at its maximum", recent.shownReason)
        assertEquals("Téléphone récent en Wi-Fi : tout au maximum", recent.reason)
        val small = EmuleAuto.choose(DeviceClass(2_048, 8), mobile = true)
        assertTrue(small.shownReason, small.shownReason.startsWith("Phone with 2 GB of memory and 8 cores:"))
    }

    /** In French the automatic choice says the same reason twice: nothing changes on the screens. */
    @Test fun frenchReasonIsTheReason() {
        val c = EmuleAuto.choose(DeviceClass(16_384, 8), mobile = true)
        assertEquals(c.reason, c.shownReason)
        assertEquals(EmuleProfile.DISCREET.label, EmuleProfile.DISCREET.shownLabel)
    }
}
