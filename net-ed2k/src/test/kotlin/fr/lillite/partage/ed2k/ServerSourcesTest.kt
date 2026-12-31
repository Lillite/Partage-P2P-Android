package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

class ServerSourcesTest {
    private val sample = listOf(
        ServerEntry(name = "Un", host = "1.2.3.4", port = 4661, users = 10, files = 100),
        ServerEntry(name = "Deux", host = "5.6.7.8", port = 4242),
    )

    private fun gzip(b: ByteArray) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()

    @Test fun readsServerMetPlainAndGzipped() {
        val met = ServerMet.write(sample)
        for (bytes in listOf(met, gzip(met))) {
            val l = ServerSources.read(bytes, ServerOrigin.DIRECTORY)
            assertEquals(listOf("1.2.3.4:4661", "5.6.7.8:4242"), l.map { it.id })
            assertEquals(100L, l[0].files)
        }
    }

    @Test fun readsTelemacoreJsonAndSkipsInactive() {
        val json = """
            {"metadata":{"last_updated_utc":"2026-12-09 09:16","total_active_servers":2},
             "server_count":3,
             "servers":[
              {"ip":"176.125.242.230","port":5555,"udp_port":5559,"active":true,"name":"emule-qt.org - eNode",
               "description":"IPv6","version":"17.15","users":25731,"files":9000000,"max_users":100000,
               "lowid_users":3000,"soft_files":1000,"hard_files":2000,"country_code":"DE","flag":"<img>"},
              {"ip":"85.17.116.222","port":6082,"active":true,"name":"ed2k-rust","users":"13739"},
              {"ip":"9.9.9.9","port":4661,"active":false,"name":"mort"}
             ]}
        """.trimIndent()
        val l = ServerSources.read(json.toByteArray(), ServerOrigin.DIRECTORY)
        assertEquals(listOf("176.125.242.230:5555", "85.17.116.222:6082"), l.map { it.id })
        val e = l[0]
        assertEquals("emule-qt.org - eNode", e.name)
        assertEquals(25731L, e.users); assertEquals(9_000_000L, e.files); assertEquals(100_000L, e.maxUsers)
        assertEquals(3000L, e.lowIdUsers); assertEquals("17.15", e.version)
        assertEquals(13739L, l[1].users)
    }

    @Test fun readsLinksAndHostPortLines() {
        val page = "Serveurs : ed2k://|server|176.123.5.89|4725|/ et ED2K://|server|85.17.116.222|6082|/ fin"
        assertEquals(listOf("176.123.5.89:4725", "85.17.116.222:6082"), ServerSources.read(page.toByteArray(), ServerOrigin.LINK).map { it.id })
        val txt = "\uFEFF# liste\n176.123.5.89:4725\n\n85.17.116.222:6082 ; ed2k-rust\nn'importe quoi\n1.2.3.4:99999\n"
        assertEquals(listOf("176.123.5.89:4725", "85.17.116.222:6082"), ServerSources.read(txt.toByteArray(), ServerOrigin.DIRECTORY).map { it.id })
    }

    @Test(expected = TagFormatException::class)
    fun htmlPageIsNotAList() {
        ServerSources.read("<!DOCTYPE html><html><body>nodes.dat - nodes server</body></html>".toByteArray(), ServerOrigin.DIRECTORY)
    }

    @Test(expected = TagFormatException::class)
    fun brokenJsonIsRefused() {
        ServerSources.read("{\"servers\": [".toByteArray(), ServerOrigin.DIRECTORY)
    }

    @Test fun listImportGoesThroughEveryFormat() {
        val dir = Files.createTempDirectory("srv").toFile()
        try {
            val list = ServerList(File(dir, "server.met"), { emptyList() })
            assertEquals(2, list.import(gzip(ServerMet.write(sample))))
            assertEquals(1, list.import("ed2k://|server|85.17.116.222|6082|/".toByteArray()))
            assertEquals(3, list.servers.value.count { it.origin != ServerOrigin.RISKY })
        } finally { dir.deleteTree() }
    }

    @Test fun newDefaultListsAreOfferedOnceInPlace() {
        val old = listOf("http://upd.emule-security.org/server.met", "http://www.gruk.org/server.met")
        val up = ServerList.withNewDefaults(old, offered = emptyList())
        assertEquals(ServerList.DEFAULT_URLS, up)
        // The user removed Shortypower afterwards: it does not come back.
        val removed = up - "https://shortypower.org/server.met"
        assertEquals(removed, ServerList.withNewDefaults(removed, offered = ServerList.DEFAULT_URLS))
        // A list of the user's own keeps its addresses, new ones go first when nothing precedes them.
        val own = listOf("https://example.org/mine.met")
        val withOwn = ServerList.withNewDefaults(own, offered = emptyList())
        assertTrue(withOwn.containsAll(ServerList.DEFAULT_URLS + own))
        assertEquals(ServerList.DEFAULT_URLS.size + 1, withOwn.size)
    }

    @Test fun addressesOf31DecReachSavedLists() {
        // A list saved before 31 Dec. 2026 (offered = the defaults of then) gets the new addresses once, last.
        val before = ServerList.DEFAULT_URLS - "https://ed2k.sharing-devils.to/server.met"
        val up = ServerList.withNewDefaults(before, offered = before)
        assertEquals("https://ed2k.sharing-devils.to/server.met", up.last())
        assertEquals(ServerList.DEFAULT_URLS, up)
        val nodesBefore = Ed2kEngine.DEFAULT_NODES_URLS - "https://raw.githubusercontent.com/chenjia404/emule_helper/master/config/nodes.dat"
        val nodesUp = Ed2kEngine.withNewNodesDefaults(nodesBefore, offered = nodesBefore)
        assertEquals("https://raw.githubusercontent.com/chenjia404/emule_helper/master/config/nodes.dat", nodesUp.last())
    }

    @Test fun nodesDefaultsDropTheRetiredAddress() {
        val old = listOf(Ed2kEngine.NODES_URL, "http://upd.emule-security.org/nodes.dat", "http://www.nodes-dat.com/dl.php?load=nodes")
        val up = Ed2kEngine.withNewNodesDefaults(old, offered = emptyList())
        assertEquals(Ed2kEngine.DEFAULT_NODES_URLS, up)
        assertFalse(up.any { "nodes-dat.com" in it })
        // An address the user typed stays, and a removed default does not come back.
        val mine = listOf("https://example.org/nodes.dat")
        assertEquals(mine, Ed2kEngine.withNewNodesDefaults(mine, offered = Ed2kEngine.DEFAULT_NODES_URLS))
    }

    @Test fun ipFilterKeepsItsRangesWhenADownloadIsNotAList() {
        val dir = Files.createTempDirectory("ipf").toFile()
        try {
            val f = IpFilter(dir)
            assertEquals(1, f.replace("1.2.3.0 - 1.2.3.255 , 000 , test\n".toByteArray(), "a"))
            runCatching { f.replace("<html>404</html>".toByteArray(), "b") }
            assertEquals(1, f.size)
            assertEquals("a", f.info().source)
        } finally { dir.deleteTree() }
    }
}
