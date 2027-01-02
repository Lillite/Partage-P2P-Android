package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.mutable.Bep44
import fr.lillite.partage.bittorrent.mutable.MutableLink
import fr.lillite.partage.bittorrent.mutable.MutableUpdate
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
        addWebTorrentTrackers = false, dhtScrape = false, dhtBootstrapNodes = listOf("$lan:$peer"),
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

    /** Read while the test DHT settles, [again] (published again) between two tries. */
    private fun readSettled(reader: TorrentEngine, link: MutableLink, again: () -> Unit): fr.lillite.partage.bittorrent.mutable.MutableRead? {
        repeat(6) {
            reader.readMutable(link)?.let { return it }
            again()
        }
        return null
    }

    /** Followed like any magnet, read again while the test DHT settles. */
    private suspend fun followSettled(reader: TorrentEngine, link: MutableLink) {
        if (runCatching { reader.addMagnet(link.toMagnet()) }.isSuccess) return
        repeat(5) {
            reader.mutables.check(link.key)
            if (reader.mutables.subscriptions.value.first { it.key == link.key }.torrentId.isNotEmpty()) return
        }
    }

    /** LF-12: a shared folder; a file added becomes a new version the follower sees. */
    private suspend fun sharedFolderVersions(publisher: TorrentEngine, reader: TorrentEngine, root: File) {
        val shared = File(root, "partage").apply { mkdirs() }
        val past = System.currentTimeMillis() - 120_000
        File(shared, "a.bin").apply { writeBytes(ByteArray(120_000) { 1 }) }.setLastModified(past)
        val (folderLink, _) = publisher.shareFolder(shared, "Dossier partagé")
        // the same folder twice, or one whose files are still being written: refused
        assertTrue(runCatching { publisher.shareFolder(shared, "Encore") }.isFailure)
        val fresh = File(root, "en-cours").apply { mkdirs() }
        File(fresh, "c.bin").writeBytes(ByteArray(1_000) { 3 })
        assertTrue(runCatching { publisher.shareFolder(fresh, "En cours") }.isFailure)
        assertNotNull("dossier non lu", readSettled(reader, folderLink) { publisher.publications.list.value.last().let { publisher.publish(it.torrentId, "", it.saltHex) } })
        followSettled(reader, folderLink)
        val firstVersion = reader.mutables.subscriptions.value.first { it.key == folderLink.key }.infoHash
        assertTrue(firstVersion.isNotEmpty())
        File(shared, "b.bin").apply { writeBytes(ByteArray(80_000) { 2 }) }.setLastModified(past)
        publisher.shareFoldersNow()
        assertTrue("l'ancienne version du dossier reste partagée", until(10_000) { publisher.torrents.value.count { it.name == "partage" } == 1 })
        // the version is the user's folder itself: never moved, renamed nor deleted, the files as they were
        val version = publisher.torrents.value.first { it.name == "partage" }.id
        assertTrue(publisher.keepsFiles(version))
        assertEquals(120_000L, File(shared, "a.bin").length())
        assertEquals(80_000L, File(shared, "b.bin").length())
        assertTrue("nouvelle version du dossier pas vue", until(90_000) {
            runBlocking { reader.mutables.check(folderLink.key) }
            reader.mutables.subscriptions.value.first { it.key == folderLink.key }.infoHash != firstVersion
        })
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
            assertTrue("rendez-vous sans nœuds", until(60_000) { r.dhtNodeCount() >= 2 })
            publisher.start()
            reader.start()
            assertTrue("DHT de test pas formée", until(120_000) { publisher.dhtNodeCount() >= 2 && reader.dhtNodeCount() >= 2 })

            // hybrid torrents (v1 + v2, the default): BEP 46 points at their v1 info-hash
            fun create(name: String): Pair<String, String> {
                val dir = File(root, "src/$name").apply { mkdirs() }
                File(dir, "a.bin").writeBytes(ByteArray(300_000) { (it * 13 + name.length).toByte() })
                val bytes = runBlocking { publisher.createTorrent(CreateRequest(dir, addPublicTrackers = false), seed = true) }
                val p = publisher.preview(bytes)
                return p.id to p.v1Hash!!.lowercase()
            }
            val (id1, v1) = create("version1")
            val seed = ByteArray(32) { (it + 1).toByte() }
            publisher.mutableSeed = { seed }
            val before = System.currentTimeMillis() / 1000
            val (link, problem) = publisher.publish(id1, "Flux de test")
            assertEquals("", problem)
            val saltHex = publisher.publications.list.value.single().saltHex
            assertEquals(Bep44.hex(publisher.mutablePublicKey(seed)), link.publicKeyHex)
            assertEquals(link, publisher.publicationLink(publisher.publications.list.value.single()))

            // read by the other session, its signature checked (published again while the DHT settles)
            val read = readSettled(reader, link) { publisher.publish(id1, "", saltHex) }
            assertNotNull("l'élément mutable n'a pas été lu", read)
            assertEquals(v1, read!!.infoHash.lowercase())
            // never below the time in seconds: a link the DHT forgot never starts again below its followers
            assertTrue("seq ${read.seq} < $before", read.seq >= before)

            // LF-27: an item signed elsewhere, its publisher never there, is put by a follower and read by another
            val away = org.libtorrent4j.Ed25519.createKeypair(ByteArray(32) { 42 })
            val value = fr.lillite.partage.bittorrent.mutable.MutableValue.encode(ByteArray(20) { 5 })
            val awayLink = MutableLink(away.first, "absent".toByteArray())
            val item = fr.lillite.partage.bittorrent.mutable.SignedItem(
                value, 7, org.libtorrent4j.Ed25519.sign(Bep44.signedBuffer(value, 7, awayLink.salt), away.first, away.second),
            )
            assertTrue("lien d'un auteur absent pas remis", until(60_000) { runBlocking { (reader.keeper.keep(awayLink, item)?.written ?: 0) > 0 } })
            val back = readSettled(nodes[2], awayLink) { runBlocking { reader.keeper.keep(awayLink, item) } }
            assertEquals(Bep44.hex(ByteArray(20) { 5 }), back?.infoHash)
            assertEquals(7L, back?.item?.seq)

            // a wrong salt reads nothing
            assertEquals(null, reader.readMutable(MutableLink(link.publicKey, "autre".toByteArray()), timeoutS = 5))

            // followed from its link like any magnet (read again while the DHT settles)
            followSettled(reader, link)
            val followed = reader.mutables.subscriptions.value.single().torrentId
            assertTrue("lien suivi sans torrent", followed.isNotEmpty())
            // the torrent pointed at really comes: its list of files is found by its v1 info-hash
            assertTrue("liste des fichiers jamais reçue", until(90_000) { reader.torrents.value.any { it.name == "version1" && it.totalSize > 0 } })

            // a new version replaces the old one once it has its files; the old one's files stay
            val (id2, v2) = create("version2")
            publisher.publish(id2, "", saltHex)
            assertEquals(id2, publisher.publications.list.value.single().torrentId)
            reader.mutables.setPolicy(link.key, MutableUpdate.REPLACE)
            assertTrue("nouvelle version pas vue", until(90_000) {
                runBlocking { reader.mutables.check(link.key) }
                reader.mutables.subscriptions.value.single().infoHash.equals(v2, ignoreCase = true)
            })
            assertTrue("ancienne version encore dans la liste", until(90_000) {
                runBlocking { reader.mutables.settle() }
                reader.torrents.value.any { it.name == "version2" && it.totalSize > 0 } && reader.torrents.value.none { it.name == "version1" }
            })

            sharedFolderVersions(publisher, reader, root)
        } finally {
            nodes.forEach { it.close() }
            r.close()
            root.deleteTree()
        }
    }
}
