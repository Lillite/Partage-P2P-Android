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

    @Test fun honest_mods_are_never_caught() {
        val mods = listOf("Xtreme 9.1", "MorphXT 12.7", "ScarAngel 4.6", "StulleMule 7.0", "Sivka v17", "NeoMule v5", "iONiX 2.6",
            "Mephisto v3.0", "Spike2 v1.4", "ZZUL 20", "X-Ray 1.7", "beba v2.73", "NetF 3.5", "EastShare 13.1", "Magic Angel 4.2",
            "DreaMule 3.2", "Tombstone 2.2", "EmuleFuture", "MagicAngel")
        for (m in mods) assertNull(m, AntiLeech.judge("http://emule-project.net", m, emuleHash, "eMule v0.50a"))
    }

    @Test fun leechers_lose_our_upload_but_keep_their_files() {
        val dir = java.nio.file.Files.createTempDirectory("bans").toFile()
        val bans = Bans(dir)
        bans.ban("00112233445566778899aabbccddeeff", "203.0.113.9", "x", "anti-leecher : mod", 3_600_000, uploadOnly = true)
        // No block for connections and downloads…
        assertNull(bans.find("00112233445566778899aabbccddeeff", "203.0.113.9"))
        assertNull(bans.find(null, "203.0.113.9"))
        // …only for upload, and it survives a restart.
        assertNotNull(bans.find("00112233445566778899aabbccddeeff", null, forUpload = true))
        val again = Bans(dir).also { it.load() }
        assertNotNull(again.find("00112233445566778899aabbccddeeff", null, forUpload = true))
        assertNull(again.find("00112233445566778899aabbccddeeff", null))
        // A client that sent corrupt data is cut entirely, and a later anti-leecher hit does not soften it.
        again.ban("aa112233445566778899aabbccddeeff", "203.0.113.10", "y", "données corrompues", 3_600_000)
        again.ban("aa112233445566778899aabbccddeeff", "203.0.113.10", "y", "anti-leecher : mod", 3_600_000, uploadOnly = true)
        assertNotNull(again.find("aa112233445566778899aabbccddeeff", null))
    }
}
