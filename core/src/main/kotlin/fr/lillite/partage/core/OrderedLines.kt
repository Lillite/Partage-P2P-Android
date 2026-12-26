package fr.lillite.partage.core

import java.util.ArrayDeque
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lines turned on several threads, written back in their order (JD-32): the journal of several
 * days is read by one thread, cleaned by the others, batch after batch, and never more than a few
 * batches wait in memory (the phone's Java memory may be almost full). The threads run below the
 * screen's priority, so the page stays smooth while the file is made.
 */
object OrderedLines {
    /** Lines per batch: big enough to be worth a thread, small enough to keep little in memory. */
    const val BATCH = 512

    /** The threads that turn lines: one core is left to the screen and the networks, four at most. */
    fun threads(): Int = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, MAX_THREADS)

    /**
     * Gives every line of [lines], through [turn], to [emit], in order. [first] runs on the reading
     * thread on each line before any line after it is turned (what a line teaches, such as a private
     * value, is known when the lines of its batch and after are turned). [stop] is asked between
     * batches; once true, nothing more is read and [emit] gets nothing more.
     */
    @Suppress("LongParameterList")
    fun map(
        lines: Iterator<String>,
        turn: (String) -> List<String>,
        emit: (String) -> Unit,
        first: (String) -> Unit = {},
        stop: () -> Boolean = { false },
        threads: Int = threads(),
    ): Long = if (threads <= 1) mapHere(lines, turn, emit, first, stop) else mapPooled(lines, turn, emit, first, stop, threads)

    private fun mapHere(lines: Iterator<String>, turn: (String) -> List<String>, emit: (String) -> Unit, first: (String) -> Unit, stop: () -> Boolean): Long {
        var count = 0L
        while (lines.hasNext() && !stop()) {
            val l = lines.next()
            first(l)
            turn(l).forEach(emit)
            count++
        }
        return count
    }

    @Suppress("LongParameterList")
    private fun mapPooled(
        lines: Iterator<String>,
        turn: (String) -> List<String>,
        emit: (String) -> Unit,
        first: (String) -> Unit,
        stop: () -> Boolean,
        threads: Int,
    ): Long {
        var count = 0L
        val pool: ExecutorService = Executors.newFixedThreadPool(threads) { r ->
            Thread(r, "diagnostic-" + NUMBER.incrementAndGet()).apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY + 2
            }
        }
        val waiting = ArrayDeque<Future<List<String>>>()
        try {
            while (lines.hasNext() && !stop()) {
                val batch = ArrayList<String>(BATCH)
                while (batch.size < BATCH && lines.hasNext()) {
                    val l = lines.next()
                    first(l)
                    batch += l
                }
                count += batch.size
                waiting.addLast(pool.submit(Callable { batch.flatMap(turn) }))
                if (waiting.size >= threads * 2) waiting.removeFirst().get().forEach(emit)
            }
            while (waiting.isNotEmpty() && !stop()) waiting.removeFirst().get().forEach(emit)
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        } finally {
            waiting.forEach { it.cancel(true) }
            pool.shutdownNow()
        }
        return count
    }

    private const val MAX_THREADS = 4
    private val NUMBER = AtomicInteger()
}
