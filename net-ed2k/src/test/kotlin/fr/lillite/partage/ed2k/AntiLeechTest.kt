package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @get:org.junit.Rule val tmp = org.junit.rules.TemporaryFolder()

    /**
     * Ticket #289: aMule restarted 5 times (its Asio bug) asks for sources at once on each new
     * connection, as every eMule client does at its start; it was banned for 2 hours as a source
     * exchange abuser and never came back. Only early requests repeated on one connection count,
     * and a client opening a new connection for each request gets a few passes an hour only.
     */
    @Test fun a_client_back_on_a_new_connection_is_no_source_exchange_abuser() {
        var clock = 0L
        val anti = AntiLeech(Bans(tmp.newFolder()), { null }, { clock })
        val u = "00112233445566778899aabbccddeeff"
        val file = "e414d966eb3c080195483d50423ef364"
        // ten restarts in an hour (the most the aMule tests make), each a new connection asking once: never counted
        for (connection in 1..AntiLeech.SX_PASSES) assertNull(anti.sxEarly(u, file, connection))
        // a new connection for every request is not a restart any more: counted
        assertEquals(1, anti.sxEarly(u, file, 100))
        assertEquals(2, anti.sxEarly(u, file, 101))
        // an hour later, a restart is let pass again
        clock += 61 * 60_000L
        assertNull(anti.sxEarly(u, file, 102))
    }

    @Test fun early_requests_again_and_again_on_one_connection_are_counted() {
        val anti = AntiLeech(Bans(tmp.newFolder()), { null }, { 0L })
        val u = "00112233445566778899aabbccddeeff"
        val file = "e414d966eb3c080195483d50423ef364"
        assertNull(anti.sxEarly(u, file, 7))
        assertEquals(listOf(1, 2, 3, 4, 5), (1..5).map { anti.sxEarly(u, file, 7) })
        // another file asked once on the same connection: its first early request is let pass
        assertNull(anti.sxEarly(u, "ffeeddccbbaa99887766554433221100", 7))
        // switching between two connections does not escape: the passes run out
        val counts = (1..20).map { anti.sxEarly(u, file, if (it % 2 == 0) 8 else 9) }
        assertTrue(counts.toString(), counts.filterNotNull().isNotEmpty() && counts.last() != null)
    }
}
