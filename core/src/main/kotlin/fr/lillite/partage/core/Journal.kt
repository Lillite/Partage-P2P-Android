package fr.lillite.partage.core

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The app's log, shared by every module: networks, libtorrent alerts, searches, the service,
 * settings and errors. Lines are written to rotating files by one background thread, so a
 * call never blocks the caller (the screen's thread included). Passwords, keys and tokens are
 * masked before anything is written. Until [open] is called (unit tests), lines are dropped.
 */
object Journal {
    enum class Level(val letter: Char) { DEBUG('D'), INFO('I'), WARN('W'), ERROR('E') }

    /** Lines below this level are dropped. DEBUG adds every libtorrent alert and every HTTP request. */
    @Volatile var level: Level = Level.INFO

    @Volatile private var dir: File? = null
    private var maxBytes = 2L * 1024 * 1024
    private var maxFiles = 6
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "journal").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val time = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT) }

    /** In-memory tail, for the log screen without reading files. */
    private val tail = ArrayDeque<String>()
    private const val TAIL = 500

    fun open(directory: File, maxFileBytes: Long = 2L * 1024 * 1024, files: Int = 6) {
        directory.mkdirs()
        maxBytes = maxFileBytes; maxFiles = files
        dir = directory
    }

    fun d(tag: String, msg: String) = log(Level.DEBUG, tag, msg, null)
    fun i(tag: String, msg: String) = log(Level.INFO, tag, msg, null)
    fun w(tag: String, msg: String, e: Throwable? = null) = log(Level.WARN, tag, msg, e)
    fun e(tag: String, msg: String, e: Throwable? = null) = log(Level.ERROR, tag, msg, e)

    /** For messages costly to build: the lambda only runs when DEBUG is on. */
    inline fun debug(tag: String, msg: () -> String) { if (level == Level.DEBUG) d(tag, msg()) }

    fun log(lv: Level, tag: String, msg: String, e: Throwable?) {
        if (lv.ordinal < level.ordinal) return
        val line = buildString {
            append(time.get().format(Date())).append(' ').append(lv.letter).append(' ')
            append('[').append(Thread.currentThread().name).append("] ").append(tag).append(": ").append(redact(msg))
            if (e != null) append('\n').append(redact(stack(e)))
        }
        synchronized(tail) { tail.addLast(line); while (tail.size > TAIL) tail.removeFirst() }
        val d = dir ?: return
        pending.incrementAndGet()
        runCatching { writer.execute { append(d, line); if (pending.decrementAndGet() == 0) flushOut() } }.onFailure { pending.decrementAndGet() }
    }

    fun recent(): List<String> = synchronized(tail) { tail.toList() }

    /** Log files, oldest first. */
    fun files(): List<File> = dir?.listFiles { f -> f.name.startsWith("journal") && f.name.endsWith(".log") }
        ?.sortedBy { it.lastModified() } ?: emptyList()

    /** Waits until every line logged so far is on disk (before an export). */
    fun flush() { runCatching { writer.submit { flushOut() }.get(5, TimeUnit.SECONDS) } }

    fun clear() {
        flush()
        runCatching { writer.submit { closeOut(); files().forEach { it.delete() } }.get(5, TimeUnit.SECONDS) }
        synchronized(tail) { tail.clear() }
    }

    // Writer thread only: one open file, written in batches (a line used to open and close it).
    private val pending = java.util.concurrent.atomic.AtomicInteger()
    private var out: java.io.Writer? = null
    private var outBytes = 0L

    private fun append(d: File, line: String) {
        val cur = File(d, "journal.log")
        if (out == null) outBytes = cur.length()
        if (outBytes > maxBytes) {
            // journal.log → journal-<time>.log; the oldest go beyond maxFiles.
            closeOut()
            cur.renameTo(File(d, "journal-${System.currentTimeMillis()}.log"))
            files().filter { it.name != "journal.log" }.dropLast(maxFiles - 1).forEach { it.delete() }
            outBytes = 0
        }
        runCatching {
            val w = out ?: java.io.BufferedWriter(java.io.OutputStreamWriter(java.io.FileOutputStream(cur, true), Charsets.UTF_8), 16 * 1024).also { out = it }
            w.write(line); w.write("\n")
            outBytes += line.length + 1
        }.onFailure { closeOut() }
    }

    private fun flushOut() { runCatching { out?.flush() }.onFailure { closeOut() } }

    private fun closeOut() { runCatching { out?.close() }; out = null }

    fun stack(e: Throwable): String = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()

    private val secrets = listOf(
        Regex("(?i)((?:pass(?:word)?|passwd|apikey|api_key|token|sid|secret|passkey|authkey|torrent_pass|auth)[\"']?\\s*[=:]\\s*[\"']?)[^\\s&\"',;}]+"),
        Regex("(?i)(Authorization:\\s*\\w+\\s+)\\S+"),
        // Short query keys of private trackers (?pk=, &key=, &uid=), only after ? or &.
        Regex("(?i)([?&](?:pk|key|uid|k)=)[^&\\s\"']+"),
    )

    /**
     * Private trackers often put the passkey in the path of the announce address
     * (https://tracker/0123…abcdef/announce, udp://tracker:80/0123…/announce): any path segment
     * of 24 letters or digits and more in an address is masked. Torrent ids printed alone stay.
     */
    private val urlKey = Regex("((?:https?|udp|wss?)://[^\\s/]+/(?:[^\\s/?#]+/)*)[A-Za-z0-9]{24,}(?=[/?#\\s\"',;)]|$)")

    /** Masks passwords, API keys, session ids and tracker passkeys. */
    fun redact(s: String): String {
        val masked = secrets.fold(s) { acc, r -> r.replace(acc) { m -> m.groupValues[1] + "***" } }
        // Cheap test first: most lines hold no address and skip the second pass.
        return if (masked.contains("://")) urlKey.replace(masked) { m -> m.groupValues[1] + "***" } else masked
    }
}
