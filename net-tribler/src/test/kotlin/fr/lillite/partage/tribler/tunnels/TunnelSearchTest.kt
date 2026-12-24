package fr.lillite.partage.tribler.tunnels

import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.tribler.Ipv8PrivateKey
import fr.lillite.partage.tribler.TriblerNode
import fr.lillite.partage.tribler.TriblerSearchSource
import fr.lillite.partage.tribler.TunnelOptions
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * LH-18, LH-21: a Tribler search through a circuit. Three real py-ipv8 tunnel nodes (relays and
 * exits, interop/tunnels-pair.py) and Tribler's own Content Discovery (interop/tribler-pair.py),
 * on 127.0.0.1. Our node knows Tribler directly; the search itself reaches Tribler through an exit,
 * under a key drawn for it: Tribler sees a second peer that is neither our key nor our port, and
 * answers it; the torrent comes back through the circuit. Runs when the engine library is there
 * and the CI gives tribler.python, tribler.pyipv8 and tribler.src.
 */
class TunnelSearchTest {
    private fun spawn(python: String, script: String, env: Pair<String, String>): Pair<Process, java.util.concurrent.LinkedBlockingQueue<JsonObject>> {
        val dir = System.getProperty("tribler.interop") ?: "interop"
        val proc = ProcessBuilder(python, "-I", File(dir, script).absolutePath).apply { environment()[env.first] = env.second }
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val lines = java.util.concurrent.LinkedBlockingQueue<JsonObject>()
        Thread {
            proc.inputStream.bufferedReader().forEachLine { l -> if (l.startsWith("{")) runCatching { lines.put(Json.parseToJsonElement(l) as JsonObject) } }
        }.apply { isDaemon = true }.start()
        return proc to lines
    }

    private fun java.util.concurrent.LinkedBlockingQueue<JsonObject>.next(what: String, test: (JsonObject) -> Boolean = { true }): JsonObject {
        while (true) {
            val o = poll(60, TimeUnit.SECONDS) ?: error("« $what » n'est pas venu")
            if (what in o && test(o)) return o
        }
    }

    @Test(timeout = 240_000)
    fun searchesTriblerThroughACircuit() {
        val python = System.getProperty("tribler.python")
        val pyipv8 = System.getProperty("tribler.pyipv8")
        val src = System.getProperty("tribler.src")
        assumeTrue("tribler.python, tribler.pyipv8 ou tribler.src absents", python != null && pyipv8 != null && src != null)
        assumeTrue("moteur des tunnels absent", TunnelTransports.unavailable() == null)
        val (relays, relayLines) = spawn(python, "tunnels-pair.py", "PYIPV8_SRC" to pyipv8)
        val (tribler, triblerLines) = spawn(python, "tribler-pair.py", "TRIBLER_SRC" to src)
        try {
            val them = relayLines.next("ready")["ready"]!!.jsonArray.map { InetSocketAddress("127.0.0.1", it.jsonPrimitive.int) }
            val triblerAt = InetSocketAddress("127.0.0.1", triblerLines.next("ready")["ready"]!!.jsonPrimitive.int)
            val key = Ipv8PrivateKey.generate()
            val options = TunnelOptions(minCircuits = 1, maxCircuits = 2, searchThroughTunnels = { true })
            TriblerNode(key, bootstrap = { them + triblerAt }, tunnels = options).use { node ->
                node.start()
                val deadline = System.currentTimeMillis() + 60_000
                while (node.discovery.peerCount() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(200)
                assertEquals("Tribler connu en direct", 1, node.discovery.peerCount())
                // nothing known yet: whatever comes, comes from the network
                assertEquals(0, node.store.size())
                // the node keeps an association open for the searches: its circuit gets built
                val built = System.currentTimeMillis() + 120_000
                while (node.tunnelEngine()!!.counts().ready == 0 && System.currentTimeMillis() < built) Thread.sleep(250)
                assertTrue("aucun circuit : ${node.tunnelEngine()!!.counts()}", node.tunnelEngine()!!.counts().ready >= 1)

                val hits = CopyOnWriteArrayList<SearchHit>()
                runBlocking { withTimeout(120_000) { hits += TriblerSearchSource { node }.search(SearchQuery("debian netinst")).toList() } }
                val debian = hits.single()
                assertEquals("Debian 13.2 netinst amd64", debian.title)
                assertTrue(node.tunnelEngine()!!.counts().ready >= 1)

                // Tribler saw the search's own key, from another address than our node's
                val ours = key.public.mid.joinToString("") { "%02x".format(it) }
                val seen = triblerLines.next("peers") { o -> o["peers"]!!.jsonArray.any { it.jsonArray[0].jsonPrimitive.content != ours } }
                val other = seen["peers"]!!.jsonArray.map { it.jsonArray }.first { it[0].jsonPrimitive.content != ours }
                assertTrue("la recherche est sortie par notre propre port", other[1].jsonPrimitive.int != node.node.localPort)
                assertTrue("le relevé a gardé le torrent", node.store.size() >= 1)
            }
        } finally {
            for (p in listOf(relays, tribler)) {
                p.outputStream.close()
                p.waitFor(10, TimeUnit.SECONDS)
                p.destroyForcibly()
            }
        }
    }
}
