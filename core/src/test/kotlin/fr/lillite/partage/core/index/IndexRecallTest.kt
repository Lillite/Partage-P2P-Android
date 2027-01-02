package fr.lillite.partage.core.index

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * RS-64 to RS-66, measured: the same corpus and the same typed searches, on the old search (every
 * word as part of the text) and on the new index. The lot is kept only with 10 % more searches answered.
 */
class IndexRecallTest {
    private val corpus = listOf(
        "Serie Name S01E02 FRENCH 1080p WEB",
        "Another Show 2x05 VOSTFR 720p",
        "Big Buck Bunny 2160p UHD",
        "Sintel Open Movie 4K",
        "Elephants Dream Integrale",
        "Debian Linux 12 netinst",
        "TheMatrix 1999 Remastered",
        "Le Fabuleux Destin d'Amélie Poulain 1080p",
        "Cosmos Laundromat First Cycle",
        "Tears of Steel Complete Season 1",
        "進撃の巨人 第1話",
        "Rocky II 1979",
    )

    /** What people type, with the torrent they want (by its position in [corpus]). */
    private val searches = listOf(
        "serie name 1x02" to 0, "another show s02e05" to 1, "big buck bunny 4k" to 2, "sintel 2160p" to 3,
        "elephants dream complete" to 4, "debain linux" to 5, "matrix 1999" to 6, "amelie poulain fullhd" to 7,
        "cosmos laudromat" to 8, "tears of steel saison 1" to 9, "巨人" to 10, "rocky 2" to 11,
        "serie name french" to 0, "sintel" to 3, "linux 12" to 5,
    )

    @Test fun rs64TheNewIndexAnswersMoreSearches() {
        val dir = Files.createTempDirectory("index-rappel").toFile()
        val store = SqliteTorrentStore.open(File(dir, "i.db")) ?: error("SQLite intégré introuvable sur cette machine")
        try {
            val torrents = corpus.mapIndexed { i, name -> IndexedTorrent("%040x".format(i), name, 1, 1, seen = i.toLong()) }
            store.putAll(torrents.asSequence())
            var before = 0
            var after = 0
            val table = StringBuilder("| Recherche | Avant | Après |\n| --- | --- | --- |\n")
            searches.forEach { (text, want) ->
                val words = IndexText.norm(text).split(' ').filter { it.isNotEmpty() }
                val old = words.all { IndexText.textOf(torrents[want]).contains(it) }
                val now = store.search(IndexQuery(text), 20, 0).any { it.hash == torrents[want].hash }
                if (old) before++
                if (now) after++
                table.append("| $text | ${if (old) "oui" else "non"} | ${if (now) "oui" else "non"} |\n")
            }
            table.append("\nTrouvées : avant $before / ${searches.size}, après $after / ${searches.size}.\n")
            println(table)
            System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(buildString { appendLine("### Banc RS lot 12 (rappel de la recherche locale)"); appendLine(); appendLine(table) }) }
            assertTrue("rien de moins qu'avant : $before puis $after", after >= before)
            assertTrue("au moins 10 % de recherches trouvées en plus : $before puis $after", after * 10 >= before * 11)
        } finally {
            store.close()
            dir.deleteTree()
        }
    }
}
