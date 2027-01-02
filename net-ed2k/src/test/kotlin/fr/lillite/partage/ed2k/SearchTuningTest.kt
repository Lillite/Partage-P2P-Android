package fr.lillite.partage.ed2k

import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-2, RS-5, RS-6, RS-7: what the eMule searches ask, with no network. */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchTuningTest {
    /** RS-2: every word of the query (3 at most, longest first); the longest alone as before when off. */
    @Test fun kadLooksUpEveryWordThreeAtMost() {
        // longest first in bytes (« été » is 5 bytes in UTF-8), the ties in their order
        assertEquals(listOf("vacances", "été", "film"), SearchTuning.kadWords("film vacances 2019 été", every = true))
        assertEquals(3, SearchTuning.kadWords("alpha bravo charlie delta", every = true).size)
        assertEquals(listOf("vacances"), SearchTuning.kadWords("film vacances", every = false))
        // words under 3 bytes are never Kad keywords
        assertEquals(listOf("film"), SearchTuning.kadWords("le film", every = true))
    }

    /** RS-6: the other spelling of a word: without accents, or the accented one seen in names. */
    @Test fun accentVariantsBothWays() {
        assertEquals("ete", SearchTuning.accentVariant("été") { null })
        assertEquals("noël", SearchTuning.accentVariant("noel") { if (it == "noel") "Noël" else null })
        assertNull(SearchTuning.accentVariant("film") { null })
        // under 3 bytes once without accents: no Kad keyword
        assertNull(SearchTuning.accentVariant("çà") { null })
    }

    /** RS-2, RS-6: the plans of a query; a spelling variant sends its own spelling in the expression. */
    @Test fun kadPlansCoverEveryWordAndSpelling() {
        val q = SearchQuery("concert été")
        val plans = Ed2kEngine.kadPlans(q, SearchTuning.ALL) { null }
        // « été » as typed (the search of before asked for « ete » only), then « ete »
        assertEquals(listOf("concert", "été", "ete"), plans.map { it.keyword })
        assertEquals("été", plans.last().variant)
        // the search of before: the longest word alone, same expression as kadQuery
        val before = Ed2kEngine.kadPlans(q, SearchTuning.BEFORE) { null }
        assertEquals(listOf(Ed2kEngine.kadQuery(q)!!.keyword), before.map { it.keyword })
        fun bytes(p: Ed2kEngine.Companion.KadPlan): ByteArray {
            val e = p.expression!!
            val b = java.nio.ByteBuffer.allocate(e.bytesCount()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            e.put(b)
            return b.array()
        }
        assertTrue(String(bytes(plans.last()), Charsets.UTF_8).contains("ete"))
        assertTrue(String(bytes(plans.first()), Charsets.UTF_8).contains("été"))
    }

    /** RS-6: the variant changes its own word only; RS-2, RS-6: 4 Kad lookups a page at most. */
    @Test fun aVariantChangesItsWordOnlyAndPlansAreCapped() {
        val plans = Ed2kEngine.kadPlans(SearchQuery("ete complete"), SearchTuning.ALL) { if (it == "ete") "été" else null }
        val v = plans.first { it.keyword == "été" }
        val e = v.expression!!
        val b = java.nio.ByteBuffer.allocate(e.bytesCount()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        e.put(b)
        val text = String(b.array(), Charsets.UTF_8)
        assertTrue(text.contains("complete"))
        assertTrue(!text.contains("complété"))
        val many = Ed2kEngine.kadPlans(SearchQuery("concerts été hiver noël"), SearchTuning.ALL) { null }
        assertEquals(SearchTuning.MAX_KAD_PLANS, many.size)
        // the search of before stays first and is never cut, even when its word has accents
        listOf("noël été télé", "été", "film télé été noël").forEach { text ->
            val q = SearchQuery(text)
            val p = Ed2kEngine.kadPlans(q, SearchTuning.ALL) { null }
            assertEquals(text, Ed2kEngine.kadQuery(q)!!.keyword, p.first().keyword)
            assertTrue(text, p.size <= SearchTuning.MAX_KAD_PLANS)
        }
        // « été » typed: the plain « ete » (the search of before) then « été » as its other spelling
        assertEquals(listOf("ete" to null, "été" to "ete"), Ed2kEngine.kadPlans(SearchQuery("été"), SearchTuning.ALL) { null }.map { it.keyword to it.variant })
    }

    /** The defaults are the bench's verdict: RS-1 and RS-4 on (their 10 % shown), the others off. */
    @Test fun onByDefaultOnlyWhatTheBenchKept() {
        assertEquals(SearchTuning.BEFORE.copy(allServers = true, directTolerance = true), SearchTuning())
        assertEquals(KadConfig().search, SearchTuning())
    }

    /** RS-5: answers still coming: listened to on up to 60 s in all; then the caller keeps what came. */
    @Test fun aSearchStillAnsweringIsListenedToUpTo60s() = runTest {
        val done = CompletableDeferred<Int>()
        var last = 0L
        val feeder = launch {
            while (true) {
                last = currentTime
                kotlinx.coroutines.delay(3_000)
            }
        }
        val got = KadWait.listenOn(done, started = 0L, lastAt = { last }, clock = { currentTime })
        feeder.cancel()
        assertNull(got)
        assertEquals(KadWait.MAX_MS, currentTime)
    }

    /** RS-5: no answer for 10 s: the search is over at once; one that ends meanwhile gives its list. */
    @Test fun aQuietSearchStopsAfter10sAndAnEndingOneGivesItsAnswers() = runTest {
        val quiet = CompletableDeferred<Int>()
        assertNull(KadWait.listenOn(quiet, started = 0L, lastAt = { 0L }, clock = { currentTime }))
        assertEquals(KadWait.QUIET_MS, currentTime)
        val ending = CompletableDeferred<Int>()
        launch {
            kotlinx.coroutines.delay(2_000)
            ending.complete(7)
        }
        assertEquals(7, KadWait.listenOn(ending, started = currentTime, lastAt = { currentTime }, clock = { currentTime }))
    }

    /** RS-7: the servers silent 8 s after the last send get the request once more, the others never. */
    @Test fun udpResendGoesOnceToTheSilentServersOnly() {
        val targets = listOf("a", "b", "c").map { ServerEntry(it, "192.0.2.${it[0].code % 250}", 4661) }
        val sent = ArrayList<String>()
        val answered = HashSet<String>()
        val resent = HashSet<String>()
        var slept = 0L
        val send = { e: ServerEntry ->
            sent += e.id
            if (e.id == targets[0].id) answered += e.id
        }
        Ed2kServers.globalSends(targets, { true }, send, answered, resent, resend = true, sleep = { slept += it })
        assertEquals(targets.map { it.id } + targets.drop(1).map { it.id }, sent)
        assertEquals(targets.drop(1).map { it.id }.toSet(), resent)
        assertTrue(slept >= Ed2kServers.RESEND_AFTER_MS)
        // a server not seen answering UDP searches lately is never asked twice (silence may mean « no file »)
        sent.clear()
        Ed2kServers.globalSends(targets, { true }, { e -> sent += e.id }, emptySet(), HashSet(), resend = true, sleep = { }) { it.id != targets[2].id }
        assertEquals(targets.map { it.id } + targets[0].id + targets[1].id, sent)
        // off (the search of before): one send each
        sent.clear()
        Ed2kServers.globalSends(targets, { true }, { e -> sent += e.id }, emptySet(), HashSet(), resend = false, sleep = { })
        assertEquals(targets.map { it.id }, sent)
    }

    /** RS-189: « Chercher encore plus » looks up every word and spelling, then the files published under an added word. */
    @Test fun furtherPlansGoToOtherNodes() {
        val q = SearchQuery("concert été")
        assertEquals(listOf("concert", "été", "ete"), Ed2kEngine.furtherPlans(q, null) { null }.map { it.keyword })
        val added = Ed2kEngine.furtherPlans(q, "Paris") { null }
        // the added word is the one looked up, the nodes still filter on the words typed
        assertEquals(listOf("paris"), added.map { it.keyword })
        assertTrue(added.single().expression != null)
        // too short to be a Kad keyword: no request at all
        assertTrue(Ed2kEngine.furtherPlans(q, "ab") { null }.isEmpty())
    }
}
