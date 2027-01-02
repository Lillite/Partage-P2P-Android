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

    private fun start(secondary: Int, udp: Boolean = false) = Ed2kEngine(
        File(root, "data"), File(root, "dl"), serverList = list, bundledNodes = { null },
        options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false, serverPingSeconds = 1),
        serverPolicy = { ServerPolicy(secondary = secondary, udpSources = udp) }, serverClock = { System.currentTimeMillis() + ahead.get() },
    ).also {
        engine = it
        it.start()
    }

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
        repeat(3) {
            list.onFailure(dead.id)
            list.onFailure("9.9.9.7:4661")
        }
        list.pruneDead()
        assertEquals(ServerLinkChoice.ALWAYS, list.get(dead.id)?.link)
        assertEquals(null, list.get("9.9.9.7:4661"))
        // chosen behind the warning: used, and still shown as less safe
        list.setLink(fake.id, ServerLinkChoice.ALWAYS)
        assertFalse("sans l'avertissement, rien", list.candidates().any { it.id == fake.id })
        list.choose(fake.id, ServerLinkChoice.ALWAYS)
        assertFalse("toujours pas confirmé", list.candidates().any { it.id == fake.id })
        list.choose(fake.id, ServerLinkChoice.ALWAYS, accepted = true)
        assertTrue(list.candidates().any { it.id == fake.id })
        assertTrue(list.isRisky(fake.id))
        list.choose(fake.id, ServerLinkChoice.AUTO)
        assertFalse(list.candidates().any { it.id == fake.id })
        // a downloaded or imported list brings no choice of its own
        val met = ServerMet.write(listOf(ServerEntry("X", "9.9.9.6", 4661, forced = true, link = ServerLinkChoice.ALWAYS)))
        list.import(met)
        assertEquals(ServerLinkChoice.AUTO, list.get("9.9.9.6:4661")!!.link)
        assertFalse(list.get("9.9.9.6:4661")!!.forced)
    }

    @Test fun neverHoldsUnderBothNamesAndByUdp() {
        servers(3)
        val file = File(root, "data/server.met").apply { parentFile.mkdirs() }
        file.writeBytes(ServerMet.write(list.servers.value + ServerEntry("S2", "localhost", fakes[2].port)))
        list = ServerList(file, { emptyList() }).also { it.load() }
        list.choose("localhost:${fakes[2].port}", ServerLinkChoice.NEVER)
        assertEquals(ServerLinkChoice.NEVER, list.get(id(2))!!.link)
        val packets = List(3) { java.util.concurrent.atomic.AtomicInteger() }
        val sockets = fakes.mapIndexed { i, f ->
            java.net.DatagramSocket(java.net.InetSocketAddress("127.0.0.1", f.port + 4)).also { s ->
                val count = {
                    while (true) {
                        s.receive(java.net.DatagramPacket(ByteArray(2048), 2048))
                        packets[i].incrementAndGet()
                    }
                }
                Thread { runCatching(count) }.apply { isDaemon = true }.start()
            }
        }
        try {
            val e = start(ServerPolicy.ALL_SERVERS, udp = true)
            waitFor(what = "les autres interrogés") { e.linked().size == 2 && packets[0].get() > 0 && packets[1].get() > 0 }
            Thread.sleep(3_000)
            assertEquals(0, packets[2].get())
            assertEquals(0, fakes[2].logins.get())
        } finally {
            sockets.forEach { it.close() }
        }
    }

    @Test fun aServerPickedByHandThatCutsIsNotCalledBackAtOnce() {
        servers(3)
        val e = start(secondary = 1)
        waitFor(what = "connectés") { e.linked().size == 2 }
        e.connect(list.get(id(2))!!)
        waitFor(what = "serveur choisi") { e.state.value.server?.server?.name == "S2" }
        fakes[2].dropClients()
        waitFor(what = "un autre prend la place") { e.state.value.server?.server?.name.let { it != null && it != "S2" } }
        waitFor(what = "coupure notée") { e.state.value.restingServers.singleOrNull()?.kind == RefusalKind.CUT }
        assertEquals(1, fakes[2].logins.get())
    }

    @Test fun aBanAnnouncedLaterIsNotForgotten() {
        servers(3)
        val e = start(secondary = 2)
        waitFor(what = "connectés") { e.linked().size == 3 }
        ahead.addAndGet(11 * 60_000L)
        Thread.sleep(1_500)
        fakes[2].say("You have been banned")
        waitFor(what = "bannissement noté") { e.state.value.restingServers.singleOrNull()?.stopped == true }
        Thread.sleep(2_500)
        fakes[2].dropClients()
        waitFor(what = "lien fermé") { e.linked().size == 2 }
        ahead.addAndGet(3 * 24 * 3_600_000L)
        Thread.sleep(3_000)
        assertEquals(1, fakes[2].logins.get())
    }

    @Test fun linksCutTogetherAreTheNetworkAndNoRefusal() {
        servers(4)
        val e = start(secondary = 3)
        waitFor(what = "connectés") { e.linked().size == 4 }
        fakes[1].dropClients()
        fakes[2].dropClients()
        waitFor(what = "deux liens fermés") { e.linked().size == 2 }
        Thread.sleep(3_000)
        ahead.addAndGet(Ed2kServers.JUDGE_AFTER + 1_000)
        Thread.sleep(2_500)
        assertEquals(emptyList<ServerRest>(), e.state.value.restingServers)
        // the cause is unknown: twice the usual two minutes
        ahead.addAndGet(2 * Ed2kServers.RETRY_DELAY)
        waitFor(what = "tous de retour") { e.linked().size == 4 }
    }

    @Test fun aServerAlwaysJoinedBecomesTheMainOneWhenItIsLost() {
        servers(3)
        repeat(3) { list.setLink(id(it), ServerLinkChoice.ALWAYS) }
        val e = start(secondary = 0)
        waitFor(what = "connectés") { e.linked().size == 3 }
        fakes[0].close()
        waitFor(what = "deuxième principal") { e.state.value.server?.server?.name.let { it == "S1" || it == "S2" } }
        val second = e.state.value.server!!.server.name
        fakes[second.last().digitToInt()].close()
        ahead.addAndGet(Ed2kServers.PROMOTION_GAP)
        val third = if (second == "S1") "S2" else "S1"
        waitFor(what = "troisième principal") { e.state.value.server?.server?.name == third }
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
        repeat(8) {
            ahead.addAndGet(5_000)
            Thread.sleep(500)
        }
        assertEquals(emptyList<ServerRest>(), e.state.value.restingServers)
    }

    @Test fun aRefusedPromotionKeepsTheOtherLinks() {
        servers(5)
        val e = start(ServerPolicy.ALL_SERVERS)
        waitFor(what = "principal et trois serveurs") { e.linked().size == 4 }
        ahead.addAndGet(Ed2kServers.SECONDARY_GAP)
        waitFor(what = "tous") { e.linked().size == 5 }
        // from now on every new login is refused; the links in place stay
        fakes.forEach { it.refusal = "" }
        fakes[0].close()
        waitFor(what = "essai refusé") { e.linked().size == 3 }
        Thread.sleep(3_000)
        assertEquals("les autres liens restent", 3, e.linked().size)
        assertEquals("un seul essai", 6, fakes.sumOf { it.logins.get() })
    }

    @Test fun theOnlyServerThatRefusesIsNotHammered() {
        servers(1)
        fakes[0].refusal = ""
        start(secondary = 3)
        waitFor(what = "premier essai") { fakes[0].logins.get() == 1 }
        // six hours, a minute at a time
        repeat(360) {
            ahead.addAndGet(60_000)
            Thread.sleep(50)
        }
        Thread.sleep(1_500)
        val n = fakes[0].logins.get()
        assertTrue("$n essais en 6 heures", n in 2..14)
    }
}
