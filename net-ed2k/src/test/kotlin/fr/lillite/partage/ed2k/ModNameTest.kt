package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * eMuleAI (Shield.cpp, WiZaRd's bad mod name scheme) banned uploads to "Partage P2P" in the
 * interop test: the mod string sent must pass that scheme.
 */
class ModNameTest {
    @Test fun formerNameIsRefusedAndReplaced() {
        assertFalse(ModName.accepted("Partage P2P"))
        assertEquals(ModName.DEFAULT, ModName.shown("Partage P2P"))
        assertEquals(ModName.DEFAULT, ModName.shown(""))
        assertEquals(ModName.DEFAULT, ModName.shown(null))
    }

    @Test fun realModNamesPass() {
        for (m in listOf(ModName.DEFAULT, "Partage v1.2", "MorphXT v12.7", "Xtreme 9.1", "v1.5-Beta6", "TK4", "Spike2", "beba v2.72"))
            assertTrue(m, ModName.accepted(m))
        assertEquals("Partage v1.2", ModName.shown(" Partage v1.2 "))
    }

    /** Two Partage P2P with custom names still recognise each other at the first Hello. */
    @Test fun customNamesKeepThePartagePrefix() {
        assertEquals("Partage MonMod", ModName.shown("MonMod"))
        assertTrue(ModName.isPartage(ModName.shown("MonMod")))
        assertTrue(ModName.accepted(ModName.shown("MorphXT v12.7")))
        val long = ModName.shown("x".repeat(60))
        assertTrue(long.length <= 50 && ModName.accepted(long) && ModName.isPartage(long))
    }

    @Test fun forgedLookingNamesFail() {
        for (m in listOf("P2P", "Morph11XT.9", "[leech]", "mod!", "fin.", "fin-", "eMule Plus", "deux  espaces\t", "a_b"))
            assertFalse(m, ModName.accepted(m))
    }

    @Test fun partageClientsAreRecognisedByTheirMod() {
        assertTrue(ModName.isPartage("Partage"))
        assertTrue(ModName.isPartage("Partage P2P"))
        assertFalse(ModName.isPartage("MorphXT v12.7"))
        assertFalse(ModName.isPartage(null))
    }
}
