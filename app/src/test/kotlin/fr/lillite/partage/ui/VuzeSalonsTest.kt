package fr.lillite.partage.ui

import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtSettingsCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 1.24: switching the Vuze DHT off stops the BiglyBT chat rooms too, and the app says so before and after. */
class VuzeSalonsTest {
    @Test fun `1-24 the page warns before, says it after, and stays silent when the chat is off`() {
        assertEquals(R.string.vuze_salons_avertissement, vuzeChatNote(chatOn = true, stoppedBySetting = false))
        assertEquals(R.string.vuze_salons_coupes, vuzeChatNote(chatOn = true, stoppedBySetting = true))
        assertNull(vuzeChatNote(chatOn = false, stoppedBySetting = false))
        assertNull(vuzeChatNote(chatOn = false, stoppedBySetting = true))
    }

    @Test fun `1-24 the switch keeps its only place and its help says what it stops`() {
        val dht = BtSettingsCatalog.items.filter { it.key == "vuzeDht" }
        assertEquals("one place only", 1, dht.size)
        val (frLabel, frHelp) = dht.single().textsIn(fr.lillite.partage.core.i18n.Texts.BASE)
        val (enLabel, enHelp) = dht.single().textsIn("en")
        assertTrue(frHelp, "salons de chat BiglyBT" in frHelp)
        assertTrue(enHelp, "BiglyBT chat rooms" in enHelp)
        // the button of the page finds that switch by the settings search, in French and in English
        assertTrue(frLabel, VUZE_SETTING_QUERY in frLabel)
        assertTrue(enLabel, VUZE_SETTING_QUERY in enLabel)
    }

    @Test fun `1-24 the chat says the Vuze DHT is off rather than an engine reason`() {
        val src = File("src/main/kotlin/fr/lillite/partage/Engines.kt").readText()
        val why = src.substringAfter("fun chatWhy(): String? = when {").substringBefore("\n    }")
        assertTrue(why.indexOf("!btSettings().vuzeDht -> context.getString(R.string.chat_bt_vuze_off)") in 1 until why.indexOf("chat == null"))
    }
}
