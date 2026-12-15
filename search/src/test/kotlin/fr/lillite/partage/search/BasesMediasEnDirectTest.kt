package fr.lillite.partage.search

import fr.lillite.partage.core.MediaDb
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkIds
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.search.media.AniListDb
import fr.lillite.partage.search.media.AniListMangaDb
import fr.lillite.partage.search.media.DeezerDb
import fr.lillite.partage.search.media.GoogleBooksDb
import fr.lillite.partage.search.media.GutendexDb
import fr.lillite.partage.search.media.ItunesDb
import fr.lillite.partage.search.media.JikanDb
import fr.lillite.partage.search.media.KitsuDb
import fr.lillite.partage.search.media.MangaDexDb
import fr.lillite.partage.search.media.MusicBrainzDb
import fr.lillite.partage.search.media.OpenLibraryDb
import fr.lillite.partage.search.media.ShikimoriDb
import fr.lillite.partage.search.media.TvMazeDb
import fr.lillite.partage.search.media.WikidataDb
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * OE-41: each database without a key, asked for real with a well-known work, and each title source
 * with its numbers. Only in the « Veille des bases de médias » robot (PARTAGE_VEILLE_MEDIAS=1): never
 * in the ordinary tests, which must not depend on the network. Writes a report (Markdown) and fails
 * when a database no longer answers or its answer is no longer read.
 */
class BasesMediasEnDirectTest {
    /** Failures of the runner's network, not of our reading: a shared address limited or refused, no route. */
    private fun ci(why: String) = listOf("unreachable", "HTTP 429", "HTTP 403", "HTTP 503", "Cloudflare", "timeout", "timed out", "UnknownHost").any { why.contains(it, ignoreCase = true) }

    private fun c(name: String, block: suspend () -> Int): Pair<String, suspend () -> Int> = name to block

    private companion object {
        /** Broken on the service's side, the code kept so that it works again as soon as the service does. */
        val KNOWN_UPSTREAM = setOf("iTunes (films)", "iTunes (séries)")
    }

    private fun itunesQuery(m: ItunesDb.Media) = when (m) {
        ItunesDb.Media.MOVIE -> "Inception"
        ItunesDb.Media.SERIES -> "Game of Thrones"
        ItunesDb.Media.ALBUM -> "Daft Punk Discovery"
        ItunesDb.Media.EBOOK -> "Les Misérables"
        ItunesDb.Media.AUDIOBOOK -> "Harry Potter"
    }

    private fun checks(): List<Pair<String, suspend () -> Int>> = listOf(
        c("TVmaze (recherche)") { TvMazeDb().search("Game of Thrones").size },
        c("TVmaze (titres)") { TvMazeDb().titles(Work("Game of Thrones", WorkKind.SERIES, ids = WorkIds(tvmaze = 82))).size },
        c("AniList") { AniListDb().search("Shingeki no Kyojin").size },
        c("AniList (mangas)") { AniListMangaDb().search("Berserk").size },
        c("Kitsu") { KitsuDb().search("Attack on Titan").size },
        c("Jikan (recherche)") { JikanDb().search("Attack on Titan").size },
        c("Jikan (titres)") { JikanDb().titles(Work("Attack on Titan", WorkKind.ANIME, ids = WorkIds(mal = 16498))).size },
        c("Shikimori") { ShikimoriDb().search("Shingeki no Kyojin").size },
        c("MusicBrainz") { MusicBrainzDb().search("Daft Punk Discovery").size },
        c("Deezer") { DeezerDb().search("Daft Punk Discovery").size },
        c("Open Library") { OpenLibraryDb().search("Les Misérables").size },
        c("Gutendex") { GutendexDb().search("Monte-Cristo").size },
        c("Google Books") { GoogleBooksDb().search("Les Misérables").size },
        c("MangaDex") { MangaDexDb().search("Berserk").size },
        c("Wikidata (recherche)") { WikidataDb().search("Inception").size },
        c("Wikidata (titres)") { WikidataDb().titles(Work("Inception", WorkKind.MOVIE, ids = WorkIds(imdb = "tt1375666"))).size },
    ) + ItunesDb.Media.entries.map { m -> c("iTunes (${m.label})") { ItunesDb(m).search(itunesQuery(m)).size } }

    private class Answer(val name: String, val n: Int?, val why: String)

    private fun report(answers: List<Answer>, dead: List<String>, unreachable: List<String>, known: List<String>) = buildString {
        appendLine("## Veille des bases de médias")
        appendLine()
        appendLine("| Base | Fiches ou titres lus |")
        appendLine("| --- | --- |")
        answers.forEach { appendLine("| ${it.name} | " + (it.n?.toString() ?: "échec : " + it.why.replace('|', '/').take(160)) + " |") }
        appendLine()
        appendLine(if (dead.isEmpty()) "Aucune base cassée." else "À regarder : " + dead.joinToString(", ") + ".")
        if (unreachable.isNotEmpty()) {
            appendLine()
            appendLine(
                "Injoignables depuis les machines de GitHub (réseau, limite de débit ou protection anti-robots, pas une panne de lecture) : " +
                    unreachable.joinToString(", ") + ".",
            )
        }
        if (known.isNotEmpty()) {
            appendLine()
            appendLine(
                "Panne connue côté service (recherche de films et séries d'iTunes, https://developer.apple.com/forums/thread/848610) : " +
                    known.joinToString(", ") + ".",
            )
        }
    }

    @Test fun everyDatabaseAnswers() = runBlocking {
        assumeTrue(System.getenv("PARTAGE_VEILLE_MEDIAS") == "1")
        val checks = checks()
        val answers = checks.map { (name, check) -> runCatching { check() }.let { Answer(name, it.getOrNull(), it.exceptionOrNull()?.message ?: "?") } }
        val failing = answers.filter { (it.n ?: 0) == 0 }
        val known = failing.filter { it.name in KNOWN_UPSTREAM }.map { it.name }
        val unreachable = failing.filter { it.name !in KNOWN_UPSTREAM && it.n == null && ci(it.why) }.map { it.name }
        val dead = failing.map { it.name } - known.toSet() - unreachable.toSet()
        val report = report(answers, dead, unreachable, known)
        System.getenv("PARTAGE_VEILLE_RAPPORT")?.let { File(it).writeText(report) }
        println(report)
        if (dead.isNotEmpty()) throw AssertionError("Bases sans réponse lisible : " + dead.joinToString(", "))
    }
}
