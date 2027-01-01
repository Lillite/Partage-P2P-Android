package fr.lillite.partage.core.index

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-108: the backup of RARBG's catalogue, on a base made like it (table `items`). */
class RarbgBaseTest {
    private fun h(i: Int) = "%040x".format(i)

    @Test fun rs108TheRarbgBackupIsRead() {
        val dir = Files.createTempDirectory("rarbg").toFile()
        val f = File(dir, "rarbg_db.sqlite")
        BundledSQLiteDriver().open(f.path).use { db ->
            db.execSQL("CREATE TABLE items(id INTEGER PRIMARY KEY, hash TEXT, title TEXT, dt TEXT, cat TEXT, size INTEGER, ext_id TEXT, imdb TEXT)")
            db.execSQL("INSERT INTO items(hash, title, dt, cat, size, imdb) VALUES('${h(1).uppercase()}', 'Un.Film.2017.1080p.BluRay.x264', '2017-06-04 12:04:14', 'movies_x264', 8000000000, 'tt0000001')")
            db.execSQL("INSERT INTO items(hash, title, dt, cat, size) VALUES('${h(2)}', 'Une.Serie.S01E01.720p', '2019-01-02 03:04:05', 'tv', 500000000)")
            db.execSQL("INSERT INTO items(hash, title, dt, cat, size) VALUES('pas une empreinte', 'Rien', '2019-01-02 03:04:05', 'tv', 1)")
            db.execSQL("INSERT INTO items(hash, title, dt, cat, size) VALUES('${h(3)}', '', NULL, 'tv', 1)")
            db.execSQL("INSERT INTO items(hash, title, dt, cat, size) VALUES('${h(4)}', 'Sans date', 'n importe quoi', 'xxx', NULL)")
        }
        assertTrue(RarbgBase.isRarbg(f))
        assertFalse("une base magnetico n'en est pas une", IndexImport.isOurs(f))
        assertEquals(5L, ImportBase.torrentsIn(f))
        val read = RarbgBase.torrents(f, now = 2_000_000_000_000) { it.toList() }
        assertEquals(listOf(h(1), h(2), h(4)), read.map { it.hash })
        assertEquals(8_000_000_000L, read[0].size)
        assertEquals(1_496_577_854_000L, read[0].published)
        assertEquals(read[0].published, read[0].seen)
        assertEquals(null, read[2].published)
        assertEquals(0L, read[2].size)
        dir.deleteTree()
    }

    @Test fun rs108OtherBasesAreNotTakenForIt() {
        val dir = Files.createTempDirectory("rarbg").toFile()
        val f = File(dir, "autre.sqlite")
        BundledSQLiteDriver().open(f.path).use { db -> db.execSQL("CREATE TABLE torrents(id INTEGER PRIMARY KEY, info_hash BLOB, name TEXT)") }
        assertFalse(RarbgBase.isRarbg(f))
        assertFalse(RarbgBase.isRarbg(File(dir, "absent.sqlite")))
        dir.deleteTree()
    }
}
