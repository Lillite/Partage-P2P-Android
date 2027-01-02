package fr.lillite.partage

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fr.lillite.partage.automation.HandoverArrival
import fr.lillite.partage.automation.Handovers
import fr.lillite.partage.core.backup.BackupArchive
import fr.lillite.partage.core.backup.Handover
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress

/** Moving to a new phone, on a real app: what each side does when the passage ends, or does not. */
@RunWith(AndroidJUnit4::class)
class PassageTelephoneTest {
    private val app = ApplicationProvider.getApplicationContext<PartageApp>()
    private val home = InetAddress.getByName("127.0.0.1")
    private val mine = File(app.engines.btFolder(), "passage-essai.bin")
    private val received = File(app.engines.btFolder(), "passage-essai (1).bin")

    @After fun tearDown() {
        Handovers.close(app.engines)
        mine.delete()
        received.delete()
        HandoverArrival.forget(app)
    }

    private fun waitFor(ok: () -> Boolean): Boolean {
        repeat(600) { if (ok()) return true else Thread.sleep(100) }
        return ok()
    }

    /** PN-5: the code closed before the end, the old phone's downloads go on. */
    @Test fun theOldPhoneStartsItsNetworksAgain() {
        if (!app.engines.started) app.engines.start()
        val link = Handovers.offer(app, app.engines, app.prefs, "move", Handovers.Files.UNFINISHED, home)!!
        assertFalse(app.engines.started)
        assertTrue(Handovers.offering)
        // the app comes back to the screen meanwhile: the files being sent still do not change
        app.engines.start()
        assertFalse(app.engines.started)
        // the other phone came, then went away
        assertTrue(Handover.Client(Handover.Offer.parse(link)!!).list().any { it.name == "sauvegarde" })
        Handovers.close(app.engines)
        assertTrue("networks left stopped", waitFor { app.engines.started })
    }

    /** The code outlives its page; it is shown once the backup is ready, and goes with the offer. */
    @Test fun theCodeGoesWithTheOffer() {
        val link = Handovers.offer(app, app.engines, app.prefs, "move", Handovers.Files.NONE, home)
        assertEquals(link, Handovers.code.value)
        val asked = System.nanoTime()
        Handover.Client(Handover.Offer.parse(link!!)!!).list()
        assertTrue("the backup was not ready", System.nanoTime() - asked < 5_000_000_000)
        Handovers.close(app.engines)
        assertEquals(null, Handovers.code.value)
    }

    /** What came back unreadable is said on both devices. */
    @Test fun aFailedSyncIsSaidOnBothSides() {
        val link = Handovers.offer(app, app.engines, app.prefs, "sync", Handovers.Files.NONE, home)!!
        assertTrue(runCatching { Handover.Client(Handover.Offer.parse(link)!!).send("fusion", "abîmé".toByteArray()) }.isFailure)
        assertTrue(waitFor { Handovers.progress.value?.error != null })
        assertTrue(Handovers.offering)
    }

    private fun arriving(restore: (Handover.Server) -> Unit): Boolean {
        val backup = BackupArchive.zip(mapOf("reglages.json" to "{}".toByteArray()))
        val file = "reçu".toByteArray()
        val name = "transferts/bt/${mine.name}"
        val sizes = mapOf("sauvegarde" to backup, name to file)
        Handover.Server({ sizes.map { Handover.Item(it.key, it.value.size.toLong()) } }, { sizes[it]?.inputStream() }, bind = home).use { s ->
            return HandoverArrival.fetch(app, app.engines, app.prefs, s.offer("127.0.0.1", "move").link()) { restore(s) }
        }
    }

    /** PN-2, PN-5: both files are kept, and the old phone is told the end only once everything is in place. */
    @Test fun theNewPhoneKeepsItsFileAndSaysTheEndLast() {
        mine.writeText("à moi")
        var placed = false
        var ended = true
        assertTrue(arriving { s ->
            placed = received.isFile
            ended = s.closed
        })
        assertTrue("files in place before the restore", placed)
        assertFalse("end said before the restore", ended)
        assertEquals("à moi", mine.readText())
        assertEquals("reçu", received.readText())
    }

    /** PN-25: cut in the middle of a file, what came waits over a start of the app, and the passage ends later with a new code. */
    @Test fun aCutPassageGoesOnWithANewCode() {
        val backup = BackupArchive.zip(mapOf("reglages.json" to "{}".toByteArray()))
        val file = kotlin.random.Random(4).nextBytes(5 shl 20)
        val name = "transferts/bt/${mine.name}"
        fun server(cutAt: Int) = Handover.Server(
            { listOf(Handover.Item("sauvegarde", backup.size.toLong()), Handover.Item(name, file.size.toLong(), 7)) },
            { n -> if (n == "sauvegarde") backup.inputStream() else Short(file, cutAt) }, bind = home,
        )
        server(3 shl 20).use { assertFalse(HandoverArrival.fetch(app, app.engines, app.prefs, it.offer("127.0.0.1", "move").link()) { error("not ready") }) }
        assertTrue("${HandoverArrival.waiting.value}", HandoverArrival.waiting.value >= 2 shl 20)
        // the app starts again
        HandoverArrival.cleanLeftovers(app)
        assertTrue(HandoverArrival.waiting.value >= 2 shl 20)
        server(Int.MAX_VALUE).use { assertTrue(HandoverArrival.fetch(app, app.engines, app.prefs, it.offer("127.0.0.1", "move").link()) { }) }
        assertTrue(file.contentEquals(mine.readBytes()))
        assertEquals(0L, HandoverArrival.waiting.value)
    }

    /** [bytes] that stop being readable at [end]. */
    private class Short(private val bytes: ByteArray, private val end: Int) : java.io.InputStream() {
        private var at = 0

        override fun skip(n: Long): Long = n.also { at += it.toInt() }

        override fun read(): Int = error("by blocks")

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= bytes.size) return -1
            if (at >= end) throw java.io.IOException("cut")
            val n = minOf(len, minOf(end, bytes.size) - at)
            bytes.copyInto(b, off, at, at + n)
            at += n
            return n
        }
    }

    /** PN-5: a restore that fails never tells the old phone that everything passed. */
    @Test fun aFailedRestoreIsNotTheEnd() {
        var told = false
        assertFalse(arriving { s ->
            s.onFinished = { told = true }
            error("panne")
        })
        assertFalse(told)
        assertEquals("panne", Handovers.progress.value?.error)
        assertFalse("a file of no download is left", mine.exists() || received.exists())
    }
}
