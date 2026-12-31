package fr.lillite.partage.diag

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import fr.lillite.partage.CrashReports
import fr.lillite.partage.PartageApp
import fr.lillite.partage.core.DiagnosticFile
import fr.lillite.partage.core.DiagnosticFile.Part
import fr.lillite.partage.core.Journal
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
    )

    /** A file ready to leave: [file] as it goes out (compressed when [gzip], DG-53), [name] the name it gets outside. */
    data class Ready(val file: File, val name: String, val gzip: Boolean, val result: DiagnosticFile.Result, val cleaned: Boolean) {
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
     * always. A line marked [CLEANED] was already cleaned as a whole event (its private fields
     * known): only the mask is left to apply.
     */
    fun filter(scrubber: ReportScrubber?): (String) -> String {
        val mask = PrivateMask(trackerValues())
        if (scrubber == null) return { line -> mask.mask(line.removePrefix(CLEANED)) }
        return { line -> if (line.startsWith(CLEANED)) mask.mask(line.substring(1)) else mask.mask(scrubber.scrub(line)) }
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
        Journal.i("Diagnostic", "Fichier demandé : ${c.parts.joinToString(",") { it.id }} · nettoyé ${c.clean} · gz ${c.gzip}")
        Journal.flush()
        val dir = File(app.cacheDir, "partage/journal-unique").apply { mkdirs() }
        val now = System.currentTimeMillis()
        // Old files go, but not those of the last hour: a share menu may still be reading one.
        listOfNotNull(dir, dir.parentFile).forEach { d -> d.listFiles()?.filter { it.isFile && now - it.lastModified() > HOUR }?.forEach { it.delete() } }
        val file = File(dir, DiagnosticFile.fileName(now, c.gzip))
        // JD-33: written under a name of its own, given its real name only once complete: a file
        // replaced by a newer request never mixes with it, and a half-written file is never shown
        val partial = java.nio.file.Files.createTempFile(dir.toPath(), "en-cours-", ".part").toFile()
        val header = "Diagnostic Partage P2P · " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.FRANCE).format(Date(now)) +
            "\nParties : " + c.parts.sortedBy { it.ordinal }.joinToString { it.title } +
            "\nNettoyé des données personnelles : " + (if (c.clean) "oui" else "non (secrets et trackers privés masqués)")
        val scrubber = scrubber(c.clean)
        val filter = filter(scrubber)
        val started = System.nanoTime()
        val sections = DiagnosticSections(app).sections(c, scrubber, filter, progress, stop).map { s ->
            DiagnosticFile.Section(s.part, s.filtered) { w ->
                if (stop()) throw java.util.concurrent.CancellationException("remplacé par une autre demande")
                part(s.part)
                s.write(w)
            }
        }
        val result = try {
            DiagnosticFile.packed(partial.outputStream(), c.gzip).use { DiagnosticFile.write(it, header, sections, c.parts, filter) }.also {
                if (stop()) throw java.util.concurrent.CancellationException("remplacé par une autre demande")
                if (!partial.renameTo(file)) {
                    file.delete()
                    check(partial.renameTo(file)) { "fichier impossible à nommer" }
                }
            }
        } finally {
            partial.delete()
        }
        Journal.i("Diagnostic", "Fichier de ${result.bytes / 1024} Kio prêt en ${(System.nanoTime() - started) / 1_000_000} ms")
        return Ready(file, file.name, c.gzip, result, c.clean)
    }

    /** A crash report as it may leave the phone (JD-11, JD-22): secrets and private trackers masked. */
    fun crashText(f: File): String {
        val mask = PrivateMask(trackerValues())
        return f.readText().lineSequence().joinToString("\n") { mask.mask(it) }
    }

    /** Opens [uri] for writing from the start; some document providers refuse « wt », « w » then. */
    fun openForWriting(uri: Uri): java.io.OutputStream =
        runCatching { app.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: app.contentResolver.openOutputStream(uri, "w") ?: error("écriture refusée")

    /** Where a saved file went, in words the user knows (JD-17). */
    data class Saved(val uri: Uri, val where: String)

    /**
     * One tap to the phone's Downloads folder (JD-15): MediaStore, no permission, Android 10 and
     * later. Null on Android 9: the page then opens Android's picker instead.
     */
    fun saveToDownloads(r: Ready): Saved? {
        if (Build.VERSION.SDK_INT < 29) return null
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, r.name)
            put(MediaStore.MediaColumns.MIME_TYPE, r.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Téléchargements inaccessible")
        runCatching {
            resolver.openOutputStream(uri)?.use { DiagnosticFile.copy(r.file, it) } ?: error("écriture refusée")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }.onFailure { resolver.delete(uri, null, null); throw it }
        Journal.action("diagnostic enregistré dans Téléchargements")
        return Saved(uri, "Téléchargements › ${r.name}")
    }

    /** To a place picked in Android's picker (JD-16). */
    fun saveTo(r: Ready, uri: Uri): Saved {
        openForWriting(uri).use { DiagnosticFile.copy(r.file, it) }
        Journal.action("diagnostic enregistré à l'endroit choisi")
        val name = runCatching {
            app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: r.name
        return Saved(uri, name)
    }

    /** The file as it leaves (compressed when asked), in the cache, for the share menu (JD-18). */
    fun outgoing(r: Ready): File = r.file.also { it.setLastModified(System.currentTimeMillis()) } // kept an hour from now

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

        /** Marks a line already cleaned (a control character, never in the app's own text). */
        const val CLEANED = "\u0001"
        private const val HOUR = 3_600_000L

        fun share(ctx: Context, file: File, mime: String, title: String) {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fichiers", file)
            val i = Intent(Intent.ACTION_SEND).setType(mime)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, title)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(i, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        /** Opens a saved file with the phone's apps (JD-17). */
        fun open(ctx: Context, uri: Uri, mime: String) {
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(Intent.createChooser(i, "Ouvrir le fichier").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        /** Shares a saved file again from where it is (JD-17). */
        fun shareUri(ctx: Context, uri: Uri, mime: String) {
            val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(i, "Diagnostic Partage P2P").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
