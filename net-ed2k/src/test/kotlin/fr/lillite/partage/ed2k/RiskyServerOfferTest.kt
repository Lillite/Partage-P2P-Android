package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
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
        root.deleteTree()
    }

    private fun waitFor(ms: Long = 20_000, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("délai dépassé : $what")
            Thread.sleep(100)
        }
    }

    /**
     * A clone of a seized name on [risky], learnt from a list (not chosen), reached by the user's
     * one-off connection; a server the user added on [safe]. [chosen]: the user added the clone.
     */
    private fun run(protect: Boolean, chosen: Boolean = false): Pair<FakeEd2kServer, FakeEd2kServer> {
        val risky = FakeEd2kServer("R").also { fakes += it }
        val safe = FakeEd2kServer("S").also { fakes += it }
        val data = File(root, "data$protect$chosen").apply { mkdirs() }
        val clone = ServerEntry("Razorback 2", "127.0.0.1", risky.port, origin = if (chosen) ServerOrigin.USER else ServerOrigin.DIRECTORY)
        // saved as if learnt from a list (lists never give a loopback address, the file can)
        File(data, "server.met").writeBytes(ServerMet.write(listOf(clone)))
        val list = ServerList(File(data, "server.met"), { emptyList() })
        list.load()
        list.add(ServerEntry("Sûr", "127.0.0.1", safe.port))
        list.rules = ServerListRules(protectSharesOnRisky = protect)
        assertTrue(list.isRisky(clone.id))
        assertEquals(!chosen, list.isRiskyForAuto(clone.id))
        val e = Ed2kEngine(
            data, File(root, "dl$protect$chosen"), serverList = list, bundledNodes = { null },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false),
            serverPolicy = { ServerPolicy(secondary = 1, udpSources = false) },
        )
        engine = e
        e.start()
        // chosen by the user, the clone is used on its own; otherwise only by the user's connection
        if (!chosen) e.connect(list.get(clone.id)!!)
        waitFor(what = "connexion aux deux serveurs") {
            e.state.value.server?.let { chosen || it.server.name == "Razorback 2" } == true && e.state.value.secondary.isNotEmpty()
        }
        return risky to safe
    }

    @Test fun sharedFilesAreNotPublishedOnALessSafeServer() {
        val (risky, safe) = run(protect = true)
        waitFor(what = "publication sur le serveur sûr") { safe.offered >= 0 }
        Thread.sleep(2_000)
        assertEquals(-1, risky.offered)
    }

    @Test fun withoutTheProtectionBothServersGetTheList() {
        val (risky, safe) = run(protect = false)
        waitFor(what = "publication sur les deux serveurs") { safe.offered >= 0 && risky.offered >= 0 }
    }

    @Test fun aServerTheUserChoseStillGetsTheList() {
        // SV-5: nothing changes for a server the user added, even a less safe one.
        val (risky, safe) = run(protect = true, chosen = true)
        waitFor(what = "publication sur les deux serveurs") { safe.offered >= 0 && risky.offered >= 0 }
    }
}
