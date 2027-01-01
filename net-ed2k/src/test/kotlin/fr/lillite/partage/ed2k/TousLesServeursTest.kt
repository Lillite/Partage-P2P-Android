package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong

/** SV-30 to SV-40: the servers the user picks, up to all of them, without ever insisting. */
class TousLesServeursTest {
    private val root: File = Files.createTempDirectory("tous-serveurs").toFile()
    private val fakes = ArrayList<FakeEd2kServer>()
    private val ahead = AtomicLong()
    private var engine: Ed2kEngine? = null
    private lateinit var list: ServerList

    @After fun tearDown() {
        engine?.close()
        fakes.forEach { it.close() }
        root.deleteTree()
    }

    private fun waitFor(ms: Long = 20_000, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("délai dépassé : $what")
            Thread.sleep(50)
        }
    }

    private fun id(i: Int) = "127.0.0.1:${fakes[i].port}"

    /** [n] servers, the first one the main one, all seen alive lately. */
    private fun servers(n: Int) {
        repeat(n) { fakes += FakeEd2kServer("S$it") }
        list = ServerList(File(root, "data/server.met"), { emptyList() })
        list.load()
        repeat(n) {
            list.add(ServerEntry("S$it", "127.0.0.1", fakes[it].port, priority = if (it == 0) ServerPriority.HIGH else ServerPriority.NORMAL))
            list.onConnected(id(it), users = 1_000L - it)
        }
    }

    private fun start(secondary: Int, now: () -> Long = { System.currentTimeMillis() + ahead.get() }) = Ed2kEngine(
        File(root, "data"), File(root, "dl"), serverList = list, bundledNodes = { null },
        options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false),
        serverPolicy = { ServerPolicy(secondary = secondary, udpSources = false) }, serverClock = now,
    ).also { engine = it; it.start() }

    private fun Ed2kEngine.linked() = (listOfNotNull(state.value.server) + state.value.secondary).map { it.server.name }.toSet()
    private fun logins() = fakes.sumOf { it.logins.get() }

    @Test fun allServersOneByOneAndEachGetsTheSharesOnce() {
        servers(13)
        val e = start(ServerPolicy.ALL_SERVERS)
        waitFor(what = "principal et trois serveurs") { e.linked().size == 4 }
        Thread.sleep(3_000)
        assertEquals("rien de plus avant 15 secondes", 4, logins())
        // each step of 15 s brings one login, never two
        for (n in 5..13) {
            ahead.addAndGet(Ed2kServers.SECONDARY_GAP)
            waitFor(what = "serveur $n") { e.linked().size == n }
            assertEquals(n, logins())
        }
        waitFor(what = "partages publiés partout") { fakes.all { it.offers.get() >= 1 } }
        Thread.sleep(1_500)
        assertEquals("une liste de partages par serveur", List(13) { 1 }, fakes.map { it.offers.get() })
    }

    @Test fun alwaysIsAboveTheNumberAndNeverIsNeverJoined() {
        servers(5)
        list.setLink(id(3), ServerLinkChoice.ALWAYS)
        list.setLink(id(4), ServerLinkChoice.ALWAYS)
        list.setLink(id(0), ServerLinkChoice.NEVER)
        val e = start(secondary = 0)
        waitFor(what = "les serveurs choisis") { e.linked() == setOf("S1", "S3", "S4") }
        Thread.sleep(2_500)
        assertEquals(setOf("S1", "S3", "S4"), e.linked())
        assertEquals(0, fakes[0].logins.get())

        // set to « Never » while in use: left at once, and not called back when the main one goes away
        list.setLink(id(3), ServerLinkChoice.NEVER)
        waitFor(what = "serveur quitté") { e.linked() == setOf("S1", "S4") }
        fakes[1].close()
        waitFor(what = "autre principal") { e.state.value.server?.server?.name == "S4" }
        ahead.addAndGet(10 * 60_000L)
        Thread.sleep(2_500)
        assertEquals(0, fakes[0].logins.get())
        assertEquals(1, fakes[3].logins.get())

        // « Connect » is the user's word
        e.connect(list.get(id(0))!!)
        waitFor(what = "connexion demandée") { e.state.value.server?.server?.name == "S0" }
        assertEquals(ServerLinkChoice.AUTO, list.get(id(0))!!.link)
    }

    @Test fun theChoiceIsKept() {
        servers(3)
        list.setLink(id(1), ServerLinkChoice.ALWAYS)
        list.setLink(id(2), ServerLinkChoice.NEVER)
        list.save()
        val again = ServerList(File(root, "data/server.met"), { emptyList() })
        again.load()
        fun links() = (0..2).map { again.get(id(it))?.link }
        val wanted = listOf(ServerLinkChoice.AUTO, ServerLinkChoice.ALWAYS, ServerLinkChoice.NEVER)
        assertEquals(wanted, links())
        again.merge(again.servers.value.map { it.copy(link = ServerLinkChoice.AUTO) }, ServerOrigin.DIRECTORY)
        assertEquals("liste mise à jour", wanted, links())
        assertFalse(again.candidates().any { it.id == id(2) })
        // grouped actions: « Never » stays, then everything goes back to automatic
        assertEquals(1, again.setLinkOfAll(true))
        assertEquals(listOf(ServerLinkChoice.ALWAYS, ServerLinkChoice.ALWAYS, ServerLinkChoice.NEVER), links())
        assertEquals(3, again.setLinkOfAll(false))
        assertEquals(List(3) { ServerLinkChoice.AUTO }, links())
    }

    @Test fun choicesKeepADeadServerAndAllLeavesRiskyOnes() {
        val dead = ServerEntry("Mort", "9.9.9.9", 4661)
        val fake = ServerEntry("Razorback 2", "9.9.9.8", 4661)
        list = ServerList(File(root, "data/server.met"), { emptyList() })
        list.load()
        list.merge(listOf(dead, dead.copy(host = "9.9.9.7"), fake), ServerOrigin.DIRECTORY)
        assertTrue(list.isRisky(fake.id))
        list.setLinkOfAll(true)
        assertEquals(ServerLinkChoice.AUTO, list.get(fake.id)!!.link)
        list.setLink("9.9.9.7:4661", ServerLinkChoice.AUTO)
        repeat(3) { list.onFailure(dead.id); list.onFailure("9.9.9.7:4661") }
        list.pruneDead()
        assertEquals(ServerLinkChoice.ALWAYS, list.get(dead.id)?.link)
        assertEquals(null, list.get("9.9.9.7:4661"))
        // chosen behind the warning: used, and still shown as less safe
        list.setLink(fake.id, ServerLinkChoice.ALWAYS)
        assertTrue(list.candidates().any { it.id == fake.id })
        assertTrue(list.isRisky(fake.id))
    }

    @Test fun aServerThatRefusesIsLeftAlone() {
        servers(3)
        fakes[2].refusal = ""
        val e = start(secondary = 2)
        waitFor(what = "les deux qui acceptent") { e.linked() == setOf("S0", "S1") }
        // tried again after 2 min, 30 min, 2 h and a day, then no more
        for ((n, minutes) in listOf(2L, 30L, 120L, 1440L, 0L).withIndex()) {
            waitFor(what = "essai ${n + 1}") { fakes[2].logins.get() == n + 1 }
            Thread.sleep(1_500)
            ahead.addAndGet(Ed2kServers.JUDGE_AFTER + 1_000)
            waitFor(what = "refus ${n + 1}") { e.state.value.restingServers.singleOrNull()?.refusals == n + 1 }
            assertEquals(n + 1, fakes[2].logins.get())
            list.onConnected(id(2)) // it still answers by UDP: only the rest holds us back
            ahead.addAndGet(minutes * 60_000)
        }
        assertTrue(e.state.value.restingServers.single().stopped)
        assertEquals(5, fakes[2].logins.get())
        assertEquals(RefusalKind.REFUSED, e.state.value.restingServers.single().kind)
        ahead.addAndGet(48 * 3_600_000L)
        Thread.sleep(2_500)
        assertEquals(5, fakes[2].logins.get())
        // « Try again »
        fakes[2].refusal = null
        e.retryServer(id(2))
        waitFor(what = "nouvel essai accepté") { "S2" in e.linked() }
        assertTrue(e.state.value.restingServers.isEmpty())
    }

    @Test fun aBanIsNeverInsistedOnEvenAfterARestart() {
        servers(3)
        fakes[2].refusal = "ERROR : Your IP has been banned from this server"
        start(secondary = 2).let { e ->
            waitFor(what = "bannissement affiché") { e.state.value.restingServers.singleOrNull()?.kind == RefusalKind.BANNED }
            assertTrue("banned" in e.state.value.restingServers.single().said)
            e.close()
        }
        ahead.addAndGet(72 * 3_600_000L)
        val e = start(secondary = 2)
        waitFor(what = "les deux autres") { e.linked() == setOf("S0", "S1") }
        Thread.sleep(3_000)
        assertEquals(1, fakes[2].logins.get())
        assertTrue(e.state.value.restingServers.single().stopped)
    }

    @Test fun aNetworkThatDropsIsNoRefusal() {
        servers(3)
        val e = start(secondary = 2)
        waitFor(what = "tous connectés") { e.linked().size == 3 }
        fakes.forEach { it.close() }
        waitFor(what = "tous coupés") { e.linked().isEmpty() }
        repeat(8) { ahead.addAndGet(5_000); Thread.sleep(500) }
        assertEquals(emptyList<ServerRest>(), e.state.value.restingServers)
    }
}
