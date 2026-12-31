package fr.lillite.partage.core

import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * The journal of several days as the diagnostic file holds it (JD-32, JD-33, JD-37, JD-38): readable
 * lines, or each event cleaned with its private fields by [cleaner], then the file's [filter]. The
 * reading thread learns the private fields of each line in order (a value is hidden on its line and
 * every line after), other threads clean the lines below the screen's priority, and the lines are
 * written back in their order.
 */
class JournalExport(
    private val period: DiagnosticPeriod,
    private val cleaner: ReportScrubber?,
    private val filter: (String) -> String,
    private val progress: (done: Long, total: Long) -> Unit = { _, _ -> },
    private val stop: () -> Boolean = { false },
    private val threads: Int = OrderedLines.threads(),
) {
    /**
     * Gives [emit] each event of [files] in the period, whole (a stack trace never leaves its event,
     * JD-44), and returns how many there were. A file last written before the period is not opened.
     */
    fun write(files: List<File>, emit: (String) -> Unit): Long {
        val kept = files.filter { period.mayHold(it.lastModified()) }
        val total = kept.sumOf { it.length() }
        var before = 0L
        var events = 0L
        progress(0, total)
        for (f in kept) {
            if (stop()) break
            val title = filter("--- ${f.name}")
            var titled = period.whole
            if (titled) emit(title)
            val counted = CountingInput(f.inputStream())
            val input = if (f.name.endsWith(".gz")) GZIPInputStream(counted, BUFFER) else counted
            input.bufferedReader(Charsets.UTF_8).use { r ->
                var read = 0
                val lines = PeriodLines(period)
                val inPeriod = r.lineSequence().filter { line ->
                    if (++read % PROGRESS_LINES == 0) progress(before + counted.count, total)
                    // only a line with a private field (« "!name": ») is read twice; one outside the
                    // period still teaches its private values to those that follow
                    if (cleaner != null && line.contains("\"!")) Journal.Event.parse(line)?.let(cleaner::learn)
                    lines.keep(line)
                }
                events += OrderedLines.map(
                    inPeriod.iterator(),
                    turn = { listOf(turn(it)) },
                    emit = { text ->
                        if (!titled) emit(title)
                        titled = true
                        emit(text)
                    },
                    stop = stop,
                    threads = threads,
                )
            }
            before += f.length()
            progress(before, total)
        }
        return events
    }

    /** One line of a journal file as the file holds it: an event read back, cleaned when asked, then filtered. */
    private fun turn(line: String): String {
        val ev = Journal.Event.parse(line) ?: return filter(line)
        // already cleaned as a whole event: the filter only masks
        val text = if (cleaner != null) cleaner.scrub(ev).lineSequence().map { CLEANED + it } else ev.text().lineSequence()
        return text.joinToString("\n") { filter(it) }
    }

    /** Bytes read from a journal file, for the progress (a compressed file counts its compressed bytes). */
    private class CountingInput(input: InputStream) : FilterInputStream(input) {
        @Volatile var count = 0L

        override fun read(): Int = super.read().also { if (it >= 0) count++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }

        override fun skip(n: Long): Long = super.skip(n).also { count += it }
    }

    companion object {
        /** Marks a line already cleaned (a control character, never in the app's own text). */
        const val CLEANED = "\u0001"

        /** Lines read between two progress reports. */
        private const val PROGRESS_LINES = 2_000
        private const val BUFFER = 64 * 1024
    }
}
