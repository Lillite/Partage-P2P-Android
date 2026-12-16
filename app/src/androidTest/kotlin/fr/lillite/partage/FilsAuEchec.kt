package fr.lillite.partage

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * When a test fails, adds to its message a summary of the coroutine workers (first, the CI summary
 * cuts long messages), then the id and the name of every live thread, and the id of
 * the thread that ran the test. Compose names threads only by their id (« previousThreadId=92 »
 * of « Detected multithreaded access to SnapshotStateObserver », ticket #144): this says which one.
 * It also sums up the workers of Dispatchers.Default / IO (« DefaultDispatcher-worker-* »): how
 * many, and where they are, grouped by their state and their first frames, to see whether they
 * are all held (ticket #154: a 22-byte read on Dispatchers.IO never came back in 10 s).
 * Placed outside the Compose rule, so that it also sees the errors that rule rethrows.
 */
class FilsAuEchec : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            @Suppress("DEPRECATION") // Thread.threadId() only from Android 16 (API 36)
            val test = Thread.currentThread().let { "${it.id}:${it.name}" }
            runCatching { base.evaluate() }.onFailure { e ->
                // a skipped test (assumption) stays skipped
                if (e is org.junit.internal.AssumptionViolatedException) throw e
                throw AssertionError("${e.message} ; ${travailleurs()} ; fil du test = $test ; fils = ${fils()}", e)
            }
        }
    }

    /** The coroutine workers, grouped by state and first frames, the largest groups first. */
    private fun travailleurs(): String = runCatching {
        val w = Thread.getAllStackTraces().filterKeys { it.name.startsWith("DefaultDispatcher-worker") }
        fun nom(f: StackTraceElement) = "${f.className.substringAfterLast('.')}.${f.methodName}"
        val groupes = w.entries.groupingBy { (t, pile) ->
            // where it waits, then the first frame of the project's own code (who asked)
            val ici = pile.take(PROFONDEUR).joinToString(" < ", transform = ::nom)
            val qui = pile.firstOrNull { f -> NOTRE_CODE.any { f.className.startsWith(it) } }?.let { " ← " + nom(it) + ":" + it.lineNumber }.orEmpty()
            t.state.name + " " + ici + qui
        }.eachCount().entries.sortedByDescending { it.value }.take(GROUPES)
        "travailleurs de coroutines = ${w.size} : " + groupes.joinToString(" | ") { "${it.value} × ${it.key}" }
    }.getOrElse { "travailleurs illisibles (${it.message})" }

    @Suppress("DEPRECATION")
    private fun fils(): String = runCatching {
        Thread.getAllStackTraces().keys.sortedBy { it.id }.joinToString { "${it.id}:${it.name}" }
    }.getOrElse { "illisibles (${it.message})" }

    private companion object {
        const val PROFONDEUR = 4
        const val GROUPES = 5
        val NOTRE_CODE = listOf("fr.lillite.", "org.dkf.", "org.libtorrent4j.")
    }
}
