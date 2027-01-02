package fr.lillite.partage.diag

import fr.lillite.partage.PartageApp
import fr.lillite.partage.UserSettings
import fr.lillite.partage.WebPages
import fr.lillite.partage.bittorrent.ActiveLimits
import fr.lillite.partage.core.DiagnosticFile
import fr.lillite.partage.core.DiagnosticFile.Part
import fr.lillite.partage.core.DiagnosticPeriod
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.JournalExport
import fr.lillite.partage.core.ReportScrubber
import fr.lillite.partage.core.StackLines
import fr.lillite.partage.core.automation.PublicSettings
import fr.lillite.partage.core.automation.SettingsDiff
import fr.lillite.partage.core.index.Ed2kStore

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

    /** How far the journal of several days is (JD-33): bytes of its files read, out of their total. */
    fun interface Progress {
        fun at(done: Long, total: Long)
    }

    /**
     * Every part's lines, in the words of the old diagnostic (Diagnostic.build) and bug report
     * (BugReport.build). [filter] is the file's filter: the journal part applies it itself, on
     * several threads (JD-32); [stop] ends the journal part early (a new file was asked). Only what is
     * dated follows [period] (JD-36); [logged] is told how many journal lines each part kept.
     */
    @Suppress("LongParameterList")
    fun sections(
        c: DiagnosticExport.Choice,
        period: DiagnosticPeriod,
        cleaner: ReportScrubber?,
        filter: (String) -> String,
        progress: Progress = Progress { _, _ -> },
        stop: () -> Boolean = { false },
        logged: (Long) -> Unit = {},
    ): List<DiagnosticFile.Section> {
        /** An event, cleaned with its private fields when cleaning (marked so the filter does not clean it twice). */
        fun event(ev: Journal.Event): String = cleaner?.scrub(ev)?.lineSequence()?.joinToString("\n") { JournalExport.CLEANED + it } ?: ev.text()
        // a value seen outside the period is hidden in it too, whatever the parts asked
        if (cleaner != null) Journal.ring().forEach(cleaner::learn)
        return listOf(
            DiagnosticFile.Section(Part.DESCRIPTION) { w -> c.description.trim().takeIf { it.isNotEmpty() }?.let(w) },
            DiagnosticFile.Section(Part.APP, ::writeApp),
            DiagnosticFile.Section(Part.NETWORKS, ::writeNetworks),
            DiagnosticFile.Section(Part.TRANSFERS) { w -> writeTransfers(w, cleaner) },
            DiagnosticFile.Section(Part.FLUX, ::writeFlux),
            DiagnosticFile.Section(Part.SETTINGS) { w -> writeSettings(w, cleaner != null) },
            DiagnosticFile.Section(Part.CRASHES) { w -> writeCrashes(w, c.crash, period) },
            DiagnosticFile.Section(Part.JOURNAL, filtered = true) { w ->
                val n = JournalExport(period, cleaner, filter, progress::at, stop).write(Journal.files(), w)
                logged(n)
                if (n == 0L && !period.whole) w(NO_LINE)
            },
            DiagnosticFile.Section(Part.RECENT) { w ->
                val events = recent(period)
                events.forEach { ev -> w(event(ev)) }
                logged(events.size.toLong())
                if (events.isEmpty() && !period.whole) w(NO_LINE)
            },
            DiagnosticFile.Section(Part.CONTEXT) { w -> w(ReportContext.build(app)) },
            DiagnosticFile.Section(Part.ANOMALIES) { w ->
                Journal.anomalies.value.filter { it.last in period }.forEach { a -> w("${a.kind} · ${a.key} · ${a.count} fois · ${a.detail}") }
            },
            DiagnosticFile.Section(Part.DURATIONS) { w ->
                Journal.spans().forEach { s -> w("${s.name} : ${s.count} fois, moyenne ${if (s.count > 0) s.totalMs / s.count else 0} ms, max ${s.maxMs} ms, ${s.slow} lentes") }
            },
            DiagnosticFile.Section(Part.ACTIONS) { w -> Journal.actions().forEach(w) },
            DiagnosticFile.Section(Part.ANDROID, ::writeAndroidLog),
            DiagnosticFile.Section(Part.I2P_ROUTER) { w -> writeI2pRouterLog(w, cleaner) },
        )
    }

    private companion object {
        /** JD-40: said in the file, so that an empty journal is never taken for a failure. */
        const val NO_LINE = "(aucune ligne de journal dans cette période)"

        /** JR-15: the built-in router never ran here (an outside router, or I2P never used). */
        const val NO_I2P_LOG = "(pas de journal du routeur I2P intégré)"

        const val MB = 1L shl 20
    }

    private fun writeCrashes(w: (String) -> Unit, crash: java.io.File?, period: DiagnosticPeriod) {
        // a report picked by hand is there whatever its date
        val files = crash?.let { listOf(it) } ?: app.crashes.list().filter { it.lastModified() in period }.take(10)
        files.filter { it.isFile }.forEach { f ->
            w("--- ${f.name}\n" + f.readText().take(200_000)) // one event: the report never leaves its name
        }
    }

    private fun writeApp(w: (String) -> Unit) {
        w(app.crashes.describeApp())
        val rt = Runtime.getRuntime()
        w("Mémoire Java : ${(rt.totalMemory() - rt.freeMemory()) / 1048576} / ${rt.maxMemory() / 1048576} Mio")
        runCatching { w("Stockage libre : ${android.os.StatFs((if (app.rescue) app.filesDir else app.engines.btDownloadDir).absolutePath).availableBytes / 1048576} Mio") }
        // PF-I9: heat, the app's load and the processor limit's step, read now
        if (!app.rescue) runCatching {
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
        // OPT-16, OPT-18: the box, the pace of the calls, and what holds each download back
        runCatching { if (e.torrent.status.value.running) e.torrent.speedReport().forEach(w) }
        runCatching { e.wifiAndMobile.report().forEach(w) } // VT-T15
        runCatching { writeActive(w) }
        runCatching { w("Pare-feu IPv6 de la box : ${e.ipv6Firewall.status}") }
        runCatching { e.torrent.outsideReport()?.let(w) } // TM-11; eMule's is in its own report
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
                e.ed2k.reachReport().forEach(w)
            }
        }
        runCatching { e.reachability().forEach { r -> w("Joignable : " + (listOf(r.title) + r.lines).joinToString(" · ") { it.text() }) } }
        runCatching { writeOrigins(e, w) }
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

    private fun writeTransfers(w: (String) -> Unit, cleaner: ReportScrubber?) {
        app.engines.transfers.value.forEach { t ->
            w("${t.network.label} · ${t.state} · ${t.doneBytes}/${t.totalBytes} o · ↓${t.downRate} ↑${t.upRate} · pairs ${t.peers} sources ${t.seeds}" +
                (t.error?.let { " · erreur : $it" } ?: "") + " · ${cleaner?.privateToken(t.name) ?: t.name}")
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
                // FX-27: an origin left off in the Flux holds its harvest too (it said « aucun » before)
                " · frein : ${if (!fr.lillite.partage.core.feed.FeedLiveOrigins.isOn(e.flux.book.settings, o)) "origine éteinte dans le Flux (En direct)" else v.low?.let { fr.lillite.partage.core.i18n.Texts.get(it.key) } ?: "aucun"}")
        }
        w("Moisson : Kad ${h.kadSearches} recherches / ${h.kadFiles} fichiers · serveurs ${h.serverSearches} / ${h.serverFiles}" +
            " · Kad joignable ${if (e.ed2k.kadOpenForPublishes) "oui" else "non"}" +
            " · sans nom ${h.unnamedWaiting} en attente, ${h.unnamedNamed}/${h.unnamedReceived} nommés" +
            // the reason names a server: only that it stopped (the journal has the detail)
            (if (h.serverRefused != null) " · moisson des serveurs arrêtée (refus ou serveur muet, voir le journal)" else ""))
        // RS-145, RS-150: figures only (the words come from the user's searches, the servers are named in the journal)
        runCatching { e.ed2k.localIndex.stats(load = false) }.getOrNull()?.let { s ->
            val by = { bit: Int -> s.byOrigin[bit] ?: 0 }
            w("Index eMule : ${s.files}/${s.capacity} fichiers · ${s.bytes / MB} Mo · Kad ${by(Ed2kStore.Origin.KAD)} · serveurs ${by(Ed2kStore.Origin.SERVER)}" +
                " · publiés ${by(Ed2kStore.Origin.PUBLISHED)} · reçus ${by(Ed2kStore.Origin.EXCHANGE)} · recherches ${by(Ed2kStore.Origin.USER)} · ${s.lastHour} en 1 h, ${s.lastDay} en 24 h")
        }
        val rows = e.ed2k.harvest.serverYields.rows()
        if (rows.isNotEmpty()) {
            w("Serveurs de la moisson : ${rows.size} · ${rows.count { it.lastHour > 0 }} utiles dans l'heure · ${rows.count { it.refusal != null }} refus ou mis de côté" +
                " · ${rows.sumOf { it.fresh }}/${rows.sumOf { it.total }} fichiers nouveaux")
        }
    }

    private fun writeSettings(w: (String) -> Unit, clean: Boolean) {
        // the e-mail addresses and the Telegram conversation of the remote notifications stay out (LE-51)
        val s = app.prefs.settings.value.let { it.copy(smtpUser = mask(it.smtpUser), mailFrom = mask(it.mailFrom), mailTo = mask(it.mailTo), telegramChat = if (it.telegramChat != 0L) 1L else 0L) }
            // the sites the user visits stay out: only how many have an exception (AF-34)
            .let { it.copy(webPages = WebPages.withoutSites(it.webPages)) }
        val doc = app.prefs.toJson(s)
        // cleaned: the user's names, addresses, folders and lists are only said to be changed
        val shown = if (clean) PublicSettings.publicDocument(app.prefs.toJson(fr.lillite.partage.freshSettings()), doc) else PublicSettings.withoutSecrets(doc)
        w(Journal.redact(settingsJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), shown)))
        w("Sources publiques : " + app.engines.publicSources().joinToString { it.name })
    }

    /** JR-15: i2pd's own journal, its last lines, masked whatever the cleaning asked. */
    private fun writeI2pRouterLog(w: (String) -> Unit, cleaner: ReportScrubber?) {
        val f = fr.lillite.partage.core.I2pdLog.file(app.filesDir)
        if (!f.isFile) {
            w(NO_I2P_LOG)
            return
        }
        w("Fichier : ${f.length()} octets, écrit le ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(f.lastModified()))}")
        // already cleaned line by line: marked, so the file's filter does not clean them twice
        fr.lillite.partage.core.I2pdLog.tail(f, cleaner).forEach { line -> w(if (cleaner != null) JournalExport.CLEANED + line else line) }
    }

    private fun writeAndroidLog(w: (String) -> Unit) {
        // the system's own logcat, by its full path (never one found in PATH)
        val p = ProcessBuilder("/system/bin/logcat", "-d", "-v", "threadtime", "-t", "5000", "--pid=${android.os.Process.myPid()}")
            .redirectErrorStream(true).start()
        p.inputStream.bufferedReader().use { r -> StackLines.group(r.lineSequence().map(Journal::redact)).forEach(w) }
        p.waitFor()
    }
}

/** What is set, without its value. */
private fun mask(v: String) = if (v.isBlank()) v else "***"

/** The last lines, from memory, of the period (JD-36). */
private fun recent(period: DiagnosticPeriod) = Journal.ring().filter { it.wall in period || it.session == period.session }.takeLast(1_500)
