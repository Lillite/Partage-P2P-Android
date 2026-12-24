package fr.lillite.partage.tribler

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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * LH-1, LH-3, LH-4, LH-21: our node against Tribler's own Content Discovery community (Tribler 8.4
 * on py-ipv8 3.2.1, interop/tribler-pair.py), on 127.0.0.1. Both ways: we find what Tribler knows,
 * Tribler finds what we know. Runs when the CI gives tribler.python and tribler.src.
 */
class TriblerInteropTest {
    @Test(timeout = 120_000)
    fun searchBothWaysWithRealTribler() {
        val python = System.getProperty("tribler.python")
        val src = System.getProperty("tribler.src")
        assumeTrue("tribler.python et tribler.src absents", python != null && src != null)
        val script = File(System.getProperty("tribler.interop") ?: "interop", "tribler-pair.py")
        val proc = ProcessBuilder(python, "-I", script.absolutePath).apply { environment()["TRIBLER_SRC"] = src }
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val lines = LinkedBlockingQueue<JsonObject>()
        Thread {
            proc.inputStream.bufferedReader().forEachLine { l -> runCatching { lines.put(Json.parseToJsonElement(l) as JsonObject) } }
        }.apply { isDaemon = true }.start()
        fun next(what: String): JsonObject {
            while (true) {
                val o = lines.poll(60, TimeUnit.SECONDS) ?: error("Tribler n'a pas dit « $what »")
                if (what in o) return o
            }
        }
        val port = next("ready")["ready"]!!.jsonPrimitive.int
        val tribler = InetSocketAddress("127.0.0.1", port)
        val key = Ipv8PrivateKey.generate()
        TriblerNode(key, bootstrap = { listOf(tribler) }, version = "Partage P2P test").use { node ->
            node.store.add(
                TorrentMetadata.signedBy(key, 42, ByteArray(20) { 0x0b }, 6_000_000_000, "Ubuntu 26.04 desktop amd64", "udp://tracker.example.invalid:6969/announce", 1_776_000_000, 1_776_000_000_000)
                    .copy(seeders = 50, leechers = 7, lastCheck = 1_776_000_000),
            )
            // and 39 more with long titles: the answer spans several packets, each one checked by Tribler
            for (i in 1..39) {
                node.store.add(
                    TorrentMetadata.signedBy(key, 42L + i, ByteArray(20) { (0x40 + i).toByte() }, 1L shl 32, "Ubuntu 26.04 point release $i, édition complète avec tous les paquets ".padEnd(150, 'x'), "udp://tracker.example.invalid:6969/announce", 1_776_000_000, 1_776_000_000_000L + i)
                        .copy(seeders = i, leechers = 1, lastCheck = 1_776_000_000),
                )
            }
            node.start()
            // Tribler verified us (introduction answered)
            assertEquals(key.public.mid.hex(), next("peer")["peer"]!!.jsonPrimitive.content)
            // we find what Tribler knows
            val found = CopyOnWriteArrayList<TorrentMetadata>()
            val deadline = System.currentTimeMillis() + 30_000
            while (node.discovery.peerCount() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(100)
            val s = node.discovery.search("debian netinst") { _, e -> found += e }
            assertEquals(1, s.peersAsked.get())
            while (found.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(100)
            val debian = found.single()
            assertEquals("Debian 13.2 netinst amd64", debian.title)
            assertEquals(754974720L, debian.size)
            assertEquals(12, debian.seeders)
            assertEquals(3, debian.leechers)
            assertTrue(debian.magnet().startsWith("magnet:?xt=urn:btih:" + "d1".repeat(20)))
            assertEquals(1, s.peersAnswered.get())
            assertTrue(node.store.byInfohash(debian.infohash) != null)
            // Tribler finds what we know, our signature checked by Tribler
            val results = HashSet<String>(next("results")["results"]!!.jsonArray.map { it.jsonPrimitive.content })
            while (true) results += (lines.poll(5, TimeUnit.SECONDS) ?: break)["results"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            assertTrue("Ubuntu 26.04 desktop amd64" in results)
            // Tribler takes 10 packets per request (SelectRequest.packets_limit), all of ours are accepted
            assertTrue(results.size.toString(), results.size in 20..40 && results.all { it.startsWith("Ubuntu 26.04") })
            val st = node.status()
            assertTrue(st.running && st.peers == 1 && st.received > 0 && st.sent > 0)
        }
        proc.outputStream.close()
        assertTrue(proc.waitFor(20, TimeUnit.SECONDS))
    }
}
