package fr.lillite.partage.core.index

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-30: public data sets read into the index (torrents-csv, CSV with a header, magnetico). */
class IndexImportTest {
    private fun h(i: Int) = "%040x".format(i)

    @Test fun rs30TorrentsCsvIsReadWithItsQuotesAndPopularity() {
        val q = '"'
        val csv = buildString {
            appendLine("infohash;name;size_bytes;created_unix;seeders;leechers;completed;scraped_date;published")
            appendLine("${h(1)};Big Buck Bunny;276134947;1700000000;12;3;99;1700000100;")
            appendLine("""${h(2)};"Nom ; avec ""guillemets""$q;10;1700000000;0;0;0;1700000100;""")
            appendLine("pas-une-empreinte;Rien;1;1;1;1;1;1;")
            appendLine("${h(3)};;1;1;1;1;1;1;")
            // A quoted name over two lines.
            appendLine("""${h(4)};"Deux""")
            appendLine("""lignes";5;1700000000;1;1;1;1700000100;""")
        }
        val got = IndexImport.csv(csv.byteInputStream(), now = 2_000_000_000_000L).toList()
        assertEquals(listOf(h(1), h(2), h(4)), got.map { it.hash })
        val bunny = got[0]
        assertEquals("Big Buck Bunny", bunny.name)
        assertEquals(276134947L, bunny.size)
        assertEquals(12, bunny.seeds)
        assertEquals(3, bunny.peers)
        assertEquals(1_700_000_000_000L, bunny.seen)
        assertEquals(1_700_000_100_000L, bunny.scraped)
        assertEquals(0, bunny.files) // torrents-csv gives no file list: completed later from the swarm
        assertEquals("Nom ; avec \"guillemets\"", got[1].name)
        assertEquals("Deux\nlignes", got[2].name)
    }

    @Test fun rs30AnyCsvWithAHeaderIsRead() {
        // A bitmagnet export through psql: commas, PostgreSQL's « \x » hashes, ISO dates.
        val csv = buildString {
            appendLine("info_hash,name,size,created_at")
            appendLine("""\x${h(5)},Sintel,100,2024-03-01 10:00:00+00""")
            // base 32 hash, a date without zone
            appendLine("${"A".repeat(32)},Tears of Steel,200,2024-03-01T10:00:00")
        }
        val got = IndexImport.csv(csv.byteInputStream()).toList()
        assertEquals(h(5), got[0].hash)
        assertEquals(1_709_287_200_000L, got[0].seen)
        assertEquals(1, got.size) // « AAAA…A » is the all-zero hash: refused
        assertNull(IndexImport.hashOf("0".repeat(40)))
        assertEquals(1_709_251_200_000L, IndexImport.timeOf("2024-03-01"))
        assertEquals("ff".repeat(20), IndexImport.hashOf("7".repeat(32)))
    }

    @Test fun rs30TheFormatIsRecognisedFromTheFirstBytes() {
        assertEquals(IndexImport.Format.MAGNETICO, IndexImport.detect("SQLite format 3\u0000xxxx".toByteArray()))
        assertEquals(IndexImport.Format.CSV, IndexImport.detect("﻿infohash;name;size_bytes\n".toByteArray()))
        assertNull(IndexImport.detect("<html><body>404</body></html>".toByteArray()))
        assertNull(IndexImport.detect("name,size\n".toByteArray())) // no hash column
    }

    @Test fun rs30AMagneticoDatabaseIsReadWithItsFiles() {
        val f = File(Files.createTempDirectory("magnetico").toFile(), "database.sqlite3")
        BundledSQLiteDriver().open(f.path).use { db ->
            db.execSQL("CREATE TABLE torrents(id INTEGER PRIMARY KEY, info_hash BLOB NOT NULL UNIQUE, name TEXT NOT NULL, total_size INTEGER NOT NULL, discovered_on INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE files(id INTEGER PRIMARY KEY, torrent_id INTEGER, size INTEGER NOT NULL, path TEXT NOT NULL)")
            db.execSQL("INSERT INTO torrents VALUES(1, x'${h(1)}', 'Ubuntu 24.04', 5000, 1700000000)")
            db.execSQL("INSERT INTO torrents VALUES(2, x'${h(2)}', 'Sans fichiers', 10, 1700000001)")
            db.execSQL("INSERT INTO torrents VALUES(3, x'${h(3)}', 'Deux fichiers', 20, 1700000002)")
            db.execSQL("INSERT INTO files(torrent_id, size, path) VALUES(1, 5000, 'ubuntu.iso')")
            db.execSQL("INSERT INTO files(torrent_id, size, path) VALUES(3, 10, 'a/un.txt')")
            db.execSQL("INSERT INTO files(torrent_id, size, path) VALUES(3, 10, 'a/deux.txt')")
            db.execSQL("INSERT INTO files(torrent_id, size, path) VALUES(9, 10, 'orphelin.txt')")
        }
        val got = IndexImport.magnetico(f) { it.toList() }
        assertEquals(listOf(h(1), h(2), h(3)), got.map { it.hash })
        assertEquals(listOf("ubuntu.iso"), got[0].paths)
        assertEquals(1, got[0].files)
        assertEquals(0, got[1].files)
        assertEquals(listOf("a/un.txt", "a/deux.txt"), got[2].paths)
        assertEquals(1_700_000_002_000L, got[2].seen)
    }
}
