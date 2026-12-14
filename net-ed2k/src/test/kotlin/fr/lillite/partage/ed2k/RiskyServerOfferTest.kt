package fr.lillite.partage.ed2k

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * SV-15 : connecté à un serveur moins sûr (choisi par l'utilisateur) et à un serveur sûr, la liste
 * des fichiers partagés ne part que vers le serveur sûr ; sans la protection, elle part vers les deux.
 */
class RiskyServerOfferTest {
    private val root: File = Files.createTempDirectory("risky").toFile()
    private val fakes = CopyOnWriteArrayList<FakeEd2kServer>()
    private var engine: Ed2kEngine? = null

    @After fun tearDown() {
        engine?.close()
        fakes.forEach { it.close() }
        root.deleteRecursively()
    }

    private fun waitFor(ms: Long = 20_000, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("délai dépassé : $what")
            Thread.sleep(100)
        }
    }

    private fun run(protect: Boolean): Pair<FakeEd2kServer, FakeEd2kServer> {
        val risky = FakeEd2kServer("R").also { fakes += it }
        val safe = FakeEd2kServer("S").also { fakes += it }
        val list = ServerList(File(root, "data$protect/server.met"), { emptyList() })
        list.load()
        // A clone of a seized name, added by the user: used, but shown as less safe.
        list.add(ServerEntry("Razorback 2", "127.0.0.1", risky.port, priority = ServerPriority.HIGH))
        list.add(ServerEntry("Sûr", "127.0.0.1", safe.port))
        list.rules = ServerListRules(protectSharesOnRisky = protect)
        assertTrue(list.isRisky("127.0.0.1:${risky.port}"))
        val e = Ed2kEngine(
            File(root, "data$protect"), File(root, "dl$protect"), serverList = list, bundledNodes = { null },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false),
            serverPolicy = { ServerPolicy(secondary = 1, udpSources = false) },
        )
        engine = e
        e.start()
        waitFor(what = "connexion aux deux serveurs") { e.state.value.server != null && e.state.value.secondary.isNotEmpty() }
        return risky to safe
    }

    @Test fun sharedFilesAreNotPublishedOnALessSafeServer() {
        val (risky, safe) = run(protect = true)
        waitFor(what = "publication sur le serveur sûr") { safe.offered >= 0 }
        Thread.sleep(1_500)
        assertEquals(-1, risky.offered)
    }

    @Test fun withoutTheProtectionBothServersGetTheList() {
        val (risky, safe) = run(protect = false)
        waitFor(what = "publication sur les deux serveurs") { safe.offered >= 0 && risky.offered >= 0 }
    }
}
