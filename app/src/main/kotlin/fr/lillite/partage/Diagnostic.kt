package fr.lillite.partage

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import fr.lillite.partage.core.Journal
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One text file with everything needed to find a bug: app and phone, the state of every
 * network, the settings (secrets masked), the transfers, the crash reports, the whole log
 * and Android's own log for this process. Shared through the system share sheet.
 */
object Diagnostic {
    fun build(app: PartageApp): File {
        Journal.i("Diagnostic", "Export demandé")
        Journal.flush()
        val dir = File(app.cacheDir, "partage").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        val out = File(dir, "diagnostic-partage-$stamp.txt")
        out.bufferedWriter().use { w ->
            fun section(title: String) { w.write("\n\n==================== $title ====================\n") }
            w.write("Diagnostic Partage P2P · " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.FRANCE).format(Date()) + "\n")
            w.write(app.crashes.describeApp() + "\n")
            runCatching {
                val rt = Runtime.getRuntime()
                w.write("Mémoire Java : ${(rt.totalMemory() - rt.freeMemory()) / 1048576} / ${rt.maxMemory() / 1048576} Mio\n")
                val stat = android.os.StatFs(app.engines.btDownloadDir.absolutePath)
                w.write("Stockage libre : ${stat.availableBytes / 1048576} Mio\n")
            }

            section("Réseaux")
            val e = app.engines
            w.write("Connexion : ${app.link.value} · démarrés : ${e.started}\n")
            listOf("BitTorrent" to e.torrentStatus.value, "eMule" to e.ed2kStatus.value).forEach { (n, s) ->
                w.write("$n : ${s.headline} (en marche : ${s.running})\n"); s.details.forEach { w.write("    $it\n") }
            }
            runCatching { w.write("Index DHT : ${e.torrent.crawl.value}\n") }
            runCatching { w.write("Pare-feu IPv6 de la box : ${e.ipv6Firewall.status}\n") }

            section("Transferts")
            e.transfers.value.forEach { t ->
                w.write("${t.network.label} · ${t.state} · ${t.doneBytes}/${t.totalBytes} o · ↓${t.downRate} ↑${t.upRate} · pairs ${t.peers} sources ${t.seeds}" +
                    (t.error?.let { " · erreur : $it" } ?: "") + " · ${t.name}\n")
            }
            if (e.transfers.value.isEmpty()) w.write("(aucun)\n")

            // DG-22: the Flux in numbers only (an address may hold a key, a name may tell a private tracker)
            section("Flux")
            runCatching {
                val feeds = e.rss.feeds
                val now = System.currentTimeMillis()
                val last = feeds.maxOfOrNull { e.rss.lastRead(it) } ?: 0L
                w.write("Flux suivis : ${feeds.size} · actifs ${feeds.count { it.enabled }} · à compte ${feeds.count { e.rss.isPrivate(it) }}" +
                    " · prêts à l'emploi ${feeds.count { it.url.startsWith(fr.lillite.partage.search.RssAutomation.SITE) }}\n")
                w.write("Dernière lecture : " + (if (last > 0) "il y a ${(now - last) / 60_000} min" else "jamais") +
                    " · en erreur ${feeds.count { e.rss.health(it).error != null }}\n")
                w.write("Éléments gardés : ${e.flux.store.size} · direct : ${e.flux.book.settings.liveOrigins.ifEmpty { setOf("coupé") }.joinToString()}" +
                    " · flux prêts à l'emploi proposés : ${if (e.flux.book.settings.recommendedRev > 0) "oui" else "pas encore"}\n")
            }.onFailure { w.write("(illisible : ${it.javaClass.simpleName})\n") }

            section("Réglages")
            runCatching {
                val json = kotlinx.serialization.json.Json { prettyPrint = true; encodeDefaults = true }
                w.write(Journal.redact(json.encodeToString(UserSettings.serializer(), app.prefs.settings.value)) + "\n")
            }
            w.write("Sources publiques : " + e.publicSources().joinToString { it.name } + "\n")

            section("Rapports de plantage")
            val crashes = app.crashes.list()
            if (crashes.isEmpty()) w.write("(aucun)\n")
            crashes.take(10).forEach { f -> w.write("--- ${f.name}\n"); w.write(f.readText().take(200_000)); w.write("\n") }

            section("Journal de l'appli")
            // Compressed and JSON files are written back as readable lines.
            Journal.files().forEach { f -> w.write("--- ${f.name}\n"); runCatching { Journal.readable(f).forEach { l -> w.write(l); w.write("\n") } } }

            section("Contexte")
            runCatching { w.write(fr.lillite.partage.diag.ReportContext.build(app)) }

            section("Anomalies")
            Journal.anomalies.value.ifEmpty { null }?.forEach { a ->
                w.write("${a.kind} · ${a.key} · ${a.count} fois · ${a.detail}\n")
            } ?: w.write("(aucune)\n")

            section("Durées mesurées")
            Journal.spans().forEach { s -> w.write("${s.name} : ${s.count} fois, moyenne ${if (s.count > 0) s.totalMs / s.count else 0} ms, max ${s.maxMs} ms, ${s.slow} lentes\n") }

            section("Dernières actions")
            Journal.actions().forEach { w.write(it); w.write("\n") }

            section("Journal Android (ce processus)")
            runCatching {
                val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "5000", "--pid=${android.os.Process.myPid()}")
                    .redirectErrorStream(true).start()
                p.inputStream.bufferedReader().use { r -> r.lineSequence().forEach { w.write(Journal.redact(it)); w.write("\n") } }
                p.waitFor()
            }.onFailure { w.write("(illisible : ${it.message})\n") }
        }
        Journal.i("Diagnostic", "Fichier de ${out.length() / 1024} Kio prêt")
        return out
    }

    fun share(ctx: Context, file: File, title: String) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fichiers", file)
        val i = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(i, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Shares a short text (one crash report) as a file too: big texts break the share sheet. */
    fun shareText(ctx: Context, text: String, name: String, title: String) {
        val dir = File(ctx.cacheDir, "partage").apply { mkdirs() }
        val f = File(dir, name).apply { writeText(text) }
        share(ctx, f, title)
    }
}
