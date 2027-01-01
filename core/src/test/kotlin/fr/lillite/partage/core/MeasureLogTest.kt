package fr.lillite.partage.core

import fr.lillite.partage.core.files.deleteTree
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.nio.file.Files

/** CX-26: the measures of the connection cahier go to the dashboard file, merged, never broken. */
class MeasureLogTest {
    @Test fun measuresAreMergedIntoOneJsonObject() {
        val dir = Files.createTempDirectory("mesures").toFile()
        try {
            val f = java.io.File(dir, "debits.json")
            f.writeText("""{ "tcp_pread_mbit_s": 812.40 }""") // written by PerformanceTest
            MeasureLog.noteIn(f, "cx_ports_memoire_ms" to 2601L)
            MeasureLog.noteIn(f, "cx_rang_source_rapide" to 1, "cx_ports_memoire_ms" to 2550.5)
            // bad key or value: ignored
            MeasureLog.noteIn(f, "Pas Bon" to 3, "cx_nan" to Double.NaN)
            val json = Json.parseToJsonElement(f.readText()) as JsonObject
            assertEquals(setOf("tcp_pread_mbit_s", "cx_ports_memoire_ms", "cx_rang_source_rapide"), json.keys)
            assertEquals("2550.50", json["cx_ports_memoire_ms"].toString())
            assertEquals("812.40", json["tcp_pread_mbit_s"].toString())
        } finally { dir.deleteTree() }
    }

    @Test fun nothingIsWrittenOutsideTheCi() {
        val dir = Files.createTempDirectory("mesures").toFile()
        try {
            // the app never sets PERF_RESULTATS: nothing is written anywhere (and nothing fails)
            MeasureLog.noteTo(null, "cx_ports_memoire_ms" to 1)
            MeasureLog.noteTo("  ", "cx_ports_memoire_ms" to 1)
            assertEquals(0, dir.listFiles()!!.size)
            val f = java.io.File(dir, "debits.json")
            MeasureLog.noteTo(f.path, "cx_ports_memoire_ms" to 1)
            assertFalse(f.readText().isBlank())
        } finally { dir.deleteTree() }
    }

    @Test fun twoThreadsAtOnceLoseNothing() {
        val dir = Files.createTempDirectory("mesures").toFile()
        try {
            val f = java.io.File(dir, "m.json")
            (1..8).map { i -> Thread { MeasureLog.noteIn(f, "cx_k$i" to i) }.apply { start() } }.forEach { it.join() }
            assertEquals(8, Regex("\"cx_k").findAll(f.readText()).count())
        } finally { dir.deleteTree() }
    }
}
