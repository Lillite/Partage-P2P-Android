package fr.lillite.partage.ed2k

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

    @After fun tearDown() { root.deleteRecursively() }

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
            // allowed again: shared, without anything left behind by the refusal
            list = listOf(first, waiting, film)
            assertTrue(
                waitFor {
                    shared.rescan()
                    shared.files.value.size == 3
                },
            )
        } finally {
            shared.stop()
        }
    }
}
