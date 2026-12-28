package fr.lillite.partage.ed2k

/** DG-50: how long each step of a start took, so that a slow one names its cause in the log. */
internal class StartSteps(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val steps = ArrayList<Pair<String, Long>>()
    private var last = now()

    /** The step [name] just ended. */
    fun mark(name: String) {
        val t = now()
        steps += name to t - last
        last = t
    }

    /** The steps of [SLOW_MS] or more, the slowest first; null when none was. */
    fun slow(): String? = steps.filter { it.second >= SLOW_MS }.sortedByDescending { it.second }
        .joinToString(" · ") { "${it.first} ${it.second} ms" }.ifEmpty { null }

    private companion object {
        const val SLOW_MS = 200L
    }
}
