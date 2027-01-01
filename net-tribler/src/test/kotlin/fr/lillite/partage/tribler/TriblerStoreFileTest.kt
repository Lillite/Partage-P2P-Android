package fr.lillite.partage.tribler

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** BD-4: the torrents Tribler told us survive a restart, bounded and in their order. */
class TriblerStoreFileTest {
    private fun file(): File = File(Files.createTempDirectory("tribler-store").toFile(), "tribler-torrents.bin")

    private fun entry(i: Int, title: String = "Film $i", seeders: Int = i) = TorrentMetadata(
        publicKey = ByteArray(74) { (it + i).toByte() }, id = i.toLong(), originId = 7, timestamp = 1_000L + i,
        infohash = ByteArray(20) { (i * 31 + it).toByte() }, size = 1_000_000L * i, torrentDate = 1_700_000_000L,
        title = title, tags = "video", trackerInfo = "udp://t.example:6969", signature = ByteArray(64) { i.toByte() },
        seeders = seeders, leechers = 2, lastCheck = 1_700_000_000L, flags = 1,
    )

    @Test fun whatWasKnownComesBackWithEveryField() {
        val f = file()
        val a = TriblerStore()
        (1..50).forEach { a.add(entry(it)) }
        a.save(f)
        val b = TriblerStore()
        assertEquals(50, b.load(f))
        val back = b.byInfohash(entry(7).infohash)!!
        val was = entry(7)
        assertEquals(was.title, back.title)
        assertEquals(was.size, back.size)
        assertEquals(was.trackerInfo, back.trackerInfo)
        assertEquals(was.flags, back.flags)
        assertEquals(was.seeders, back.seeders)
        assertArrayEquals(was.publicKey, back.publicKey)
        assertArrayEquals(was.signature, back.signature)
        assertArrayEquals(was.signedPart(), back.signedPart())
        // found by a search at once, before any peer answers
        assertEquals(listOf(entry(7).infohashHex), b.search(listOf("film", "7")).map { it.infohashHex }.filter { it == entry(7).infohashHex })
    }

    @Test fun theBoundStillDropsTheOldestAfterAReload() {
        val f = file()
        val a = TriblerStore(capacity = 10)
        (1..10).forEach { a.add(entry(it)) }
        a.save(f)
        val b = TriblerStore(capacity = 10)
        b.load(f)
        b.add(entry(11))
        assertEquals(10, b.size())
        assertEquals(null, b.byInfohash(entry(1).infohash))
        assertTrue(b.byInfohash(entry(2).infohash) != null)
        // a smaller store keeps only what fits: the newest
        val c = TriblerStore(capacity = 3)
        c.load(f)
        assertEquals(3, c.size())
        assertEquals(listOf(10, 9, 8).map { entry(it).infohashHex }, c.recent(3).map { it.infohashHex })
    }

    @Test fun nothingIsWrittenWhenNothingChanged() {
        val f = file()
        val a = TriblerStore()
        a.save(f)
        assertFalse(f.exists())
        a.add(entry(1))
        a.save(f)
        val first = f.lastModified()
        f.setLastModified(first - 60_000)
        a.save(f)
        assertEquals(first - 60_000, f.lastModified())
    }

    @Test fun healthAloneIsWrittenOnlyWhenAsked() {
        val f = file()
        val a = TriblerStore()
        a.add(entry(1, seeders = 1))
        a.save(f)
        a.updateHealth(entry(1).infohash, 50, 3, 1_700_000_100L)
        f.setLastModified(1_000_000L)
        a.save(f, healthToo = false)
        assertEquals(1_000_000L, f.lastModified())
        a.save(f)
        assertEquals(50, TriblerStore().apply { load(f) }.byInfohash(entry(1).infohash)!!.seeders)
    }

    @Test fun aLongTitleIsKeptWholeSoItsSignatureStillMatches() {
        val f = file()
        val long = "é".repeat(40_000) + "\uD83C\uDFAC"
        val a = TriblerStore()
        a.add(entry(1, title = long))
        a.save(f)
        val back = TriblerStore().apply { load(f) }.byInfohash(entry(1).infohash)!!
        assertEquals(long, back.title)
        assertArrayEquals(entry(1, title = long).signedPart(), back.signedPart())
    }

    @Test fun aDamagedOrForeignFileNeverBreaksTheStart() {
        val f = file()
        val a = TriblerStore()
        (1..20).forEach { a.add(entry(it)) }
        a.save(f)
        // cut in the middle: what came before the cut is kept
        val bytes = f.readBytes()
        val cut = File(f.parentFile, "cut.bin").apply { writeBytes(bytes.copyOf(bytes.size / 2)) }
        val b = TriblerStore()
        b.load(cut)
        assertTrue(b.size() in 1..19)
        assertTrue(b.byInfohash(entry(1).infohash) != null)
        assertEquals(null, b.byInfohash(entry(20).infohash))
        // another file entirely
        val other = File(f.parentFile, "other.bin").apply { writeText("pas un fichier de torrents") }
        assertEquals(0, TriblerStore().load(other))
        assertEquals(0, TriblerStore().load(File(f.parentFile, "absent.bin")))
    }

    @Test fun whatArrivedBeforeTheReloadIsKeptAsTheNewest() {
        val f = file()
        val a = TriblerStore()
        a.add(entry(1, seeders = 1))
        a.save(f)
        val b = TriblerStore()
        b.add(entry(2))
        b.load(f)
        assertEquals(2, b.size())
        assertEquals(listOf(entry(2).infohashHex, entry(1).infohashHex), b.recent(2).map { it.infohashHex })
    }

    @Test fun aNodeReadsTheFileAtStartAndWritesItAtStop() {
        val f = file()
        TriblerStore().apply { (1..5).forEach { add(entry(it)) } }.save(f)
        val n = TriblerNode(Ipv8PrivateKey.generate(), bootstrap = { emptyList() }, storeFile = f)
        n.start()
        assertEquals(5, n.store.size())
        n.store.add(entry(6))
        n.close()
        assertEquals(6, TriblerStore().apply { load(f) }.size())
    }
}
