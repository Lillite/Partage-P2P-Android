package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.social.TorrentFriend
import fr.lillite.partage.bittorrent.social.TorrentFriends
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * LF-13, LF-14, LF-23 with real libtorrent sessions on this machine: a member publishes the list of
 * their public torrents and a review signed with ed25519; another session follows their link, reads
 * the list and the review. A private torrent is never listed nor reviewed.
 */
class ReviewsEngineTest {
    private val lan: String = java.net.DatagramSocket().use {
        it.connect(java.net.InetAddress.getByName("192.0.2.123"), 9)
        it.localAddress.hostAddress
    }

    private fun options(port: Int, peer: Int) = BtSettings(
        listenPort = port, dht = true, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
        addWebTorrentTrackers = false, dhtBootstrapNodes = listOf("$lan:$peer"), crossSeed = false, swarmMerge = false,
        // every node of the test shares one address: libtorrent's flood guard (5 DHT packets a second per
        // address, then 5 minutes blocked) would take the whole test network for an attacker
        rawOverrides = mapOf(
            "dht_restrict_routing_ips" to "false", "dht_restrict_search_ips" to "false", "dht_ignore_dark_internet" to "false",
            "dht_block_ratelimit" to "100000",
        ),
    )

    private fun until(ms: Long, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (ok()) return true
            Thread.sleep(250)
        }
        return ok()
    }

    private suspend fun create(e: TorrentEngine, root: File, name: String, private: Boolean): String {
        val dir = File(root, "src/$name").apply { mkdirs() }
        File(dir, "a.bin").writeBytes(ByteArray(200_000) { (it * 7 + name.length).toByte() })
        return e.preview(e.createTorrent(CreateRequest(dir, addPublicTrackers = false, isPrivate = private), seed = true)).id
    }

    @Test fun aListAndAReviewAreReadByAnotherSessionAndAPrivateTorrentNeverGoesOut() = runBlocking {
        val root = Files.createTempDirectory("avis").toFile()
        val rendezvous = TestPorts.free()
        val r = TorrentEngine(File(root, "r"), File(root, "r/dl"), options(rendezvous, TestPorts.free()))
        val nodes = (0 until 4).map { i -> TorrentEngine(File(root, "n$i"), File(root, "n$i/dl"), options(TestPorts.free(), rendezvous)) }
        val (member, reader) = nodes[0] to nodes[1]
        try {
            // the others first, so the rendezvous can hand them to the member and the reader when they
            // bootstrap (libtorrent never asks its routers again once its first lookup came back empty)
            r.start()
            nodes.drop(2).forEach { it.start() }
            assertTrue("rendez-vous sans nœuds", until(60_000) { r.dhtNodeCount() >= 2 })
            member.start()
            reader.start()
            assertTrue("DHT de test pas formée", until(120_000) { member.dhtNodeCount() >= 2 && reader.dhtNodeCount() >= 2 })
            val seed = ByteArray(32) { (it + 3).toByte() }
            member.mutableSeed = { seed }
            val open = create(member, root, "public", private = false)
            val closed = create(member, root, "prive", private = true)
            assertTrue(until(30_000) { member.torrents.value.count { it.totalSize > 0 } == 2 })

            // LF-23: the private torrent is never listed, never reviewed
            assertEquals(listOf("public"), member.listedTorrents().map { it.name })
            assertTrue(runCatching { member.writeReview(closed, 5, "x") }.isFailure)
            assertTrue(runCatching { member.readReviews(closed) }.isFailure)

            // the list and the review go out
            assertEquals("", member.publishDirectory())
            var problem = member.writeReview(open, 4, "Bien, merci")
            assertTrue(until(60_000) { problem.isEmpty() || runBlocking { member.writeReview(open, 4, "Bien, merci").also { problem = it } }.isEmpty() })
            val link = member.directoryLink()!!
            val key = TorrentFriends.keyOf(link)!!

            // the reader follows the link: the list comes, with the member's review key
            reader.torrentFriends.add(TorrentFriend(key, "Membre"))
            var list = reader.readTorrentList(key)
            repeat(5) {
                if (list.isNullOrEmpty()) {
                    member.publishDirectory()
                    list = reader.readTorrentList(key)
                }
            }
            assertNotNull("liste jamais lue", list)
            assertEquals(listOf("public"), list!!.map { it.name })
            assertTrue(reader.torrentFriends.list.value.single().reviewKey.isNotEmpty())

            // the reader adds the torrent from the list and reads the member's review, signature checked
            reader.addMagnet("magnet:?xt=urn:btih:${list!!.single().infoHash}")
            assertTrue("torrent de la liste jamais reçu", until(90_000) { reader.torrents.value.any { it.name == "public" && it.totalSize > 0 } })
            val id = reader.torrents.value.first { it.name == "public" }.id
            var reviews = reader.readReviews(id)
            repeat(5) {
                if (reviews.isEmpty()) {
                    member.writeReview(open, 4, "Bien, merci")
                    reviews = reader.readReviews(id)
                }
            }
            assertEquals(1, reviews.size)
            assertEquals(4, reviews.single().stars)
            assertEquals("Bien, merci", reviews.single().text)
        } finally {
            nodes.forEach { it.close() }
            r.close()
            root.deleteTree()
        }
    }
}
