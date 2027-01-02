package fr.lillite.partage.fuzz

import com.code_intelligence.jazzer.api.FuzzedDataProvider
import java.lang.management.ManagementFactory

private const val LARGEST = 1 shl 16
private const val SLOWEST_NS = 5_000_000_000L
private val threads = ManagementFactory.getThreadMXBean()

/**
 * What a stranger sends: the bytes as they come, or a short piece of them repeated up to 64 KB.
 * Random bytes alone never nest a list ten thousand times, nor make a search expression crawl.
 */
internal fun FuzzedDataProvider.grown(): ByteArray {
    if (!consumeBoolean()) return consumeRemainingAsBytes()
    val piece = consumeBytes(consumeInt(1, 48)).takeIf { it.isNotEmpty() } ?: return ByteArray(0)
    val times = consumeInt(1, LARGEST / piece.size)
    val head = consumeBytes(consumeInt(0, 256))
    val tail = consumeRemainingAsBytes()
    val out = ByteArray(head.size + piece.size * times + tail.size)
    head.copyInto(out)
    repeat(times) { piece.copyInto(out, head.size + it * piece.size) }
    tail.copyInto(out, head.size + piece.size * times)
    return out
}

internal fun FuzzedDataProvider.grownText(): String = String(grown(), Charsets.UTF_8)

/**
 * Runs a reader whose callers catch an [Exception] (a refused file, a dropped packet). What they
 * do not catch stays a finding: a stack or a memory exhausted, or more than five seconds of
 * processor time for one input.
 */
@Suppress("TooGenericExceptionCaught", "SwallowedException") // every exception is a clean refusal here
internal fun reads(reader: () -> Unit) = timed {
    try {
        reader()
    } catch (e: Exception) {
        // refused
    }
}

/** Same time limit, for a reader that must not throw at all: it answers null or an empty list. */
internal fun timed(reader: () -> Unit) {
    val start = threads.currentThreadCpuTime
    reader()
    val spent = threads.currentThreadCpuTime - start
    check(spent < SLOWEST_NS) { "${spent / 1_000_000} ms pour une seule entrée" }
}
