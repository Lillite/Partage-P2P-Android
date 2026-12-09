package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AntiLeechTest {
    private val emuleHash = ByteArray(16) { (it * 7 + 3).toByte() }.also { it[5] = 14; it[14] = 111 }

    @Test fun lets_normal_clients_in() {
        assertNull(AntiLeech.judge("http://emule-project.net", "", emuleHash, "eMule v0.70b"))
        assertNull(AntiLeech.judge("Partage P2P", "", emuleHash, "eMule v0.70b"))
        assertNull(AntiLeech.judge("aMule", "", emuleHash, "aMule 2.3.3"))
        assertNull(AntiLeech.judge("bob", "Xtreme 9.1", emuleHash, "eMule v0.50a"))
        // short words only count as whole mod names, never inside nicknames
        assertNull(AntiLeech.judge("halsdorf", "", emuleHash, "eMule v0.50a"))
    }

    @Test fun catches_leechers() {
        assertNotNull(AntiLeech.judge("x", "DarkMule v6", emuleHash, ""))
        assertNotNull(AntiLeech.judge("x", "LSD.19", emuleHash, ""))
        assertNotNull(AntiLeech.judge("I use applejuice", "", emuleHash, ""))
        assertEquals("empreinte d'utilisateur impossible", AntiLeech.judge("x", "", ByteArray(16), ""))
        val unmarked = emuleHash.clone().also { it[5] = 0 }
        assertNotNull(AntiLeech.judge("http://emule-project.net", "", unmarked, "eD2k"))
        assertNotNull(AntiLeech.judge("x", "MonMod 2", emuleHash, "", extra = listOf("monmod")))
    }
}
