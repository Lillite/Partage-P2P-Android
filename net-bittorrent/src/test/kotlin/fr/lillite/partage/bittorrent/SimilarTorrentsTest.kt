package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.SimilarTorrents.Facts
import fr.lillite.partage.bittorrent.SimilarTorrents.Why
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** LF-8: three levels of « similar », the surest first, the torrent itself never listed. */
class SimilarTorrentsTest {
    private val mb = 1L shl 20

    @Test fun theThreeLevelsAreFoundAndSorted() {
        val me = Facts("me", "The.Movie.2019.1080p-GRP", v1Hash = "aa", files = listOf("The.Movie/movie.mkv" to 4000 * mb, "The.Movie/movie.nfo" to 100L), fileRoots = setOf("r1"))
        val candidates = listOf(
            Facts("self", "copie", v1Hash = "AA"),
            Facts("name", "the movie 2019 1080p grp"),
            Facts("files", "Autre nom", files = listOf("x/movie.mkv" to 4000 * mb)),
            Facts("content", "Totalement différent", fileRoots = setOf("r1", "r9")),
            Facts("none", "Rien à voir", files = listOf("a.mkv" to 10 * mb)),
            Facts("small", "petit", files = listOf("movie.nfo" to 100L)),
        )
        val got = SimilarTorrents.find(me, candidates)
        assertEquals(listOf("content", "files", "name"), got.map { it.facts.id })
        assertEquals(listOf(Why.SAME_CONTENT, Why.SAME_FILES, Why.SAME_NAME), got.map { it.why })
    }

    @Test fun halfTheFilesAtLeastMakeTheSameFiles() {
        val me = Facts("me", "Saison", files = (1..4).map { "S/e$it.mkv" to (500L + it) * mb })
        val half = Facts("half", "Pack", files = listOf("p/e1.mkv" to 501 * mb, "p/e2.mkv" to 502 * mb))
        val few = Facts("few", "Un seul", files = listOf("q/e1.mkv" to 501 * mb, "q/z.mkv" to 900 * mb, "q/y.mkv" to 901 * mb, "q/w.mkv" to 902 * mb))
        val got = SimilarTorrents.find(me, listOf(half, few)).map { it.facts.id }
        assertEquals(listOf("half"), got)
        assertTrue(SimilarTorrents.normalName("Été à Paris!") == "ete a paris")
    }
}
