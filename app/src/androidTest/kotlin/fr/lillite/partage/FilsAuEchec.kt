package fr.lillite.partage

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * When a test fails, adds to its message the id and the name of every live thread, and the id of
 * the thread that ran the test. Compose names threads only by their id (« previousThreadId=92 »
 * of « Detected multithreaded access to SnapshotStateObserver », ticket #144): this says which one.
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
                throw AssertionError("${e.message} ; fil du test = $test ; fils = ${fils()}", e)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun fils(): String = runCatching {
        Thread.getAllStackTraces().keys.sortedBy { it.id }.joinToString { "${it.id}:${it.name}" }
    }.getOrElse { "illisibles (${it.message})" }
}
