package fr.lillite.partage.diag

import fr.lillite.partage.PartageApp
import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.ActiveLimits
import fr.lillite.partage.core.DiagnosticFile
import fr.lillite.partage.core.DiagnosticFile.Part
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.ReportScrubber

/**
 * The lines of each part of the diagnostic file (cahier JD-6), in the words of the old
 * diagnostic and bug report. Called off the main thread by [DiagnosticExport.prepare].
 */
internal class DiagnosticSections(private val app: PartageApp) {
    /** PF-D4: built once per diagnostic, not per section. */
    private val settingsJson = kotlinx.serialization.json.Json {
        prettyPrint = true
        encodeDefaults = true
    }

    /** Every part's lines, in the words of the old diagnostic (Diagnostic.build) and bug report (BugReport.build). */
    fun sections(c: DiagnosticExport.Choice, cleaner: ReportScrubber?): List<DiagnosticFile.Section> {
        /** An event, cleaned with its private fields when cleaning (marked so the filter does not clean it twice). */
        fun event(ev: Journal.Event): String = cleaner?.scrub(ev)?.lineSequence()?.joinToString("\n") { DiagnosticExport.CLEANED + it } ?: ev.text()
        return listOf(
            DiagnosticFile.Section(Part.DESCRIPTION) { w -> c.description.trim().takeIf { it.isNotEmpty() }?.let(w) },
            DiagnosticFile.Section(Part.APP, ::writeApp),
            DiagnosticFile.Section(Part.NETWORKS, ::writeNetworks),
            DiagnosticFile.Section(Part.TRANSFERS, ::writeTransfers),
            DiagnosticFile.Section(Part.FLUX, ::writeFlux),
            DiagnosticFile.Section(Part.SETTINGS, ::writeSettings),
            DiagnosticFile.Section(Part.CRASHES) { w ->
                val files = c.crash?.let { listOf(it) } ?: app.crashes.list().take(10)
                files.filter { it.isFile }.forEach { f -> w("--- ${f.name}"); w(f.readText().take(200_000)) }
            },
            DiagnosticFile.Section(Part.JOURNAL) { w -> writeJournal(w, cleaner, ::event) },
            DiagnosticFile.Section(Part.RECENT) { w -> Journal.ring().takeLast(1_500).forEach { ev -> w(event(ev)) } },
            DiagnosticFile.Section(Part.CONTEXT) { w -> w(ReportContext.build(app)) },
            DiagnosticFile.Section(Part.ANOMALIES) { w ->
                Journal.anomalies.value.forEach { a -> w("${a.kind} · ${a.key} · ${a.count} fois · ${a.detail}") }
            },
            DiagnosticFile.Section(Part.DURATIONS) { w ->
                Journal.spans().forEach { s -> w("${s.name} : ${s.count} fois, moyenne ${if (s.count > 0) s.totalMs / s.count else 0} ms, max ${s.maxMs} ms, ${s.slow} lentes") }
            },
            DiagnosticFile.Section(Part.ACTIONS) { w -> Journal.actions().forEach(w) },
            DiagnosticFile.Section(Part.ANDROID, ::writeAndroidLog),
        )
    }

    private fun writeApp(w: (String) -> Unit) {
        w(app.crashes.describeApp())
        val rt = Runtime.getRuntime()
        w("Mémoire Java : ${(rt.totalMemory() - rt.freeMemory()) / 1048576} / ${rt.maxMemory() / 1048576} Mio")
        runCatching { w("Stockage libre : ${android.os.StatFs(app.engines.btDownloadDir.absolutePath).availableBytes / 1048576} Mio") }
        // PF-I9: heat, the app's load and the processor limit's step, read now
        runCatching {
            val cpu = app.engines.cpu
            // the last reading (every 5 s, at most 5 s old); never read again here: a second headroom
            // read within a second gives NaN, and a new sample would move the regulator
            val st = cpu.state.value
            w("Limite du processeur : ${st.mode} (réglage ${app.prefs.settings.value.cpuLimit.target} %) · " + CpuText.line(st))
        }
        w(Locks.line())
    }

    private fun writeNetworks(w: (String) -> Unit) {
        val e = app.engines
        w("Connexion : ${app.link.value} · démarrés : ${e.started}")
        listOf("BitTorrent" to e.torrentStatus.value, "eMule" to e.ed2kStatus.value).forEach { (n, s) ->
            w("$n : ${s.headline} (en marche : ${s.running})"); s.details.forEach { w("    $it") }
        }
        runCatching { w("Index DHT : ${e.torrent.crawl.value}") }
        runCatching { writeActive(w) }
        runCatching { w("Pare-feu IPv6 de la box : ${e.ipv6Firewall.status}") }
        // CX-64: what each way in brings (no « direct » peer: the box or the VPN lets nobody in)
        runCatching {
            if (e.torrent.status.value.running) {
                val o = e.torrent.peerOrigins()
                w("Pairs BitTorrent par origine : ${o.direct} entrés directement, ${o.holepunched} percés (holepunch), ${o.outgoing} appelés par nous, " +
                    "${o.local} du réseau local, ${o.i2p} I2P, ${o.webTorrent} WebTorrent")
            }
        }
        runCatching {
            if (e.ed2k.status.value.running) {
                val l = e.ed2k.linksState()
                val b = e.ed2k.buddy.state()
                w("eMule entrées sans port ouvert : ${b.callbacksReceived} rappels par buddy Kad, ${l.punched} passages NAT-T (${l.punchFailed} échoués), ${l.ipv6In} entrées IPv6")
            }
        }
        runCatching { e.currentPortReport()?.let { w("Type de NAT au dernier test des ports : ${it.nat}") } }
    }

    /** RS-92d: the active limits against this phone's safe value, and every limit set past it. */
    private fun writeActive(w: (String) -> Unit) {
        val e = app.engines
        // read only: building a report never writes the settings
        val bt = app.prefs.settings.value.bt ?: return
        val ram = e.totalRam()
        val fds = ActiveLimits.fdLimit()
        val safe = ActiveLimits.safe(ram, fds)
        w(
            "Torrents actifs : file ${if (bt.queueing) "activée" else "coupée"} · max. ${bt.activeLimit} (téléchargements ${bt.activeDownloads}, partages ${bt.activeSeeds})" +
                " · valeur sûre de ce téléphone $safe (limite : ${ActiveLimits.bound(ram, fds)}) · descripteurs " +
                "${ActiveLimits.openDescriptors()} / $fds",
        )
        ActiveLimits.check(bt, ram, fds, e.torrent.transfers.value.size).forEach {
            w("    AVERTISSEMENT : ${it.key} = ${it.value}, au-dessus de la valeur sûre ${it.safe} (${it.bound})")
        }
    }

    private fun writeTransfers(w: (String) -> Unit) {
        app.engines.transfers.value.forEach { t ->
            w("${t.network.label} · ${t.state} · ${t.doneBytes}/${t.totalBytes} o · ↓${t.downRate} ↑${t.upRate} · pairs ${t.peers} sources ${t.seeds}" +
                (t.error?.let { " · erreur : $it" } ?: "") + " · ${t.name}")
        }
    }

    /** DG-22: the Flux in numbers only (an address may hold a key, a name may tell a private tracker). */
    private fun writeFlux(w: (String) -> Unit) {
        val e = app.engines
        val feeds = e.rss.feeds
        val now = System.currentTimeMillis()
        val last = feeds.maxOfOrNull { e.rss.lastRead(it) } ?: 0L
        w("Flux suivis : ${feeds.size} · actifs ${feeds.count { it.enabled }} · à compte ${feeds.count { e.rss.isPrivate(it) }}" +
            " · prêts à l'emploi ${feeds.count { it.url.startsWith(fr.lillite.partage.search.RssAutomation.SITE) }}")
        w("Dernière lecture : " + (if (last > 0) "il y a ${(now - last) / 60_000} min" else "jamais") +
            " · en erreur ${feeds.count { e.rss.health(it).error != null }}")
        w("Éléments gardés : ${e.flux.store.size} · direct : ${e.flux.book.settings.liveOrigins.ifEmpty { setOf("coupé") }.joinToString()}" +
            " · flux prêts à l'emploi proposés : ${if (e.flux.book.settings.recommendedRev > 0) "oui" else "pas encore"}")
        writeHarvest(w)
    }

    /** RS-77, RS-81: what Kad and the servers brought the live feed within the hour, and what holds them. */
    private fun writeHarvest(w: (String) -> Unit) {
        val e = app.engines
        val h = e.ed2k.harvest.status()
        listOf(fr.lillite.partage.core.FeedOrigin.KAD, fr.lillite.partage.core.FeedOrigin.ED2K).forEach { o ->
            val v = e.feedNetworkView(o) ?: return@forEach
            w("Direct ${o.label} : ${v.perHour} nouveaux en 1 h" + (if (o == fr.lillite.partage.core.FeedOrigin.KAD) " · ${v.published} publiés chez nous" else "") +
                " · frein : ${v.low?.let { fr.lillite.partage.core.i18n.Texts.get(it.key) } ?: "aucun"}")
        }
        w("Moisson : Kad ${h.kadSearches} recherches / ${h.kadFiles} fichiers · serveurs ${h.serverSearches} / ${h.serverFiles}" +
            " · Kad joignable ${if (e.ed2k.kadOpenForPublishes) "oui" else "non"}" +
            " · sans nom ${h.unnamedWaiting} en attente, ${h.unnamedNamed}/${h.unnamedReceived} nommés" +
            // the reason names a server: only that it stopped (the journal has the detail)
            (if (h.serverRefused != null) " · moisson des serveurs arrêtée (refus ou serveur muet, voir le journal)" else ""))
    }

    private fun mask(v: String) = if (v.isBlank()) v else "***"

    private fun writeSettings(w: (String) -> Unit) {
        // the e-mail addresses and the Telegram conversation of the remote notifications stay out (LE-51)
        val s = app.prefs.settings.value.let { it.copy(smtpUser = mask(it.smtpUser), mailFrom = mask(it.mailFrom), mailTo = mask(it.mailTo), telegramChat = if (it.telegramChat != 0L) 1L else 0L) }
        w(Journal.redact(settingsJson.encodeToString(UserSettings.serializer(), s)))
        w("Sources publiques : " + app.engines.publicSources().joinToString { it.name })
    }

    /** The journal of several days: readable lines, or each event cleaned with its private fields. */
    private fun writeJournal(w: (String) -> Unit, cleaner: ReportScrubber?, event: (Journal.Event) -> String) {
        Journal.files().forEach { f ->
            w("--- ${f.name}")
            if (cleaner == null) Journal.readable(f).forEach(w)
            else {
                val input = if (f.name.endsWith(".gz")) java.util.zip.GZIPInputStream(f.inputStream()) else f.inputStream()
                input.bufferedReader(Charsets.UTF_8).use { r ->
                    r.lineSequence().forEach { line -> w(Journal.Event.parse(line)?.let(event) ?: line) }
                }
            }
        }
    }

    private fun writeAndroidLog(w: (String) -> Unit) {
        // the system's own logcat, by its full path (never one found in PATH)
        val p = ProcessBuilder("/system/bin/logcat", "-d", "-v", "threadtime", "-t", "5000", "--pid=${android.os.Process.myPid()}")
            .redirectErrorStream(true).start()
        p.inputStream.bufferedReader().use { r -> r.lineSequence().forEach { w(Journal.redact(it)) } }
        p.waitFor()
    }
}
