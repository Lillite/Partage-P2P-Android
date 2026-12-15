package fr.lillite.partage.core

import java.io.File
import java.io.RandomAccessFile
import java.util.Locale

/**
 * Public performance dashboard (cahier CX, line CX-26): the measuring tests of the connection
 * cahier (core, search, net-ed2k, net-bittorrent) note their numbers here. Only when the CI sets
 * the PERF_RESULTATS environment variable (performances.yml); otherwise nothing is written, so
 * the app itself never writes anything. Same file and format as PerformanceTest (one JSON object
 * of numbers, merged), with a file lock because several test processes may write at once.
 */
object MeasureLog {
    private val KEY = Regex("[a-z0-9_]+")
    private val ENTRY = Regex(""""([a-z0-9_]+)"\s*:\s*([0-9.eE+-]+)""")

    /** Writes [values] into the file named by PERF_RESULTATS; keys in lower case, finite numbers only. */
    fun note(vararg values: Pair<String, Number>) = noteTo(System.getenv("PERF_RESULTATS"), *values)

    /** [note] with the variable's value given (tests): null or blank writes nothing. */
    internal fun noteTo(path: String?, vararg values: Pair<String, Number>) {
        if (path.isNullOrBlank()) return
        noteIn(File(path), *values)
    }

    /** [note] into [file] (tests). */
    @Synchronized
    fun noteIn(file: File, vararg values: Pair<String, Number>) {
        val good = values.filter { (k, v) -> KEY.matches(k) && v.toDouble().isFinite() }
        if (good.isEmpty()) return
        file.absoluteFile.parentFile?.mkdirs()
        RandomAccessFile(File(file.path + ".verrou"), "rw").use { lock ->
            lock.channel.lock().use { merge(file, good) }
        }
    }

    private fun merge(file: File, good: List<Pair<String, Number>>) {
        val all = sortedMapOf<String, Double>()
        if (file.isFile) ENTRY.findAll(file.readText()).forEach { m -> m.groupValues[2].toDoubleOrNull()?.let { all[m.groupValues[1]] = it } }
        good.forEach { (k, v) -> all[k] = v.toDouble() }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(all.entries.joinToString(",\n", "{\n", "\n}\n") { (k, v) -> "  \"$k\": ${"%.2f".format(Locale.ROOT, v)}" })
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}
