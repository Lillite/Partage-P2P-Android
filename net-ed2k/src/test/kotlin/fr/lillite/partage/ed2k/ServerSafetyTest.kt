package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.file.Files

/** Cahier SV : niveaux de confiance, signaux, catalogue des serveurs moins sûrs, rien retiré. */
class ServerSafetyTest {
    private var clock = 1_000_000L

    private fun withList(bundled: List<ServerEntry> = emptyList(), block: (ServerList, File) -> Unit) {
        val dir = Files.createTempDirectory("safety").toFile()
        try {
            val f = File(dir, "server.met")
            block(ServerList(f, { bundled }, now = { clock }), f)
        } finally { dir.deleteRecursively() }
    }

    private fun status(users: Long, files: Long, obfuscation: Boolean = true) = ServerUdpStatus(
        users = users, files = files, maxUsers = 0, softFiles = 0, hardFiles = 0,
        udpFlags = if (obfuscation) ServerEntry.UDP_FLAG_UDPOBFUSCATION else 0,
        lowIdUsers = 0, udpObfuscationPort = 0, tcpObfuscationPort = 0, udpKey = 0, pingMs = 50,
    )

    private fun answerTwice(list: ServerList, id: String, users: Long, files: Long, obfuscation: Boolean = true) {
        repeat(2) { clock += 120; list.onStatus(id, status(users, files, obfuscation)) }
    }

    // ---- SV-1 à SV-3 : les trois niveaux ----

    @Test fun mainListServerIsSafe() = withList { list, _ ->
        list.merge(listOf(ServerEntry("eMule Sunrise", "176.123.5.89", 4725)), ServerOrigin.DIRECTORY)
        val v = list.safety(list.get("176.123.5.89:4725")!!)
        assertEquals(ServerSafety.SAFE, v.level)
        assertNull(v.reason)
    }

    @Test fun learntServerIsBeingCheckedThenSafe() = withList { list, _ ->
        list.merge(listOf(ServerEntry("Nouveau", "8.8.4.4", 4661)), ServerOrigin.SERVER)
        val id = "8.8.4.4:4661"
        val v = list.safety(list.get(id)!!)
        assertEquals(ServerSafety.CHECKING, v.level)
        assertTrue(v.reason!!.contains("0/2"))
        answerTwice(list, id, 500, 400_000)
        assertEquals(ServerSafety.SAFE, list.safety(list.get(id)!!).level)
    }

    @Test fun failedChecksAreLessSafe() = withList { list, _ ->
        // empty index
        list.merge(listOf(ServerEntry("Vide", "8.8.4.4", 4661)), ServerOrigin.SERVER)
        answerTwice(list, "8.8.4.4:4661", 2_000_000, 0)
        val empty = list.safety(list.get("8.8.4.4:4661")!!)
        assertEquals(ServerSafety.RISKY, empty.level)
        assertTrue(empty.reason!!.contains("aucun fichier"))
        // borrowed name
        list.merge(listOf(ServerEntry("eMule Sunrise", "176.123.5.89", 4725)), ServerOrigin.DIRECTORY)
        list.merge(listOf(ServerEntry("eMule  SUNRISE", "9.9.9.9", 4725)), ServerOrigin.LINK)
        answerTwice(list, "9.9.9.9:4725", 100, 10_000)
        assertTrue(list.safety(list.get("9.9.9.9:4725")!!).reason!!.contains("porte le nom"))
    }

    @Test fun levelStaysShownWhenTheUserChoseTheServer() = withList { list, _ ->
        list.merge(listOf(ServerEntry("Vide", "8.8.4.4", 4661)), ServerOrigin.SERVER)
        answerTwice(list, "8.8.4.4:4661", 2_000_000, 0)
        list.setForced("8.8.4.4:4661", true)
        // SV-2: still less safe; SV-5: but used, as before.
        assertEquals(ServerSafety.RISKY, list.safety(list.get("8.8.4.4:4661")!!).level)
        assertTrue(list.candidates().any { it.id == "8.8.4.4:4661" })
        // A forced server in its first checks is not "being checked" any more.
        list.merge(listOf(ServerEntry("Appris", "8.8.8.8", 4661)), ServerOrigin.SERVER)
        list.setForced("8.8.8.8:4661", true)
        assertEquals(ServerSafety.SAFE, list.safety(list.get("8.8.8.8:4661")!!).level)
    }

    // ---- SV-4 et SV-5 : signaux de prudence, qui n'écartent rien ----

    @Test fun cautiousSignals() = withList { list, _ ->
        list.merge(
            listOf(
                ServerEntry("Official Safe Server", "8.8.4.4", 4661),
                ServerEntry("Razorback 4", "176.116.0.62", 7555),
                ServerEntry("Mince", "8.8.8.8", 4661),
                ServerEntry("Copie", "9.9.9.9", 4661),
                ServerEntry("Original", "1.1.1.1", 4661),
            ),
            ServerOrigin.DIRECTORY,
        )
        clock += 120
        list.onStatus("8.8.4.4:4661", status(10, 10_000, obfuscation = false))
        list.onStatus("8.8.8.8:4661", status(50_000, 60_000))
        list.onStatus("9.9.9.9:4661", status(300, 2_345_678))
        list.onStatus("1.1.1.1:4661", status(900, 2_345_678))
        val official = list.safety(list.get("8.8.4.4:4661")!!).signals
        assertTrue(official.any { it.contains("nom rassurant") })
        assertTrue(official.any { it.contains("obfuscation") })
        assertTrue(official.any { it.contains("version du logiciel inconnue") })
        assertTrue(list.safety(list.get("176.116.0.62:7555")!!).signals.any { it.contains("nom célèbre") })
        assertTrue(list.safety(list.get("8.8.8.8:4661")!!).signals.any { it.contains("peu de fichiers") })
        assertTrue(list.safety(list.get("9.9.9.9:4661")!!).signals.any { it.contains("Original") })
        // None of them is kept out: every one stays safe and used (SV-5).
        for (id in listOf("8.8.4.4:4661", "176.116.0.62:7555", "8.8.8.8:4661", "9.9.9.9:4661", "1.1.1.1:4661")) {
            assertEquals(id, ServerSafety.SAFE, list.safety(list.get(id)!!).level)
            assertTrue(id, list.candidates().any { it.id == id })
        }
    }

    @Test fun anOrdinaryServerHasNoSignal() = withList { list, _ ->
        list.merge(listOf(ServerEntry("eMule Sunrise", "176.123.5.89", 4725, version = "17.15")), ServerOrigin.DIRECTORY)
        clock += 120
        list.onStatus("176.123.5.89:4725", status(50_000, 22_000_000))
        list.onDescription("176.123.5.89:4725", null, null, "17.15")
        assertEquals(emptyList<String>(), list.safety(list.get("176.123.5.89:4725")!!).signals)
    }

    // ---- SV-6 à SV-11 : gardés, catalogue, filtre IP, blocage, export ----

    @Test fun excludedServersFromEveryOriginAreKept() = withList { list, _ ->
        for ((i, o) in listOf(ServerOrigin.DIRECTORY, ServerOrigin.SERVER, ServerOrigin.CLIENT, ServerOrigin.LINK, ServerOrigin.SECONDARY).withIndex()) {
            val e = ServerEntry("Razorback 3.$i", "2.2.2.${i + 1}", 4661)
            assertEquals(o.name, 1, list.merge(listOf(e), o))
            assertEquals(ServerSafety.RISKY, list.safety(list.get(e.id)!!).level)
            assertTrue(list.candidates().none { it.id == e.id })
        }
    }

    @Test fun anOldListKeepsItsExcludedServers() = withList { list, f ->
        // An old list saved by an earlier version (or by eMule) holding a usurper.
        f.writeBytes(ServerMet.write(listOf(ServerEntry("UsenetNL.biz", "77.120.115.66", 5041), ServerEntry("Razorback 2.4", "3.3.3.3", 4661))))
        list.load()
        assertNotNull(list.get("3.3.3.3:4661"))
        assertEquals(ServerSafety.RISKY, list.safety(list.get("3.3.3.3:4661")!!).level)
        assertNotNull(list.get("77.120.115.66:5041"))
    }

    @Test fun catalogueIsMergedShownAndNeverUsed() = withList { list, f ->
        list.load()
        for (r in RiskyServers.ALL) {
            val e = list.get(r.id)
            assertNotNull(r.id, e)
            assertEquals(r.id, ServerSafety.RISKY, list.safety(e!!).level)
            assertTrue(r.id, list.candidates().none { it.id == r.id })
            assertTrue(r.reason.isNotBlank() && r.source.isNotBlank())
        }
        assertEquals(RiskyServers.ALL.size, RiskyServers.ALL.map { it.id }.toSet().size)
        assertEquals("wiki aMule", list.safety(list.get("195.245.244.243:4661")!!).source)
        // Every catalogue address is also on the exclusion list: one rule, two views.
        RiskyServers.ALL.forEach { assertNotNull(it.id, ServerTrust.excluded(it.toServer())) }
        // Its origin survives server.met (the ordinal is saved).
        list.save()
        val again = ServerMet.read(f.readBytes(), ServerOrigin.DIRECTORY).first { it.id == "195.245.244.243:4661" }
        assertEquals(ServerOrigin.RISKY, again.origin)
    }

    @Test fun catalogueIsNotPrunedAndKeepsTheUsersOwnEntry() = withList { list, _ ->
        list.load()
        val id = RiskyServers.ALL.first().id
        repeat(10) { list.onFailure(id) }
        assertTrue(list.pruneDead().none { it.id == id })
        assertNotNull(list.get(id))
        // A server the user already had keeps its description when the catalogue is merged again.
        list.onDescription(id, null, "ma note", null)
        list.merge(RiskyServers.servers(), ServerOrigin.RISKY)
        assertEquals("ma note", list.get(id)!!.description)
    }

    @Test fun ipFilteredServerIsShownAsLessSafe() = withList { list, _ ->
        list.merge(listOf(ServerEntry("Piège", "8.8.4.4", 4661)), ServerOrigin.DIRECTORY)
        list.ipBlocked = { a -> a == InetAddress.getByName("8.8.4.4") }
        val v = list.safety(list.get("8.8.4.4:4661")!!)
        assertEquals(ServerSafety.RISKY, v.level)
        assertEquals(ServerTrust.IP_FILTER_REASON, v.reason)
        assertTrue(list.candidates().none { it.id == "8.8.4.4:4661" })
        assertEquals(ServerSafety.RISKY, list.safetyOfAll()["8.8.4.4:4661"]!!.level)
    }

    @Test fun userBlockStillWinsAndExportKeepsEverything() = withList { list, _ ->
        list.load()
        list.merge(listOf(ServerEntry("Razorback 2.9", "4.4.4.4", 4661)), ServerOrigin.SERVER)
        val exported = ServerMet.read(list.export(), ServerOrigin.DIRECTORY).map { it.id }.toSet()
        assertTrue("4.4.4.4:4661" in exported)
        assertTrue(RiskyServers.ALL.all { it.id in exported })
        list.blocked = { it.host == "4.4.4.4" }
        assertNull(list.get("4.4.4.4:4661"))
        assertEquals(0, list.merge(listOf(ServerEntry("Razorback 2.9", "4.4.4.4", 4661)), ServerOrigin.SERVER))
    }

    @Test fun isRiskyFollowsTheLevel() = withList { list, _ ->
        list.load()
        list.merge(listOf(ServerEntry("eMule Sunrise", "176.123.5.89", 4725)), ServerOrigin.DIRECTORY)
        assertTrue(list.isRisky(RiskyServers.ALL.first().id))
        assertFalse(list.isRisky("176.123.5.89:4725"))
        assertFalse(list.isRisky("0.0.0.0:1"))
    }

    @Test fun rulesDefaultsProtectTheUser() {
        val r = ServerListRules()
        assertTrue(r.protectSharesOnRisky)
        assertFalse(r.statusOfRisky)
    }
}
