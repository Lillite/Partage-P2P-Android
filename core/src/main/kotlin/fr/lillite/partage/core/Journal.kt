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
        runCatching { writer.execute { append(d, line) } }
    }

    fun recent(): List<String> = synchronized(tail) { tail.toList() }

    /** Log files, oldest first. */
    fun files(): List<File> = dir?.listFiles { f -> f.name.startsWith("journal") && f.name.endsWith(".log") }
        ?.sortedBy { it.lastModified() } ?: emptyList()

    /** Waits until every line logged so far is on disk (before an export). */
    fun flush() { runCatching { writer.submit {}.get(5, TimeUnit.SECONDS) } }

    fun clear() {
        flush()
        runCatching { writer.submit { files().forEach { it.delete() } }.get(5, TimeUnit.SECONDS) }
        synchronized(tail) { tail.clear() }
    }

    private fun append(d: File, line: String) {
        val cur = File(d, "journal.log")
        if (cur.length() > maxBytes) {
            // journal.log → journal-<time>.log; the oldest go beyond maxFiles.
            cur.renameTo(File(d, "journal-${System.currentTimeMillis()}.log"))
            files().filter { it.name != "journal.log" }.dropLast(maxFiles - 1).forEach { it.delete() }
        }
        runCatching { cur.appendText(line + "\n") }
    }

    fun stack(e: Throwable): String = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()

    private val secrets = listOf(
        Regex("(?i)((?:pass(?:word)?|passwd|apikey|api_key|token|sid|secret|passkey|auth)[\"']?\\s*[=:]\\s*[\"']?)[^\\s&\"',;}]+"),
        Regex("(?i)(Authorization:\\s*\\w+\\s+)\\S+"),
    )

    /** Masks passwords, API keys, session ids and tracker passkeys. */
    fun redact(s: String): String = secrets.fold(s) { acc, r -> r.replace(acc) { m -> m.groupValues[1] + "***" } }
}
