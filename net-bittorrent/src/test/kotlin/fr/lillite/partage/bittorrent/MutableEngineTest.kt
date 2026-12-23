package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.mutable.Bep44
import fr.lillite.partage.bittorrent.mutable.MutableLink
import fr.lillite.partage.bittorrent.mutable.MutableUpdate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * LF-10, LF-11 with real libtorrent sessions on this machine: a torrent published under an ed25519
 * key is read by another session, followed from its « btpk » link, and replaced when the publisher
 * points the link at a new version.
 */
class MutableEngineTest {
    /** libtorrent runs its DHT only on interfaces with a gateway: the sessions meet on this machine's address. */
    private val lan: String = java.net.DatagramSocket().use {
        it.connect(java.net.InetAddress.getByName("192.0.2.123"), 9)
        it.localAddress.hostAddress
    }

    private fun options(port: Int, peer: Int) = BtSettings(
        listenPort = port, dht = true, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
        addWebTorrentTrackers = false, dhtBootstrapNodes = listOf("$lan:$peer"),
        rawOverrides = mapOf("dht_restrict_routing_ips" to "false", "dht_restrict_search_ips" to "false", "dht_ignore_dark_internet" to "false"),
    )

    private fun until(ms: Long, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (ok()) return true
            Thread.sleep(250)
        }
        return ok()
    }

    @Test fun aPublishedTorrentIsReadFollowedAndReplaced() = runBlocking {
        val root = Files.createTempDirectory("bep46").toFile()
        val rendezvous = TestPorts.free()
        val r = TorrentEngine(File(root, "r"), File(root, "r/dl"), options(rendezvous, TestPorts.free()))
        val nodes = (0 until 4).map { i -> TorrentEngine(File(root, "n$i"), File(root, "n$i/dl"), options(TestPorts.free(), rendezvous)) }
        val (publisher, reader) = nodes[0] to nodes[1]
        try {
            r.start()
            nodes.drop(2).forEach { it.start() }
            until(60_000) { r.dhtNodeCount() >= 2 }
            publisher.start()
            reader.start()
            assertTrue("DHT de test pas formée", until(120_000) { publisher.dhtNodeCount() >= 2 && reader.dhtNodeCount() >= 2 })

            fun create(name: String): String {
                val dir = File(root, "src/$name").apply { mkdirs() }
                File(dir, "a.bin").writeBytes(ByteArray(300_000) { (it * 13 + name.length).toByte() })
                val bytes = runBlocking { publisher.createTorrent(CreateRequest(dir, addPublicTrackers = false), seed = true) }
                return publisher.preview(bytes).id
            }
            val v1 = create("version1")
            val seed = ByteArray(32) { (it + 1).toByte() }
            publisher.mutableSeed = { seed }
            val link = publisher.publish(v1, "Flux de test")
            val saltHex = publisher.publications.list.value.single().saltHex
            assertEquals(Bep44.hex(publisher.mutablePublicKey(seed)), link.publicKeyHex)
            assertEquals(link, publisher.publicationLink(publisher.publications.list.value.single()))

            // read by the other session, its signature checked (published again while the DHT settles)
            var read: fr.lillite.partage.bittorrent.mutable.MutableRead? = null
            for (attempt in 0 until 6) {
                read = reader.readMutable(link)
                if (read != null) break
                publisher.publish(v1, "", saltHex)
            }
            assertNotNull("l'élément mutable n'a pas été lu", read)
            assertEquals(v1, read!!.infoHash)

            // a wrong salt reads nothing
            assertEquals(null, reader.readMutable(MutableLink(link.publicKey, "autre".toByteArray()), timeoutS = 5))

            // followed from its link like any magnet
            val added = reader.addMagnet(link.toMagnet())
            assertEquals(v1, added.id)
            assertEquals(v1, reader.mutables.subscriptions.value.single().torrentId)

            // a new version replaces the old one, whose files stay
            val v2 = create("version2")
            publisher.publish(v2, "", saltHex)
            assertEquals(v2, publisher.publications.list.value.single().torrentId)
            reader.mutables.setPolicy(link.key, MutableUpdate.REPLACE)
            assertTrue("nouvelle version pas vue", until(90_000) {
                runBlocking { reader.mutables.check(link.key) }
                reader.mutables.subscriptions.value.single().torrentId == v2
            })
            assertTrue("nouvelle version absente de la liste", until(10_000) { reader.torrents.value.any { it.id == v2 } && reader.torrents.value.none { it.id == v1 } })
            assertFalse(reader.torrents.value.any { it.id == v1 })
        } finally {
            nodes.forEach { it.close() }
            r.close()
            root.deleteRecursively()
        }
    }
}
