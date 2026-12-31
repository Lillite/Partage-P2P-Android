package fr.lillite.partage.diag

import android.content.ClipData
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import fr.lillite.partage.CrashReports
import fr.lillite.partage.PartageApp
import fr.lillite.partage.core.DiagnosticFile
import fr.lillite.partage.core.DiagnosticFile.Part
import fr.lillite.partage.core.DiagnosticPeriod
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.JournalExport
import fr.lillite.partage.core.PrivateMask
import fr.lillite.partage.core.ReportScrubber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The single diagnostic file of the page « Journal, plantages et rapports » (cahier JD): the
 * parts the user ticked, written once to the cache, then saved to Downloads, to a place picked
 * in Android's picker, or shared. Everything here runs off the main thread.
 */
class DiagnosticExport(private val app: PartageApp) {
    /** What the user chose (JD-6 to JD-12). [crash] null = every crash report (the last 10). */
    data class Choice(
        val parts: Set<Part>,
        val clean: Boolean,
        val gzip: Boolean,
        val description: String = "",
        val crash: File? = null,
        val span: Span = Span(),
        val split: Long = DiagnosticFile.SPLIT_DEFAULT,
    )

    /**
     * The period asked (JD-34). [from] and [to] only count for a precise one (JD-35); [to] 0 = now,
     * whenever the file is made.
     */
    data class Span(val kind: DiagnosticPeriod.Kind = DiagnosticPeriod.Kind.ALL, val from: Long = 0, val to: Long = 0) {
        /** False when it ends before it starts, or starts later than [now]. */
        fun valid(now: Long = System.currentTimeMillis()) = kind != DiagnosticPeriod.Kind.PRECISE || precise(now) != null

        private fun precise(now: Long) = if (to == 0L && from > now) null else DiagnosticPeriod.precise(from, if (to == 0L) Long.MAX_VALUE else to)

        fun period(now: Long): DiagnosticPeriod =
            if (kind == DiagnosticPeriod.Kind.PRECISE) requireNotNull(precise(now)) { "la fin est avant le début" }
            else DiagnosticPeriod.of(kind, now, launchedAt(now), Journal.session)
    }

    /**
     * What is ready to leave: one file, or the pieces of a big one in order (JD-42), as they go out
     * (compressed when [gzip], DG-53). [empty]: the journal was asked but has no line in the period (JD-40).
     */
    data class Ready(val files: List<File>, val gzip: Boolean, val result: DiagnosticFile.Result, val cleaned: Boolean, val empty: Boolean = false) {
        val file get() = files.first()
        val name: String get() = file.name
        val mime get() = DiagnosticFile.mime(gzip)
    }

    /** Values that tell a private tracker (JD-11): hosts and ids of sites with an account, added indexers. */
    fun trackerValues(): List<String> = buildList {
        runCatching { app.prefs.settings.value.indexers.forEach { add(runCatching { it.url.toUri().host }.getOrNull() ?: it.url); add(it.name) } }
        runCatching {
            val st = savedSites(app)
            st.sites.filter { it.id in st.config.keys }.forEach { site ->
                site.links.forEach { l -> runCatching { l.toUri().host }.getOrNull()?.let(::add) }
                add(site.id); add(site.name)
            }
        }
    }.filter { it.isNotBlank() }

    /** The report cleaner of one file (one instance: the same peer is « IP-3 » on every line), or null when not asked. */
    fun scrubber(clean: Boolean): ReportScrubber? = if (!clean) null else
        ReportScrubber(BugReport(app).privateValues(), CrashReports.KINDS + Journal.anomalies.value.map { it.kind } + "StrictMode")

    /**
     * The filter every line goes through: the report cleaner when asked, the private tracker mask
     * always. A line marked [JournalExport.CLEANED] was already cleaned as a whole event (its private fields
     * known): only the mask is left to apply.
     */
    fun filter(scrubber: ReportScrubber?): (String) -> String {
        val mask = PrivateMask(trackerValues())
        if (scrubber == null) return { line -> mask.mask(line.removePrefix(JournalExport.CLEANED)) }
        return { line -> if (line.startsWith(JournalExport.CLEANED)) mask.mask(line.substring(1)) else mask.mask(scrubber.scrub(line)) }
    }

    /**
     * Writes the chosen parts into the cache (JD-13). [part] is told when each part starts and
     * [progress] how far the journal of several days is (JD-33); [stop] ends the journal early
     * when another file was asked.
     */
    internal fun prepare(
        c: Choice,
        part: (Part) -> Unit = {},
        progress: DiagnosticSections.Progress = DiagnosticSections.Progress { _, _ -> },
        stop: () -> Boolean = { false },
    ): Ready {
        Journal.i("Diagnostic", "Fichier demandé : ${c.parts.joinToString(",") { it.id }} · nettoyé ${c.clean} · gz ${c.gzip} · période ${c.span.kind.id} · découpé ${c.split / 1_000_000} Mo")
        Journal.flush()
        val dir = File(app.cacheDir, "partage/journal-unique").apply { mkdirs() }
        val now = System.currentTimeMillis()
        // Old files go, but not those of the last hour: a share menu may still be reading one.
        listOfNotNull(dir, dir.parentFile).forEach { d -> d.listFiles()?.filter { it.isFile && now - it.lastModified() > HOUR }?.forEach { it.delete() } }
        val period = c.span.period(now)
        val header = { k: Int -> headerOf(c, period, now, k) }
        val scrubber = scrubber(c.clean)
        val filter = filter(scrubber)
        val started = System.nanoTime()
        var lines = 0L
        val sections = DiagnosticSections(app).sections(c, period, scrubber, filter, progress, stop) { lines += it }.map { s ->
            DiagnosticFile.Section(s.part, s.filtered) { w ->
                if (stop()) throw replaced()
                part(s.part)
                s.write(w)
            }
        }
        // JD-33: written under names of their own, given their real ones only once all complete: a file
        // replaced by a newer request never mixes with it, and a half-written file is never shown
        val partials = ArrayList<File>()
        val files = ArrayList<File>()
        val result = try {
            DiagnosticFile.writePieces(c.split, c.gzip, header, sections, c.parts, filter) {
                java.nio.file.Files.createTempFile(dir.toPath(), "en-cours-", ".part").toFile().also { partials += it }.outputStream()
            }.also {
                if (stop()) throw replaced()
                partials.forEachIndexed { i, partial -> files += named(partial, File(dir, DiagnosticFile.pieceName(DiagnosticFile.fileName(now, c.gzip), i + 1, partials.size))) }
            }
        } finally {
            partials.forEach { it.delete() }
            if (files.size < partials.size) files.forEach { it.delete() }
        }
        Journal.i("Diagnostic", "Fichier de ${result.bytes / 1024} Kio (${files.size} morceau(x)) prêt en ${(System.nanoTime() - started) / 1_000_000} ms")
        return Ready(files, c.gzip, result, c.clean, empty = nothingIn(c, period, now, lines, ownLine = Journal.level <= Journal.Level.INFO))
    }

    /** Several reports of one file: the same address has the same mask in all. */
    fun crashTexts(files: List<File>, clean: Boolean): List<String> {
        val filter = filter(scrubber(clean))
        return files.map { f -> f.readText().lineSequence().joinToString("\n", transform = filter) }
    }

    /** Opens [uri] for writing from the start; some document providers refuse « wt », « w » then. */
    fun openForWriting(uri: Uri): java.io.OutputStream =
        runCatching { app.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: app.contentResolver.openOutputStream(uri, "w") ?: error("écriture refusée")

    /** Where the saved file, or each of its pieces, went, in words the user knows (JD-17). */
    data class Saved(val uris: List<Uri>, val where: String) {
        val uri get() = uris.first()
    }

    /**
     * One tap to the phone's Downloads folder (JD-15), every piece at once (JD-46): MediaStore, no
     * permission, Android 10 and later. Null on Android 9: the page then opens Android's picker instead.
     */
    fun saveToDownloads(r: Ready): Saved? {
        if (Build.VERSION.SDK_INT < 29) return null
        val resolver = app.contentResolver
        val uris = saveAll(r.files) { f ->
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                put(MediaStore.MediaColumns.MIME_TYPE, r.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Téléchargements inaccessible")
            Target(uri, delete = { resolver.delete(uri, null, null) }) {
                resolver.openOutputStream(uri)?.use { DiagnosticFile.copy(f, it) } ?: error("écriture refusée")
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
        }
        Journal.action("diagnostic enregistré dans Téléchargements")
        return Saved(uris, if (uris.size == 1) "Téléchargements › ${r.name}" else "Téléchargements")
    }

    /** To a place picked in Android's picker (JD-16). */
    fun saveTo(r: Ready, uri: Uri): Saved {
        openForWriting(uri).use { DiagnosticFile.copy(r.file, it) }
        Journal.action("diagnostic enregistré à l'endroit choisi")
        return Saved(listOf(uri), displayName(app.contentResolver, uri) ?: r.name)
    }

    /** Every piece into the folder picked in Android's picker (JD-46). */
    fun saveToFolder(r: Ready, tree: Uri): Saved {
        val resolver = app.contentResolver
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val uris = saveAll(r.files) { f ->
            val uri = DocumentsContract.createDocument(resolver, folder, r.mime, f.name) ?: error("dossier inaccessible")
            Target(uri, delete = { DocumentsContract.deleteDocument(resolver, uri) }) { openForWriting(uri).use { DiagnosticFile.copy(f, it) } }
        }
        Journal.action("diagnostic enregistré dans le dossier choisi")
        return Saved(uris, displayName(resolver, folder) ?: r.name)
    }

    /** The files as they leave (compressed when asked), in the cache, for the share menu (JD-18). */
    fun outgoing(r: Ready): List<File> = r.files.onEach { it.setLastModified(System.currentTimeMillis()) } // kept an hour from now

    /** Short text of the parts the relay and a GitHub ticket accept, always cleaned (JD-19). */
    fun publicParts(c: Choice): List<BugReport.Part> {
        val ids = mapOf(
            Part.DESCRIPTION to "description", Part.CRASHES to "plantage", Part.CONTEXT to "contexte", Part.ANOMALIES to "anomalies",
            Part.ACTIONS to "actions", Part.DURATIONS to "durees", Part.RECENT to "journal",
        )
        val keep = c.parts.intersect(DiagnosticFile.PUBLIC_PARTS).mapNotNull { ids[it] }.toSet()
        // only the report the user picked (or the one of the crash offer): never one joined unasked
        val crash = if (Part.CRASHES in c.parts) c.crash else null
        val mask = PrivateMask(trackerValues())
        return BugReport(app).build(c.description, crash, withLog = Part.RECENT in c.parts)
            .filter { it.id in keep }
            .map { it.copy(text = it.text.lineSequence().joinToString("\n") { l -> mask.mask(l) }) }
    }

    companion object {
        /** The sites and their accounts; read from their file on the rescue page, where the engines stay closed (PN-21). */
        fun savedSites(app: PartageApp) =
            (if (app.rescue) fr.lillite.partage.search.cardigann.CardigannCatalog(File(app.filesDir, "cardigann")) else app.engines.sites).state.value

        /** When the app was started, on the clock of [now] (JD-34). */
        private fun launchedAt(now: Long) = now - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())

        private const val HOUR = 3_600_000L

        /** The address other apps read a file of the cache at. */
        fun uriOf(ctx: Context, file: File): Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fichiers", file)

        /** Shares every file of [uris] in one go (JD-46). */
        fun shareUris(ctx: Context, uris: List<Uri>, mime: String, title: String) {
            val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            i.setType(mime).putExtra(Intent.EXTRA_SUBJECT, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // every address in the clip: the right to read goes to each one, not to the first only
            i.clipData = ClipData.newRawUri(title, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            ctx.startActivity(Intent.createChooser(i, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        /** Opens a saved file with the phone's apps (JD-17). */
        fun open(ctx: Context, uri: Uri, mime: String) {
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(Intent.createChooser(i, "Ouvrir le fichier").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

private fun replaced() = java.util.concurrent.CancellationException("remplacé par une autre demande")

/**
 * The journal was asked for a period that has none of its lines: worth telling (JD-40). The line that
 * notes this very request ([ownLine]) does not count, once in each part it is in.
 */
internal fun nothingIn(c: DiagnosticExport.Choice, period: DiagnosticPeriod, now: Long, lines: Long, ownLine: Boolean): Boolean {
    val parts = listOf(Part.JOURNAL, Part.RECENT).count { it in c.parts }
    return !period.whole && parts > 0 && lines <= if (ownLine && now in period) parts else 0
}

/** What piece [k] starts with (JD-36, JD-45). */
private fun headerOf(c: DiagnosticExport.Choice, period: DiagnosticPeriod, now: Long, k: Int): String = buildList {
    add("Diagnostic Partage P2P · " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.FRANCE).format(Date(now)))
    add("Parties : " + c.parts.sortedBy { it.ordinal }.joinToString { it.title })
    add("Nettoyé des données personnelles : " + if (c.clean) "oui" else "non (secrets et trackers privés masqués)")
    add("Période : " + period.describe(now))
    if (c.split > 0) add("Découpage : ${c.split / 1_000_000} Mo au plus par fichier · partie $k")
}.joinToString("\n")

/** Gives a complete file its real name. */
private fun named(partial: File, file: File): File {
    if (!partial.renameTo(file)) {
        file.delete()
        check(partial.renameTo(file)) { "fichier impossible à nommer" }
    }
    return file
}

private class Target(val uri: Uri, val delete: () -> Unit, val write: () -> Unit)

/** All the pieces or none: when one fails, those already written are taken away (a set with a hole is of no use). */
private fun saveAll(files: List<File>, create: (File) -> Target): List<Uri> {
    val done = ArrayList<Target>()
    runCatching { files.forEach { f -> create(f).also { done += it }.write() } }
        .onFailure { e ->
            done.forEach { t -> runCatching { t.delete() } }
            throw e
        }
    return done.map { it.uri }
}

private fun displayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
    resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
}.getOrNull()

/** A crash report (JD-11, JD-22): secrets and private trackers masked; [clean]: to be shared, without names nor addresses either. */
fun DiagnosticExport.crashText(f: java.io.File, clean: Boolean = false): String = crashTexts(listOf(f), clean).single()
