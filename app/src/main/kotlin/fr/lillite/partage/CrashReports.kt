package fr.lillite.partage

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import fr.lillite.partage.core.CrashStreak
import fr.lillite.partage.core.StartMode
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.readUpTo
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Crash reports kept on the phone, to be shared from Settings. Java/Kotlin crashes are
 * written as they happen; native crashes (libtorrent) and freezes (ANR) are read back from
 * Android's exit records at the next start.
 */
class CrashReports(private val context: Context) {
    private val dir = File(context.filesDir, "plantages").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("plantages", Context.MODE_PRIVATE)

    /**
     * Whether the previous run ended in a crash. Then the transfers that were running come back
     * paused, so a torrent that kills the app cannot make it crash again at every launch.
     */
    @Volatile var abnormalExit = false
        private set

    /** PN-20, PN-21: how this run starts, from the crashes in a row. */
    @Volatile var startMode = StartMode.NORMAL
        private set

    /** When the last run ended, as Android noted it; 0 when it does not say. */
    @Volatile var lastExitAt = 0L
        private set

    /** Runs of the app that ended by themselves in a crash or a freeze since the last start. */
    private var failures = 0

    /** The last exit counted in [failures]. */
    private var countedUpTo = 0L

    /** The app's state, joined to every crash (JR-33); set once the engines exist. */
    @Volatile var appState: (() -> String)? = null

    /**
     * What surrounds a crash (JR-11, 23, 32): the state of the app, the user's last actions and
     * the last lines of the log, all written before the process dies.
     */
    private fun around(): List<() -> String> = listOf(
        { appState?.invoke()?.let { section("Contexte", listOf(it)) }.orEmpty() },
        { section("Dernières actions", fr.lillite.partage.core.Journal.actions().takeLast(30)) },
        { section("Dernières lignes du journal", fr.lillite.partage.core.Journal.ring().takeLast(300).map { it.text() }) },
    )

    private fun section(title: String, lines: List<String>): String = buildString {
        appendLine()
        appendLine("--- $title")
        lines.forEach { appendLine(it) }
    }

    /** Kept aside, and given back to the heap at a crash: a full heap left no room for the report itself. */
    private val spare = AtomicReference<ByteArray?>(ByteArray(SPARE))

    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            // #326: the heap first, while it still holds what filled it (robot only, see OomDump).
            fr.lillite.partage.diag.OomDump.dumpIfAsked(context, e)
            spare.set(null)
            runCatching {
                val trace = e.stackTraceToString()
                write("java", assemble(listOf({ "Fil : ${t.name}" }, { "\n\n$trace" }, { "\n\n" + signature(trace) }) + around()))
                prefs.edit(commit = true) { putBoolean("aSignaler", true).putLong(JAVA_CRASH, System.currentTimeMillis()) }
            }
            runCatching { fr.lillite.partage.core.Journal.e("Plantage", "Exception non gérée dans ${t.name}", e); fr.lillite.partage.core.Journal.flush() }
            previous?.uncaughtException(t, e)
        }
        runCatching { collectExitReasons() }
        runCatching { chooseStart() }
    }

    /** Android 9 and 10 keep no record of the exits: there, only the crashes seen by the app itself count. */
    private fun chooseStart() {
        val java = prefs.getLong(JAVA_CRASH, 0)
        if (Build.VERSION.SDK_INT < 30 && java > 0) {
            failures = 1
            abnormalExit = true
            lastExitAt = java
        }
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        val before = CrashStreak(prefs.getInt(STREAK, 0), prefs.getLong(STREAK_AT, 0), prefs.getLong(STREAK_VERSION, version))
        val asked = prefs.getString(STREAK_ASKED, null)?.let { runCatching { StartMode.valueOf(it) }.getOrNull() }
        val (now, mode) = before.next(failures, System.currentTimeMillis(), version, asked)
        startMode = mode
        prefs.edit(commit = true) {
            putInt(STREAK, now.count).putLong(STREAK_AT, now.at).putLong(STREAK_VERSION, now.version)
            remove(STREAK_ASKED).remove(JAVA_CRASH)
            // counted once, even when its report could not be written and comes back at the next start
            if (countedUpTo > 0) putLong(COUNTED, countedUpTo)
        }
        if (now.count > 0) fr.lillite.partage.core.Journal.w("Appli", "Arrêts brutaux de suite : ${now.count} · démarrage ${mode.name.lowercase()}")
    }

    /** This run has lasted: the crashes before it are over. */
    fun stable() = prefs.edit { putInt(STREAK, 0) }

    /** Chosen on the rescue page, for the next start. */
    fun startNext(mode: StartMode) = prefs.edit(commit = true) { putString(STREAK_ASKED, mode.name) }

    /** A non-fatal failure worth a report (a network that could not start, a frozen start…). */
    fun record(kind: String, e: Throwable) = runCatching { write(kind, e.stackTraceToString()) }

    /** An unexpected error of a background [task], after which the app went on: a full report, like a crash's. */
    fun background(task: String, e: Throwable) {
        val trace = e.stackTraceToString()
        val signature = signature(trace)
        // the same error of an earlier run gives way to this one, and all together they stay few: never at the expense of a crash
        val old = list().filter { survived(it) }
        val same = old.filter { f -> runCatching { signature.trim() in f.readText() }.getOrDefault(false) }
        ((old - same.toSet()).drop(MAX_BACKGROUND - 1) + same).forEach { it.delete() }
        write(BACKGROUND, assemble(listOf({ "Tâche : $task (l'appli a continué)" }, { "\n\n$trace" }, { "\n\n$signature" }) + around()))
    }

    fun record(kind: String, text: String) = runCatching { write(kind, text) }

    /** The last run was stopped from outside (CF-76): the description, once, for the advice dialog. */
    fun externalStop(): String? = prefs.getString("arretExterieur", null)
    fun externalStopSeen() = prefs.edit { remove("arretExterieur") }

    /** A crash happened since the user last answered the « send the report? » banner (JR-34). */
    fun pendingReport(): Boolean = prefs.getBoolean("aSignaler", false)
    fun reportHandled() = prefs.edit { putBoolean("aSignaler", false) }

    fun describeApp(): String = "Partage P2P ${versionName()} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.SUPPORTED_ABIS.firstOrNull()}"

    /** Reports only: a temporary file left by a kill during a write is not a report. */
    fun list(): List<File> = dir.listFiles { f -> f.name.endsWith(".txt") }?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun clear() { dir.listFiles()?.forEach { it.delete() } }

    /** Reports added since the user last looked; shown once on the main screen. */
    fun unseen(): Int = list().count { it.lastModified() > prefs.getLong("vu", 0) }

    /** Among them, those of a run that stopped: not the errors the app went on after. */
    fun unseenStops(): Int = list().count { it.lastModified() > prefs.getLong("vu", 0) && !survived(it) }

    /** The last report of a run that stopped. */
    fun lastStop(): File? = list().firstOrNull { !survived(it) }

    private fun survived(report: File) = "-$BACKGROUND" in report.name
    fun markSeen() = prefs.edit().putLong("vu", System.currentTimeMillis()).apply()

    private fun header(kind: String) = buildString {
        appendLine("Partage P2P ${versionName()} · rapport « $kind »")
        appendLine("Date : " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.FRANCE).format(Date()))
        appendLine("Appareil : ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("ABI : ${Build.SUPPORTED_ABIS.joinToString()}")
        appendLine()
    }

    private fun write(kind: String, body: String) {
        val at = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        freeName(dir, "$at-$kind").writeTextAtomically(header(kind) + body)
        // Keep the last 30, the errors the app went on after not counted (see [background]).
        list().filterNot { survived(it) }.drop(30).forEach { it.delete() }
    }

    private fun collectExitReasons() {
        if (Build.VERSION.SDK_INT < 30) return
        val am = context.getSystemService(ActivityManager::class.java)
        val last = prefs.getLong("derniereSortie", 0)
        // First start after installing or clearing the app's data: the exits Android still lists
        // belong to the previous life of the app (clearing the data itself stops it). They are
        // logged, but not shown as « stopped from outside ».
        val firstStart = !prefs.contains("derniereSortie")
        val all = am.getHistoricalProcessExitReasons(context.packageName, 0, 10).filter { it.timestamp > last }
        // The built-in I2P router ends its own process each time it is turned off or the app stops
        // (I2pService.onUnbind): noted in the log, but neither a crash nor a stop from outside.
        val (ended, infos) = all.partition { endedItself(it.processName, context.packageName, it.reason, it.status) }
        for (i in ended) {
            fr.lillite.partage.core.Journal.i("Appli", "Fin du processus ${i.processName.substringAfter(':')} · ${time(i.timestamp)} · " +
                "${i.description ?: "-"} · importance ${i.importance} · PSS ${i.pss} Kio · RSS ${i.rss} Kio")
        }
        // The last run crashed (Java, native, a signal the app raised itself): the next start is a safe one.
        abnormalExit = infos.any { isCrash(it.reason, it.status) }
        val own = infos.filter { it.processName == context.packageName }
        val counted = prefs.getLong(COUNTED, last)
        val now = System.currentTimeMillis()
        failures = if (firstStart) 0 else own.count { isNew(it.timestamp, counted, now) && isFailure(it.reason, it.status, it.description) }
        countedUpTo = maxOf(counted, own.maxOfOrNull { it.timestamp } ?: 0)
        lastExitAt = own.maxOfOrNull { it.timestamp } ?: 0
        // CF-76: the app stopped from outside (forced stop, the phone's battery manager killing it).
        infos.maxByOrNull { it.timestamp }?.let { i ->
            if (isMemoryLimit(i.reason, i.description)) {
                // DG-66: not the battery settings: the advice of a stop from outside would mislead.
                if (!firstStart) fr.lillite.partage.core.Journal.anomaly("limite de mémoire d'Android", "appli", "Android a arrêté l'appli : elle dépassait la mémoire permise (${i.description ?: i.reason}) · PSS ${i.pss} Kio · RSS ${i.rss} Kio")
                return@let
            }
            val killed = i.reason == ApplicationExitInfo.REASON_USER_REQUESTED ||
                (i.reason == ApplicationExitInfo.REASON_SIGNALED && i.status == 9) || i.reason == ApplicationExitInfo.REASON_OTHER
            if (killed && !firstStart) {
                prefs.edit { putString("arretExterieur", i.description?.takeIf { it.isNotBlank() } ?: "raison ${i.reason}") }
                fr.lillite.partage.core.Journal.anomaly("arrêt par le téléphone", "appli", "L'appli a été arrêtée de l'extérieur (${i.description ?: i.reason}) : réglages de batterie du téléphone à vérifier")
            }
        }
        // Each exit is noted as seen on the disk as soon as its report is written: an app that dies again
        // within seconds would otherwise report the same one at every start.
        val done = eachOnce(infos.sortedBy { it.timestamp }, seen = { prefs.edit(commit = true) { putLong("derniereSortie", it.timestamp) } }, ::reportExit)
        if (!done) return
        // Always written (now when Android lists no exit yet): the next start is no longer the first.
        prefs.edit { putLong("derniereSortie", all.maxOfOrNull { it.timestamp } ?: maxOf(last, System.currentTimeMillis())) }
    }

    /** The kind of report an exit deserves, null for one that is neither a crash nor a freeze. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun kindOfExit(reason: Int, description: String?): String? = when (reason) {
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "natif"

        // Killed by a signal without going through Android's crash handler (no tombstone):
        // a native library that resets SIGBUS/SIGSEGV to the default action and re-raises it.
        ApplicationExitInfo.REASON_SIGNALED -> "signal"

        ApplicationExitInfo.REASON_ANR -> "blocage"

        ApplicationExitInfo.REASON_LOW_MEMORY -> "memoire"

        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "ressources"

        else -> if (isMemoryLimit(reason, description)) "memoire" else null
    }

    /** What Android says of an exit, in readable lines; the same in a full report and in a short one. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun exitFacts(i: ApplicationExitInfo, kind: String): String = buildString {
        if (i.reason == ApplicationExitInfo.REASON_SIGNALED) appendLine("Signal : ${signalName(i.status)}")
        appendLine("Raison : ${i.description?.takeIf { it.isNotBlank() } ?: kind}")
        appendLine("Processus : ${i.processName}")
        appendLine("Importance : ${i.importance} · PSS : ${i.pss} Kio · RSS : ${i.rss} Kio")
        appendLine("Survenu : ${time(i.timestamp)}")
        appendLine()
    }

    private fun time(at: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.FRANCE).format(Date(at))

    /** One past exit: a line of the log, and a report when it was a crash or a freeze. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun reportExit(i: ApplicationExitInfo) {
        fr.lillite.partage.core.Journal.i("Appli", "Fin précédente du processus · raison ${i.reason} (${i.description ?: "-"}) · " +
            time(i.timestamp) + " · PSS ${i.pss} Kio" +
            if (i.reason == ApplicationExitInfo.REASON_SIGNALED) " · signal ${signalName(i.status)}" else "")
        val kind = kindOfExit(i.reason, i.description) ?: return
        if (isBug(i.reason, i.status)) prefs.edit { putBoolean("aSignaler", true) }
        runCatching { write(kind, fullExit(i, kind)) }.getOrElse { e ->
            fr.lillite.partage.core.Journal.w("Appli", "Rapport « $kind » abrégé : ${e.javaClass.simpleName}")
            write(kind, exitFacts(i, kind) + "(trace non lue : ${e.javaClass.simpleName})")
        }
    }

    /** The report of an exit with its trace, as Android kept it. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun fullExit(i: ApplicationExitInfo, kind: String): String {
        val native = i.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
        // A native tombstone of a busy process (threads, mappings, log buffers) can pass 512 KiB.
        val cap = if (native) 4 * 1024 * 1024 else 512 * 1024
        val trace = runCatching { i.traceInputStream?.use { it.readUpTo(cap) } }.getOrNull()
        // Native crash: the tombstone is a protobuf, decoded into the usual text (DG-2); the
        // signature is taken on the faulting thread only (DG-3). If it does not decode, the
        // readable runs of bytes are kept as before.
        val tomb = if (trace != null && native) fr.lillite.partage.core.TombstoneText.decode(trace) else null
        val text = when {
            trace == null -> "(pas de trace fournie par Android)"
            tomb != null -> tomb.text
            native -> printable(trace) // tombstone (protobuf): keep the readable parts
            else -> trace.toString(Charsets.UTF_8)
        }
        return signature(tomb?.crashText ?: text) + exitFacts(i, kind) + text
    }

    private fun signature(trace: String): String =
        "Signature : ${fr.lillite.partage.core.CrashSignature.of(trace)} · ${fr.lillite.partage.core.CrashSignature.title(trace)}\n"

    private fun signalName(n: Int): String = when (n) {
        4 -> "4 (SIGILL)"; 6 -> "6 (SIGABRT)"; 7 -> "7 (SIGBUS, accès mémoire à un fichier impossible)"
        8 -> "8 (SIGFPE)"; 9 -> "9 (SIGKILL, tué par le système)"; 11 -> "11 (SIGSEGV)"; 15 -> "15 (SIGTERM)"
        else -> n.toString()
    }

    /** Runs of printable characters, at least 4 long: frames, library names and messages from a binary tombstone. */
    private fun printable(b: ByteArray): String {
        val out = StringBuilder()
        val run = StringBuilder()
        for (x in b) {
            val c = x.toInt() and 0xFF
            if (c in 0x20..0x7E) run.append(c.toChar())
            else { if (run.length >= 4) out.appendLine(run); run.clear() }
        }
        if (run.length >= 4) out.appendLine(run)
        return out.toString()
    }

    private fun versionName(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "?"

    companion object {
        /** Report kinds written by the app: public words a bug report keeps readable (DG-4). */
        val KINDS = listOf("natif", "signal", "blocage", "memoire", "ressources", "java", "demarrage-bloque", BACKGROUND)

        /** An error of a background task the app went on after. */
        private const val BACKGROUND = "tache-de-fond"
        private const val MAX_BACKGROUND = 10

        /**
         * Whether an exit is a bug worth the « send the report? » offer (JR-34): a native crash, a
         * freeze, or a signal the app raised itself (SIGSEGV, SIGBUS, SIGABRT re-raised by a
         * library). A SIGKILL never is: only the system or another process sends it (forced stop,
         * the phone's battery manager, the robots' Macrobenchmark); the report is still written
         * and the « stopped from outside » advice (CF-76) still shown.
         */
        fun isBug(reason: Int, status: Int): Boolean = when (reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR -> true
            ApplicationExitInfo.REASON_SIGNALED -> status != SIGKILL
            else -> false
        }

        /**
         * DG-66: Android 17 stops an app that uses more memory than the phone allows it. It says so with
         * its own reason since API 37.2, and before with REASON_OTHER and « MemoryLimiter:AnonSwap ».
         */
        @RequiresApi(Build.VERSION_CODES.R)
        fun isMemoryLimit(reason: Int, description: String?): Boolean = reason == MEMORY_LIMITER ||
            (reason == ApplicationExitInfo.REASON_OTHER && description?.contains("MemoryLimiter") == true)

        /** ApplicationExitInfo.REASON_MEMORY_LIMITER (API 37.2), by its value: older phones do not have the name. */
        private const val MEMORY_LIMITER = 17

        /**
         * Whether an exit is the end of a process of the app other than the main one (the I2P router),
         * which stops by a SIGKILL it sends itself. Android does not say who sent it: one killed by the
         * phone looks the same, and the log keeps its details. Its native crashes stay reports.
         */
        @RequiresApi(Build.VERSION_CODES.R)
        fun endedItself(process: String?, packageName: String, reason: Int, status: Int): Boolean =
            process != null && process.startsWith("$packageName:") && reason == ApplicationExitInfo.REASON_SIGNALED && status == SIGKILL

        /**
         * Whether the app brought itself down, so that its torrents come back paused. Android or the
         * phone's battery manager killing it (SIGKILL) is no crash: the downloads go on by themselves.
         */
        fun isCrash(reason: Int, status: Int): Boolean = when (reason) {
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> true
            ApplicationExitInfo.REASON_SIGNALED -> status != SIGKILL
            else -> false
        }

        /** A run that counts in the crashes in a row (PN-21): a crash, a freeze, or more memory than the phone allows. */
        @RequiresApi(Build.VERSION_CODES.R)
        fun isFailure(reason: Int, status: Int, description: String?): Boolean =
            isCrash(reason, status) || reason == ApplicationExitInfo.REASON_ANR ||
                reason == ApplicationExitInfo.REASON_INITIALIZATION_FAILURE || isMemoryLimit(reason, description)

        /** An exit that still counts in the crashes in a row: not [counted] yet, and of the last day. */
        internal fun isNew(at: Long, counted: Long, now: Long): Boolean = at > counted && now - at < CrashStreak.FORGOTTEN_MS

        private const val COUNTED = "derniereComptee"
        private const val JAVA_CRASH = "plantageJava"
        private const val STREAK = "suite"
        private const val STREAK_AT = "suiteLe"
        private const val STREAK_VERSION = "suiteVersion"
        private const val STREAK_ASKED = "suiteChoix"
        private const val SIGKILL = 9
        private const val SPARE = 1 shl 20

        /** The [parts] one after the other: one that fails (no memory left, engines not there yet) never takes the others away. */
        internal fun assemble(parts: List<() -> String>): String =
            parts.joinToString("") { part -> runCatching(part).getOrElse { "\n(partie non lue : ${it.javaClass.simpleName})\n" } }

        /**
         * Deals with each of [items] and marks it [seen] at once, so it never comes back. Stops at the
         * first that [handle] could not deal with (a full disk): it and the next ones wait for the next start.
         */
        internal fun <T> eachOnce(items: List<T>, seen: (T) -> Unit, handle: (T) -> Unit): Boolean = items.all { item ->
            runCatching { handle(item) }.isSuccess.also { if (it) seen(item) }
        }

        /** A report file not taken yet: two exits of the same kind read in the same second keep one each. */
        internal fun freeName(dir: File, base: String): File =
            generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) "$base.txt" else "$base-$it.txt") }.first { !it.exists() }

        /** The kind in a report's first line (« rapport « natif » »), null when absent. */
        fun kindOf(report: String): String? = Regex("rapport « ([\\w-]{1,40}) »").find(report.take(300))?.groupValues?.get(1)
    }
}
