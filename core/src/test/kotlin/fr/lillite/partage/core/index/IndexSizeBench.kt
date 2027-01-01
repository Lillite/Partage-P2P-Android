package fr.lillite.partage.core.index

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * RS-109: the cost of a big index, in space and in search time (BANC_N torrents, run by hand:
 * BANC_N=20000000 gradle :core:test --tests '*IndexSizeBench*'). Measured on 31 Dec. 2026 on the
 * work machine: 1 million 462 Mo, search 0,17 s ; 5 millions 2,4 Go, 0,5 s ; 20 millions 9,6 Go, 2,8 s.
 * Short synthetic names of one file, all written as one list: the space is below real torrents
 * (names, paths), which is why the screen keeps the estimate of RS-99 (1 500 bytes a torrent).
 */
class IndexSizeBench {
    private val words = listOf(
        "film", "serie", "album", "linux", "ubuntu", "debian", "2024", "1080p", "720p", "x264",
        "hevc", "flac", "mp3", "livre", "cours", "jeu", "docu", "anime", "saison", "episode",
    )

    @Test fun rs109Bench() {
        val n = System.getenv("BANC_N")?.toIntOrNull() ?: 0
        Assume.assumeTrue("lancé seulement avec BANC_N", n > 0)
        val dir = Files.createTempDirectory("banc").toFile()
        val store = SqliteTorrentStore.open(File(dir, "i.db"))!!
        val r = java.util.Random(1)
        val t0 = System.nanoTime()
        val rows = (1..n).asSequence().map { i ->
            IndexedTorrent("%040x".format(i), (1..5).joinToString(" ") { words[r.nextInt(words.size)] } + " $i", 1_000_000L + i, 1)
        }
        store.mergeAll(rows, "banc", Int.MAX_VALUE)
        val insert = (System.nanoTime() - t0) / 1e9
        val times = listOf("film 1080p", "ubuntu", "saison episode", "flac album 2024", "docu").flatMap { q ->
            (1..5).map {
                val s = System.nanoTime()
                store.search(IndexQuery(q), 50, 0)
                (System.nanoTime() - s) / 1e6
            }
        }.sorted()
        val mb = File(dir, "i.db").length() / 1_000_000
        println("BANC n=$n insertion=${"%.0f".format(insert)} s disque=$mb Mo mediane=${"%.0f".format(times[times.size / 2])} ms max=${"%.0f".format(times.last())} ms")
        store.close()
        dir.deleteTree()
    }
}
