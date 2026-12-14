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
import fr.lillite.partage.UserSettings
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

    /** A file ready to leave: [plain] is the text, [name] the name it gets outside (.gz when compressed). */
    data class Ready(val plain: File, val name: String, val gzip: Boolean, val result: DiagnosticFile.Result, val cleaned: Boolean) {
        val mime get() = DiagnosticFile.mime(gzip)
    }

    /** Values that tell a private tracker (JD-11): hosts and ids of sites with an account, added indexers. */
    fun trackerValues(): List<String> = buildList {
        runCatching { app.prefs.settings.value.indexers.forEach { add(runCatching { it.url.toUri().host }.getOrNull() ?: it.url) } }
        runCatching {
            val st = app.engines.sites.state.value
            st.sites.filter { it.id in st.config.keys }.forEach { site ->
                site.links.forEach { l -> runCatching { l.toUri().host }.getOrNull()?.let(::add) }
                add(site.id)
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

    /** Writes the chosen parts into the cache (JD-13). */
    fun prepare(c: Choice): Ready {
        Journal.i("Diagnostic", "Fichier demandé : ${c.parts.joinToString(",") { it.id }} · nettoyé ${c.clean} · gz ${c.gzip}")
        Journal.flush()
        val dir = File(app.cacheDir, "partage/journal-unique").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val now = System.currentTimeMillis()
        val plain = File(dir, DiagnosticFile.fileName(now, false))
        val header = "Diagnostic Partage P2P · " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.FRANCE).format(Date(now)) +
            "\nParties : " + c.parts.sortedBy { it.ordinal }.joinToString { it.title } +
            "\nNettoyé des données personnelles : " + (if (c.clean) "oui" else "non (secrets et trackers privés masqués)")
        val scrubber = scrubber(c.clean)
        val result = plain.outputStream().use { DiagnosticFile.write(it, header, sections(c, scrubber), c.parts, filter(scrubber)) }
        Journal.i("Diagnostic", "Fichier de ${result.bytes / 1024} Kio prêt")
        return Ready(plain, DiagnosticFile.fileName(now, c.gzip), c.gzip, result, c.clean)
    }

    /** Every part's lines, in the words of the old diagnostic (Diagnostic.build) and bug report (BugReport.build). */
    fun sections(c: Choice, cleaner: ReportScrubber?): List<DiagnosticFile.Section> {
        val e = app.engines
        /** An event, cleaned with its private fields when cleaning (marked so the filter does not clean it twice). */
        fun event(ev: Journal.Event): String = cleaner?.scrub(ev)?.lineSequence()?.joinToString("\n") { CLEANED + it } ?: ev.text()
        return listOf(
            DiagnosticFile.Section(Part.DESCRIPTION) { w -> c.description.trim().takeIf { it.isNotEmpty() }?.let(w) },
            DiagnosticFile.Section(Part.APP) { w ->
                w(app.crashes.describeApp())
                val rt = Runtime.getRuntime()
                w("Mémoire Java : ${(rt.totalMemory() - rt.freeMemory()) / 1048576} / ${rt.maxMemory() / 1048576} Mio")
                runCatching { w("Stockage libre : ${android.os.StatFs(e.btDownloadDir.absolutePath).availableBytes / 1048576} Mio") }
            },
            DiagnosticFile.Section(Part.NETWORKS) { w ->
                w("Connexion : ${app.link.value} · démarrés : ${e.started}")
                listOf("BitTorrent" to e.torrentStatus.value, "eMule" to e.ed2kStatus.value).forEach { (n, s) ->
                    w("$n : ${s.headline} (en marche : ${s.running})"); s.details.forEach { w("    $it") }
                }
                runCatching { w("Index DHT : ${e.torrent.crawl.value}") }
                runCatching { w("Pare-feu IPv6 de la box : ${e.ipv6Firewall.status}") }
            },
            DiagnosticFile.Section(Part.TRANSFERS) { w ->
                e.transfers.value.forEach { t ->
                    w("${t.network.label} · ${t.state} · ${t.doneBytes}/${t.totalBytes} o · ↓${t.downRate} ↑${t.upRate} · pairs ${t.peers} sources ${t.seeds}" +
                        (t.error?.let { " · erreur : $it" } ?: "") + " · ${t.name}")
                }
            },
            // DG-22: the Flux in numbers only (an address may hold a key, a name may tell a private tracker)
            DiagnosticFile.Section(Part.FLUX) { w ->
                val feeds = e.rss.feeds
                val now = System.currentTimeMillis()
                val last = feeds.maxOfOrNull { e.rss.lastRead(it) } ?: 0L
                w("Flux suivis : ${feeds.size} · actifs ${feeds.count { it.enabled }} · à compte ${feeds.count { e.rss.isPrivate(it) }}" +
                    " · prêts à l'emploi ${feeds.count { it.url.startsWith(fr.lillite.partage.search.RssAutomation.SITE) }}")
                w("Dernière lecture : " + (if (last > 0) "il y a ${(now - last) / 60_000} min" else "jamais") +
                    " · en erreur ${feeds.count { e.rss.health(it).error != null }}")
                w("Éléments gardés : ${e.flux.store.size} · direct : ${e.flux.book.settings.liveOrigins.ifEmpty { setOf("coupé") }.joinToString()}" +
                    " · flux prêts à l'emploi proposés : ${if (e.flux.book.settings.recommendedRev > 0) "oui" else "pas encore"}")
            },
            DiagnosticFile.Section(Part.SETTINGS) { w ->
                val json = kotlinx.serialization.json.Json { prettyPrint = true; encodeDefaults = true }
                w(Journal.redact(json.encodeToString(UserSettings.serializer(), app.prefs.settings.value)))
                w("Sources publiques : " + e.publicSources().joinToString { it.name })
            },
            DiagnosticFile.Section(Part.CRASHES) { w ->
                val files = c.crash?.let { listOf(it) } ?: app.crashes.list().take(10)
                files.filter { it.isFile }.forEach { f -> w("--- ${f.name}"); w(f.readText().take(200_000)) }
            },
            DiagnosticFile.Section(Part.JOURNAL) { w ->
                // Compressed and JSON files are written back as readable lines; cleaned events keep their private fields hidden.
                Journal.files().forEach { f ->
                    w("--- ${f.name}")
                    if (cleaner == null) Journal.readable(f).forEach(w)
                    else {
                        val input = if (f.name.endsWith(".gz")) java.util.zip.GZIPInputStream(f.inputStream()) else f.inputStream()
                        input.bufferedReader(Charsets.UTF_8).use { r ->
                            r.lineSequence().forEach { line -> w(Journal.Event.parse(line)?.let(::event) ?: line) }
                        }
                    }
                }
            },
            DiagnosticFile.Section(Part.RECENT) { w ->
                Journal.ring().takeLast(1_500).forEach { ev -> w(event(ev)) }
            },
            DiagnosticFile.Section(Part.CONTEXT) { w -> w(ReportContext.build(app)) },
            DiagnosticFile.Section(Part.ANOMALIES) { w ->
                Journal.anomalies.value.forEach { a -> w("${a.kind} · ${a.key} · ${a.count} fois · ${a.detail}") }
            },
            DiagnosticFile.Section(Part.DURATIONS) { w ->
                Journal.spans().forEach { s -> w("${s.name} : ${s.count} fois, moyenne ${if (s.count > 0) s.totalMs / s.count else 0} ms, max ${s.maxMs} ms, ${s.slow} lentes") }
            },
            DiagnosticFile.Section(Part.ACTIONS) { w -> Journal.actions().forEach(w) },
            DiagnosticFile.Section(Part.ANDROID) { w ->
                val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "5000", "--pid=${android.os.Process.myPid()}")
                    .redirectErrorStream(true).start()
                p.inputStream.bufferedReader().use { r -> r.lineSequence().forEach { w(Journal.redact(it)) } }
                p.waitFor()
            },
        )
    }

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
            resolver.openOutputStream(uri)?.use { DiagnosticFile.copy(r.plain, it, r.gzip) } ?: error("écriture refusée")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }.onFailure { resolver.delete(uri, null, null); throw it }
        Journal.action("diagnostic enregistré dans Téléchargements")
        return Saved(uri, "Téléchargements › ${r.name}")
    }

    /** To a place picked in Android's picker (JD-16). */
    fun saveTo(r: Ready, uri: Uri): Saved {
        app.contentResolver.openOutputStream(uri, "wt")?.use { DiagnosticFile.copy(r.plain, it, r.gzip) } ?: error("écriture refusée")
        Journal.action("diagnostic enregistré à l'endroit choisi")
        val name = runCatching {
            app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: r.name
        return Saved(uri, name)
    }

    /** The file as it leaves (compressed when asked), in the cache, for the share menu (JD-18). */
    fun outgoing(r: Ready): File {
        if (!r.gzip) return r.plain
        val gz = File(r.plain.parentFile, r.name)
        gz.outputStream().use { DiagnosticFile.copy(r.plain, it, true) }
        return gz
    }

    /** Short text of the parts the relay and a GitHub ticket accept, always cleaned (JD-19). */
    fun publicParts(c: Choice): List<BugReport.Part> {
        val ids = mapOf(
            Part.DESCRIPTION to "description", Part.CRASHES to "plantage", Part.CONTEXT to "contexte", Part.ANOMALIES to "anomalies",
            Part.ACTIONS to "actions", Part.DURATIONS to "durees", Part.RECENT to "journal",
        )
        val keep = c.parts.intersect(DiagnosticFile.PUBLIC_PARTS).mapNotNull { ids[it] }.toSet()
        val crash = if (Part.CRASHES in c.parts) c.crash ?: app.crashes.list().firstOrNull() else null
        val mask = PrivateMask(trackerValues())
        return BugReport(app).build(c.description, crash, withLog = Part.RECENT in c.parts)
            .filter { it.id in keep }
            .map { it.copy(text = it.text.lineSequence().joinToString("\n") { l -> mask.mask(l) }) }
    }

    companion object {
        /** Marks a line already cleaned (a control character, never in the app's own text). */
        const val CLEANED = "\u0001"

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
