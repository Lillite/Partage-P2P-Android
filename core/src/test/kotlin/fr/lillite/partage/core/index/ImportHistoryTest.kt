package fr.lillite.partage.core.index

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-111: the history of the imports of lists. */
class ImportHistoryTest {
    private fun dir() = Files.createTempDirectory("historique").toFile()

    @Test fun rs111NewestFirstWithWhatFailed() {
        val d = dir()
        val h = ImportHistory(File(d, "h.jsonl"))
        assertEquals(emptyList<ImportHistory.Entry>(), h.read())
        h.add(ImportHistory.Entry(1, "A", added = 10, stoppedForSpace = true, resumedAt = 4_000))
        h.add(ImportHistory.Entry(2, "B", error = "x".repeat(2_000)))
        val read = ImportHistory(File(d, "h.jsonl")).read()
        assertEquals(listOf("B", "A"), read.map { it.origin })
        assertEquals("erreur gardée, coupée", ImportHistory.ERROR_MAX, read[0].error!!.length)
        assertEquals(ImportHistory.Entry(1, "A", added = 10, stoppedForSpace = true, resumedAt = 4_000), read[1])
        d.deleteTree()
    }

    @Test fun rs111KeepsTheLastOnesAndSkipsABrokenLine() {
        val d = dir()
        val f = File(d, "h.jsonl")
        val h = ImportHistory(f)
        repeat(ImportHistory.MAX + 5) { h.add(ImportHistory.Entry(it.toLong(), "L$it")) }
        assertEquals(ImportHistory.MAX, h.read().size)
        assertEquals("L${ImportHistory.MAX + 4}", h.read().first().origin)
        f.appendText("pas du json\n")
        h.add(ImportHistory.Entry(9_999, "après"))
        assertEquals("après", h.read().first().origin)
        assertEquals(ImportHistory.MAX, h.read().size)
        d.deleteTree()
    }
}
