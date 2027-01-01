package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.MeasureLog
import java.io.File

/** config/mesures-fixes.txt, and what the dashboard bench measures in every module. */
internal object MesuresFixes {
    private val lines: List<List<String>> by lazy {
        File("../config/mesures-fixes.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { l -> l.split(" | ").map { it.trim() } }
    }

    /** Name to info hash. */
    fun torrents(): Map<String, String> = lines.filter { it[0] == "torrent" }.associate { it[1] to it[2] }

    fun searches(): List<String> = lines.filter { it[0] == "recherche" }.map { it[1] }

    /** Memory really held by this process (VmRSS), in MB. */
    fun memoryMb(): Long =
        File("/proc/self/status").useLines { all -> all.first { it.startsWith("VmRSS") } }.filter { it.isDigit() }.toLong() / 1024

    /** Processor time used by this process so far, in seconds. */
    fun cpuSeconds(): Long = ProcessHandle.current().info().totalCpuDuration().map { it.seconds }.orElse(0)

    fun note(vararg values: Pair<String, Number>) = MeasureLog.noteIn(File("build/mesures/tableau-de-bord.json"), *values)
}
