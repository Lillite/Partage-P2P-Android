package fr.lillite.partage.core.index

/**
 * RS-99: the time an import has left, from the bytes of its file read so far. The pace is the
 * average since this import started (a resumed import counts from its own start, its rows passed
 * over read fast at first: the time left then grows a little before it settles), and nothing is
 * told before [MIN_MS] or [MIN_PERCENT] % of the file: the first rows say little. Time spent in a
 * pause (low battery) does not count.
 */
class ImportClock(private val totalBytes: Long, private val now: () -> Long = System::currentTimeMillis) {
    private val start = now()
    private var paused = 0L
    private var pausedSince = -1L

    /** The import waits (its time stops); [resume] lets it go on. */
    fun pause() {
        if (pausedSince < 0) pausedSince = now()
    }

    fun resume() {
        if (pausedSince >= 0) paused += now() - pausedSince
        pausedSince = -1
    }

    /** Milliseconds left once [readBytes] of the file are read; null while too little is known. */
    fun left(readBytes: Long): Long? {
        // all of the file read while the import goes on (a base copied first, then read): unknown here
        if (totalBytes <= 0 || readBytes <= 0 || readBytes >= totalBytes) return null
        val at = if (pausedSince >= 0) pausedSince else now()
        val spent = at - start - paused
        if (spent < MIN_MS || readBytes * 100 < totalBytes * MIN_PERCENT) return null
        val rest = (totalBytes - readBytes).coerceAtLeast(0)
        return (rest.toDouble() * spent / readBytes).toLong()
    }

    companion object {
        const val MIN_MS = 20_000L
        const val MIN_PERCENT = 1
    }
}
