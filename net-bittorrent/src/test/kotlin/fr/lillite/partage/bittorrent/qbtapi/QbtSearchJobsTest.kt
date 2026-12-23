package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSnapshot
import fr.lillite.partage.core.SourceState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** LE-23: search/ of the qBittorrent API on the app's merged search. */
class QbtSearchJobsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val asked = java.util.concurrent.CopyOnWriteArrayList<Pair<SearchQuery, Set<String>?>>()

    private val ops = object : QbtPluginOps {
        val enabled = mutableMapOf("piratebay" to true, "nyaa" to true)
        override fun list() = enabled.map { (n, on) -> QbtPluginInfo(n, n.uppercase(), "https://$n.example", "1.0", on, listOf("all", "anime")) }
        override fun install(sources: List<String>) = Unit
        override fun uninstall(names: List<String>) = Unit
        override fun enable(names: List<String>, on: Boolean) = names.forEach { enabled[it] = on }
        override fun update() = Unit
    }

    private fun hit(t: String, seeds: Int, all: Int) = MergedHit(
        key = t, title = t, size = 1000L * seeds,
        links = listOf(SearchHit(t, 1000L * seeds, "magnet:?xt=urn:btih:" + "a".repeat(40), NetworkId.BITTORRENT, "piratebay", pageUrl = "https://p.example/$t", published = 1_700_000_000_000)),
        networks = setOf(NetworkId.BITTORRENT), origins = setOf("piratebay"), sources = all, completeSources = seeds, score = 1.0,
    )

    private fun finished(q: SearchQuery, n: Int) = SearchSnapshot(q, (1..n).map { hit("r$it", it, it + 2) }, mapOf("piratebay" to SourceState.Done(n)))

    @After fun end() = scope.cancel()

    private fun waitStopped(jobs: QbtSearchJobs, id: Int) {
        val until = System.currentTimeMillis() + 5000
        while (jobs.status(id)[0].jsonObject["status"]!!.jsonPrimitive.content != "Stopped") {
            if (System.currentTimeMillis() > until) fail("recherche $id jamais finie")
            Thread.sleep(20)
        }
    }

    private fun errorCode(block: () -> Unit): Int {
        try {
            block()
        } catch (e: HttpError) {
            return e.code
        }
        return -1
    }

    @Test fun startStatusResultsAndPages() {
        val jobs = QbtSearchJobs({ q, names -> flowOf(finished(q, 7)).also { asked += q to names } }, ops, scope)
        val id = jobs.start("debian", "anime", listOf("enabled"))
        waitStopped(jobs, id)
        assertEquals(Category.VIDEO, asked.single().first.category)
        assertEquals(null, asked.single().second)
        val all = jobs.results(id, 0, 0)
        assertEquals(7, all["total"]!!.jsonPrimitive.int)
        val first = all["results"]!!.jsonArray[0].jsonObject
        assertEquals("r1", first["fileName"]!!.jsonPrimitive.content)
        assertEquals(1, first["nbSeeders"]!!.jsonPrimitive.int)
        assertEquals(2, first["nbLeechers"]!!.jsonPrimitive.int)
        assertEquals(1_700_000_000L, first["pubDate"]!!.jsonPrimitive.long)
        assertEquals("https://p.example/r1", first["descrLink"]!!.jsonPrimitive.content)
        val page = jobs.results(id, 2, 3)["results"]!!.jsonArray
        assertEquals(listOf("r4", "r5"), page.map { it.jsonObject["fileName"]!!.jsonPrimitive.content })
        // a negative offset counts from the end, like qBittorrent
        assertEquals("r7", jobs.results(id, 1, -1)["results"]!!.jsonArray.single().jsonObject["fileName"]!!.jsonPrimitive.content)
        jobs.delete(id)
        assertEquals(0, jobs.status(null).size)
        assertEquals(404, errorCode { jobs.results(id, 0, 0) })
    }

    @Test fun namedPluginsOnlyAndAll() {
        val jobs = QbtSearchJobs({ q, names -> flowOf(finished(q, 1)).also { asked += q to names } }, ops, scope)
        waitStopped(jobs, jobs.start("x", "all", listOf("nyaa")))
        assertEquals(setOf("nyaa"), asked.last().second)
        waitStopped(jobs, jobs.start("x", "all", listOf("all")))
        assertEquals(setOf("piratebay", "nyaa"), asked.last().second)
        assertEquals(400, errorCode { jobs.start("x", "all", listOf("inconnu")) })
    }

    @Test fun fiveAtOnceThenRefusedAndStop() {
        val never: Flow<SearchSnapshot> = flow { awaitCancellation() }
        val jobs = QbtSearchJobs({ _, _ -> never }, ops, scope)
        val ids = (1..5).map { jobs.start("q$it", "all", emptyList()) }
        assertEquals(409, errorCode { jobs.start("q6", "all", emptyList()) })
        jobs.stop(ids[0])
        assertEquals("Stopped", jobs.status(ids[0])[0].jsonObject["status"]!!.jsonPrimitive.content)
        assertTrue(jobs.start("q6", "all", emptyList()) > 0)
    }

    @Test fun pluginsInQbittorrentShape() {
        val jobs = QbtSearchJobs({ q, _ -> flowOf(finished(q, 0)) }, ops, scope)
        jobs.enable(listOf("nyaa"), false)
        val p = jobs.plugins().map { it.jsonObject }
        val nyaa = p.first { it["name"]!!.jsonPrimitive.content == "nyaa" }
        assertEquals("false", nyaa["enabled"]!!.jsonPrimitive.content)
        assertEquals("Anime", nyaa["supportedCategories"]!!.jsonArray[1].jsonObject["name"]!!.jsonPrimitive.content)
    }
}
