package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Starts and stops the real engine offline: threads, Kad state and resume files. */
class EngineLifecycleTest {
    @Test fun startAddStopRestart() = runBlocking {
        val root = Files.createTempDirectory("ed2k").toFile()
        val nodes = File("../app/src/main/assets/nodes.dat").readBytes()
        fun engine() = Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = ServerList(File(root, "data/server.met"), { emptyList() }), bundledNodes = { nodes },
            options = Ed2kOptions(tcpPort = 47201, kadPort = 47211, portMapping = false),
        )
        var e = engine()
        try {
            e.start()
            val link = Links.parse("ed2k://|file|essai.bin|1048576|0123456789ABCDEF0123456789ABCDEF|/")!!
            val id = e.add(link)
            waitFor(10) { e.transfers.value.any { it.id == id } && e.status.value.running }
            assertTrue(e.status.value.details.first().startsWith("Kad"))
            e.stop()
            assertTrue("état Kad sauvegardé", File(root, "data/kad.state").length() > 0)
            assertTrue("reprise sauvegardée", File(root, "data/resume/$id.atp").isFile)

            e = engine()
            e.start()
            waitFor(10) { e.transfers.value.any { it.id == id } }
            assertEquals(1048576L, e.transfers.value.single().totalBytes)
        } finally {
            e.close()
            root.deleteTree()
        }
    }

    private fun waitFor(seconds: Int, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (condition()) return
            Thread.sleep(200)
        }
        throw AssertionError("Délai dépassé")
    }
}
