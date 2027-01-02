package fr.lillite.partage.ed2k

import fr.lillite.partage.core.MeasureLog
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress

/**
 * VT-M5: aMule, with its usual settings, against the sources of [BancVitesseEmuleTest], which greet it as a real eMule and, like one, never send a
 * block twice over a connection ([Envoi.named]). Only with
 * BANCS_COMPARAISON=1 (performances.yml, on Mondays), where aMule is installed. Nothing is refused here:
 * the gaps are published, and one against the app becomes a line of the plan.
 */
class ComparaisonAmuleTest {
    @Test fun sameSources() {
        assumeTrue("Comparaison : BANCS_COMPARAISON=1", System.getenv("BANCS_COMPARAISON") == "1")
        for ((name, c) in CasEmule.ALL) {
            // aMule has no such buffers
            if (name == "petits_tampons") continue
            // under a heavy load aMule 2.3.3 stops reading some connections for good (AmuleStallWatch): three chances
            var r = once(name, c)
            var tries = 1
            while (!r.whole && tries < 3) {
                r = once(name, c)
                tries++
            }
            if (r.whole && tries > 1) MeasureLog.note("vt_am_${name}_essais" to tries.toDouble())
            // stopped on the way every time: said so, apart from the real figures
            MeasureLog.note((if (r.whole) "vt_am_${name}_moyenne_mio_s" else "vt_am_${name}_incomplet_mio_s") to r.mean)
        }
    }

    private fun once(name: String, c: CasEmule): ResultatEmule = AmuleInteropTest().run {
        setUp()
        try {
            download(c).also {
                println("COMPARAISON aMule $name : $it")
                assertTrue("$name : rien reçu", it.useful > 0)
            }
        } finally {
            tearDown()
        }
    }

    private fun AmuleInteropTest.download(c: CasEmule): ResultatEmule {
        val f = c.content()
        val sources = c.start(HOST, f, named = true).onEach { closeables += it }
        // aMule only asks its sources once connected, and forgets those of a link now and then: the server gives them too
        val server = FakeEd2kServer("banc", bind = InetAddress.getByName(HOST), plainSources = true, sources = { sources.map { InetAddress.getByName(it.host).address to it.port } })
        fakes += server
        val received = File(root, "recus-amule").apply { mkdirs() }
        val (_, ec) = startAmule(received, listOf(ServerEntry("banc", HOST, server.port)))
        Thread.sleep(2_000)
        amulecmd(ec, "connect $HOST:${server.port}")
        wait("aMule connecté", 60) { server.logins.get() > 0 }
        wait("fichier ajouté", 60) {
            amulecmd(ec, "add " + f.link(sources))
            sources.any { it.firstAsked != 0L }
        }
        val whole = f.data.size / BLOCK
        var done = 0
        var moved = System.nanoTime()
        // over once all is sent, or when nothing has come for a minute
        while (System.nanoTime() - moved < 60_000_000_000) {
            val now = sources.flatMap { it.sent }.toSet().size
            if (now > done) moved = System.nanoTime()
            done = now
            if (done >= whole && File(received, "debit.bin").length() == f.data.size.toLong()) break
            Thread.sleep(250)
        }
        return ResultatEmule.of(f, sources, whole = File(received, "debit.bin").length() == f.data.size.toLong())
    }

    private fun AmuleInteropTest.wait(what: String, seconds: Int, ok: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!ok()) {
            check(System.nanoTime() < end) { "$what : délai dépassé\n${amuleLog()}" }
            Thread.sleep(1_000)
        }
    }

    private companion object {
        const val HOST = "10.77.0.1"
        const val BLOCK = org.dkf.jed2k.Constants.BLOCK_SIZE_INT
    }
}
