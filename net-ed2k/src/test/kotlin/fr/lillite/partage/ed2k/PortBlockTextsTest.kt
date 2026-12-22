package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Msg
import fr.lillite.partage.core.i18n.Texts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.util.Locale

/** CX-55: the cause of a closed port (CX-37) is shown in the phone's language on the port screens. */
class PortBlockTextsTest {
    private val before = Texts.locale

    @After fun back() { Texts.locale = before }

    @Test
    fun everyCauseSaidInFrenchAndEnglish() {
        Texts.locale = Locale.FRENCH
        for (b in PortBlock.entries) {
            // the screen's French is the engine's own words, letter for letter
            assertEquals(b.cause, Msg("ports.block.${b.name}.cause").text())
            assertEquals(b.explain, Msg("ports.block.${b.name}.explain").text())
        }
        Texts.locale = Locale.ENGLISH
        for (b in PortBlock.entries) {
            assertNotEquals(b.explain, Msg("ports.block.${b.name}.explain").text())
            assertNotEquals("ports.block.${b.name}.cause", Msg("ports.block.${b.name}.cause").text())
        }
    }
}
