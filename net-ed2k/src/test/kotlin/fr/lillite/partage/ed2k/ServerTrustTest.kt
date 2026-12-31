package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ServerTrustTest {
    private var clock = 1_000_000L

    private fun withList(block: (ServerList) -> Unit) {
        val dir = Files.createTempDirectory("trust").toFile()
        try { block(ServerList(File(dir, "server.met"), { emptyList() }, now = { clock })) } finally { dir.deleteTree() }
    }

    private fun status(users: Long, files: Long) = ServerUdpStatus(
        users = users, files = files, maxUsers = 0, softFiles = 0, hardFiles = 0, udpFlags = 0,
        lowIdUsers = 0, udpObfuscationPort = 0, tcpObfuscationPort = 0, udpKey = 0, pingMs = 50,
    )

    @Test fun mainListsAreRecognised() {
        assertTrue(ServerTrust.isMainList("http://upd.emule-security.org/server.met"))
        assertTrue(ServerTrust.isMainList("https://telemacore.github.io/ed2k-server-list/servers.json"))
        assertTrue(ServerTrust.isMainList("http://www.gruk.org/server.met"))
        assertFalse(ServerTrust.isMainList("https://emuling.gitlab.io/server.met"))
        // Added 31 Dec. 2026: a server operator's own list, so its servers wait in quarantine.
        assertFalse(ServerTrust.isMainList("https://ed2k.sharing-devils.to/server.met"))
        assertFalse(ServerTrust.isMainList("https://upd.emule-security.org.evil.example/server.met"))
    }

    @Test fun learntServerWaitsForTwoAnswersAndFiles() = withList { list ->
        list.merge(listOf(ServerEntry("eMule Sunrise", "176.123.5.89", 4725)), ServerOrigin.SERVER)
        val id = "176.123.5.89:4725"
        assertNotNull(list.quarantine(list.get(id)!!))
        assertTrue(list.candidates().none { it.id == id })
        list.onStatus(id, status(45_000, 3_000_000))
        clock += 30 // a second answer within a minute counts once
        list.onStatus(id, status(45_000, 3_000_000))
        assertEquals(1, list.get(id)!!.answers)
        clock += 180
        list.onStatus(id, status(45_000, 3_000_000))
        assertNull(list.quarantine(list.get(id)!!))
        assertTrue(list.candidates().any { it.id == id })
    }

    @Test fun emptyIndexWithManyUsersStaysOut() = withList { list ->
        list.merge(listOf(ServerEntry("Big", "8.8.4.4", 4661)), ServerOrigin.SERVER)
        val id = "8.8.4.4:4661"
        repeat(3) { clock += 120; list.onStatus(id, status(2_000_000, 0)) }
        assertTrue(list.quarantine(list.get(id)!!)!!.contains("aucun fichier"))
        list.setForced(id, true)
        assertTrue(list.candidates().any { it.id == id })
    }

    @Test fun borrowedNameIsCaught() = withList { list ->
        list.merge(listOf(ServerEntry("eMule Sunrise", "176.123.5.89", 4725)), ServerOrigin.DIRECTORY)
        list.merge(listOf(ServerEntry("e-Mule  SUNRISE", "9.9.9.9", 4725)), ServerOrigin.LINK)
        repeat(2) { clock += 120; list.onStatus("9.9.9.9:4725", status(100, 1000)) }
        assertTrue(list.quarantine(list.get("9.9.9.9:4725")!!)!!.contains("porte le nom"))
        // Generic names are shared by many real servers.
        list.merge(listOf(ServerEntry("eD2K server", "185.213.22.235", 4661)), ServerOrigin.DIRECTORY)
        list.merge(listOf(ServerEntry("eD2K Server", "1.1.1.2", 4661)), ServerOrigin.SERVER)
        repeat(2) { clock += 120; list.onStatus("1.1.1.2:4661", status(100, 1000)) }
        assertNull(list.quarantine(list.get("1.1.1.2:4661")!!))
    }

    @Test fun mainListLiftsQuarantine() = withList { list ->
        list.merge(listOf(ServerEntry("ed2k-rust", "85.17.116.222", 6082)), ServerOrigin.SECONDARY)
        assertNotNull(list.quarantine(list.get("85.17.116.222:6082")!!))
        list.merge(listOf(ServerEntry("ed2k-rust", "85.17.116.222", 6082)), ServerOrigin.DIRECTORY)
        assertEquals(ServerOrigin.DIRECTORY, list.get("85.17.116.222:6082")!!.origin)
        assertNull(list.quarantine(list.get("85.17.116.222:6082")!!))
    }

    @Test fun excludedServersAreKeptAsLessSafeButNeverUsedUnlessTheUserDecides() = withList { list ->
        // SV-6: kept and shown as less safe instead of being dropped, never a candidate.
        val clone = ServerEntry("Razorback 2.6", "1.2.3.4", 4661)
        assertEquals(1, list.merge(listOf(clone), ServerOrigin.DIRECTORY))
        assertEquals(1, list.merge(listOf(ServerEntry("x", "195.245.244.243", 4662)), ServerOrigin.SERVER))
        assertEquals(1, list.merge(listOf(ServerEntry("Master Server 1", "83.233.30.55", 4500)), ServerOrigin.DIRECTORY))
        for (id in listOf(clone.id, "195.245.244.243:4662", "83.233.30.55:4500", "77.120.115.66:5041", "195.245.244.243:4661")) {
            val e = list.get(id)!!
            assertEquals(id, ServerSafety.RISKY, list.safety(e).level)
            assertNotNull(list.quarantine(e))
            assertTrue(list.candidates().none { it.id == id })
        }
        // A live server named Razorback 4 is not the seized one (but its name gives no trust).
        assertEquals(1, list.merge(listOf(ServerEntry("Razorback 4", "176.116.0.62", 7555)), ServerOrigin.DIRECTORY))
        val r4 = list.get("176.116.0.62:7555")!!
        assertEquals(ServerSafety.SAFE, list.safety(r4).level)
        assertTrue(list.safety(r4).signals.any { it.contains("nom célèbre") })
        // The same /24 on another port is not that dead family.
        assertNull(ServerTrust.excluded(ServerEntry("autre", "83.233.30.55", 4661)))
        // The user decides: forced, it is used, and still shown as less safe (SV-2, SV-5, SV-14).
        list.setForced(clone.id, true)
        assertTrue(list.candidates().any { it.id == clone.id })
        assertEquals(ServerSafety.RISKY, list.safety(list.get(clone.id)!!).level)
        // Added by hand (never listed before), it is used too.
        val own = ServerEntry("Razorback 3.1", "1.2.3.5", 4661)
        assertTrue(list.add(own))
        assertTrue(list.candidates().any { it.id == own.id })
        assertEquals(ServerSafety.RISKY, list.safety(list.get(own.id)!!).level)
    }

    @Test fun quarantineSurvivesTheFile() {
        val dir = Files.createTempDirectory("trustfile").toFile()
        try {
            val f = File(dir, "server.met")
            val a = ServerList(f, { emptyList() }, now = { clock })
            a.merge(listOf(ServerEntry("Nouveau", "8.8.4.4", 4661)), ServerOrigin.SERVER)
            clock += 120; a.onStatus("8.8.4.4:4661", status(10, 10))
            a.setForced("8.8.4.4:4661", true)
            a.save()
            val b = ServerList(f, { emptyList() }, now = { clock })
            val e = b.servers.also { b.ensureLoaded() }.value.single { it.id == "8.8.4.4:4661" }
            assertEquals(ServerOrigin.SERVER, e.origin); assertEquals(1, e.answers); assertTrue(e.forced)
        } finally { dir.deleteTree() }
    }
}
