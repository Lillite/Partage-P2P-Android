package fr.lillite.partage.core.trackers

import fr.lillite.partage.core.trackers.CatalogLoader.Companion.Fetched
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

/**
 * Ticket 82 : une liste lente un jour sur deux (délai de connexion dépassé) ou en panne passagère
 * (HTTP 5xx) est redemandée une fois avant d'être déclarée injoignable ; un refus (HTTP 4xx,
 * redirection vers un autre site) ne l'est pas. Les miroirs sont toujours essayés dans l'ordre.
 */
class CatalogMirrorsTest {
    private val corps = "udp://tracker.example:1337/announce\n".toByteArray()

    /** Faux téléchargement : chaque adresse donne, appel après appel, les réponses de sa file. */
    private class Faux(vararg reponses: Pair<String, List<() -> Fetched>>) {
        private val files = reponses.associate { (u, l) -> u to ArrayDeque(l) }
        val appels = ArrayList<String>()
        fun lire(url: String): Fetched {
            appels += url
            return files.getValue(url).removeFirst()()
        }
    }

    private fun ok() = { Fetched(corps, null) }
    private fun code(c: String) = { Fetched(null, c) }
    private fun delai(): () -> Fetched = { throw SocketTimeoutException("Connect timed out") }

    @Test fun aListThatTimesOutOnceIsReadOnTheSecondRound() {
        val f = Faux("https://a/l" to listOf(delai(), ok()))
        val r = CatalogLoader.fetchMirrors(listOf("https://a/l"), pauseMs = 0, fetchOne = f::lire)
        assertArrayEquals(corps, r.body)
        assertEquals("https://a/l", r.from)
        assertEquals(2, r.rounds)
        assertEquals(listOf("https://a/l", "https://a/l"), f.appels)
    }

    @Test fun aServerErrorIsAskedOnceMoreThenReported() {
        val f = Faux("https://a/l" to listOf(code("HTTP 500 Internal Server Error"), code("HTTP 500 Internal Server Error")))
        val r = CatalogLoader.fetchMirrors(listOf("https://a/l"), pauseMs = 0, fetchOne = f::lire)
        assertNull(r.body)
        assertEquals("HTTP 500 Internal Server Error", r.reason)
        assertEquals(2, r.rounds)
        assertEquals(2, f.appels.size)
    }

    @Test fun aRefusalIsFinalAndNotAskedAgain() {
        val f = Faux("https://a/l" to listOf(code("HTTP 403 Forbidden")))
        val r = CatalogLoader.fetchMirrors(listOf("https://a/l"), pauseMs = 0, fetchOne = f::lire)
        assertNull(r.body)
        assertEquals("HTTP 403 Forbidden", r.reason)
        assertEquals(1, r.rounds)
        assertEquals(listOf("https://a/l"), f.appels)
    }

    @Test fun theNextMirrorIsUsedBeforeAnyPause() {
        val f = Faux("https://a/l" to listOf(delai()), "https://b/l" to listOf(ok()))
        val r = CatalogLoader.fetchMirrors(listOf("https://a/l", "https://b/l"), pauseMs = 0, fetchOne = f::lire)
        assertEquals("https://b/l", r.from)
        assertEquals(1, r.rounds)
        assertEquals(listOf("https://a/l", "https://b/l"), f.appels)
    }

    @Test fun anErrorThatIsNotInputOutputIsNotAskedAgain() {
        val f = Faux("https://a/l" to listOf({ throw IllegalArgumentException("adresse invalide") }))
        val r = CatalogLoader.fetchMirrors(listOf("https://a/l"), pauseMs = 0, fetchOne = f::lire)
        assertNull(r.body)
        assertEquals("IllegalArgumentException : adresse invalide", r.reason)
        assertEquals(1, r.rounds)
        assertEquals(1, f.appels.size)
    }

    @Test fun aServerErrorOnOneMirrorAsksThemAllAgainAndKeepsTheLastReason() {
        val f = Faux(
            "https://a/l" to listOf(code("HTTP 503 Service Unavailable"), code("HTTP 503 Service Unavailable")),
            "https://b/l" to listOf(code("HTTP 404 Not Found"), code("HTTP 404 Not Found")),
        )
        val r = CatalogLoader.fetchMirrors(listOf("https://a/l", "https://b/l"), pauseMs = 0, fetchOne = f::lire)
        assertEquals("HTTP 404 Not Found", r.reason)
        assertEquals(2, r.rounds)
        assertEquals(listOf("https://a/l", "https://b/l", "https://a/l", "https://b/l"), f.appels)
    }

    @Test fun aListWithoutMirrorGivesNothingAtOnce() {
        val r = CatalogLoader.fetchMirrors(emptyList(), pauseMs = 60_000) { error("jamais appelé") }
        assertNull(r.body)
        assertNull(r.reason)
        assertEquals(1, r.rounds)
    }

    @Test fun theTimeOutReasonKeepsItsExceptionName() {
        val f = Faux("https://a/l" to listOf(delai(), delai()))
        val r = CatalogLoader.fetchMirrors(listOf("https://a/l"), pauseMs = 0, fetchOne = f::lire)
        assertEquals("SocketTimeoutException : Connect timed out", r.reason)
        assertEquals(2, r.rounds)
        assertEquals(2, f.appels.size)
    }

    @Test fun theRobotWaitsBeforeTheSecondRound() {
        val f = Faux("https://a/l" to listOf(delai(), ok()))
        val debut = System.nanoTime()
        CatalogLoader.fetchMirrors(listOf("https://a/l"), pauseMs = 200, fetchOne = f::lire)
        assertTrue((System.nanoTime() - debut) / 1_000_000 >= 200)
    }
}
