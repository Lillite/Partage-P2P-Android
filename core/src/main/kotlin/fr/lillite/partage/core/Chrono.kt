package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import java.util.concurrent.ConcurrentHashMap

/**
 * Connection timings (CX-25): how long after a start, or after a network change, each step
 * came (ports open, first server login, Kad connected, first peer, first byte…). Each step is
 * written to the journal once per run, and the last values are kept for Journal, plantages et rapports
 * and the performance robot.
 */
object Chrono {
    private class Run(val startedAt: Long, val steps: MutableMap<String, Long> = ConcurrentHashMap())

    private val runs = ConcurrentHashMap<String, Run>()

    /** Clock in milliseconds; replaced only by tests. */
    @Volatile var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    /** Starts (or starts again) the run [run], for instance « eMule » or « eMule · changement de réseau ». */
    fun begin(run: String) {
        runs[run] = Run(clock())
    }

    /**
     * Notes [step] of [run] the first time it happens; later calls for the same step do nothing.
     * Returns the milliseconds since the run began, or null when the run was not begun or the step
     * was already noted.
     */
    fun mark(run: String, step: String): Long? {
        val r = runs[run] ?: return null
        val ms = clock() - r.startedAt
        if (r.steps.putIfAbsent(step, ms) != null) return null
        Journal.i("Chrono", "$run · $step en $ms ms")
        return ms
    }

    /** Last values of every run: run → (step → ms). */
    fun snapshot(): Map<String, Map<String, Long>> = runs.mapValues { (_, r) -> r.steps.toSortedMap() }

    /** Readable summary, one line per run (Journal, plantages et rapports). */
    fun summary(): String = snapshot().entries.sortedBy { it.key }.joinToString("\n") { (run, steps) ->
        "$run : " + if (steps.isEmpty()) Texts.get("chrono.running") else steps.entries.sortedBy { it.value }.joinToString(", ") { "${it.key} ${it.value} ms" }
    }

    /** Tests only. */
    fun clear() = runs.clear()
}
