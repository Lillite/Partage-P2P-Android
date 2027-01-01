package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** CM-3: a file taken out of the shared folders while it waits or is being hashed is never shared. */
class PartageRetireTest {
    private val root: File = Files.createTempDirectory("partage-retire").toFile()

    @After fun tearDown() { root.deleteTree() }

    private fun waitFor(ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            if (ok()) return true
            Thread.sleep(10)
        }
        return ok()
    }

    @Test fun aFileHeldBackWhileItIsHashedIsNotShared() {
        val opened = CountDownLatch(1)
        val go = CountDownLatch(1)
        fun file(name: String) = File(root, name).apply { writeText(name) }
        val slow = FileShareSource(file("rib.pdf"))
        val first = object : ShareSource by slow {
            override fun open(): FileChannel {
                opened.countDown()
                go.await(10, TimeUnit.SECONDS)
                return slow.open()
            }
        }
        val waiting = FileShareSource(file("impots.pdf"))
        val film = FileShareSource(file("film.mkv"))
        var list: List<ShareSource> = listOf(first, waiting, film)
        val shared = SharedFiles(File(root, "data"), scanner = { list })
        shared.start()
        try {
            assertTrue(opened.await(10, TimeUnit.SECONDS))
            list = listOf(film)
            shared.rescan()
            go.countDown()
            assertTrue(waitFor { shared.files.value.any { it.known.name == "film.mkv" } && shared.hashing.value == null })
            assertEquals(listOf("film.mkv"), shared.files.value.map { it.known.name })
            // allowed again: shared after one reading, without anything left behind by the refusal
            list = listOf(first, waiting, film)
            shared.rescan()
            assertTrue(waitFor { shared.files.value.size == 3 })
        } finally {
            shared.stop()
        }
    }

    @Test fun oneReadingIsEnoughForAllTheNewFiles() {
        val many = (1..400).map { FileShareSource(File(root, "f$it.bin").apply { writeText("contenu $it") }) }
        val shared = SharedFiles(File(root, "data"), scanner = { many })
        shared.start()
        try {
            assertTrue("${shared.files.value.size} sur 400", waitFor { shared.files.value.size == 400 })
        } finally {
            shared.stop()
        }
    }

    @Test fun aLongReadingBegunBeforeNeverPutsTheFilesBack() {
        val rib = FileShareSource(File(root, "rib.pdf").apply { writeText("rib") })
        val film = FileShareSource(File(root, "film.mkv").apply { writeText("film") })
        var held = false
        val begun = CountDownLatch(1)
        val go = CountDownLatch(1)
        val slow = java.util.concurrent.atomic.AtomicBoolean(false)
        val shared = SharedFiles(File(root, "data"), scanner = {
            val list = if (held) listOf(film) else listOf(rib, film)
            if (slow.compareAndSet(true, false)) {
                begun.countDown()
                go.await(10, TimeUnit.SECONDS)
            }
            list
        })
        shared.start()
        try {
            assertTrue(waitFor { shared.files.value.size == 2 })
            slow.set(true)
            val old = Thread { shared.rescan() }.apply { start() }
            assertTrue(begun.await(10, TimeUnit.SECONDS))
            held = true
            val new = Thread { shared.rescan() }.apply { start() }
            Thread.sleep(200)
            go.countDown()
            listOf(old, new).forEach { it.join(10_000) }
            assertEquals(listOf("film.mkv"), shared.files.value.map { it.known.name })
        } finally {
            shared.stop()
        }
    }

    @Test fun whatWasDownloadedIsStillKnownOnceTheHistoryIsErased() {
        val dir = File(root, "data").apply { mkdirs() }
        DownloadMarks(dir).keep(listOf("livre.pdf" to 12L))
        val again = DownloadMarks(dir)
        assertTrue(again.wasDownloaded("livre.pdf", 12))
        assertEquals(false, again.wasDownloaded("livre.pdf", 13))
        // moved by a rule: known by its name alone, where the size is not read
        assertEquals(false, again.wasDownloaded("livre.pdf", DownloadMarks.ANY_SIZE))
        again.keep(listOf("livre.pdf" to DownloadMarks.ANY_SIZE))
        assertTrue(again.wasDownloaded("livre.pdf", DownloadMarks.ANY_SIZE))
        assertTrue("le nom est lisible", dir.walkTopDown().filter { it.isFile }.none { "livre" in it.readText() })
    }
}
