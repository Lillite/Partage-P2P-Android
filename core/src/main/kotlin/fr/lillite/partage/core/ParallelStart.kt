package fr.lillite.partage.core

/**
 * Runs the start of several networks at the same time (CX-15): BitTorrent opens its native
 * session and reads its resume data while eMule loads its IP filter and server list, so the
 * whole start lasts as long as the slowest network instead of the sum of all.
 *
 * Each block runs on its own named thread except the last one, which runs on the caller's thread
 * (the one the « démarrage bloqué » watchdog follows). A block that throws never stops the others:
 * its error is returned, in the order the blocks were given. The call returns once all are done.
 */
object ParallelStart {
    /** Threads running a start block right now, for the stuck-start report. */
    val helpers: Set<Thread> get() = synchronized(running) { running.toSet() }
    private val running = HashSet<Thread>()

    class Step(val name: String, val block: () -> Unit)

    /** Runs [steps] together; returns each step's error (null when it went well), in order. */
    fun run(steps: List<Step>, parallel: Boolean = true): List<Throwable?> {
        if (steps.isEmpty()) return emptyList()
        val errors = arrayOfNulls<Throwable>(steps.size)
        fun runOne(i: Int) {
            // Every error is handed back to the caller (one per step): none may stop the other step.
            @Suppress("TooGenericExceptionCaught")
            try { steps[i].block() } catch (t: Throwable) {
                if (t is VirtualMachineError && t !is OutOfMemoryError) throw t
                errors[i] = t
            }
        }
        if (!parallel || steps.size == 1) {
            steps.indices.forEach(::runOne)
            return errors.toList()
        }
        val threads = steps.indices.toList().dropLast(1).map { i ->
            Thread({ runOne(i) }, "demarrage-" + steps[i].name.lowercase().filter { it.isLetterOrDigit() })
        }
        // known before they run: the stuck-start report sees them from their first instant
        synchronized(running) { running += threads }
        try {
            threads.forEachIndexed { i, t ->
                // no thread to be had (memory): that step runs here instead, before the last one
                val started = runCatching { t.start() }.isSuccess
                if (!started) runOne(i)
            }
            runOne(steps.lastIndex)
        } finally {
            // the caller never returns (nor lets go of its lock) while a helper still starts its network
            threads.forEach { t -> if (t.state != Thread.State.NEW) t.join() }
            synchronized(running) { running -= threads.toSet() }
        }
        return errors.toList()
    }
}
