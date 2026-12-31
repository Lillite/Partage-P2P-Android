package fr.lillite.partage.bittorrent.mutable

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** LF-11: the links published are kept, pointed at a new torrent, put again in time. */
class MutablePublicationsTest {
    @Test fun publicationsAreKeptRepointedAndPutAgainInTime() {
        val dir = Files.createTempDirectory("pub").toFile()
        var now = 1_000L
        val file = java.io.File(dir, "mutable-publies.json")
        val p = MutablePublications(file) { now }
        val a = p.put("Ma série", "aa")
        assertEquals(MutablePublications.SALT_SIZE * 2, a.saltHex.length)
        assertEquals(listOf(a), p.due(60_000))
        p.done(a.saltHex, "")
        assertTrue(p.due(60_000).isEmpty())
        now += 60_000
        assertEquals(1, p.due(60_000).size)

        // pointed at a new torrent: same salt (same link), name kept when none given
        val b = p.put("", "bb", a.saltHex)
        assertEquals(a.saltHex, b.saltHex)
        assertEquals("Ma série", b.name)
        assertEquals(1, p.list.value.size)

        // a failed putting is tried again 15 min later, not every minute, the time of the last good one kept
        p.done(a.saltHex, "DHT absente")
        assertEquals(1_000L, p.list.value.single().publishedAt)
        assertTrue(p.due(Long.MAX_VALUE).isEmpty())
        now += MutablePublications.RETRY_MS
        assertEquals(1, p.due(Long.MAX_VALUE).size)

        // the torrent left the list: nothing more until pointed at another one
        p.done(a.saltHex, "absent", gone = true)
        now += 10 * MutablePublications.RETRY_MS
        assertTrue(p.due(0).isEmpty())
        p.put("", "cc", a.saltHex)
        assertEquals(1, p.due(0).size)

        // read back from the file
        assertEquals(p.list.value, MutablePublications(file) { now }.list.value)
        p.remove(a.saltHex)
        assertTrue(MutablePublications(file).list.value.isEmpty())
        dir.deleteTree()
    }
}
