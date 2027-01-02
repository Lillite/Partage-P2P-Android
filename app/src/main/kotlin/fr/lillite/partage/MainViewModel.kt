package fr.lillite.partage

import android.app.Application
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSnapshot
import fr.lillite.partage.core.TitleVariants
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.readUpTo
import fr.lillite.partage.core.withLanguages
import fr.lillite.partage.ed2k.languages
import fr.lillite.partage.files.openToReplace
import fr.lillite.partage.i18n.appPlural
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.ui.saving
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Most titles of a work one search takes (OE-7: setting from 1 to 30). */
const val MAX_WORK_TITLES = 30

/** RS-42: gap between two sources asked when the live feed opens (dozens of indexers behind one Prowlarr). */
private const val SCREEN_STAGGER_MS = 1_000L

/** RS-143: the gzip buffer of the eMule index export. */
private const val EXPORT_BUFFER = 1 shl 16


/** RS-35: the notes of a search result are asked of Kad again after this (eMule: one notes search per file and 29 min). */
internal const val NOTES_KEEP_MS = 29 * 60_000L

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PartageApp
    val engines get() = app.engines
    val settings get() = app.prefs.settings
    /** The settings store itself (lot A: backups, handover). */
    val settingsStore get() = app.prefs
    val link get() = app.link
    val transfers: StateFlow<List<TransferInfo>> get() = app.engines.transfers
    val internet get() = app.internet
    val resumeNotice get() = app.resumeNotice
    val torrentStatus get() = app.engines.torrentStatus
    val ed2kStatus get() = app.engines.ed2kStatus
    /** Server, ID, Kad, ports and rates for the eMule tab. */
    val ed2kState get() = app.engines.ed2k.state

    /** Connects to the server the user picked (the engine queues it, so this returns at once). */
    fun connectEd2k(server: fr.lillite.partage.ed2k.ServerEntry) {
        ensureRunning()
        background { engines.ed2k.connect(server) }
    }

    // ---- eMule servers ----

    /** The server list (server.met), live. */
    val ed2kServers get() = app.engines.ed2kServers.servers

    fun disconnectEd2kServers() { background { engines.ed2k.disconnectServers() } }
    fun setServerPriority(id: String, p: fr.lillite.partage.ed2k.ServerPriority) { background { engines.ed2kServers.setPriority(id, p); engines.ed2kServers.save() } }
    fun setServerStatic(id: String, on: Boolean) { background { engines.ed2kServers.setStatic(id, on); engines.ed2kServers.save() } }
    fun setServerForced(id: String, on: Boolean) { background { engines.ed2kServers.setForced(id, on); engines.ed2kServers.save() } }
    /** SV-30: the user's choice for the login to a server. */
    fun setServerLink(id: String, choice: fr.lillite.partage.ed2k.ServerLinkChoice, accepted: Boolean = false) { background { engines.ed2kServers.choose(id, choice, accepted); engines.ed2kServers.save() } }
    /** SV-40: every safe server on « Always », or every choice back to automatic. */
    fun setAllServerLinks(always: Boolean) { background { engines.ed2kServers.setLinkOfAll(always); engines.ed2kServers.save() } }
    /** SV-37: tries again a server left alone after it refused us. */
    fun retryServer(id: String) { background { engines.ed2k.retryServer(id) } }
    /** SV-16: asks a server (a less safe one too) for its status now. */
    fun askServerStatus(id: String) { background { engines.ed2k.askServerStatus(id) } }
    /** SV-1: every server's level (safe, being checked, less safe), computed off the main thread by the caller. */
    fun ed2kServerSafety(): Map<String, fr.lillite.partage.ed2k.SafetyVerdict> = engines.ed2kServers.safetyOfAll()
    fun removeServer(id: String) { background { engines.ed2kServers.remove(id); engines.ed2kServers.save() } }

    /** Favourite on Wi-Fi or on mobile data: tried first on that network. */
    fun setNetworkFavorite(id: String, mobile: Boolean, on: Boolean) = updateEmule {
        if (mobile) it.copy(mobileFavorites = if (on) it.mobileFavorites + id else it.mobileFavorites - id)
        else it.copy(wifiFavorites = if (on) it.wifiFavorites + id else it.wifiFavorites - id)
    }

    fun blockServer(s: fr.lillite.partage.ed2k.ServerEntry) = updateEmule { it.copy(blockedServers = (it.blockedServers + s.host).distinct()) }

    /** Adds a server typed by the user (address and port, or an ed2k://|server| link). */
    fun addServer(text: String) {
        val t = text.trim()
        // Several servers pasted at once (links from a web page, or one "address:port" per line).
        val many = runCatching { fr.lillite.partage.ed2k.ServerSources.readText(t, fr.lillite.partage.ed2k.ServerOrigin.USER) }.getOrDefault(emptyList())
        if (many.size > 1) {
            background {
                val n = many.count { engines.ed2kServers.add(it) }
                engines.ed2kServers.save()
                _message.value = appText(R.string.zf_mvm_serveur_ajoute, n, many.size)
            }
            return
        }
        val raw = if (t.startsWith("ed2k://", true)) t else {
            val host = t.substringBeforeLast(':').trim(); val port = t.substringAfterLast(':', "").trim()
            "ed2k://|server|$host|$port|/"
        }
        val link = fr.lillite.partage.core.Links.parse(raw) as? fr.lillite.partage.core.ParsedLink.Ed2kServer
        if (link == null) { _message.value = appText(R.string.zf_mvm_adresse_serveur_invalide); return }
        background {
            val ok = engines.ed2kServers.add(fr.lillite.partage.ed2k.ServerEntry(link.host, link.host, link.port, ipv6 = link.ipv6.orEmpty()))
            engines.ed2kServers.save()
            _message.value = if (ok) appText(R.string.zf_mvm_serveur_ajoute2, link.host, link.port) else appText(R.string.zf_mvm_serveur_deja_present)
        }
    }

    fun updateServerList() {
        _message.value = appText(R.string.zf_mvm_mise_jour_liste)
        engines.updateServerList(force = true) { _message.value = it }
    }

    fun importServerMet(bytes: ByteArray) {
        background {
            _message.value = runCatching { engines.ed2kServers.import(bytes).also { engines.ed2kServers.save() } }
                .fold({ appText(R.string.zf_mvm_server_met_importe, it) }, { appText(R.string.zf_mvm_fichier_server_met, it.message) })
        }
    }

    fun exportServerMet(): ByteArray = engines.ed2kServers.export()

    // ---- eMule sharing and upload ----
    val sharedFiles get() = app.engines.ed2k.shared.files
    val hashing get() = app.engines.ed2k.shared.hashing
    val uploadState get() = app.engines.ed2k.uploadState
    val rateStatus get() = app.engines.ed2k.rateStatus
    fun vpnForwardStatus(): fr.lillite.partage.ed2k.VpnForwardStatus = app.engines.vpnForward.status
    fun linksState(): fr.lillite.partage.ed2k.LinksState = app.engines.ed2k.linksState()
    suspend fun localIndexSize(): Int = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.engines.ed2k.localIndex.size }
    fun clearLocalIndex() { viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { app.engines.ed2k.localIndex.clear() } }

    /** RS-105: the lists of the eMule catalogue, by name (empty while nothing was imported). */
    suspend fun ed2kCatalogLists(): List<fr.lillite.partage.core.index.Ed2kCatalog.Origin> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { app.engines.ed2kCatalog()?.origins() }.getOrNull().orEmpty() }
    fun vpnUp(): Boolean = app.engines.vpnUp()

    fun setSharePriority(md4Hex: String, p: fr.lillite.partage.ed2k.SharePriority) {
        background { engines.ed2k.setSharePriority(md4Hex, p) }
    }

    val damagedFiles get() = app.engines.ed2k.shared.damaged

    /** ED-98: reads these shared files again now. */
    fun recheckShared(paths: List<String>) {
        background { engines.ed2k.shared.recheck(paths) }
        _message.value = appText(R.string.zf_mvm_verification_lancee)
    }

    fun stopRecheckShared() = engines.ed2k.shared.stopRecheck()

    fun shareDamagedAsNew(path: String) = background { engines.ed2k.shared.shareAsNew(path) }

    fun rescanShared() {
        engines.ed2k.rescanShared()
        _message.value = appText(R.string.zf_mvm_nouvelle_analyse_fichiers)
    }

    /** A folder picked with the system picker: keep read access across reboots, then share it (CM-3: once asked about its personal documents). */
    fun addShareFolder(uri: android.net.Uri) {
        if (!shareQuestions.addFolder(uri)) _message.value = appText(R.string.zf_mvm_android_refuse_acces)
    }

    /** CM-3: asks before personal documents of a folder are shared. */
    val shareQuestions by lazy { fr.lillite.partage.files.ShareQuestions(app, viewModelScope) }

    /** Folder where finished eMule files are copied too (read and write access kept). */
    fun setFinishedFolder(uri: android.net.Uri?) {
        if (uri != null) {
            val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { app.contentResolver.takePersistableUriPermission(uri, flags) }
                .onFailure { _message.value = appText(R.string.zf_mvm_android_refuse_acces); return }
        }
        updateEmule { it.copy(finishedFolder = uri?.toString().orEmpty()) }
    }

    fun removeShareFolder(tree: String) {
        updateEmule { fr.lillite.partage.files.ShareQuestions.removed(it, tree) }
        runCatching {
            app.contentResolver.releasePersistableUriPermission(android.net.Uri.parse(tree), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        engines.ed2k.rescanShared()
    }

    fun shareFolderLabel(tree: String): String = engines.safShares.label(tree)

    // ---- eMule security (step 4) ----

    fun ipFilterInfo(): fr.lillite.partage.ed2k.IpFilterInfo = engines.ed2k.ipFilter.info()
    fun ipFilterHits(): List<fr.lillite.partage.ed2k.BlockedHit> = engines.ed2k.ipFilter.recentHits()

    fun updateAntiLeechList() {
        _message.value = appText(R.string.zf_mvm_telechargement_liste_anti)
        app.io.launch {
            runCatching { engines.updateAntiLeechListNow() }
                .onSuccess { _message.value = appText(R.string.zf_mvm_liste_anti_leecher, it) }
                .onFailure { _message.value = appText(R.string.zf_mvm_liste_injoignable) + (it.message ?: appText(R.string.zf_mvm_erreur)) }
        }
    }

    fun updateIpFilterNow() {
        _message.value = appText(R.string.zf_mvm_telechargement_filtre)
        val url = settings.value.emule.ipFilterUrl
        viewModelScope.launch {
            runCatching { engines.ed2k.updateIpFilter(url) }
                .onSuccess { n ->
                    app.prefs.update { it.copy(emule = it.emule.copy(ipFilterLastUpdate = System.currentTimeMillis())) }
                    _message.value = appText(R.string.zf_mvm_filtre_jour_plages, n)
                }
                .onFailure { _message.value = appText(R.string.zf_mvm_filtre_non_mis, it.message) }
        }
    }

    /** "🇫🇷 " for an IPv4 or IPv6 address, or "" (flags off, no base, unknown address). */
    fun flag(ip: String?): String =
        if (!settings.value.emule.flags) "" else fr.lillite.partage.ed2k.GeoIp.flag(engines.ed2k.geoIp.country(ip)).let { if (it.isEmpty()) "" else "$it " }

    /** Same, from a country code already looked up by the engine. */
    fun flagOf(cc: String?): String =
        if (!settings.value.emule.flags || cc == null) "" else fr.lillite.partage.ed2k.GeoIp.flag(cc) + " "

    fun geoIpInfo(): String {
        val g = engines.ed2k.geoIp
        return if (g.size == 0) appText(R.string.zf_mvm_base_absente_appuie)
        else appText(R.string.zf_mvm_plages_mise_jour, g.size) + java.text.DateFormat.getDateInstance().format(java.util.Date(g.updated))
    }

    fun updateGeoIp() {
        _message.value = appText(R.string.zf_mvm_telechargement_base_pays)
        engines.updateGeoIpIfDue(force = true) { r ->
            _message.value = r.fold({ appText(R.string.zf_mvm_base_pays_jour, it) }, { appText(R.string.zf_mvm_base_pays, it.message) })
        }
    }

    fun importGeoIp(uri: android.net.Uri) {
        viewModelScope.launch {
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)!!.use { engines.ed2k.geoIp.import(it) }
                }
            }.onSuccess { _message.value = appText(R.string.zf_mvm_base_pays_importee, it) }
                .onFailure { _message.value = appText(R.string.zf_mvm_fichier_refuse, it.message) }
        }
    }

    fun importIpFilter(uri: android.net.Uri) {
        viewModelScope.launch {
            runCatching {
                val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)!!.use { it.readUpTo(64 * 1024 * 1024) }
                }
                engines.ed2k.importIpFilter(bytes)
            }.onSuccess { _message.value = appText(R.string.zf_mvm_filtre_importe_plages, it) }
                .onFailure { _message.value = appText(R.string.zf_mvm_fichier_refuse, it.message) }
        }
    }

    fun bans(): List<fr.lillite.partage.ed2k.Ban> = engines.ed2k.bans.list()
    fun unban(key: String) { background { engines.ed2k.bans.unban(key) } }
    fun clearBans() { background { engines.ed2k.bans.clear() } }

    fun aichStats(): fr.lillite.partage.ed2k.AichStats = engines.ed2k.aich.stats()

    private val _portTest = kotlinx.coroutines.flow.MutableStateFlow<fr.lillite.partage.ed2k.PortTestResult?>(null)
    val portTest: kotlinx.coroutines.flow.StateFlow<fr.lillite.partage.ed2k.PortTestResult?> = _portTest
    private val _portTesting = kotlinx.coroutines.flow.MutableStateFlow(false)
    val portTesting: kotlinx.coroutines.flow.StateFlow<Boolean> = _portTesting

    fun testPorts() {
        if (_portTesting.value) return
        if (!engines.ed2k.state.value.running) { _message.value = appText(R.string.zf_mvm_demarre_emule_avant); return }
        _portTesting.value = true
        viewModelScope.launch {
            try { _portTest.value = engines.ed2k.testPorts() } finally { _portTesting.value = false }
        }
    }

    /** « Capacité de la ligne », bytes/s (0 = unknown). */
    fun lineCapacity(up: Boolean): Long = engines.lineCapacity(up)

    /** When the line's speed test last ran (0 = never). */
    fun lineMeasuredAt(): Long = engines.ed2k.stats.line().second

    fun measureLine() {
        if (engines.lineMeasuring) { _message.value = appText(R.string.zf_mvm_mesure_deja_cours); return }
        _message.value = appText(R.string.zf_mvm_mesure_ligne_quinzaine)
        engines.measureLine { r ->
            _message.value = r.fold(
                { appText(R.string.zf_mvm_ligne_reception_envoi, fr.lillite.partage.core.Format.rate(it.down), fr.lillite.partage.core.Format.rate(it.up)) },
                { appText(R.string.zf_mvm_mesure_impossible, it.message) },
            )
        }
    }

    fun exportIdentity(uri: android.net.Uri) {
        background {
            runCatching { app.contentResolver.openToReplace(uri)!!.use { it.write(engines.ed2k.exportIdentity().toByteArray()) } }
                .onSuccess { _message.value = appText(R.string.zf_mvm_identite_emule_exportee) }
                .onFailure { _message.value = appText(R.string.zf_mvm_export_impossible, it.message) }
        }
    }

    fun importIdentity(uri: android.net.Uri) {
        background {
            runCatching {
                val text = app.contentResolver.openInputStream(uri)!!.use { String(it.readUpTo(64 * 1024)) }
                engines.ed2k.importIdentity(text)
                // A new identity needs a fresh start of eMule.
                if (engines.ed2k.state.value.running) { engines.ed2k.stop(); engines.applySettings() }
            }.onSuccess { _message.value = appText(R.string.zf_mvm_identite_emule_importee) }
                .onFailure { _message.value = appText(R.string.zf_mvm_import_impossible, it.message) }
        }
    }

    // ---- eMule downloads (step 6) ----
    val ed2kDownloads get() = app.engines.ed2k.downloads
    val ed2kCategories get() = app.engines.ed2k.categories
    val ed2kHistory get() = app.engines.ed2k.history

    /** Adds ed2k links with the add screen's choices. */
    fun ed2kAdd(links: List<String>, opts: fr.lillite.partage.ed2k.AddOptions) {
        ensureRunning()
        app.io.launch {
            var ok = 0
            val errors = ArrayList<String>()
            for (l in links) {
                runCatching {
                    val parsed = fr.lillite.partage.core.Links.parse(l) ?: error(appText(R.string.zf_mvm_lien_illisible))
                    engines.ed2k.add(parsed, opts)
                }.onSuccess { ok++ }.onFailure { errors += it.message ?: appText(R.string.zf_mvm_erreur) }
            }
            _message.value = when {
                errors.isEmpty() -> if (ok > 1) appText(R.string.zf_mvm_telechargements_ajoutes, ok) else appText(R.string.zf_mvm_telechargement_ajoute)
                ok == 0 -> appText(R.string.zf_mvm_echec, errors.first())
                else -> appText(R.string.zf_mvm_ajoutes_echec, ok, errors.size, errors.first())
            }
        }
    }

    fun ed2kPause(ids: Collection<String>) = background { ids.forEach { engines.ed2k.pause(it) } }
    fun ed2kResume(ids: Collection<String>) = background { ids.forEach { engines.ed2k.resume(it) } }
    fun ed2kStop(ids: Collection<String>) = background { ids.forEach { engines.ed2k.stop(it) } }
    fun ed2kRemove(ids: Collection<String>, deleteFiles: Boolean) = background { ids.forEach { engines.ed2k.remove(it, deleteFiles) } }
    /** null: eMule's automatic priority. */
    fun ed2kPriority(ids: Collection<String>, p: fr.lillite.partage.ed2k.Ed2kPriority?) = background { ids.forEach { engines.ed2k.setPriority(it, p) } }
    fun ed2kSetCategory(ids: Collection<String>, category: Int) = background { ids.forEach { engines.ed2k.setCategory(it, category) } }
    fun ed2kSequential(id: String, on: Boolean) = background { engines.ed2k.setSequential(id, on) }
    fun ed2kFirstLast(id: String, on: Boolean) = background { engines.ed2k.setFirstLast(id, on) }
    fun ed2kA4af(id: String, on: Boolean) = background { engines.ed2k.setA4af(id, on) }
    fun ed2kForceA4af(id: String?) = background { engines.ed2k.forceA4af(id) }
    fun ed2kRename(id: String, name: String) = background { engines.ed2k.rename(id, name) }
    fun ed2kRenameMany(ids: List<String>, find: String, replace: String, prefix: String, suffix: String, numberFrom: Int?) =
        background { engines.ed2k.renameMany(ids, find, replace, prefix, suffix, numberFrom) }
    fun ed2kFolder(id: String, folder: String?) = background { engines.ed2k.setFolder(id, folder) }
    fun ed2kSaveCategory(c: fr.lillite.partage.ed2k.Ed2kCategory) = background { engines.ed2k.saveCategory(c) }
    fun ed2kDeleteCategory(id: Int) = background { engines.ed2k.deleteCategory(id) }
    fun ed2kClearFinished() = background { engines.ed2k.clearFinished() }
    fun ed2kRemoveHistory(md4: String) = background { engines.ed2k.removeHistory(md4) }
    fun ed2kClearHistory() = background { engines.ed2k.clearHistory() }
    fun ed2kAddSources(id: String, list: List<String>) = background { engines.ed2k.addSources(id, list) }
    fun ed2kFileSettings(id: String, maxSources: Int, dropNoNeeded: Int) = background { engines.ed2k.setFileSettings(id, maxSources, dropNoNeeded) }
    fun ed2kDropSources(id: String, kind: Int, rank: Int = 0) = background {
        val n = engines.ed2k.dropSources(id, kind, rank)
        _message.value = if (n == 0) appText(R.string.zf_mvm_aucune_source_genre) else appText(R.string.zf_mvm_source_retiree_elles, n)
    }
    fun ed2kForbidSource(id: String, host: String, port: Int) = background { engines.ed2k.forbidSource(id, host, port) }
    fun ed2kUnforbidSources(id: String) = background { engines.ed2k.unforbidSources(id) }
    fun ed2kDroppedSources(id: String): List<Pair<String, Int>> = engines.ed2k.droppedSources(id)
    fun ed2kGraph(id: String): List<fr.lillite.partage.ed2k.GraphPoint> = engines.ed2k.graph(id)

    suspend fun ed2kSources(id: String): List<fr.lillite.partage.ed2k.SourceInfo> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { engines.ed2k.sources(id) }.getOrDefault(emptyList()) }
    suspend fun ed2kSxStats(): fr.lillite.partage.ed2k.SxStats? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engines.ed2k.sourceExchangeStats() }
    suspend fun ed2kReport(id: String): String? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { engines.ed2k.fileReport(id) }.getOrNull() }
    suspend fun ed2kFileInfo(id: String): fr.lillite.partage.ed2k.Ed2kFileInfo? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engines.ed2k.fileInfo(id) }

    /** Opens the file in another app: a finished file, or the start of a partial one (preview). */
    fun ed2kOpen(id: String) {
        app.io.launch {
            val f = runCatching { engines.ed2k.previewFile(id) }.getOrNull()
            if (f == null) _message.value = appText(R.string.zf_mvm_apercu_encore_possible)
            else if (!FinishedFiles.open(app, f)) _message.value = appText(R.string.zf_mvm_aucune_appli_sait)
        }
    }

    /** ED-32: rebuilds a ZIP from the parts already downloaded. */
    fun ed2kRecover(id: String) {
        app.io.launch {
            _message.value = runCatching { engines.ed2k.recoverArchive(id) }.fold({ r ->
                when {
                    r == null -> appText(R.string.zf_mvm_seules_archives_zip)
                    r.output == null -> appText(R.string.zf_mvm_rien_recuperer_instant, r.seen)
                    else -> appText(R.string.zf_mvm_fichier_recupere_vus, r.recovered, r.seen, r.output!!.name)
                }
            }, { appText(R.string.zf_mvm_recuperation_impossible, it.message) })
        }
    }

    /** Imports an eMule / aMule download: its .part.met and .part files picked by the user. */
    fun ed2kImportPart(met: android.net.Uri, part: android.net.Uri, opts: fr.lillite.partage.ed2k.AddOptions) {
        ensureRunning()
        app.io.launch {
            val tmp = java.io.File(engines.ed2k.downloadDir, ".import-${System.currentTimeMillis()}.part")
            _message.value = runCatching {
                val metBytes = app.contentResolver.openInputStream(met)!!.use { it.readUpTo(1 shl 20) }
                tmp.parentFile?.mkdirs()
                app.contentResolver.openInputStream(part)!!.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                engines.ed2k.importPart(metBytes, tmp, opts)
            }.fold({ appText(R.string.zf_mvm_telechargement_importe) }, { tmp.delete(); appText(R.string.zf_mvm_import_impossible, it.message) })
        }
    }

    // ---- eMule profiles and settings backup (ED-78) ----

    /** A profile picked by hand: the automatic choice stops (EM-3). */
    fun applyEmuleProfile(p: EmuleProfile) {
        updateEmule { p.applyTo(it).copy(profileAuto = false, profileAutoChecked = true) }
        _message.value = appText(R.string.zf_mvm_profil_applique, p.label)
    }

    /** EM-1: back to the profile the app chooses for this phone and network. */
    fun applyEmuleAuto() {
        val choice = emuleAutoChoice()
        updateEmule { EmuleAuto.applyAuto(choice.profile, it).copy(profileAuto = true, profileAutoChecked = true) }
        _message.value = appText(R.string.zf_mvm_profil_automatique, choice.profile.label)
    }

    /** EM-30: the eMule settings « Réglages recommandés » would give now. */
    fun emuleRecommended(): EmuleSettings = EmuleSettingsCatalog.recommended(app.prefs.settings.value.emule, emuleAutoChoice())

    /** EM-31: what « Réglages recommandés » would change now. */
    fun emuleRecommendedChanges(): List<EmuleSettingsCatalog.Change> =
        app.prefs.settings.value.emule.let { EmuleSettingsCatalog.changes(it, EmuleSettingsCatalog.recommended(it, emuleAutoChoice())) }

    /** EM-30, EM-32: applies the recommended eMule settings; « Annuler » puts back the ones from before for 30 s. */
    fun applyEmuleRecommended() {
        val before = app.prefs.settings.value.emule
        val choice = emuleAutoChoice()
        val n = EmuleSettingsCatalog.changes(before, EmuleSettingsCatalog.recommended(before, choice)).size
        updateEmule { EmuleSettingsCatalog.recommended(it, choice) }
        fr.lillite.partage.core.Journal.i("eMule", "Réglages recommandés appliqués ($n changement(s))")
        val text = if (n == 0) appText(R.string.zf_mvm_reglages_emule_etaient) else appText(R.string.zf_mvm_reglages_recommandes_appliques, n)
        _undo.value = if (n == 0) null else text to {
            updateEmule { before }
            fr.lillite.partage.core.Journal.i("eMule", "Réglages recommandés annulés")
            _message.value = appText(R.string.zf_mvm_reglages_avant_remis)
        }
        _message.value = text
    }

    // ---- EM-10 to EM-18: « État d'eMule » ----

    /** What the eMule health check looks at, now. */
    fun emuleHealthInput(clockSkew: Long? = null): fr.lillite.partage.ed2k.HealthInput {
        val s = settings.value
        val e = s.emule
        val st = engines.ed2k.state.value
        val mobile = app.link.value == Link.MOBILE
        val pausedForMobile = emulePausedForMobile(s, mobile, st.running)
        val paused = emulePausedReason(st.running, pausedForMobile, engines.ed2kStatus.value)
        val dir = runCatching { engines.ed2k.downloadFolders().first() }.getOrNull()
        return fr.lillite.partage.ed2k.HealthInput(
            enabled = s.ed2k || s.kad, serversOn = s.ed2k && e.servers, kadOn = s.kad,
            pausedReason = paused, pausedForMobile = pausedForMobile, onMobileData = mobile, viaVpn = e.vpnOnly,
            state = st, sinceStartMs = EmuleHealthWatch.sinceStart(),
            lastPortTest = _portTest.value,
            ipFilterOn = e.ipFilter, ipFilterRanges = runCatching { ipFilterInfo().ranges }.getOrDefault(0),
            folderWritable = emuleFoldersWritable(dir, e.finishedFolder),
            freeBytes = dir?.usableSpace ?: Long.MAX_VALUE, minFreeBytes = e.minFreeMb.toLong() * 1_048_576,
            uploadOn = e.uploadEnabled, clockSkewSeconds = clockSkew,
            portActions = true,
        )
    }

    /** eMule (servers or Kad) is off only because mobile data is not allowed for it. */
    private fun emulePausedForMobile(s: UserSettings, mobile: Boolean, running: Boolean): Boolean =
        (s.ed2k || s.kad) && !s.emule.runsOnMobile() && mobile && !running

    private fun emulePausedReason(running: Boolean, pausedForMobile: Boolean, status: fr.lillite.partage.core.EngineStatus): String? = when {
        running -> null
        pausedForMobile -> appText(R.string.zf_mvm_coupe_donnees_mobiles)
        status.headline.endsWith("en pause") -> status.details.firstOrNull() ?: appText(R.string.zf_mvm_pause)
        else -> null
    }

    /** The download folder, and the folder for finished files when one is chosen, can still be written. */
    private fun emuleFoldersWritable(dir: java.io.File?, finished: String): Boolean {
        val downloads = dir != null && dir.isDirectory && dir.canWrite()
        val finishedOk = finished.isEmpty() || app.contentResolver.persistedUriPermissions.any { it.uri.toString() == finished && it.isWritePermission }
        return downloads && finishedOk
    }

    /** EM-11: phone clock minus Cloudflare's, in seconds (null when unreachable); asked only from « État d'eMule ». */
    suspend fun emuleClockSkew(): Long? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val body = String(fr.lillite.partage.ed2k.ServerList.download("https://www.cloudflare.com/cdn-cgi/trace", 4096))
            val ts = Regex("""(?m)^ts=(\d+)""").find(body)!!.groupValues[1].toLong()
            System.currentTimeMillis() / 1000 - ts
        }.getOrNull()
    }

    /** EM-14: runs a one-tap fix of the « État d'eMule » screen (folder and VPN help are the screen's own). */
    fun emuleHealthAction(a: fr.lillite.partage.ed2k.HealthAction) {
        fr.lillite.partage.core.Journal.i("eMule", "État d'eMule : ${a.label}")
        when (a) {
            fr.lillite.partage.ed2k.HealthAction.START -> runCatching { ensureRunning() }
            fr.lillite.partage.ed2k.HealthAction.ALLOW_MOBILE -> allowEmuleOnMobile()
            fr.lillite.partage.ed2k.HealthAction.TEST_PORTS -> testPorts()
            fr.lillite.partage.ed2k.HealthAction.UPDATE_SERVER_LIST -> updateServerList()
            fr.lillite.partage.ed2k.HealthAction.RELOAD_KAD -> background {
                val n = engines.ed2k.kadReloadBundled()
                _message.value = if (n > 0) appText(R.string.zf_mvm_contacts_kad_recharges, n) else appText(R.string.zf_mvm_kad_demarre)
            }
            fr.lillite.partage.ed2k.HealthAction.UPDATE_IP_FILTER -> updateIpFilterNow()
            fr.lillite.partage.ed2k.HealthAction.ENABLE_UPLOAD -> { updateEmule { it.copy(uploadEnabled = true) }; _message.value = appText(R.string.zf_mvm_envoi_active) }
            fr.lillite.partage.ed2k.HealthAction.RECOMMENDED -> applyEmuleRecommended()
            fr.lillite.partage.ed2k.HealthAction.RECONNECT, fr.lillite.partage.ed2k.HealthAction.RETRY_PORTS -> emuleConnectionAction(a)
            else -> Unit
        }
    }

    /** EM-14: the two repairs the connection specification's lot 2 offers (anti-ban: one login per server in 2 min). */
    private fun emuleConnectionAction(a: fr.lillite.partage.ed2k.HealthAction) = background {
        _message.value = if (!engines.ed2k.state.value.running) {
            appText(R.string.zf_mvm_emule_arrete_demarre)
        } else if (a == fr.lillite.partage.ed2k.HealthAction.RECONNECT) {
            val wait = engines.ed2k.reconnectServer()
            if (wait == 0L) appText(R.string.zf_mvm_reconnexion_serveur)
            else appText(R.string.zf_mvm_reconnexion_possible_serveurs, (wait + 999) / 1000)
        } else if (engines.ed2k.retryPortMapping()) {
            appText(R.string.zf_mvm_nouvel_essai_ouverture)
        } else {
            appText(R.string.zf_mvm_ouverture_ports_impossible)
        }
    }

    /** What the automatic profile picks now, and why (EM-5). */
    fun emuleAutoChoice(): EmuleAuto.Choice = EmuleAutoProfile.choice(app)

    fun exportEmuleSettings(uri: android.net.Uri) {
        background {
            runCatching { app.contentResolver.openToReplace(uri)!!.use { it.write(EmuleProfile.export(app.prefs.settings.value.emule).toByteArray()) } }
                .onSuccess { _message.value = appText(R.string.zf_mvm_reglages_emule_exportes) }
                .onFailure { _message.value = appText(R.string.zf_mvm_export_impossible, it.message) }
        }
    }

    /**
     * Full eMule backup as one zip: settings (reglages-emule.json), friends, credits, known
     * files, notes, bans, categories, history, server list, statistics, and the identity.
     */
    fun exportBackup(uri: android.net.Uri) {
        background {
            runCatching {
                val files = engines.ed2k.backupFiles()
                app.contentResolver.openToReplace(uri)!!.use { os ->
                    java.util.zip.ZipOutputStream(os).use { z ->
                        z.putNextEntry(java.util.zip.ZipEntry("reglages-emule.json")); z.write(EmuleProfile.export(app.prefs.settings.value.emule).toByteArray()); z.closeEntry()
                        files.forEach { (n, b) -> z.putNextEntry(java.util.zip.ZipEntry("emule/$n")); z.write(b); z.closeEntry() }
                    }
                }
                files.size
            }.onSuccess { _message.value = appText(R.string.zf_mvm_sauvegarde_complete_faite, it) }
                .onFailure { _message.value = appText(R.string.zf_mvm_sauvegarde_impossible, it.message) }
        }
    }

    fun importBackup(uri: android.net.Uri) {
        background {
            runCatching {
                val files = HashMap<String, ByteArray>()
                var settings: String? = null
                app.contentResolver.openInputStream(uri)!!.use { input ->
                    java.util.zip.ZipInputStream(input).use { z ->
                        var total = 0L
                        while (true) {
                            val e = z.nextEntry ?: break
                            val bytes = z.readUpTo(64 * 1024 * 1024)
                            total += bytes.size
                            require(total < 256L * 1024 * 1024) { appText(R.string.zf_mvm_sauvegarde_trop_grosse) }
                            when {
                                e.name == "reglages-emule.json" -> settings = String(bytes)
                                e.name.startsWith("emule/") && !e.name.contains("..") -> files[e.name.removePrefix("emule/")] = bytes
                            }
                        }
                    }
                }
                require(settings != null || files.isNotEmpty()) { appText(R.string.zf_mvm_sauvegarde_emule_partage) }
                val wasRunning = engines.ed2k.state.value.running
                if (wasRunning) engines.ed2k.stop()
                val n = engines.ed2k.restoreFiles(files)
                settings?.let { t -> val next = EmuleProfile.import(t, app.prefs.settings.value.emule); app.prefs.update { it.copy(emule = next) } }
                engines.applySettings()
                n
            }.onSuccess { _message.value = appText(R.string.zf_mvm_sauvegarde_restauree_fichiers, it) }
                .onFailure { _message.value = appText(R.string.zf_mvm_restauration_impossible, it.message) }
        }
    }

    fun importEmuleSettings(uri: android.net.Uri) {
        background {
            runCatching {
                val text = app.contentResolver.openInputStream(uri)!!.use { String(it.readUpTo(512 * 1024)) }
                val next = EmuleProfile.import(text, app.prefs.settings.value.emule)
                app.prefs.update { it.copy(emule = next) }
                engines.applySettings()
            }.onSuccess { _message.value = appText(R.string.zf_mvm_reglages_emule_importes) }
                .onFailure { _message.value = appText(R.string.zf_mvm_import_impossible, it.message) }
        }
    }

    /**
     * ED-65: files picked from an eMule or aMule configuration folder (or a .zip of it):
     * server.met, nodes.dat, clients.met, cryptkey.dat, preferences.dat, known.met, ipfilter.dat,
     * preferences.ini / amule.conf. The report goes to the message bar.
     */
    fun importEmuleConfig(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        background {
            runCatching {
                val files = LinkedHashMap<String, ByteArray>()
                for (u in uris) {
                    val name = app.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: u.lastPathSegment ?: continue
                    val bytes = app.contentResolver.openInputStream(u)!!.use { it.readUpTo(64 * 1024 * 1024) }
                    if (name.endsWith(".zip", ignoreCase = true)) {
                        java.util.zip.ZipInputStream(bytes.inputStream()).use { z ->
                            var e = z.nextEntry
                            while (e != null) {
                                val n = e.name.substringAfterLast('/').lowercase()
                                if (!e.isDirectory && n in fr.lillite.partage.ed2k.ConfigImport.KNOWN) files[n] = z.readUpTo(64 * 1024 * 1024)
                                e = z.nextEntry
                            }
                        }
                    } else files[name.lowercase()] = bytes
                }
                require(files.isNotEmpty()) { appText(R.string.zf_mvm_aucun_fichier_reconnu) }
                val report = engines.ed2k.importConfig(files)
                report.settings?.let { st ->
                    app.prefs.update { u ->
                        val e = u.emule
                        u.copy(emule = e.copy(
                            nickname = st.nick ?: e.nickname,
                            tcpPort = st.tcpPort ?: e.tcpPort,
                            udpPort = st.udpPort ?: e.udpPort,
                            uploadLimitWifi = st.maxUpload ?: e.uploadLimitWifi,
                            downloadLimitWifi = st.maxDownload ?: e.downloadLimitWifi,
                            lineDownKb = st.lineDown ?: e.lineDownKb,
                            lineUpKb = st.lineUp ?: e.lineUpKb,
                            // a PC's connection values only raise ours (Windows XP's 9 half-open
                            // connections would cripple a phone), and its source limit is not taken:
                            // no setting may make a file or a source be missed
                            maxConnections = maxOf(st.maxConnections?.coerceIn(20, 10_000) ?: 0, e.maxConnections),
                            halfOpen = maxOf(st.halfOpen?.coerceIn(5, fr.lillite.partage.ed2k.Ed2kOptions.MAX_HALF_OPEN) ?: 0, e.halfOpen),
                            newConnectionsPer5s = maxOf(st.newConnectionsPer5s?.coerceIn(5, fr.lillite.partage.ed2k.Ed2kOptions.MAX_CONNECTIONS_PER_SECOND * 5) ?: 0, e.newConnectionsPer5s),
                            maxSourcesPerFile = if (e.maxSourcesPerFile <= 0) 0 else maxOf(st.maxSourcesPerFile ?: 0, e.maxSourcesPerFile),
                            obfuscation = st.obfuscation ?: e.obfuscation,
                        ))
                    }
                    engines.applySettings()
                }
                if (report.listUrls.isNotEmpty()) {
                    // Addresses of the PC's addresses.dat join the list (http only towards the
                    // eMule list sites, as anywhere else in the app).
                    val ok = report.listUrls.filter { u -> u.startsWith("https://", true) || fr.lillite.partage.core.LocalHosts.allowedUrl(u) || runCatching { fr.lillite.partage.core.LocalHosts.isHttpListSite(java.net.URI(u).host) }.getOrDefault(false) }
                    app.prefs.update { u -> u.copy(emule = u.emule.copy(listUrls = (u.emule.listUrls + ok).distinct())) }
                }
                report.lines.joinToString("\n")
            }.onSuccess { _message.value = appText(R.string.zf_mvm_import_emule_amule, it) }
                .onFailure { _message.value = appText(R.string.zf_mvm_import_impossible, it.message) }
        }
    }

    /** eMule's mobile data this month, bytes. */
    fun mobileUsed(): Long = engines.mobileUsage.usedBytes()
    fun resetMobileUsage() { engines.mobileUsage.reset(); background { engines.applySettings() } }

    /** « Autoriser en données mobiles » from the eMule tab and the search. */
    fun allowEmuleOnMobile() {
        updateEmule { it.copy(onMobile = true, networkMode = 0) }
        _message.value = appText(R.string.zf_mvm_emule_autorise_donnees, app.prefs.settings.value.emule.mobileQuotaMb / 1024)
    }

    /** OA-53: the last reading of the Centre de santé, for the Accueil's card and the mark on Réglages. */
    data class HealthBrief(val light: fr.lillite.partage.health.HealthCenter.Light, val summary: String)

    private val _health = MutableStateFlow<HealthBrief?>(null)
    val health: StateFlow<HealthBrief?> = _health.asStateFlow()

    fun setHealth(light: fr.lillite.partage.health.HealthCenter.Light, summary: String) {
        _health.value = HealthBrief(light, summary)
    }

    /** OA-51: « Tout réparer », the list the user saw; each repair is one the app already has, no setting changes. */
    fun runRepairs(list: List<fr.lillite.partage.health.HealthCenter.Repair>) {
        fr.lillite.partage.core.Journal.action("Centre de santé : tout réparer (" + list.joinToString { it.name } + ")")
        list.forEach { r ->
            when (r) {
                fr.lillite.partage.health.HealthCenter.Repair.START_NETWORKS -> startNetworks()
                fr.lillite.partage.health.HealthCenter.Repair.EMULE_START -> emuleHealthAction(fr.lillite.partage.ed2k.HealthAction.START)
                fr.lillite.partage.health.HealthCenter.Repair.EMULE_RETRY_PORTS -> emuleHealthAction(fr.lillite.partage.ed2k.HealthAction.RETRY_PORTS)
                fr.lillite.partage.health.HealthCenter.Repair.EMULE_RECONNECT -> emuleHealthAction(fr.lillite.partage.ed2k.HealthAction.RECONNECT)
                fr.lillite.partage.health.HealthCenter.Repair.EMULE_SERVER_LIST -> emuleHealthAction(fr.lillite.partage.ed2k.HealthAction.UPDATE_SERVER_LIST)
                fr.lillite.partage.health.HealthCenter.Repair.EMULE_RELOAD_KAD -> emuleHealthAction(fr.lillite.partage.ed2k.HealthAction.RELOAD_KAD)
                fr.lillite.partage.health.HealthCenter.Repair.EMULE_IP_FILTER -> emuleHealthAction(fr.lillite.partage.ed2k.HealthAction.UPDATE_IP_FILTER)
            }
        }
    }

    /** OA-41: « Tous » or « Essentiels » for every settings page; eMule's own simple or expert mode follows. */
    fun setAllSettings(all: Boolean) {
        update { it.copy(allSettings = all, emule = it.emule.copy(expert = all)) }
    }

    fun updateEmule(change: (EmuleSettings) -> EmuleSettings) {
        app.prefs.update { it.copy(emule = change(it.emule)) }
        background { engines.applySettings() }
    }

    /** A link or file opened from another app, waiting for the user's confirmation. */
    sealed interface Pending {
        val label: String
        data class Link(val link: String, override val label: String) : Pending
        class Torrent(val bytes: ByteArray, override val label: String) : Pending
        /** An eMule collection shared from another app (CF-75): its links, added together once confirmed. */
        class Links(val links: List<String>, override val label: String) : Pending
    }

    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending.asStateFlow()

    fun propose(p: Pending) { _pending.value = p }

    fun confirmPending(accept: Boolean) {
        val p = _pending.value ?: return
        _pending.value = null
        if (!accept) return
        when (p) {
            is Pending.Link -> download(p.link, p.label)
            is Pending.Torrent -> addTorrentFile(p.bytes)
            is Pending.Links -> p.links.forEach { l -> download(l, (fr.lillite.partage.core.Links.parse(l) as? fr.lillite.partage.core.ParsedLink.Ed2kFile)?.name ?: appText(R.string.zf_mvm_lien)) }
        }
    }

    /** A collection file shared from another app (CF-75): proposed with all its files. */
    fun openCollection(uri: android.net.Uri) {
        viewModelScope.launch {
            readCollection(uri)?.let { c -> propose(Pending.Links(c.files.map { it.link() }, appText(R.string.zf_mvm_collection_fichier, c.name, c.files.size))) }
        }
    }

    // ---- BitTorrent add screen ----

    /** State of the add screen: what is being added, its files once known, and the user's choices. */
    data class AddRequest(
        val magnet: String?,
        val label: String,
        val preview: fr.lillite.partage.bittorrent.TorrentPreview? = null,
        val loading: Boolean = false,
        val error: String? = null,
        /** Where it was found, kept in the BitTorrent history. */
        val origin: fr.lillite.partage.bittorrent.TorrentOrigin = fr.lillite.partage.bittorrent.TorrentOrigin.LINK,
        val originDetail: String = "",
        /** Which opening this sheet belongs to: a late result of an older one never lands on it. */
        val token: Long = 0,
        /** LH-14: through the Tribler tunnels with this many relays (0: in the clear); its file list is asked through them too. */
        val anonymousHops: Int = 0,
        /** DG-79: opened by a web page, which chose the moment: the first instants of the sheet take no touch meant for the page. */
        val fromPage: Boolean = false,
    )

    /** LH-14: the hops a new torrent starts with (Réglages › BitTorrent: « Nouveaux torrents anonymes »). */
    private fun defaultAnonymousHops(): Int = btSettings().let { if (it.triblerAnonymousByDefault && it.triblerTunnels && it.tribler) it.triblerHops.coerceIn(1, 3) else 0 }

    /**
     * LH-14: « Anonyme » switched on the add sheet. A file list still being asked in the clear is stopped
     * and asked again through the tunnels (what was already asked cannot be taken back: the help says so).
     */
    fun setAddAnonymous(hops: Int) {
        val r = _addRequest.value ?: return
        val was = r.anonymousHops
        _addRequest.value = r.copy(anonymousHops = hops.coerceIn(0, 3))
        val magnet = r.magnet ?: return
        if (r.loading && (was > 0) != (hops > 0)) fetchPreview(r.token, magnet, hops)
    }

    private fun fetchPreview(token: Long, magnet: String, hops: Int) {
        metadataJob?.cancel()
        _addRequest.value?.takeIf { it.token == token }?.let { _addRequest.value = it.copy(loading = true, error = null) }
        metadataJob = viewModelScope.launch {
            val result = runCatching {
                if (!engines.started) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engines.start() }
                engines.torrent.fetchMetadata(magnet, timeoutSeconds = 90, anonymousHops = hops)
            }
            if (coroutineContext[Job]?.isActive == false) return@launch
            updateAdd(token) { it.copy(
                preview = result.getOrNull(),
                loading = false,
                error = result.exceptionOrNull()?.message
                    ?: if (result.getOrNull() == null) appText(R.string.zf_mvm_aucun_pair_encore) else null,
            ) }
        }
    }

    private val _addRequest = MutableStateFlow<AddRequest?>(null)
    private val addTokens = java.util.concurrent.atomic.AtomicLong()

    /** Replaces the sheet with [change] of it, only while it still belongs to the opening [token]. */
    private fun updateAdd(token: Long, change: (AddRequest) -> AddRequest) =
        _addRequest.update { cur -> if (cur != null && cur.token == token) change(cur) else cur }
    val addRequest: StateFlow<AddRequest?> = _addRequest.asStateFlow()
    private var metadataJob: Job? = null

    /** Opens the add screen for a magnet or a .torrent address; the files appear once the metadata arrives. */
    fun openAddLink(
        link: String,
        label: String? = null,
        origin: fr.lillite.partage.bittorrent.TorrentOrigin = fr.lillite.partage.bittorrent.TorrentOrigin.LINK,
        originDetail: String = "",
    ) {
        // LF-10: a BEP 46 link (« xs=urn:btpk: »), opened, shared, pasted or sent in a message, is followed
        val mutable = fr.lillite.partage.bittorrent.mutable.MutableLink.parse(link)
        if (mutable != null) followMutable(mutable) else openAddOtherLink(link, label, origin, originDetail)
    }

    /** DG-77: a link touched in the page of [site]: only a magnet whose add screen asks first; those that would start at once are left alone. */
    fun openPageMagnet(link: String, site: String) {
        // never in place of what the user is about to confirm
        if (_addRequest.value != null) return
        val magnet = fr.lillite.partage.core.Links.parse(link) is fr.lillite.partage.core.ParsedLink.Magnet
        if (magnet && fr.lillite.partage.bittorrent.mutable.MutableLink.parse(link) == null) {
            openAddLink(link, originDetail = site)
            markFromPage()
        }
    }

    private fun markFromPage() = _addRequest.update { it?.copy(fromPage = true) }

    /** The .torrent of a page being read: one at a time, whatever the page offers meanwhile. */
    private var pageJob: Job? = null

    /** DG-79: a .torrent touched in the page of [site], read with that page's own access; the add screen then asks as always. */
    fun openPageTorrent(link: String, cookies: String?, userAgent: String, site: String) {
        if (_addRequest.value != null || pageJob?.isActive == true) return
        _message.value = appText(R.string.zf_mvm_lecture_page_site)
        pageJob = viewModelScope.launch {
            runCatching { fr.lillite.partage.search.SearchDownloads.fromPage(link, cookies, userAgent) }
                .onSuccess { r ->
                    _message.value = null
                    when (r) {
                        is fr.lillite.partage.search.SearchDownloads.Result.Magnet -> openPageMagnet(r.uri, site)

                        is fr.lillite.partage.search.SearchDownloads.Result.Torrent -> if (_addRequest.value == null) {
                            openAddFile(r.bytes, siteOrigin(fr.lillite.partage.bittorrent.TorrentOrigin.LINK), site)
                            markFromPage()
                        }
                    }
                }
                .onFailure { e -> _message.value = appText(R.string.zf_mvm_echec2) + (e.message ?: appText(R.string.zf_mvm_lien_illisible)) }
        }
    }

    /** A details page of a search result, read with the site's cookies, then opened as its magnet or .torrent. */
    private fun openSitePage(
        link: String,
        label: String?,
        origin: fr.lillite.partage.bittorrent.TorrentOrigin,
        originDetail: String,
    ) {
        _message.value = appText(R.string.zf_mvm_lecture_page_site)
        viewModelScope.launch {
            runCatching { fr.lillite.partage.search.SearchDownloads.resolve(link.trim()) }
                .onSuccess { r ->
                    _message.value = null
                    when (r) {
                        is fr.lillite.partage.search.SearchDownloads.Result.Magnet -> openAddLink(r.uri, label, siteOrigin(origin), originDetail.ifBlank { hostOf(link) })
                        is fr.lillite.partage.search.SearchDownloads.Result.Torrent -> openAddFile(r.bytes, siteOrigin(origin), originDetail.ifBlank { hostOf(link) })
                    }
                }
                .onFailure { e ->
                    if (e is fr.lillite.partage.core.NeedsVerification) { _message.value = e.message; openVerification(e.url) }
                    else _message.value = appText(R.string.zf_mvm_echec2) + (e.message ?: appText(R.string.zf_mvm_lien_illisible))
                }
        }
    }

    private fun openAddOtherLink(
        link: String,
        label: String?,
        origin: fr.lillite.partage.bittorrent.TorrentOrigin,
        originDetail: String,
    ) {
        // A result's details page, or a site opened in the app's page: the link is read with its cookies first.
        if (fr.lillite.partage.search.SearchDownloads.handles(link.trim())) {
            openSitePage(link, label, origin, originDetail)
            return
        }
        val parsed = fr.lillite.partage.core.Links.parse(link.trim())
        if (parsed is fr.lillite.partage.core.ParsedLink.Ed2kSearch) {
            _goSearch.value++
            search(SearchQuery(parsed.query), newTab = true)
            return
        }
        if (parsed !is fr.lillite.partage.core.ParsedLink.Magnet && parsed !is fr.lillite.partage.core.ParsedLink.TorrentUrl) {
            download(link, label)
            return
        }
        ensureRunning()
        val name = label ?: (parsed as? fr.lillite.partage.core.ParsedLink.Magnet)?.name ?: appText(R.string.zf_mvm_torrent)
        val magnet = (parsed as? fr.lillite.partage.core.ParsedLink.Magnet)?.raw
        val token = addTokens.incrementAndGet()
        val hops = defaultAnonymousHops()
        _addRequest.value = AddRequest(magnet = magnet, label = name, loading = true, origin = origin, originDetail = originDetail, token = token, anonymousHops = hops)
        previewJob?.cancel()
        metadataJob?.cancel()
        // LH-14: a magnet's file list is asked through the tunnels when it is to be anonymous
        if (magnet != null) {
            fetchPreview(token, magnet, hops)
            return
        }
        metadataJob = viewModelScope.launch {
            val result = runCatching {
                if (!engines.started) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engines.start() }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    engines.torrent.preview(engines.torrent.fetchTorrent((parsed as fr.lillite.partage.core.ParsedLink.TorrentUrl).url))
                }
            }
            updateAdd(token) { it.copy(
                preview = result.getOrNull(),
                loading = false,
                error = result.exceptionOrNull()?.message
                    ?: if (result.getOrNull() == null) appText(R.string.zf_mvm_aucun_pair_encore) else null,
            ) }
        }
    }

    fun openAddUri(uri: android.net.Uri) {
        viewModelScope.launch {
            val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { app.contentResolver.openInputStream(uri)?.use { it.readUpTo(10 * 1024 * 1024 + 1) } }
                    .onFailure { fr.lillite.partage.core.Journal.w("Ajout", "Fichier illisible : ${it.message}") }.getOrNull()
            }
            if (bytes != null) openAddFile(bytes) else _message.value = appText(R.string.zf_mvm_impossible_lire_fichier)
        }
    }

    fun openAddFile(
        bytes: ByteArray,
        origin: fr.lillite.partage.bittorrent.TorrentOrigin = fr.lillite.partage.bittorrent.TorrentOrigin.FILE,
        originDetail: String = "",
    ) {
        ensureRunning()
        // DG-14: reading a .torrent (bdecode, file list, hashes) is off the main thread; the sheet
        // opens at once in its loading state, as for a magnet.
        // Each opening has its own token: a late result (reading cannot be interrupted, and two
        // files with the same origin give equal sheets) only lands on the sheet it was made for.
        val token = addTokens.incrementAndGet()
        _addRequest.value = AddRequest(magnet = null, label = appText(R.string.zf_mvm_fichier_torrent), loading = true, origin = origin, originDetail = originDetail, token = token, anonymousHops = defaultAnonymousHops())
        previewJob?.cancel()
        metadataJob?.cancel()
        previewJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val r = runCatching { engines.torrent.preview(bytes) }.fold(
                { AddRequest(magnet = null, label = it.name, preview = it, origin = origin, originDetail = originDetail, token = token, anonymousHops = _addRequest.value?.takeIf { r -> r.token == token }?.anonymousHops ?: defaultAnonymousHops()) },
                { AddRequest(magnet = null, label = appText(R.string.zf_mvm_fichier_torrent), error = it.message ?: appText(R.string.zf_mvm_fichier_invalide), token = token) },
            )
            if (coroutineContext[Job]?.isActive == false) return@launch
            // Only if the sheet is still this one (not cancelled or replaced meanwhile).
            updateAdd(token) { r.copy(fromPage = it.fromPage) }
        }
    }

    private var previewJob: Job? = null

    fun cancelAdd() {
        previewJob?.cancel()
        metadataJob?.cancel()
        _addRequest.value = null
    }

    fun confirmAdd(choices: fr.lillite.partage.bittorrent.AddOptions) {
        val r = _addRequest.value ?: return
        // the sheet's own choice, always given (0 included): « Nouveaux torrents anonymes » only chose its start
        val opts = choices.copy(origin = r.origin, originDetail = r.originDetail, anonymousHops = if (r.preview?.isPrivate == true) 0 else r.anonymousHops)
        val pendingMeta = metadataJob
        _addRequest.value = null
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // The file list may still be loading: its temporary torrent must be gone before the real add,
            // or the add is taken for a duplicate and then removed with it.
            pendingMeta?.cancelAndJoin()
            _message.value = runCatching {
                if (!engines.started) engines.start()
                when {
                    r.magnet != null -> engines.torrent.addMagnet(r.magnet, opts)
                    r.preview != null -> engines.torrent.addTorrentBytesEx(r.preview.torrentBytes, opts)
                    else -> error(appText(R.string.zf_mvm_rien_ajouter))
                }
            }.fold(
                { if (it.duplicate) appText(R.string.zf_mvm_deja_present_trackers) else appText(R.string.zf_mvm_ajoute) + r.label },
                { appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) },
            )
        }
    }

    val torrents get() = engines.torrent.torrents
    /** Why transfers are held (battery, charger, Wi-Fi only); null = they are not. */
    val held get() = engines.held
    fun startAnyway() { engines.holdOverridden = true }
    val bt get() = engines.torrent
    fun defaultSavePath(): String = engines.btDownloadDir.absolutePath

    /** AL-4: where eMule downloads really go. */
    fun emuleSavePath(): String = engines.ed2k.downloadDir.absolutePath

    /** Default folders of new downloads, once storage access may have changed. */
    fun refreshFolders() { app.io.launch { runCatching { engines.refreshFolders() } } }
    fun copyMessage(text: String) { _message.value = text }

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** LF-10: follows a BEP 46 link and opens its page, where its torrent shows once the DHT answers. */
    private fun followMutable(link: fr.lillite.partage.bittorrent.mutable.MutableLink) {
        ensureRunning()
        openSettings("bt-mutable")
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val r = runCatching { bt.addMagnet(link.toMagnet()) }
            val failed = r.exceptionOrNull()
            _message.value = when {
                failed == null -> app.getString(R.string.lf_mutable_suivi_ok)
                failed is fr.lillite.partage.bittorrent.TorrentEngine.MutableWaiting -> app.getString(R.string.lf_mutable_attente)
                else -> failed.message ?: failed.javaClass.simpleName
            }
        }
    }

    fun ensureRunning(): Boolean = TransferService.start(app)

    /** Called each time the app comes to the screen: starts the networks if the setting allows it. */
    fun startOnOpen() {
        val s = settings.value
        if (engines.started || !startsOnOpen(s, app.crashes.startMode)) return
        fr.lillite.partage.core.Journal.i("Réseaux", "Démarrage à l'ouverture de l'appli")
        runCatching { ensureRunning() }
            .onFailure { fr.lillite.partage.core.Journal.w("Réseaux", "Démarrage à l'ouverture impossible : ${it.message}") }
    }

    /** « Démarrer les réseaux » on the Home screen, when they are stopped. */
    fun startNetworks() {
        fr.lillite.partage.core.Journal.action("démarrer les réseaux (accueil)")
        // asked for by the user: a passage to another phone still waiting ends
        fr.lillite.partage.automation.Handovers.close(engines)
        runCatching { check(ensureRunning()) { appText(R.string.zf_mvm_erreur) } }
            .onFailure { _message.value = appText(R.string.zf_mvm_impossible_demarrer_reseaux) + (it.message ?: appText(R.string.zf_mvm_erreur)) }
    }

    /** True once the networks were started in this run of the app (false after « Tout arrêter »). */
    val networksStarted get() = engines.started

    /** One search tab (ED-24): its query, the networks asked, and the live results. */
    data class SearchTab(
        val id: Long,
        val query: SearchQuery,
        val emule: Boolean,
        val bittorrent: Boolean,
        val mode: String,
        val snapshot: SearchSnapshot? = null,
        /** LD-41: the I2P chip when the search was run. */
        val i2p: Boolean = true,
        /** OE-60: the results an exact search leaves out are shown again, on the spot (no new request). */
        val exactOff: Boolean = false,
        /** The work the search was run for (OE-60: « Relancer avec tous les titres »), null for a search typed by hand. */
        val work: fr.lillite.partage.core.Work? = null,
        /** OE-51: only the files announcing one of these languages (or several, or none) are shown; empty: all. */
        val fileLanguages: Set<String> = emptySet(),
    )

    private val _searchTabs = MutableStateFlow<List<SearchTab>>(emptyList())
    val searchTabs: StateFlow<List<SearchTab>> = _searchTabs.asStateFlow()
    private val _currentSearch = MutableStateFlow(0L)
    val currentSearch: StateFlow<Long> = _currentSearch.asStateFlow()
    private val searchJobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()
    /** Results each tab wants available: raised as the user moves through the pages, so the next ones load. */
    private val searchDemand = java.util.concurrent.ConcurrentHashMap<Long, MutableStateFlow<Int>>()

    /** RS-183: « Chercher encore plus » of each tab. */
    private val searchFurther = java.util.concurrent.ConcurrentHashMap<Long, fr.lillite.partage.core.SearchFurther>()
    private var nextTabId = 1L
    /** The search screen is on view (app in front): only then does the shown tab stay live. */
    private val searchScreenOpen = MutableStateFlow(false)
    fun setSearchScreenOpen(open: Boolean) { searchScreenOpen.value = open }

    /** New files seen on every network (live feed), newest first. */
    val feedItems get() = engines.feed.items
    private var feedJob: Job? = null

    /** The feed on screen: its sites are asked for their latest files (3 times less often on mobile data). */
    private val feedLock = Any()

    fun setFeedOpen(open: Boolean) {
        synchronized(feedLock) {
            feedJob?.cancel(); feedJob = null
            // DG-31: while the screen reads, the background reading of the Flux waits (same pace, shared).
            engines.liveScreenOpen = open
            if (!open) return
            feedJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
                val active = app.link.map { if (it == Link.NONE) 0 else if (it == Link.MOBILE) 3 else 1 }
                    .stateIn(this, kotlinx.coroutines.flow.SharingStarted.Eagerly, 0)
                val sources = fr.lillite.partage.core.feed.FeedBackground.screenSources(settings.value.fluxLiveMode, engines.feedSources())
                val me = coroutineContext[kotlinx.coroutines.Job]
                // RS-42: a few seconds apart, not every indexer of a Prowlarr at the same moment
                try { engines.feed.poll(sources, active, staggerMillis = SCREEN_STAGGER_MS) } finally { synchronized(feedLock) { if (feedJob === me || feedJob == null) engines.liveScreenOpen = false } }
            }
        }
    }

    /** Asks the main screen to show the search tab (a saved-search notification was touched). */
    private val _goSearch = MutableStateFlow(0)
    val goSearch: StateFlow<Int> = _goSearch.asStateFlow()

    /** Shown once: a rotation does not ask for it again. */
    fun goSearchShown() { _goSearch.value = 0 }

    val savedSearches get() = engines.savedSearches.list

    fun search(text: String, category: Category) { if (text.isNotBlank()) search(SearchQuery(text.trim(), category)) }

    /**
     * Runs [q] in the current tab, or in a new one ([newTab], or when there is none yet). The network
     * selector and the eMule mode come from the settings unless given.
     */
    fun search(
        q: SearchQuery,
        newTab: Boolean = false,
        emule: Boolean = settings.value.searchEmule,
        bittorrent: Boolean = settings.value.searchBittorrent,
        mode: String = settings.value.emuleSearchMode,
        i2p: Boolean = settings.value.searchI2p,
        work: fr.lillite.partage.core.Work? = null,
        fileLanguages: Set<String> = emptySet(),
    ) {
        ensureRunning()
        fr.lillite.partage.core.PastSearch(q.text, fr.lillite.partage.core.SearchKind.FILES, emule, bittorrent, mode, exact = q.exact?.code.orEmpty())
            .let { p -> background { engines.searchHistory.add(p) } }
        val reuse = if (newTab) null else _searchTabs.value.firstOrNull { it.id == _currentSearch.value }
        val id = reuse?.id ?: nextTabId++
        val tab = SearchTab(id, q, emule, bittorrent, mode, i2p = i2p, work = work, fileLanguages = fileLanguages)
        _searchTabs.update { tabs ->
            val list = if (reuse != null) tabs.map { if (it.id == id) tab else it } else tabs + tab
            // eight tabs at most: the oldest goes
            if (list.size > MAX_SEARCH_TABS) list.drop(list.size - MAX_SEARCH_TABS) else list
        }
        _searchTabs.value.map { it.id }.toSet().let { live ->
            searchJobs.keys.filter { it !in live }.forEach { searchJobs.remove(it)?.cancel() }
            searchDemand.keys.retainAll(live)
            searchFurther.keys.retainAll(live)
        }
        _currentSearch.value = id
        searchJobs.remove(id)?.cancel()
        val demand = MutableStateFlow(INITIAL_DEMAND).also { searchDemand[id] = it }
        val further = fr.lillite.partage.core.SearchFurther(settings.value.furtherQueries).also { searchFurther[id] = it }
        searchJobs[id] = viewModelScope.launch {
            // Building the sources can load the DHT index from disk: off the main thread.
            val s = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engines.search(q, emule, bittorrent, mode, i2p, count = true) }
            // Live while its tab is the one on screen: normal rhythm on Wi-Fi, three times slower on mobile data.
            val live = kotlinx.coroutines.flow.combine(searchScreenOpen, _currentSearch, app.prefs.settings, app.link) { open, cur, st, link ->
                if (!st.liveSearch || !open || cur != id || link == Link.NONE) 0 else if (link == Link.MOBILE) 3 else 1
            }.stateIn(this, kotlinx.coroutines.flow.SharingStarted.Eagerly, 0)
            var noted = false
            s.run(q, demand, live, further).collect { snap ->
                _searchTabs.update { tabs -> tabs.map { if (it.id == id) it.copy(snapshot = snap) else it } }
                // RS-37: each search counts once in « Où je cherche », when its first round is over
                if (!noted && snap.finished) {
                    noted = true
                    // off the search's own job: a tab closed right after still counts
                    app.io.launch { runCatching { engines.searchReach.record(snap) } }
                }
            }
        }
    }

    fun selectSearchTab(id: Long) { _currentSearch.value = id }

    // ---- exact search (OE-53 to OE-61) ----

    /** The « Exacte » chip for this session: null until touched, then the setting [UserSettings.exactDefault] no longer decides. */
    private val _exactOn = MutableStateFlow<Boolean?>(null)
    val exactOn: StateFlow<Boolean> = kotlinx.coroutines.flow.combine(_exactOn, app.prefs.settings) { on, s -> on ?: s.exactDefault }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)
    fun setExactOn(on: Boolean) { _exactOn.value = on }

    /** How exact (mode, case, accents), kept in the settings: the same next time. */
    val exactKind: fr.lillite.partage.core.ExactSearch get() = fr.lillite.partage.core.ExactSearch.of(settings.value.exactKind) ?: fr.lillite.partage.core.ExactSearch()
    fun setExactKind(e: fr.lillite.partage.core.ExactSearch) = app.prefs.update { it.copy(exactKind = e.code) }
    fun setExactDefault(on: Boolean) = app.prefs.update { it.copy(exactDefault = on) }

    /** The exact search a new search is run as, or null when the chip is off. A « same title » search is for works only. */
    fun currentExact(forWork: Boolean = false): fr.lillite.partage.core.ExactSearch? {
        if (!(_exactOn.value ?: settings.value.exactDefault)) return null
        val e = exactKind
        return if (!forWork && e.mode == fr.lillite.partage.core.ExactMode.SAME_TITLE) e.copy(mode = fr.lillite.partage.core.ExactMode.PHRASE) else e
    }

    /** A search of the history again as it was run (OE-61): exact or not, and how. */
    fun restoreExact(code: String) {
        val e = fr.lillite.partage.core.ExactSearch.of(code)
        setExactOn(e != null)
        if (e != null) setExactKind(e)
    }

    /** OE-60: shows again (or hides again) what the exact search of tab [id] leaves out, without searching again. */
    fun setTabExactOff(id: Long, off: Boolean) = _searchTabs.update { tabs -> tabs.map { if (it.id == id) it.copy(exactOff = off) else it } }

    /** OE-60: the same work again, with every title of the setting and not exact. */
    fun searchWorkAgainWithAllTitles(tab: SearchTab) {
        val w = tab.work ?: return
        searchFilesForAll(w, null, tab.query.season, tab.query.episode, exact = null, fileLanguages = tab.fileLanguages)
    }

    // ---- search history ----

    val searchHistory get() = engines.searchHistory.items
    fun suggestSearches(text: String, works: Boolean) =
        engines.searchHistory.suggest(text, if (works) fr.lillite.partage.core.SearchKind.WORKS else fr.lillite.partage.core.SearchKind.FILES)
    fun removePastSearch(s: fr.lillite.partage.core.PastSearch) = background { engines.searchHistory.remove(s) }
    fun clearSearchHistory() = background { engines.searchHistory.clear() }

    // --- Lot P : protection (CF-81, CF-82, CF-84) ---

    /**
     * CF-81: erases the traces in one go: search history and live feed, conversations, journal
     * and crash reports, finished downloads and BitTorrent history, web interface connections.
     * With [files], the finished files also go to the app's trash (restorable for its delay).
     * Saved searches, wishes, friends and settings are kept.
     */
    fun wipeTraces(files: Boolean) {
        app.io.launch {
            val done = ArrayList<String>()
            // before the histories go: they tell which files the app downloaded
            val items = if (files) runCatching { fr.lillite.partage.files.Library.scan(engines) }.getOrDefault(emptyList()) else emptyList()
            runCatching {
                engines.searchHistory.clear()
                // RS-37: the names of the sites asked go too (accounts included)
                engines.searchReach.clear()
                engines.feed.clear()
                engines.findRecent.clear()
                engines.recentPages.clear()
            }.onSuccess { done += "recherches" }
            runCatching { engines.ed2k.community.conversations.value.map { it.key }.forEach(engines.ed2k.community::forget) }.onSuccess { done += "conversations" }
            runCatching { engines.downloadLog.clear(); engines.torrent.history.clear() }.onSuccess { done += "historiques" }
            runCatching { engines.clearWebLogins() }
            runCatching { app.crashes.clear(); fr.lillite.partage.core.Journal.clear() }.onSuccess { done += "journal" }
            var moved = 0
            if (files) {
                // The finished torrents leave the list, then the files the app downloaded go: never those the
                // user had before and shares, nor what they put in the same folders.
                engines.torrent.torrents.value.filter { it.progress >= 1f }.forEach { t -> runCatching { engines.torrent.remove(t.id, false) } }
                kotlinx.coroutines.delay(1_500)
                val roots = engines.downloadRoot.let { listOf(it, java.io.File(it, "eMule"), java.io.File(it, "BitTorrent")) } + engines.btDownloadDir + engines.ed2k.downloadDir
                fr.lillite.partage.files.Library.groups(items.map { it.file }, roots).forEach { f ->
                    if (runCatching { engines.files.trash.put(f) }.getOrNull() != null) moved++
                    // the folder cannot move whole: what it holds, one by one
                    else if (f.isDirectory) items.filter { it.file.startsWith(f) }.forEach { if (runCatching { engines.files.trash.put(it.file) }.getOrNull() != null) moved++ }
                }
                engines.files.forgetGone()
                runCatching { engines.ed2k.shared.rescan() }
                done += appText(R.string.zf_mvm_fichier_mis_corbeille, moved)
            }
            _message.value = appText(R.string.zf_mvm_traces_effacees) + done.joinToString()
        }
    }

    private val _leak = kotlinx.coroutines.flow.MutableStateFlow<fr.lillite.partage.security.LeakTest.Report?>(null)
    val leakReport: kotlinx.coroutines.flow.StateFlow<fr.lillite.partage.security.LeakTest.Report?> = _leak
    private val _leakRunning = kotlinx.coroutines.flow.MutableStateFlow(false)
    val leakRunning: kotlinx.coroutines.flow.StateFlow<Boolean> = _leakRunning

    /** CF-82: the real leak test (asks api.ipify.org once, outside the VPN, on request). */
    fun runLeakTest() {
        if (_leakRunning.value) return
        _leakRunning.value = true
        viewModelScope.launch {
            try { _leak.value = fr.lillite.partage.security.LeakTest.run(app, engines) } finally { _leakRunning.value = false }
        }
    }

    val webLogins get() = engines.webLogins
    val webLoginCount get() = engines.webLoginCount
    fun clearWebLogins() = background { engines.clearWebLogins() }
    fun webUiTotpSecret(): String? = engines.webUiTotpSecret()
    /** The new secret, or null (and the reason shown) when it could not be written: the old one still works. */
    suspend fun newWebUiTotpSecret(): String? = saving { engines.newWebUiTotpSecret() }
    fun setSearchHistoryOff(off: Boolean) = app.prefs.update { it.copy(searchHistoryOff = off) }

    /** OA-33: a search of « Rechercher partout » kept among the recent ones (unless they are off). */
    fun addFindRecent(q: String) = background { if (!settings.value.findRecentOff) engines.findRecent.add(q) }
    val findRecent get() = engines.findRecent.items
    fun clearFindRecent() = background { engines.findRecent.clear() }
    fun setFindRecentOff(off: Boolean) = app.prefs.update { it.copy(findRecentOff = off) }

    /** OA-70: the pinned pages and settings, in the order chosen. */
    val pins get() = engines.pins.items
    fun togglePin(e: fr.lillite.partage.core.find.FindEntry) = background { engines.pins.toggle(e) }
    fun movePin(id: String, by: Int) = background { engines.pins.move(id, by) }

    /** OA-71: the pages and settings opened last, unless the user turned it off. */
    val recentPages get() = engines.recentPages.items
    fun addRecentPage(e: fr.lillite.partage.core.find.FindEntry) = background { if (!settings.value.openedPagesOff) engines.recentPages.pushFront(e) }
    fun clearRecentPages() = background { engines.recentPages.clear() }
    fun setOpenedPagesOff(off: Boolean) = app.prefs.update { it.copy(openedPagesOff = off) }

    /** OA-71: a settings page shown (in Réglages or in a network tab) becomes the first recent page. */
    fun pageShown(route: String) {
        val e = fr.lillite.partage.find.findPageEntry(route) ?: return
        // a setting just opened on this page is already the first recent line: the page does not take a second place
        val head = engines.recentPages.items.value.firstOrNull()?.id
        if (head != null && head.startsWith("set:" + e.id.removePrefix("route:") + ":")) return
        addRecentPage(e)
    }


    /**
     * The search tab [id] should have at least [count] results: the sources that have further pages
     * fetch them (Int.MAX_VALUE: everything, up to the per-search cap).
     */
    fun wantResults(id: Long, count: Int) { searchDemand[id]?.update { maxOf(it, count) } }

    /** RS-183: the sources of the search tab [id] are sent further than they went by themselves. */
    fun searchFurther(id: Long) { searchFurther[id]?.ask() }

    /** RS-194: ends what [searchFurther] started; the results found stay. */
    fun stopFurther(id: Long) { searchFurther[id]?.stop() }

    /** RS-196: taken by the searches started from now on. */
    fun setFurtherQueries(n: Int) = app.prefs.update { it.copy(furtherQueries = n.coerceIn(1, fr.lillite.partage.core.SearchFurther.QUERIES_MAX)) }

    fun closeSearchTab(id: Long) {
        searchJobs.remove(id)?.cancel()
        searchDemand.remove(id)
        searchFurther.remove(id)
        val tabs = _searchTabs.value
        val i = tabs.indexOfFirst { it.id == id }
        _searchTabs.value = tabs.filterNot { it.id == id }
        if (_currentSearch.value == id) _currentSearch.value = _searchTabs.value.getOrNull((i - 1).coerceAtLeast(0))?.id ?: 0L
    }

    fun cancelSearch() { searchJobs[_currentSearch.value]?.cancel() }

    // ---- Sites read through Cardigann definitions, and the app's verification page ----

    val siteCatalog get() = engines.sites
    val siteAccesses = fr.lillite.partage.search.SiteAccess.sites
    private val _verify = MutableStateFlow<String?>(null)
    /** Address shown in the verification page (Cloudflare, captcha, sign-in), or null. */
    val verify: StateFlow<String?> = _verify.asStateFlow()

    fun openVerification(url: String) {
        // LD-41: the app's page reaches the Internet only; an I2P site is never opened there
        if (fr.lillite.partage.search.I2pSites.isI2pUrl(url)) { _message.value = getApplication<Application>().getString(fr.lillite.partage.R.string.recherche_i2p_pas_de_page); return }
        feedChecks.stop()
        // DG-73: an address with a key is neither opened nor shown
        _verify.value = fr.lillite.partage.search.pageToOpen(url)
    }
    fun closeVerification() {
        _verify.value = null
        feedChecks.stop()
    }

    /** FX-28, FX-30: the checks the feeds of the Flux wait for, one site after the other. */
    val feedChecks = FeedChecks(app) { _message.value = it }

    fun verifyFeeds(checks: List<FeedCheck>) { _verify.value = feedChecks.start(checks) }

    /** FX-30: leaves this site for later and opens the next one. */
    fun skipVerification(check: FeedCheck) { if (feedChecks.step.value?.check == check) _verify.value = feedChecks.next() }

    /** The user passed the check: the site's cookies and the page's browser identity are kept, and the search runs again. */
    fun verificationDone(url: String, cookies: String?, userAgent: String) {
        if (feedChecks.step.value != null) {
            _verify.value = feedChecks.passed(url, cookies, userAgent)
            return
        }
        _verify.value = null
        // RS-218: the app never reads this site
        if (fr.lillite.partage.search.trackers.NativeTrackers.pageOnly(url)) return
        val host = fr.lillite.partage.search.siteOf(url) ?: return
        if (cookies.isNullOrBlank()) { _message.value = appText(R.string.zf_mvm_aucun_cookie_recu, host); return }
        fr.lillite.partage.search.SiteAccess.save(host, cookies, userAgent)
        _message.value = appText(R.string.zf_mvm_acces_enregistre, host)
        _searchTabs.value.firstOrNull { it.id == _currentSearch.value }?.let { search(it.query, false, it.emule, it.bittorrent, it.mode, it.i2p, work = it.work, fileLanguages = it.fileLanguages) }
    }

    fun forgetSiteAccess(host: String) = fr.lillite.partage.search.SiteAccess.forget(host)

    fun setSiteEnabled(id: String, on: Boolean) {
        engines.sites.setEnabled(id, on)
        if (on) app.io.launch {
            if (!runCatching { engines.sites.fetchNow(id) }.getOrDefault(false))
                _message.value = appText(R.string.zf_mvm_definition_indisponible_instant, id)
        }
    }

    /**
     * Several sites ticked or unticked at once (search › Sites). The definitions that are missing are
     * fetched one after the other (from GitHub, never from the sites themselves).
     */
    fun setSitesEnabled(ids: Collection<String>, on: Boolean) {
        engines.sites.setEnabledMany(ids, on)
        if (!on) return
        val missing = ids.filterNot { engines.sites.hasDefinition(it) }
        if (missing.isEmpty()) return
        app.io.launch {
            var failed = 0
            for (id in missing) if (!runCatching { engines.sites.fetchNow(id) }.getOrDefault(false)) failed++
            if (failed > 0) _message.value = appText(R.string.zf_mvm_definition_indisponible_instant2, failed)
        }
    }

    /** The public sources built into the app (APIs, RSS, DHT engines), ticked or unticked by name. */
    fun setPublicSourcesEnabled(names: Collection<String>, on: Boolean) =
        update { it.copy(disabledSources = if (on) it.disabledSources - names.toSet() else it.disabledSources + names) }

    /** The site whose settings are open (API key, passkey, sort…), from the list or a search chip. */
    private val _siteSettings = MutableStateFlow<String?>(null)
    val siteSettings: StateFlow<String?> = _siteSettings.asStateFlow()

    fun openSiteSettings(id: String) {
        _siteSettings.value = id
        // PF-C15: checking for the definition reads the disk, so never on the main thread (a tap)
        app.io.launch { if (engines.sites.definition(id) == null) engines.sites.fetchNow(id) }
    }
    fun closeSiteSettings() { _siteSettings.value = null }

    /** A key (sealed) or an ordinary setting; blank goes back to the definition's default. */
    fun setSiteSetting(id: String, key: String, value: String?, secret: Boolean) {
        if (secret) engines.sites.setSecret(id, key, value) else engines.sites.setConfig(id, key, value?.takeIf { it.isNotEmpty() })
    }

    fun refreshSites() {
        _message.value = appText(R.string.zf_mvm_mise_jour_sites)
        app.io.launch {
            _message.value = runCatching { engines.sites.refresh() }.fold({ appText(R.string.zf_mvm_sites_jour_definitions, it) }, { appText(R.string.zf_mvm_mise_jour_impossible, it.message) })
        }
    }

    /** Files often downloaded with this one (ED-23), asked to the eD2k servers, in a new tab. */
    fun relatedSearch(md4: String) =
        search(SearchQuery(fr.lillite.partage.ed2k.Ed2kEngine.relatedQuery(md4)), newTab = true, emule = true, bittorrent = false)

    fun saveSearch(tab: SearchTab) {
        engines.savedSearches.add(tab.query, tab.emule, tab.bittorrent, tab.snapshot?.hits?.map { it.key }.orEmpty())
        _message.value = appText(R.string.zf_mvm_recherche_enregistree_seras)
    }

    fun removeSavedSearch(id: Long) = engines.savedSearches.remove(id)
    fun setSavedAlert(id: Long, on: Boolean) = engines.savedSearches.setAlert(id, on)

    /** Opens a saved search in a new tab and forgets its "new" marks. */
    fun openSaved(id: Long) {
        val s = engines.savedSearches.list.value.firstOrNull { it.id == id } ?: return
        engines.savedSearches.opened(id)
        _goSearch.value++
        search(s.query(), newTab = true, emule = s.emule, bittorrent = s.bittorrent, mode = "all")
    }

    fun checkSavedNow() {
        app.io.launch {
            val n = runCatching { engines.checkSavedSearches(force = true) }.getOrElse { _message.value = appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)); return@launch }
            _message.value = if (n == 0) appText(R.string.zf_mvm_aucun_nouveau_resultat) else appText(R.string.zf_mvm_nouveau_resultat, n)
        }
    }

    /** Remembers the network selector and the eMule mode (ED-18). */
    fun setSearchNetworks(emule: Boolean, bittorrent: Boolean, mode: String) =
        app.prefs.update { it.copy(searchEmule = emule, searchBittorrent = bittorrent, emuleSearchMode = mode) }

    /** LD-41: the I2P chip of the network selector. */
    fun setSearchI2p(on: Boolean) = app.prefs.update { it.copy(searchI2p = on) }

    /** LD-41: the I2P router's HTTP proxy for « .i2p » sites (empty = automatic). */
    fun setI2pHttpProxy(value: String) = app.prefs.update { it.copy(i2pHttpProxy = value.trim()) }

    /** LD-41: whether a « .i2p » site can be reached now, and how many search sites are on I2P. */
    fun i2pSearchState(): Engines.I2pSearchState = app.engines.i2pSearchState()

    fun setBlockedWords(words: List<String>) = app.prefs.update { it.copy(blockedWords = words.map { w -> w.trim() }.filter { w -> w.isNotEmpty() }.distinct()) }
    fun setHideFakes(on: Boolean) = app.prefs.update { it.copy(hideFakes = on) }
    fun setLiveSearch(on: Boolean) = app.prefs.update { it.copy(liveSearch = on) }
    fun setCountSearchSources(on: Boolean) = app.prefs.update { it.copy(countSearchSources = on) }
    fun setCountSearchSourcesDht(on: Boolean) = app.prefs.update { it.copy(countSearchSourcesDht = on) }
    fun setShowOrigins(on: Boolean) = app.prefs.update { it.copy(showOrigins = on) }

    // ---- Lot R: sort, hide what is here, several at once, saved filters, a result's work, wishlist, series ----

    fun setSearchSort(sort: fr.lillite.partage.core.search.ResultSort) = app.prefs.update { it.copy(searchSort = sort.name) }
    fun setHideOwned(on: Boolean) = app.prefs.update { it.copy(hideOwned = on) }
    fun saveFilter(f: fr.lillite.partage.wishes.SavedFilter) = app.prefs.update { s ->
        s.copy(savedFilters = s.savedFilters.filterNot { it.name.equals(f.name, ignoreCase = true) } + f)
    }
    /** Forgets the files finished here (CF-38): « Supprimé depuis » is shown again only for those finished from now on. */
    fun clearDownloadLog() = background { engines.downloadLog.clear() }
    fun deleteFilter(name: String) = app.prefs.update { s -> s.copy(savedFilters = s.savedFilters.filterNot { it.name == name }) }

    /** Downloads every chosen result at once (CF-39): each its best link, without a dialog per file. */
    fun downloadAll(hits: List<MergedHit>) {
        if (hits.isEmpty()) return
        ensureRunning()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            var ok = 0
            val failed = ArrayList<String>()
            for (h in hits) runCatching { engines.downloadResult(h.best.link) }.onSuccess { ok++ }.onFailure { failed += h.title }
            _message.value = appText(R.string.zf_mvm_telechargement_ajoute2, ok) + if (failed.isNotEmpty()) appText(R.string.zf_mvm_echec3, failed.size) + failed.take(2).joinToString() else ""
        }
    }

    /** The card of the work a result is (CF-42): looking, found, or none. */
    sealed interface WorkLookup {
        data object Looking : WorkLookup
        data class Found(val work: fr.lillite.partage.core.Work) : WorkLookup
        data class None(val why: String) : WorkLookup
    }
    private val _workOfHit = MutableStateFlow<WorkLookup?>(null)
    val workOfHit: StateFlow<WorkLookup?> = _workOfHit.asStateFlow()
    private var workOfHitJob: kotlinx.coroutines.Job? = null

    fun lookUpWork(resultName: String) {
        workOfHitJob?.cancel()
        val wanted = fr.lillite.partage.core.search.WorkMatch.wanted(resultName)
            ?: run { _workOfHit.value = WorkLookup.None(appText(R.string.zf_mvm_nom_fichier_dit)); return }
        _workOfHit.value = WorkLookup.Looking
        workOfHitJob = viewModelScope.launch {
            val (dbs, bridge) = engines.mediaDbs()
            if (dbs.isEmpty()) { _workOfHit.value = WorkLookup.None(appText(R.string.zf_mvm_aucune_base_medias)); return@launch }
            val ms = if (bridge) engines.mediaSearch else fr.lillite.partage.search.media.MediaSearch(null)
            var last: fr.lillite.partage.search.media.WorkResults? = null
            kotlinx.coroutines.withTimeoutOrNull(25_000) {
                ms.search(wanted.title, dbs).collect { r ->
                    last = r
                    fr.lillite.partage.core.search.WorkMatch.best(wanted, r.works)?.let { _workOfHit.value = WorkLookup.Found(it) }
                }
            }
            if (_workOfHit.value !is WorkLookup.Found) {
                _workOfHit.value = WorkLookup.None(
                    if (last?.works.isNullOrEmpty()) appText(R.string.zf_mvm_bases_medias_ont, wanted.title)
                    else appText(R.string.zf_mvm_aucune_fiche_correspond, wanted.title) + (wanted.year?.let { " ($it)" } ?: "") + ".",
                )
            }
        }
    }
    fun closeWorkLookup() { workOfHitJob?.cancel(); _workOfHit.value = null }

    val wishes get() = engines.wishes.wishes
    val followedShows get() = engines.wishes.shows
    fun addWish(text: String, category: fr.lillite.partage.core.Category, c: fr.lillite.partage.wishes.WishCriteria) {
        if (text.isBlank()) return
        background { engines.wishes.addWish(text, category, c) }
        _message.value = appText(R.string.zf_mvm_ajoute_liste_souhaits, settings.value.wishHours)
        ensureRunning()
    }
    fun removeWish(id: Long) = background { engines.wishes.changeWishes { l -> l.filterNot { it.id == id } } }
    fun setWishEnabled(id: Long, on: Boolean) = background { engines.wishes.changeWishes { l -> l.map { if (it.id == id) it.copy(enabled = on) else it } } }
    /** Searched again from now on (after the file taken turned out wrong, say). */
    fun wishAgain(id: Long) = background { engines.wishes.changeWishes { l -> l.map { if (it.id == id) it.copy(gotTitle = null, gotAt = 0, lastCheck = 0) else it } } }
    fun follow(tvmaze: Int, name: String, c: fr.lillite.partage.wishes.WishCriteria, pastToo: Boolean) {
        background { engines.wishes.follow(tvmaze, name, c, pastToo) }
        _message.value = appText(R.string.zf_mvm_serie_suivie_chaque)
        ensureRunning()
    }
    fun unfollow(tvmaze: Int) = background { engines.wishes.changeShows { l -> l.filterNot { it.tvmaze == tvmaze } } }
    fun setFollowEnabled(tvmaze: Int, on: Boolean) = background { engines.wishes.changeShows { l -> l.map { if (it.tvmaze == tvmaze) it.copy(enabled = on) else it } } }
    fun setWishHours(h: Int) = app.prefs.update { it.copy(wishHours = h.coerceIn(1, 168)) }
    fun checkWishesNow() {
        ensureRunning()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _message.value = runCatching { engines.checkWishes(force = true) }
                .fold({
                    when {
                        it == null -> appText(R.string.zf_mvm_verification_deja_cours)
                        it.isEmpty() -> appText(R.string.zf_mvm_rien_nouveau_instant)
                        else -> appText(R.string.zf_mvm_telecharge) + it.joinToString()
                    }
                }, { appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) })
        }
    }

    /** Series of TVmaze for « Suivre une série »: name, year, number. */
    suspend fun findShows(name: String): List<fr.lillite.partage.core.Work> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching { fr.lillite.partage.search.media.TvMazeDb().search(name) }.getOrDefault(emptyList()).filter { it.ids.tvmaze != null }
    }
    // ---- Works search (media databases) ----

    private val _works = MutableStateFlow<fr.lillite.partage.search.media.WorkResults?>(null)
    val works: StateFlow<fr.lillite.partage.search.media.WorkResults?> = _works.asStateFlow()
    private var worksJob: kotlinx.coroutines.Job? = null
    val mediaKeys get() = engines.mediaKeys.keys

    /** Asks every database the user has on, for [text], and shows the cards as answers come. */
    fun searchWorks(text: String, kind: fr.lillite.partage.core.WorkKind? = null) {
        if (text.isBlank()) return
        fr.lillite.partage.core.PastSearch(text, fr.lillite.partage.core.SearchKind.WORKS).let { p -> background { engines.searchHistory.add(p) } }
        worksJob?.cancel()
        _works.value = fr.lillite.partage.search.media.WorkResults(emptyList(), emptyList(), emptySet(), emptyMap())
        worksJob = viewModelScope.launch {
            // IMDb's files, when due: fetched beside the search, never in its way (200 Mo)
            if (app.link.value == Link.WIFI && settings.value.imdbFiles && engines.imdbFiles.needsRefresh()) refreshImdbFiles(force = false)
            // OE-25, OE-36: the other files of the works search, the same way (Wi-Fi only, beside the search)
            if (app.link.value == Link.WIFI && (settings.value.animeOffline || settings.value.imdbAkas)) refreshMediaFiles(force = false)
            val (dbs, bridge) = engines.mediaDbs()
            val ms = if (bridge) engines.mediaSearch else fr.lillite.partage.search.media.MediaSearch(null)
            if (dbs.isEmpty()) { _works.value = fr.lillite.partage.search.media.WorkResults(emptyList(), emptyList(), emptySet(), emptyMap()); return@launch }
            ms.search(text.trim(), dbs, kind).collect { _works.value = it }
        }
    }

    fun clearWorks() { worksJob?.cancel(); _works.value = null }

    /** The file search for a work: its titles and numbers go to every network, in a new tab. */
    fun searchFilesFor(work: fr.lillite.partage.core.Work, title: String = work.title, season: Int = 0, episode: Int = 0) {
        val text = buildString {
            append(title)
            if (season > 0) append(" S%02d".format(season))
            if (season > 0 && episode > 0) append("E%02d".format(episode))
        }
        search(work.query(text, season, episode).copy(exact = currentExact(forWork = true)), newTab = true, work = work)
    }

    // ---- Every title of a work, searched together (OE-16, OE-26) ----

    private val _workTitles = MutableStateFlow<fr.lillite.partage.search.media.TitleCollection?>(null)
    /** The titles gathered for the card on screen, as the databases answer. */
    val workTitles: StateFlow<fr.lillite.partage.search.media.TitleCollection?> = _workTitles.asStateFlow()
    private var workTitlesJob: kotlinx.coroutines.Job? = null
    private var workTitlesFor: fr.lillite.partage.core.Work? = null

    /** Starts gathering every title of [work] (the card was opened): in the background, nothing waits on it. */
    fun startWorkTitles(work: fr.lillite.partage.core.Work) {
        if (workTitlesFor == work && workTitlesJob?.isActive == true) return
        workTitlesJob?.cancel()
        workTitlesFor = work
        _workTitles.value = null
        workTitlesJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            engines.workTitles.collect(work, engines.titleSources()).collect { _workTitles.value = it }
        }
    }

    fun stopWorkTitles() { workTitlesJob?.cancel(); workTitlesJob = null; workTitlesFor = null; _workTitles.value = null }

    /** The titles proposed for [work] (OE-14): all of them, up to the most a search can take (30). */
    fun titleChoices(work: fr.lillite.partage.core.Work, titles: fr.lillite.partage.search.media.TitleCollection?): List<String> =
        titleLanguages(work, titles).map { it.text }

    /**
     * The same titles with their language (OE-46): those of the languages of the setting first
     * (OE-49), the chosen one still on top.
     */
    fun titleLanguages(work: fr.lillite.partage.core.Work, titles: fr.lillite.partage.search.media.TitleCollection?): List<fr.lillite.partage.core.TitleChoice> =
        TitleVariants.withLanguages(work.title, work.originalTitle, titles?.titles ?: work.knownTitles(),
            java.util.Locale.getDefault().language.ifEmpty { "fr" }, MAX_WORK_TITLES, work.originalLanguage, settings.value.workLanguages,
        )

    /**
     * The titles ticked when the user has not touched them: the chosen one alone for an exact search
     * (OE-59); otherwise those of the languages of the setting (OE-49), the chosen one alone when none
     * is in them (OE-48), or the first ones of the setting when it names no language (as before).
     */
    fun defaultTitles(choices: List<fr.lillite.partage.core.TitleChoice>, exact: Boolean): List<String> =
        fr.lillite.partage.core.TitleLanguages.defaultTitles(
            choices, exact, settings.value.workTitles.coerceIn(1, MAX_WORK_TITLES), settings.value.workLanguages,
        )

    /** OE-49: the languages ticked by default on a work's card, in order (empty: every language). */
    fun setWorkLanguages(keys: List<String>) = app.prefs.update { it.copy(workLanguages = keys.distinct()) }

    /**
     * « Chercher les fichiers » with every title (OE-26): the titles the user kept ([chosen]), or, when
     * they did not touch them, the first ones of the setting; when the titles are still coming in, at
     * most 3 s more for them.
     */
    fun searchFilesForAll(
        work: fr.lillite.partage.core.Work,
        chosen: List<String>?,
        season: Int = 0,
        episode: Int = 0,
        exact: fr.lillite.partage.core.ExactSearch? = currentExact(forWork = true),
        fileLanguages: Set<String> = emptySet(),
        filesInTitleLanguages: Boolean = false,
    ) {
        viewModelScope.launch {
            val titles = if (chosen != null) chosen else {
                if (workTitlesFor == work && _workTitles.value?.done != true)
                    kotlinx.coroutines.withTimeoutOrNull(TITLES_WAIT_MS) { _workTitles.first { it?.done == true } }
                defaultTitles(titleLanguages(work, _workTitles.value.takeIf { workTitlesFor == work }), exact != null)
            }
            fun withEpisode(t: String) = buildString {
                append(t)
                if (season > 0) append(" S%02d".format(season))
                if (season > 0 && episode > 0) append("E%02d".format(episode))
            }
            // OE-51: the languages of the titles really searched (the defaults may change while the titles come in)
            val langs = if (!filesInTitleLanguages) fileLanguages else {
                val all = titleLanguages(work, _workTitles.value.takeIf { workTitlesFor == work })
                fr.lillite.partage.ui.tickedLanguages(all, titles.toSet()).toSet()
            }
            val main = titles.firstOrNull() ?: work.title
            search(
                work.query(withEpisode(main), season, episode, titles.drop(1).map(::withEpisode)).copy(exact = exact), newTab = true,
                work = work, fileLanguages = langs,
            )
        }
    }

    fun setWorkTitles(n: Int) = app.prefs.update { it.copy(workTitles = n.coerceIn(1, MAX_WORK_TITLES)) }
    fun setCarefulTitles(n: Int) = app.prefs.update { it.copy(carefulTitles = n.coerceIn(1, fr.lillite.partage.core.SearchSource.CAREFUL_TITLES_MAX)) }

    fun setImdbAkas(on: Boolean) {
        app.prefs.update { it.copy(imdbAkas = on) }
        if (!on) viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { engines.imdbAkas.delete() } else refreshMediaFiles(force = false)
    }

    fun setAnimeOffline(on: Boolean) {
        app.prefs.update { it.copy(animeOffline = on) }
        if (!on) viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { engines.animeOffline.delete() } else refreshMediaFiles(force = false)
    }

    private val _mediaFilesState = MutableStateFlow("")
    /** Where the anime database and IMDb's titles stand (OE-25, OE-36). */
    val mediaFilesState: StateFlow<String> = _mediaFilesState.asStateFlow()

    /** Fetches the anime database and IMDb's titles now, on Wi-Fi only, when their option is on. */
    fun refreshMediaFiles(force: Boolean = true) {
        if (app.link.value != Link.WIFI) { _mediaFilesState.value = appText(R.string.zf_mvm_attente_ces_fichiers); return }
        _mediaFilesState.value = appText(R.string.zf_mvm_telechargement_cours)
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            engines.refreshMediaFiles(onWifi = true, force = force)
            val df = java.text.DateFormat.getDateInstance()
            _mediaFilesState.value = listOfNotNull(
                engines.animeOffline.takeIf { settings.value.animeOffline }?.let {
                    if (it.ready) appText(R.string.zf_mvm_base_animes_jour) + df.format(java.util.Date(it.updatedAt)) + "."
                    else appText(R.string.zf_mvm_base_animes_encore)
                },
                engines.imdbAkas.takeIf { settings.value.imdbAkas }?.let {
                    if (!settings.value.imdbFiles || !engines.imdbFiles.ready) appText(R.string.zf_mvm_titres_imdb_active)
                    else if (it.ready) appText(R.string.zf_mvm_titres_imdb_jour) + df.format(java.util.Date(it.updatedAt)) + "." else appText(R.string.zf_mvm_titres_imdb_encore)
                },
            ).joinToString(" ")
        }
    }

    fun setMediaDb(id: String, on: Boolean) = app.prefs.update { it.copy(mediaDbsOff = if (on) it.mediaDbsOff - id else it.mediaDbsOff + id) }
    fun setMediaKey(key: String, value: String?) = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { engines.mediaKeys.set(key, value) }
    fun setImdbFiles(on: Boolean) {
        app.prefs.update { it.copy(imdbFiles = on) }
        if (!on) viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { engines.imdbFiles.delete() }
        else refreshImdbFiles(force = false)
    }

    private val _imdbState = MutableStateFlow("")
    val imdbState: StateFlow<String> = _imdbState.asStateFlow()

    /** Fetches IMDb's files now, on Wi-Fi only. */
    fun refreshImdbFiles(force: Boolean = true) {
        if (app.link.value != Link.WIFI) { _imdbState.value = appText(R.string.zf_mvm_attente_fichiers_imdb); return }
        _imdbState.value = appText(R.string.zf_mvm_telechargement_fichiers_imdb)
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = engines.refreshImdbFiles(onWifi = true, force = force)
            _imdbState.value = if (engines.imdbFiles.ready) appText(R.string.zf_mvm_fichiers_imdb_jour) + java.text.DateFormat.getDateInstance().format(java.util.Date(engines.imdbFiles.updatedAt)) + "."
                else if (!ok) appText(R.string.zf_mvm_echec_telechargement_nouvel) else ""
        }
    }

    private val _aniDbIds = MutableStateFlow<Map<String, String>>(emptyMap())
    /** What AniDB said about files the user asked about (ed2k hash → text). */
    val aniDbIds: StateFlow<Map<String, String>> = _aniDbIds.asStateFlow()
    val hasAniDbAccount get() = engines.mediaKeys["anidbudp.user"] != null && engines.mediaKeys["anidbudp.password"] != null

    /** Asks AniDB which anime, episode and group a file is (one request, kept for good). */
    fun identifyOnAniDb(ed2k: String, size: Long) {
        val a = engines.aniDbUdp() ?: run { _aniDbIds.update { it + (ed2k to appText(R.string.zf_mvm_entre_ton_compte)) }; return }
        _aniDbIds.update { it + (ed2k to appText(R.string.zf_mvm_question_posee_anidb)) }
        viewModelScope.launch {
            val text = runCatching { a.identify(ed2k, size) }.fold({ r ->
                when (r) {
                    is fr.lillite.partage.search.media.AniDbUdp.Result.Found -> with(r.file) {
                        listOfNotNull(englishTitle ?: animeTitle, appText(R.string.zf_mvm_episode, episode), episodeTitle, group?.let { appText(R.string.zf_mvm_groupe, it) }).joinToString(" · ")
                    }
                    fr.lillite.partage.search.media.AniDbUdp.Result.Unknown -> appText(R.string.zf_mvm_anidb_connait_fichier)
                    is fr.lillite.partage.search.media.AniDbUdp.Result.Several -> appText(R.string.zf_mvm_anidb_connait_plusieurs)
                }
            }, { it.message ?: appText(R.string.zf_mvm_anidb_erreur) })
            _aniDbIds.update { it + (ed2k to text) }
        }
    }

    fun setSavedSearchHours(h: Int) = app.prefs.update { it.copy(savedSearchHours = h.coerceIn(1, 168)) }

    // ---- Fake list (ED-22) ----

    fun markFake(hit: MergedHit) {
        val e = hit.links.firstNotNullOfOrNull { it.id as? fr.lillite.partage.core.ContentId.Ed2kHash } ?: run {
            _message.value = appText(R.string.zf_mvm_seuls_fichiers_emule); return
        }
        background { engines.ed2k.fakes.add(e.hex, hit.size, hit.title) }
        _message.value = appText(R.string.zf_mvm_marque_comme_faux, hit.title)
    }

    fun fakeList(): List<fr.lillite.partage.ed2k.FakeList.Entry> = engines.ed2k.fakes.list()
    fun removeFake(md4: String) = background { engines.ed2k.fakes.remove(md4) }

    fun importFakes(uri: android.net.Uri) {
        app.io.launch {
            _message.value = runCatching {
                val bytes = app.contentResolver.openInputStream(uri)!!.use { it.readUpTo(8 shl 20) }
                appText(R.string.zf_mvm_faux_ajoutes, engines.ed2k.fakes.import(String(bytes, Charsets.UTF_8)))
            }.getOrElse { appText(R.string.zf_mvm_fichier_refuse2) + (it.message ?: appText(R.string.zf_mvm_erreur)) }
        }
    }

    fun download(hit: MergedHit) {
        // The local DHT index and the Partage P2P directory are told apart from ordinary search sources.
        val from = hit.best.origin
        val origin = when {
            from == fr.lillite.partage.bittorrent.DhtIndexSource.NAME -> fr.lillite.partage.bittorrent.TorrentOrigin.DHT
            "Partage P2P" in from -> fr.lillite.partage.bittorrent.TorrentOrigin.DIRECTORY
            else -> fr.lillite.partage.bittorrent.TorrentOrigin.SEARCH
        }
        // RS-88: the trackers, peers, web seeds and eD2k sources of the result's other copies come along.
        val link = runCatching { fr.lillite.partage.core.search.CopyLinks.merge(hit.best, hit.links, engines::isPublicCopy) }.getOrDefault(hit.best.link)
        openAddLink(link, hit.title, origin, from)
    }

    private fun siteOrigin(o: fr.lillite.partage.bittorrent.TorrentOrigin) =
        if (o == fr.lillite.partage.bittorrent.TorrentOrigin.LINK) fr.lillite.partage.bittorrent.TorrentOrigin.SITE else o

    private fun hostOf(link: String): String = runCatching { java.net.URI(link.trim()).host.orEmpty().removePrefix("www.") }.getOrDefault("")

    // ---- BitTorrent history ----

    /** Every torrent ever added, most recent first (kept after removal). */
    val btHistory get() = engines.torrent.history.entries

    fun btHistoryRemove(id: String) = background { engines.torrent.history.remove(id) }
    fun btHistoryClear() = background { engines.torrent.history.clear() }

    /** Adds a torrent of the history again, with its kept .torrent when there is one. */
    fun btHistoryAddAgain(id: String) {
        // like every other add: the transfer service keeps the engines alive in the background
        ensureRunning()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _message.value = runCatching {
                if (!engines.started) engines.start()
                engines.torrent.addFromHistory(id)
            }.fold(
                { if (it.duplicate) appText(R.string.zf_mvm_deja_present_transferts) else appText(R.string.zf_mvm_ajoute_nouveau_depuis) },
                { appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) },
            )
        }
    }

    /** A short note at the bottom of the screen. */
    fun say(text: String) { _message.value = text }

    fun download(link: String, label: String? = null) {
        ensureRunning()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _message.value = runCatching { engines.download(link) }
                .fold({ appText(R.string.zf_mvm_ajoute) + (label ?: appText(R.string.zf_mvm_telechargement)) }, { appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) })
        }
    }

    fun addTorrentFile(bytes: ByteArray) {
        ensureRunning()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _message.value = runCatching { engines.addTorrentFile(bytes) }
                .fold({ appText(R.string.zf_mvm_torrent_ajoute) }, { appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) })
        }
    }

    // Engine actions wait on the session lock (held while starting or stopping): never on the main thread.
    fun pause(t: TransferInfo) { background { engines.engineFor(t).pause(t.id) } }
    fun resume(t: TransferInfo) { background { engines.engineFor(t).resume(t.id) } }
    fun remove(t: TransferInfo, deleteFiles: Boolean) { background { engines.engineFor(t).remove(t.id, deleteFiles) } }

    // ---- Kad (eMule step 5) ----

    private val _kad = MutableStateFlow<fr.lillite.partage.ed2k.KadDetails?>(null)
    /** Kad screen data; refreshed by [refreshKad] while the screen is shown. */
    val kadDetails: StateFlow<fr.lillite.partage.ed2k.KadDetails?> = _kad.asStateFlow()

    fun refreshKad() {
        app.io.launch { _kad.value = runCatching { engines.ed2k.kadDetails() }.getOrNull() }
    }

    /**
     * Manual bootstrap: "IP:port" of a Kad contact, an ed2k://|nodeslist|…|/ link, or the
     * address of a nodes.dat.
     */
    fun kadBootstrap(text: String) {
        val t = text.trim()
        app.io.launch {
            _message.value = runCatching {
                when {
                    t.startsWith("ed2k://", true) -> engines.download(t).let { appText(R.string.zf_mvm_ajoute2, it) }
                    t.startsWith("http://", true) || t.startsWith("https://", true) ->
                        appText(R.string.zf_mvm_nodes_dat_importe, engines.ed2k.kadImportNodesFrom(t))
                    else -> {
                        val host = t.substringBeforeLast(':', "").trim('[', ']')
                        val port = t.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 }
                        require(host.isNotBlank() && port != null) { appText(R.string.zf_mvm_ecris_port_lien) }
                        check(engines.ed2k.state.value.kad != null) { appText(R.string.zf_mvm_kad_demarre) }
                        check(engines.ed2k.kadBootstrap(host, port)) { appText(R.string.zf_mvm_contact_injoignable) }
                        appText(R.string.zf_mvm_kad_contact_interroge, host, port)
                    }
                }
            }.getOrElse { appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) }
        }
    }

    fun importNodes(uri: android.net.Uri) {
        app.io.launch {
            _message.value = runCatching {
                val bytes = app.contentResolver.openInputStream(uri)!!.use { it.readUpTo(1 shl 20) }
                appText(R.string.zf_mvm_nodes_dat_importe, engines.ed2k.kadImportNodes(bytes))
            }.getOrElse { appText(R.string.zf_mvm_fichier_refuse2) + (it.message ?: appText(R.string.zf_mvm_erreur)) }
        }
    }

    /** RS-30: where an import of a public data set is (null when none runs). */
    private val _indexImport = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val indexImport: kotlinx.coroutines.flow.StateFlow<String?> = _indexImport

    /** RS-30, RS-94: imports a data set the user picked (every format of DataSetFormats and IndexImport, archives included). */
    fun importIndex(uri: android.net.Uri) = runIndexImport(done = ::importDone, inForeground = true) { _ ->
        // RS-97: the file's own name is the list's name
        val name = pickedName(uri)
        toldInHistory(name) { importList(uri, name) }
    }

    /** RS-97, RS-99: the import of the list [name] picked at [uri], read in place or copied. */
    private fun importList(uri: android.net.Uri, name: String): Int {
        val size = pickedLong(uri, android.provider.OpenableColumns.SIZE, -1L)
        // RS-99: the same file picked again after a cut resumes where it was
        val head = runCatching { app.contentResolver.openInputStream(uri)!!.use { it.readUpTo(1 shl 16) } }.getOrDefault(ByteArray(0))
        val modified = pickedLong(uri, android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED, 0L)
        val key = fr.lillite.partage.core.index.ImportResume.keyOf(name, size, modified, head)
        val space = importSpace()
        importBaseInPlace(uri, head, name, size, key, space)?.let { return it }
        return app.contentResolver.openInputStream(uri)!!.use { raw ->
            val counted = fr.lillite.partage.core.index.CountingInputStream(raw)
            val clock = fr.lillite.partage.core.index.ImportClock(size)
            engines.torrent.importDataSet(
                counted, java.io.File(app.cacheDir, "import-index.db"), { read -> importProgress(read, counted.count, size, space, clock) },
                origin = name, resumeKey = key, space = space, pause = importPause(clock),
            )
        }
    }

    /** RS-97: the file's own name, the list's name. */
    private fun pickedName(uri: android.net.Uri): String = runCatching {
        app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')?.takeIf { it.isNotBlank() } ?: "import"

    /** RS-99: a number the system tells of a picked file (its size, its date), [none] when it does not. */
    private fun pickedLong(uri: android.net.Uri, column: String, none: Long): Long = runCatching {
        app.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else none }
    }.getOrNull() ?: none

    /**
     * RS-99: a SQLite base is read where it is when the system lends its file (no copy in the
     * cache). Null for another file, or when SQLite cannot open it there (the reason is written to
     * the journal): it is then copied, after its room is checked. Once open in place, an error is
     * the import's own, told as such.
     */
    private fun importBaseInPlace(uri: android.net.Uri, head: ByteArray, name: String, size: Long, key: String?, space: fr.lillite.partage.core.index.ImportSpace): Int? {
        if (!String(head, Charsets.ISO_8859_1).startsWith("SQLite format 3")) return null
        val pfd = runCatching { app.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        pfd?.use {
            val lent = java.io.File("/proc/self/fd/${it.fd}")
            val torrents = fr.lillite.partage.core.index.ImportBase.torrentsIn(lent)
            if (torrents != null) {
                // RS-99: the count is exact before the start, and so is the room it takes (what an earlier cut wrote aside)
                val rest = (torrents - engines.torrent.importResumeAt(key, name)).coerceAtLeast(0)
                val bytes = rest * fr.lillite.partage.core.index.ImportSpace.BYTES_PER_TORRENT
                val told = if (space.short(bytes)) appText(R.string.zf_mvm_import_estimation_trop, rest, bytesText(bytes), bytesText(space.floor))
                else appText(R.string.zf_mvm_import_estimation, rest, bytesText(bytes))
                val clock = fr.lillite.partage.core.index.ImportClock(torrents)
                return engines.torrent.importBaseInPlace(lent, { read -> importRowsProgress(read, torrents, told, clock) }, name, key, space, importPause(clock))
            }
        }
        fr.lillite.partage.core.Journal.w("Index", "Base SQLite non lue sur place (fichier non prêté ou chemin refusé par le système, base en mode WAL, ou sans table de torrents) : copiée avant d'être lue")
        if (size > 0 && space.short(size)) error(appText(R.string.zf_mvm_import_place_copie, bytesText(size), bytesText(space.floor)))
        return null
    }

    /** RS-99: where an import of a base read in place is, in rows of the [total] it holds. */
    private fun importRowsProgress(read: Int, total: Long, estimate: String, clock: fr.lillite.partage.core.index.ImportClock) {
        val percent = if (total > 0) (read * 100L / total).toInt().coerceIn(0, 100) else 0
        _indexImport.value = appText(R.string.zf_mvm_import_cours_lignes, read, total, percent) + timeLeft(clock, read.toLong()) + "\n" + estimate
    }

    /** RS-99: « environ 1:23:45 restantes », once the pace is known. */
    private fun timeLeft(clock: fr.lillite.partage.core.index.ImportClock, done: Long): String =
        clock.left(done)?.let { " · " + appText(R.string.zf_mvm_import_reste, android.text.format.DateUtils.formatElapsedTime(it / 1000)) }.orEmpty()

    /**
     * RS-99: the import waits, between two chunks written, while the user's battery rule holds the
     * transfers (« seulement en charge », or below the « pause batterie faible » level, not charging);
     * its time left does not count the wait.
     */
    private fun importPause(clock: fr.lillite.partage.core.index.ImportClock?, stopped: () -> Boolean = { false }) = fr.lillite.partage.bittorrent.ImportPause(
        blocked = {
            val prefs = app.prefs.settings.value
            val bm = app.getSystemService(android.os.BatteryManager::class.java)
            val percent = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
            when {
                // « Démarrer quand même » of the transfers, or « Importer quand même » of this import
                importAnyway || app.engines.holdOverridden || bm.isCharging -> null
                prefs.chargingOnly -> appText(R.string.zf_mvm_import_pause_chargeur)
                prefs.lowBatteryPercent > 0 && percent in 0 until prefs.lowBatteryPercent -> appText(R.string.zf_mvm_import_pause_batterie, percent, prefs.lowBatteryPercent)
                else -> null
            }
        },
        onPaused = { why ->
            clock?.pause()
            _importPaused.value = true
            _indexImport.value = why
        },
        onResumed = {
            clock?.resume()
            _importPaused.value = false
            _indexImport.value = appText(R.string.zf_mvm_import_repart)
        },
        stopped = stopped,
    )

    /** RS-99: « Importer quand même »: the import paused by the battery rule goes on (for this import only). */
    @Volatile private var importAnyway = false

    private val _importPaused = MutableStateFlow(false)

    /** RS-99: the import waits for the battery rule (the « Importer quand même » button shows). */
    val importPaused: StateFlow<Boolean> = _importPaused.asStateFlow()

    fun importAnywayNow() {
        importAnyway = true
    }

    private fun bytesText(bytes: Long): String = android.text.format.Formatter.formatFileSize(app, bytes)

    /**
     * RS-99: where an import is, in lines and in bytes of the file; once 10 000 lines are read, what
     * the whole import should take, and whether the free space is enough.
     */
    private fun importProgress(read: Int, readBytes: Long, total: Long, space: fr.lillite.partage.core.index.ImportSpace?, clock: fr.lillite.partage.core.index.ImportClock? = null) {
        if (readBytes < 0 || total <= 0) {
            _indexImport.value = appText(R.string.zf_mvm_import_cours_torrents, read)
            return
        }
        val percent = (readBytes * 100 / total).toInt().coerceIn(0, 100)
        val now = appText(R.string.zf_mvm_import_cours_octets, read, bytesText(readBytes), bytesText(total), percent) + (clock?.let { timeLeft(it, readBytes) }.orEmpty())
        val estimate = space?.estimate(read.toLong(), readBytes, total)
        _indexImport.value = when {
            estimate == null -> now
            estimate.fits -> now + "\n" + appText(R.string.zf_mvm_import_estimation, estimate.torrents, bytesText(estimate.bytes))
            else -> now + "\n" + appText(R.string.zf_mvm_import_estimation_trop, estimate.torrents, bytesText(estimate.bytes), bytesText(space.floor))
        }
    }

    /** RS-94: the end of an import, with what was left aside when anything was. */
    private fun importDone(added: Int): String {
        val total = appText(R.string.zf_mvm_import_termine_torrents, added)
        val r = engines.torrent.lastImport ?: return total
        // RS-114: the v2 hashes alone are kept now, counted apart
        val v2 = if (r.v2Only > 0) appText(R.string.zf_mvm_import_dont_v2, total, r.v2Only) else total
        // RS-99: resumed after a cut, said with the lines passed over
        val done = if (r.resumedAt > 0) appText(R.string.zf_mvm_import_repris, v2, r.resumedAt) else v2
        val aside = if (r.privates + r.unreadable + r.unknownFiles == 0) done
        else appText(R.string.zf_mvm_import_laisses_cote, done, r.privates, r.unreadable, r.unknownFiles)
        // RS-99: stopped short of the free space floor, and how to go on
        return if (r.stoppedForSpace) appText(R.string.zf_mvm_import_arrete_place, aside, bytesText(importSpace().floor)) else aside
    }

    /** RS-99, RS-111: the room an import leaves, as the user set it on the « Listes importées » screen. */
    private fun importSpace(): fr.lillite.partage.core.index.ImportSpace {
        val s = app.prefs.settings.value
        return engines.torrent.defaultImportSpace(s.importMinFreeGb.coerceIn(1, IMPORT_MIN_FREE_GB_MAX).toLong() shl 30, s.importFreePercent.coerceIn(0, IMPORT_PERCENT_MAX))
    }

    /** RS-111: the lists imported, with their torrents and pastilles (read on the IO threads). */
    suspend fun importedLists(): List<fr.lillite.partage.core.index.ListOrigin> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engines.torrent.dhtIndex.origins() }

    /** RS-111: the imports of lists, newest first, with their errors. */
    suspend fun importHistory(): List<fr.lillite.partage.core.index.ImportHistory.Entry> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engines.torrent.importHistory() }

    /** RS-97, RS-111: forgets the list [name] (what another list or the DHT gave stays), told when done. */
    fun removeList(name: String) = runIndexImport(
        running = appText(R.string.listes_retrait_cours, name),
        done = { app.resources.getQuantityString(R.plurals.listes_retire, it, name, it) },
    ) { _ ->
        val removed = engines.torrent.dhtIndex.removeOriginOrFail(name)
        // RS-101: its harvest starts again from the beginning (else only the new items would come back)
        if (name == fr.lillite.partage.core.index.ArchiveHarvest.ORIGIN) engines.torrent.forgetArchiveHarvest()
        // RS-102: the same for the user's own instance
        engines.torrent.forgetInstance(name)
        removed
    }

    /** RS-103: the pace at which the lists imported once are looked at again (days, 0 = never). */
    fun setListUpdateDays(days: Int) {
        update { it.copy(listUpdateDays = days.coerceIn(0, LIST_UPDATE_DAYS_MAX)) }
        ListUpdateJob.schedule(app, days.coerceIn(0, LIST_UPDATE_DAYS_MAX), ListUpdateJob.harvests(app))
    }

    /** RS-101: Internet Archive harvested every day on Wi-Fi and charging, or not. */
    fun setArchiveHarvest(on: Boolean) {
        update { it.copy(archiveHarvest = on) }
        ListUpdateJob.schedule(app, settings.value.listUpdateDays, ListUpdateJob.harvests(app))
    }

    /** RS-101: a collection harvested, or no longer (only valid identifiers; never fewer than one). */
    fun toggleArchiveCollection(name: String) {
        val c = name.trim()
        if (!fr.lillite.partage.core.index.ArchiveHarvest.validCollection(c)) {
            _message.value = appText(R.string.ia_collection_invalide, c)
            return
        }
        update { s ->
            val now = if (c in s.archiveCollections) s.archiveCollections - c else s.archiveCollections + c
            s.copy(archiveCollections = now.ifEmpty { s.archiveCollections })
        }
    }

    /** RS-102: the user's own instance (bitmagnet, magneticow), and whether a password is kept (never the password itself). */
    val instance: StateFlow<InstanceStore.Saved?> by lazy { app.instances.saved.also { viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { app.instances.load() } } }

    /** RS-102: sets the instance (its password sealed; null keeps the one kept); an invalid address or a password in clear is told. */
    fun saveInstance(kind: fr.lillite.partage.core.index.InstanceHarvest.Kind, url: String, user: String, password: String?) {
        val i = fr.lillite.partage.core.index.InstanceHarvest.Instance(kind, url.trim(), user.trim())
        if (!i.valid()) {
            _message.value = appText(R.string.instance_adresse_invalide)
            return
        }
        if (!fr.lillite.partage.core.index.HomeNetwork.passwordSafe(i.base, password.orEmpty())) {
            _message.value = appText(R.string.instance_mot_de_passe_en_clair)
            return
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val before = app.instances.load()?.instance
            runCatching { app.instances.save(i, password) }
                .onSuccess {
                    // another instance, or another kind: its import starts from the beginning
                    if (before != null && before.key != i.copy(url = i.base).key) engines.torrent.forgetInstance(before.origin)
                    val saved = app.instances.saved.value
                    _message.value = appText(if (saved?.hasPassword == true) R.string.instance_enregistree else R.string.instance_enregistree_sans)
                    ListUpdateJob.schedule(app, settings.value.listUpdateDays, ListUpdateJob.harvests(app))
                }
                .onFailure { _message.value = appText(R.string.zf_mvm_import_impossible, it.message ?: appText(R.string.zf_mvm_erreur)) }
        }
    }

    /** RS-102: forgets the instance (its torrents stay in the index, under its list; set again, it is read whole). */
    fun removeInstance() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            app.instances.load()?.instance?.let { engines.torrent.forgetInstance(it.origin) }
            app.instances.remove()
            ListUpdateJob.schedule(app, settings.value.listUpdateDays, ListUpdateJob.harvests(app))
        }
    }

    fun setInstanceDaily(on: Boolean) {
        update { it.copy(instanceDaily = on) }
        ListUpdateJob.schedule(app, settings.value.listUpdateDays, ListUpdateJob.harvests(app))
    }

    private val _instanceRunning = MutableStateFlow(false)

    /** RS-102: an import of the instance runs (its « Arrêter » button). */
    val instanceRunning: StateFlow<Boolean> = _instanceRunning

    /** RS-102: an import of the instance now (whole the first time, then the new torrents), stopped by its button. */
    fun importInstanceNow() {
        val i = app.instances.saved.value?.instance ?: return
        runIndexImport(
            running = appText(R.string.instance_import_cours, i.origin),
            done = { app.resources.getQuantityString(R.plurals.instance_import_fini, it, it) },
            failed = { if (archiveStop.get()) appText(R.string.instance_import_arrete) else appText(R.string.zf_mvm_import_impossible, it) },
            inForeground = true,
        ) { progress ->
            val s = settings.value
            archiveStop.set(false)
            _instanceRunning.value = true
            try {
                engines.torrent.harvestInstance(
                    i, app.instances.password(), onProgress = progress, pause = importPause(null) { archiveStop.get() },
                    space = engines.torrent.defaultImportSpace(s.importMinFreeGb.coerceIn(1, IMPORT_MIN_FREE_GB_MAX).toLong() shl 30, s.importFreePercent.coerceIn(0, IMPORT_PERCENT_MAX)),
                )
            } finally {
                _instanceRunning.value = false
            }
        }
    }

    /** RS-101: the harvest started from the screen is to end at its next page (the « Arrêter » button). */
    private val archiveStop = java.util.concurrent.atomic.AtomicBoolean(false)

    private val _archiveRunning = MutableStateFlow(false)

    /** RS-101: a harvest started from the screen is under way (its « Arrêter » button shows). */
    val archiveRunning: StateFlow<Boolean> = _archiveRunning

    fun stopArchiveHarvest() = archiveStop.set(true)

    /**
     * RS-101: a pass of the Internet Archive harvest now, in its notification: it waits while the
     * battery rule holds (« Importer quand même » lifts it), stops on the « Arrêter » button and
     * goes on at its page next time.
     */
    fun harvestArchiveNow() = runIndexImport(
        running = appText(R.string.ia_moisson_cours),
        done = { app.resources.getQuantityString(R.plurals.ia_moisson_finie, it, it) },
        failed = { if (archiveStop.get()) appText(R.string.ia_moisson_arretee) else appText(R.string.zf_mvm_import_impossible, it) },
        inForeground = true,
    ) { progress ->
        val s = settings.value
        archiveStop.set(false)
        _archiveRunning.value = true
        try {
            engines.torrent.harvestArchive(
                s.archiveCollections, onProgress = progress, pause = importPause(null) { archiveStop.get() },
                space = engines.torrent.defaultImportSpace(s.importMinFreeGb.coerceIn(1, IMPORT_MIN_FREE_GB_MAX).toLong() shl 30, s.importFreePercent.coerceIn(0, IMPORT_PERCENT_MAX)),
            )
        } finally {
            _archiveRunning.value = false
        }
    }

    /** RS-104: the enrichment's daily cap (0: off). */
    fun setEnrichPerDay(n: Int) = update { it.copy(enrichPerDay = n.coerceIn(0, ENRICH_PER_DAY_MAX)) }

    /** RS-104: what the enrichment did; read off the main thread. */
    suspend fun enrichStatus(): fr.lillite.partage.bittorrent.EnrichStatus? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { engines.torrent.enrichStatus() }.getOrNull() }

    /** RS-109: the size of the index (torrents; 0 = automatic). */
    fun setIndexMaxTorrents(n: Int) = update { it.copy(indexMaxTorrents = n.coerceIn(0, INDEX_MAX_TORRENTS_MAX)) }

    /** RS-109: what [n] chosen would give: the torrents the index may keep, and those that would go at once. */
    fun indexSizeEffect(n: Int): Pair<Int, Int> {
        val t = engines.torrent
        val s = settings.value
        val c = if (n <= 0) null else fr.lillite.partage.bittorrent.DhtIndex.SizeChoice(
            n.coerceAtMost(INDEX_MAX_TORRENTS_MAX),
            t.defaultImportSpace(s.importMinFreeGb.coerceIn(1, IMPORT_MIN_FREE_GB_MAX).toLong() shl 30, s.importFreePercent.coerceIn(0, IMPORT_PERCENT_MAX)),
        )
        return runCatching { t.dhtIndex.capacityFor(c) to t.dhtIndex.wouldRemove(c) }.getOrDefault(0 to 0)
    }

    /** RS-111: the room left by an import of a list, set by the user. */
    fun setImportRoom(minFreeGb: Int, percent: Int) {
        update { it.copy(importMinFreeGb = minFreeGb.coerceIn(1, IMPORT_MIN_FREE_GB_MAX), importFreePercent = percent.coerceIn(0, IMPORT_PERCENT_MAX)) }
    }

    /**
     * RS-113: the torrents another client keeps in [folder] into the catalogue, as the list [origin]
     * (« qBittorrent », « Transmission »…): shown on the « Listes importées » screen, removed in one go.
     */
    fun catalogClientFolder(folder: fr.lillite.partage.bittorrent.importer.ImportFolder, origin: String, resumeKey: String?) =
        runIndexImport(done = ::importDone, inForeground = true) { progress ->
            toldInHistory(origin) { engines.torrent.catalogClientFolder(folder, origin, progress, importSpace(), resumeKey, importPause(null)) }
        }

    /**
     * RS-105: an eMule collection or a list of ed2k links picked at [uri] into the eMule catalogue,
     * as the list named after the file (picked again, it is the same list: its files merge).
     */
    fun importEd2kList(uri: android.net.Uri) = runIndexImport(
        running = appText(R.string.catalogue_emule_titre),
        done = { appText(R.string.catalogue_emule_fini, it, lastEd2kImport?.merged ?: 0, lastEd2kImport?.unreadable ?: 0) },
        inForeground = true,
        reading = { appText(R.string.catalogue_emule_cours, it) },
    ) { progress ->
        val name = pickedName(uri)
        val catalog = engines.ed2kCatalog(create = true) ?: error(appText(R.string.catalogue_emule_illisible))
        val tally = fr.lillite.partage.ed2k.Ed2kCatalogImport.Tally()
        val stream = app.contentResolver.openInputStream(uri) ?: error(appText(R.string.catalogue_emule_illisible_fichier))
        val r = stream.use { input ->
            catalog.importAll(name, fr.lillite.partage.ed2k.Ed2kCatalogImport.rows(input, tally), between = progress)
        }
        lastEd2kImport = r.copy(unreadable = r.unreadable + tally.unreadable)
        r.added
    }

    /** RS-105: the list [name] out of the eMule catalogue (what another list gives stays). */
    fun removeEd2kList(name: String) = runIndexImport(
        running = appText(R.string.listes_retrait_cours, name),
        done = { app.resources.getQuantityString(R.plurals.catalogue_emule_retire, it, name, it) },
    ) { _ -> engines.ed2kCatalog()?.removeOrigin(name) ?: 0 }

    @Volatile private var lastEd2kImport: fr.lillite.partage.core.index.Ed2kCatalog.Imported? = null

    /** RS-145, RS-150: the figures of the eMule index page, read off the main thread. */
    suspend fun ed2kIndexView(): fr.lillite.partage.ui.Ed2kIndexView = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val h = engines.ed2k.harvest
        fr.lillite.partage.ui.Ed2kIndexView(
            runCatching { engines.ed2k.localIndex.stats() }.getOrNull(),
            h.words.best(fr.lillite.partage.ui.INDEX_EMULE_WORDS),
            h.serverYields.rows(),
            runCatching { engines.ed2k.localIndex.languages() }.getOrNull(),
        )
    }

    /** RS-143: the export needs the eMule index on disk (in memory or off, there is nothing to give). */
    suspend fun ed2kIndexOnDisk(): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching { engines.ed2k.localIndex.onDisk }.getOrDefault(false)
    }

    /**
     * RS-143: the public part of the eMule index (the harvest's files, never those of the user's
     * searches, nor one named with a word taken from them) written to [uri] as ed2k links, compressed when its name ends with .gz.
     */
    fun exportEd2kIndex(uri: android.net.Uri) = runIndexImport(
        running = appText(R.string.index_emule_export_cours),
        done = { appPlural(R.plurals.index_emule_exporte, it, it) },
        failed = { appText(R.string.index_emule_export_impossible, it) },
        inForeground = true,
        reading = { appPlural(R.plurals.index_emule_export_ecrits, it, it) },
    ) { progress ->
        val gz = pickedName(uri).endsWith(".gz", ignoreCase = true)
        try {
            // "wt": a file chosen again is emptied first (plain "w" leaves the old end on some providers)
            app.contentResolver.openOutputStream(uri, "wt")?.use { raw ->
                val packed = if (gz) java.util.zip.GZIPOutputStream(raw, EXPORT_BUFFER) else null
                val w = (packed ?: raw).bufferedWriter(Charsets.UTF_8)
                val personal = engines.ed2kExportPrivate()
                engines.ed2k.localIndex.exportPublic(w, java.time.LocalDate.now().toString(), personal, progress).also {
                    // closes the deflater (its native memory) and writes the end of the gzip
                    w.close()
                }
            } ?: error(appText(R.string.index_emule_export_ouvrir))
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // never a cut file left behind as if it were whole
            runCatching { android.provider.DocumentsContract.deleteDocument(app.contentResolver, uri) }
            throw e
        }
    }

    /** RS-30: downloads and imports the torrents-csv data set, only when the user asks. */
    // RS-99: never paused (a download left waiting is closed by the server): cut, it resumes at its line when started again
    fun importTorrentsCsv() = runIndexImport(done = ::importDone, inForeground = true) { progress ->
        toldInHistory(fr.lillite.partage.bittorrent.TORRENTS_CSV_ORIGIN) {
            engines.torrent.importTorrentsCsv(java.io.File(app.cacheDir, "import-index.db"), progress, space = importSpace())
        }
    }

    /** RS-100, RS-108: the lists the app offers in one button (built into the app, checked each week in the repository). */
    val publicLists: fr.lillite.partage.core.index.ListCatalog by lazy { fr.lillite.partage.core.index.ListCatalog.bundled() }

    /**
     * RS-100, RS-108: gets the list [e] of the catalogue. A list read as it arrives is imported at
     * once (Wi-Fi, through the proxy, like torrents-csv); one sent by BitTorrent (magnet or
     * .torrent) is added to the downloads, then imported from the file once it is there.
     */
    fun getPublicList(e: fr.lillite.partage.core.index.ListCatalog.Entry) {
        when (e.get) {
            fr.lillite.partage.core.index.ListCatalog.HTTP -> runIndexImport(done = ::importDone, inForeground = true) { progress ->
                toldInHistory(e.name) { engines.torrent.importListUrl(e.url, e.name, java.io.File(app.cacheDir, "import-index.db"), progress, space = importSpace()) }
            }
            fr.lillite.partage.core.index.ListCatalog.MAGNET -> download(e.url, appText(R.string.listes_publiques_par_bittorrent, e.name))
            else -> app.io.launch {
                runCatching { engines.torrent.fetchTorrentFile(e.url) }
                    .onSuccess { addTorrentFile(it) }
                    .onFailure { _message.value = appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) }
            }
        }
    }

    /** RS-111: a failed import of the list [origin] is told in the history, whatever stopped it (a cancel is not a failure). */
    private inline fun toldInHistory(origin: String, block: () -> Int): Int {
        val at = System.currentTimeMillis()
        return try {
            block()
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            if (e !is kotlin.coroutines.cancellation.CancellationException) {
                runCatching { engines.torrent.recordImportFailure(origin, at, e.message ?: e.javaClass.simpleName) }
            }
            throw e
        }
    }

    /** RS-72: the index in numbers, read on the IO threads (a large SQLite index takes a moment). */
    suspend fun indexCounts(): fr.lillite.partage.core.index.IndexCounts =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engines.torrent.dhtIndex.counts() }

    /** RS-72: the torrents of the index last seen, of the kinds in [kinds] (all kinds when empty). */
    suspend fun indexNewest(limit: Int, kinds: Set<String> = emptySet()): List<fr.lillite.partage.bittorrent.DhtEntry> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engines.torrent.dhtIndex.newest(limit, kinds) }

    /** RS-72: names refused as absurd (RS-60) since the start. */
    fun indexRefused(): Long = engines.torrent.dhtIndex.refused.get()

    /** RS-72: searches a torrent of the index by its name, in a new BitTorrent tab. */
    fun searchIndexed(name: String) {
        if (name.isBlank()) return
        _goSearch.value++
        search(SearchQuery(name.trim()), newTab = true, emule = false, bittorrent = true, mode = "all")
    }

    /**
     * RS-71: writes the whole index to the file the user picked: a consistent SQLite copy that
     * this app (and any SQLite tool) reads back, or a CSV when the index is kept in memory.
     */
    fun exportIndex(uri: android.net.Uri) = runIndexImport(
        running = app.getString(R.string.index_export_en_cours),
        done = { app.resources.getQuantityString(R.plurals.index_export_fini, it, it) },
        failed = { app.getString(R.string.index_export_impossible, it) },
    ) { _ ->
        val tmp = java.io.File(app.cacheDir, "export-index.tmp")
        try {
            tmp.delete()
            val n = engines.torrent.dhtIndex.exportTo(tmp)
            app.contentResolver.openToReplace(uri)!!.use { out -> tmp.inputStream().use { it.copyTo(out) } }
            n
        } finally { tmp.delete() }
    }

    /** RS-92: memory of the phone, for the active-torrents warning. */
    fun phoneRam(): Long = engines.totalRam()

    private fun runIndexImport(
        running: String = appText(R.string.zf_mvm_import_cours),
        done: (Int) -> String = { appText(R.string.zf_mvm_import_termine_torrents, it) },
        failed: (String) -> String = { appText(R.string.zf_mvm_import_impossible, it) },
        /** RS-99: an import of a list goes on with the app in the background, shown in its own notification. */
        inForeground: Boolean = false,
        /** What the import says while it reads (RS-105: links of the eMule catalogue, not torrents). */
        reading: (Int) -> String = { appText(R.string.zf_mvm_import_cours_torrents, it) },
        block: ((Int) -> Unit) -> Int,
    ) {
        if (_indexImport.value != null) return
        // RS-103: never beside an update of a list under way
        if (!ImportGate.enter()) {
            _message.value = appText(R.string.listes_maj_en_cours)
            return
        }
        _indexImport.value = running
        // RS-99: its own foreground service (nothing else started), its notification following its state
        val shown = try {
            if (!inForeground) null else {
                val of = ImportNotification.started()
                ImportService.start(app, running)
                app.io.launch { _indexImport.collect { text -> if (text != null) ImportNotification.progress(app, text, of) } }
            }
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // RS-103: the gate never stays taken (the service may be refused with the app in the background)
            ImportGate.leave()
            _indexImport.value = null
            _message.value = appText(R.string.zf_mvm_import_impossible, e.message ?: appText(R.string.zf_mvm_erreur))
            return
        }
        importAnyway = false
        _importPaused.value = false
        app.io.launch {
            try {
                val result = try {
                    runCatching {
                        done(block { read -> _indexImport.value = reading(read) })
                    }.getOrElse { failed(it.message ?: appText(R.string.zf_mvm_erreur)) }
                } finally {
                    if (shown != null) ImportService.stop(app)
                }
                _message.value = result
                _importPaused.value = false
                shown?.cancelAndJoin()
                if (shown != null) ImportNotification.done(app, result)
                _indexImport.value = null
            } finally {
                ImportGate.leave()
            }
        }
    }

    private val _portTestRunning = MutableStateFlow(false)
    /** CX-44: a « Tester mes ports maintenant » is under way (one at a time, it outlives the page). */
    val portTestRunning: StateFlow<Boolean> = _portTestRunning.asStateFlow()

    /** CX-44: opens every port again, waits for the box, then checks each one; the result is in `engines.portReport`. */
    fun testPortsNow() {
        if (_portTestRunning.value) return
        _portTestRunning.value = true
        fr.lillite.partage.core.Journal.action("tester mes ports maintenant")
        app.io.launch {
            try {
                runCatching { engines.checkPortsNow() }
                    // CX-44: nothing to test (the networks are not started): said, never a silent button
                    .onSuccess { if (it.isEmpty()) _message.value = app.getString(fr.lillite.partage.R.string.cx_test_nothing) }
                    .onFailure { _message.value = app.getString(fr.lillite.partage.R.string.cx_test_failed, it.message ?: it.javaClass.simpleName) }
            } finally {
                _portTestRunning.value = false
            }
        }
    }

    /** CX-43: « Remettre au maximum » of the « Connexion avancée » page of [network]. */
    fun connectionToMax(network: fr.lillite.partage.ui.AdvancedNetwork) {
        fr.lillite.partage.core.Journal.action("connexion avancée : remettre au maximum (${network.name})")
        when (network) {
            fr.lillite.partage.ui.AdvancedNetwork.EMULE -> updateEmule(fr.lillite.partage.networks.ConnectionMax::emule)
            fr.lillite.partage.ui.AdvancedNetwork.BITTORRENT -> updateBt(fr.lillite.partage.networks.ConnectionMax::bittorrent)
        }
    }

    fun recheckKadFirewall() {
        background { if (!engines.ed2k.kadRecheckFirewall()) error(appText(R.string.zf_mvm_kad_demarre)) }
        _message.value = appText(R.string.zf_mvm_test_pare_feu)
    }

    /** Our note (rating, comment) of a file, shared or still downloading. */
    fun myNote(md4Hex: String): Pair<Int, String>? = engines.ed2k.myNote(md4Hex)

    /** Our rating (0 to 5) and comment of a file (shared or downloading), sent to other clients. */
    fun setNote(md4Hex: String, rating: Int, comment: String) {
        background { engines.ed2k.setNote(md4Hex, rating, comment) }
    }

    /** Notes other users published on Kad for a file (waits up to 40 s). */
    suspend fun kadNotes(md4Hex: String, size: Long): List<fr.lillite.partage.ed2k.KadNote> =
        engines.ed2k.kadNotes(md4Hex, size)

    /** RS-35: the Kad notes of search results, kept [NOTES_KEEP_MS] so that a result opened again asks Kad no more. */
    private val resultNotes = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<fr.lillite.partage.ed2k.KadNote>>>()

    /** RS-35: the notes of a search result, one Kad search per file in [NOTES_KEEP_MS] at most (eMule's pace). */
    suspend fun resultNotes(md4Hex: String, size: Long): List<fr.lillite.partage.ed2k.KadNote> {
        val key = md4Hex.lowercase()
        resultNotes[key]?.takeIf { System.currentTimeMillis() - it.first < NOTES_KEEP_MS }?.let { return it.second }
        val kadUp = engines.ed2k.state.value.kad != null
        val notes = try {
            kadNotes(key, size)
        } catch (e: kotlinx.coroutines.CancellationException) {
            // the card closed before the end: nothing is kept, the next opening asks again
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // not kept either: the next opening asks again
            fr.lillite.partage.core.Journal.d("Recherche", "Notes Kad de $key : ${e.message}")
            return emptyList()
        }
        // « none » is kept only when Kad really searched (not when it was not running yet)
        if (notes.isNotEmpty() || kadUp) resultNotes[key] = System.currentTimeMillis() to notes
        return notes
    }

    /** Runs an engine action on the app's IO scope; a failure is shown instead of crashing. */
    fun background(action: () -> Unit) {
        app.io.launch { runCatching(action).onFailure { _message.value = appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) } }
    }

    /** Saves what only the screens use (recent and favourite folders): no engine is reconfigured. */
    fun updateUiOnly(change: (UserSettings) -> UserSettings) = app.prefs.update(change)

    /** AF-22: the display to go back to and when the change was made, while « Garder cet affichage ? » waits. */
    private val _displayKeep = MutableStateFlow<Pair<DisplaySettings, Long>?>(null)
    val displayKeep: StateFlow<Pair<DisplaySettings, Long>?> = _displayKeep.asStateFlow()
    private var displayKeepJob: Job? = null

    /**
     * AF-22: a size changed; without « Garder » within [Display.CONFIRM_SECONDS] s the display
     * before it comes back. Kept here, not in the page, so a rotation or leaving the page does not
     * lose the way back.
     */
    fun askKeepDisplay(before: DisplaySettings) {
        val target = Display.revertTarget(_displayKeep.value?.first, before)
        _displayKeep.value = target to System.currentTimeMillis()
        displayKeepJob?.cancel()
        displayKeepJob = viewModelScope.launch {
            kotlinx.coroutines.delay(Display.CONFIRM_SECONDS * 1000L)
            update { it.copy(display = target) }
            _displayKeep.value = null
        }
    }

    /** AF-22: « Garder » ([keep]) or « Revenir ». */
    fun keepDisplay(keep: Boolean) {
        displayKeepJob?.cancel()
        val pending = _displayKeep.value
        _displayKeep.value = null
        if (!keep && pending != null) update { it.copy(display = pending.first) }
    }

    /** AF-23, AF-24: the display goes elsewhere; nothing left to confirm. */
    fun forgetKeepDisplay() { displayKeepJob?.cancel(); _displayKeep.value = null }

    /**
     * RS-18: every enabled torrent indexer of a Prowlarr or Jackett ([kind] "prowlarr" or
     * "jackett") added as its own Torznab source, named « indexer (Prowlarr) »; an address
     * already in the list is kept as it is. Gives (added, found).
     */
    suspend fun importIndexers(kind: String, url: String, apiKey: String): Result<Pair<Int, Int>> {
        val k = if (kind == "jackett") fr.lillite.partage.search.IndexerImport.Kind.JACKETT else fr.lillite.partage.search.IndexerImport.Kind.PROWLARR
        val label = if (k == fr.lillite.partage.search.IndexerImport.Kind.JACKETT) "Jackett" else "Prowlarr"
        // any answer or address the import cannot read (key with a line break, odd JSON…) is shown
        // in the window, never a crash
        val found = runCatching {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fr.lillite.partage.search.IndexerImport.list(k, url, apiKey) }
        }.getOrElse { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            return Result.failure(e)
        }
        var added = 0
        update { s ->
            val fresh = importedIndexers(s.indexers, found, label, apiKey)
            added = fresh.size
            s.copy(indexers = s.indexers + fresh)
        }
        return Result.success(added to found.size)
    }

    fun update(change: (UserSettings) -> UserSettings) {
        app.prefs.update(change)
        app.io.launch { runCatching { engines.applySettings() }.onFailure { fr.lillite.partage.core.Journal.e("Réglages", "Application des réglages", it) } }
    }

    fun btSettings(): fr.lillite.partage.bittorrent.BtSettings = engines.btSettings()

    /** The BitTorrent download folder in use (the chosen one, or the default). */
    fun btFolderPath(): String = engines.btDownloadDir.absolutePath

    /** LC-18: write speed of [dir] and advice compared with the internal memory, measured off the main thread. */
    suspend fun writeSpeed(dir: java.io.File): Pair<fr.lillite.partage.core.files.WriteSpeed.Result, String?> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val folder = fr.lillite.partage.core.files.WriteSpeed.measure(dir)
            val internal = fr.lillite.partage.core.files.WriteSpeed.measure(app.filesDir)
            folder to fr.lillite.partage.core.files.WriteSpeed.advice(folder, internal)
        }

    fun updateBt(change: (fr.lillite.partage.bittorrent.BtSettings) -> fr.lillite.partage.bittorrent.BtSettings) =
        update { it.copy(bt = change(it.bt ?: engines.btSettings())) }

    fun messageShown() { _message.value = null; _undo.value = null }

    private val _undo = MutableStateFlow<Pair<String, () -> Unit>?>(null)
    /** EM-32: the message that offers « Annuler », and what it does. */
    val undo: StateFlow<Pair<String, () -> Unit>?> = _undo.asStateFlow()

    private val _localNetwork = MutableStateFlow(LocalNetwork.granted(app))
    /** False on Android 17+ when the user refused access to the home network. */
    val localNetwork: StateFlow<Boolean> = _localNetwork.asStateFlow()

    fun refreshLocalNetwork() { _localNetwork.value = LocalNetwork.granted(app) }

    /** Sockets opened before the grant stay blocked: reopen them so UPnP and local peers start working. */
    fun onLocalNetworkGranted() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { engines.onLocalNetworkGranted() } }
    }

    val crashes get() = app.crashes

    /** A new bug report (JR-55); built only when the user opens « Signaler un bug ». */
    fun bugReport() = fr.lillite.partage.diag.BugReport(app)

    /** The single diagnostic file of « Journal, plantages et rapports » (cahier JD). */
    fun diagnosticExport() = fr.lillite.partage.diag.DiagnosticExport(app)

    /** Makes the diagnostic file in the app's own scope (JD-33): leaving the page does not stop it. */
    fun prepareDiagnostic(c: fr.lillite.partage.diag.DiagnosticExport.Choice) = fr.lillite.partage.diag.DiagnosticJob.start(app, c)

    init {
        // Every message shown to the user goes to the log too (errors included).
        viewModelScope.launch { _message.collect { m -> if (m != null) fr.lillite.partage.core.Journal.i("Écran", m) } }
        if (app.crashes.startMode == fr.lillite.partage.core.StartMode.CAREFUL) {
            _message.value = appText(R.string.zf_mvm_appli_fermee_brutalement)
        } else if (app.crashes.startMode == fr.lillite.partage.core.StartMode.OFFLINE) {
            _message.value = appText(R.string.prot_hors_ligne)
        }
        // The report folder is read off the main thread (PF-C15: it was the first disk read of the
        // screen, StrictMode); the message shows a moment later, unless another one came first.
        else viewModelScope.launch {
            val n = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { app.crashes.unseenStops() }.getOrDefault(0) }
            if (n > 0) _message.compareAndSet(null, appText(R.string.zf_mvm_appli_arretee_derniere))
        }
    }

    // ---- Tools ----

    /**
     * LG-1, LG-2: plays file [index] of torrent [id] in the built-in player (or the player chosen in
     * Réglages › Lecteur), while it downloads, with its subtitles and the files after it.
     */
    fun play(id: String, index: Int, path: String, tv: Boolean = false) {
        app.io.launch {
            val items = runCatching {
                val d = bt.detail(id) ?: return@runCatching null
                val save = bt.torrents.value.firstOrNull { it.id == id }?.savePath ?: return@runCatching null
                // « .!pp » of unfinished files (PartSuffix) is not part of the name: titles, subtitles and the queue go by the real one
                val files = d.files.map { fr.lillite.partage.player.PlayItems.TorrentFile(it.index, fr.lillite.partage.bittorrent.PartSuffix.remove(it.path), it.size, it.progress >= 1f) }
                val current = files.firstOrNull { it.index == index } ?: return@runCatching null
                fr.lillite.partage.player.PlayItems.ofTorrent(id, current, files, save, settings.value.player.subtitlesNearby) { bt.streamUrl(id, it) }
            }.getOrNull()
            // « Lire sur la télé » never falls back to another app's player: it says why instead
            if (items.isNullOrEmpty()) {
                if (tv) _message.value = app.getString(R.string.tele_fichier_indisponible) else playWith(id, index, path)
            } else {
                fr.lillite.partage.player.Play.open(app, items, tv = tv)
            }
        }
    }

    /** LG-1: a finished file (« Mes fichiers », a torrent's file) in the built-in player, with what follows it in its folder. */
    fun playFile(f: java.io.File, key: String? = null, alone: Boolean = false, tv: Boolean = false) {
        app.io.launch {
            val items = fr.lillite.partage.player.PlayItems.ofFile(f, settings.value.player.subtitlesNearby)
            val first = items.first().let { if (key == null) it else it.copy(key = key) }
            fr.lillite.partage.player.Play.open(app, if (alone) listOf(first) else listOf(first) + items.drop(1), tv = tv)
        }
    }

    /** LG-1: an eMule file in the built-in player: finished, or its start already downloaded (its parts in order). */
    fun ed2kPlay(id: String) {
        app.io.launch {
            val f = runCatching { engines.ed2k.previewFile(id) }.getOrNull()
            if (f == null) _message.value = fr.lillite.partage.i18n.appText(fr.lillite.partage.R.string.lecteur_apercu_impossible)
            // alone: the files next to it in the eMule folder are other downloads, maybe unfinished
            else playFile(f, fr.lillite.partage.core.media.ResumeBook.ed2kKey(id), alone = true)
        }
    }

    /** Opens a file in the user's video or music player while it downloads (« Lire avec une autre appli »). */
    fun playWith(id: String, index: Int, path: String) {
        val url = bt.streamUrl(id, index) ?: run { _message.value = appText(R.string.zf_mvm_fichier_encore_disponible); return }
        val mime = fr.lillite.partage.bittorrent.StreamServer.mimeOf(path)
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)
            .setDataAndType(android.net.Uri.parse(url), mime)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { app.startActivity(android.content.Intent.createChooser(intent, appText(R.string.zf_mvm_lire)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { _message.value = appText(R.string.zf_mvm_aucun_lecteur_installe) }
    }

    /** Peer addresses come as "ip:port" or "[ipv6]:port". */
    fun ban(address: String) {
        val ip = if (address.startsWith("[")) address.substringAfter('[').substringBefore(']') else address.substringBeforeLast(':')
        background { _message.value = if (bt.banPeer(ip)) appText(R.string.zf_mvm_banni, ip) else appText(R.string.zf_mvm_adresse_non_reconnue) }
    }

    val stats get() = bt.stats

    data class Creation(
        val running: Boolean = false,
        val piece: Int = 0,
        val total: Int = 0,
        val result: ByteArray? = null,
        val error: String? = null,
        val name: String = "",
        /** The new torrent was added to the list and is being shared (CT-19 « Voir dans Torrents »). */
        val seeded: Boolean = false,
    )

    private val _creation = MutableStateFlow(Creation())
    val creation: StateFlow<Creation> = _creation.asStateFlow()
    @Volatile private var cancelCreation = false

    fun createTorrent(req: fr.lillite.partage.bittorrent.CreateRequest, seed: Boolean) {
        ensureRunning()
        cancelCreation = false
        _creation.value = Creation(running = true, name = req.source.name)
        viewModelScope.launch {
            runCatching {
                bt.createTorrent(req, seed, { cancelCreation }) { p, t -> _creation.value = _creation.value.copy(piece = p, total = t) }
            }.fold(
                { _creation.value = Creation(result = it, name = req.source.name, seeded = seed) },
                { _creation.value = Creation(error = creationError(it), name = req.source.name) },
            )
        }
    }

    fun cancelCreation() { cancelCreation = true }

    /** libtorrent's English messages, said in French (CT-22). */
    private fun creationError(t: Throwable): String {
        val m = t.message.orEmpty()
        return when {
            t is fr.lillite.partage.bittorrent.TorrentCreator.CancellationException -> appText(R.string.zf_mvm_creation_annulee)
            m.contains("content files can't be empty") -> appText(R.string.zf_mvm_aucun_fichier_mettre)
            m.contains("Permission denied", ignoreCase = true) || m.contains("EACCES") -> appText(R.string.zf_mvm_lecture_refusee_autorise)
            m.isBlank() -> appText(R.string.zf_mvm_erreur)
            else -> m
        }
    }

    // ---- « Créer un torrent » window, opened from anywhere (CT-1 to CT-7) ----

    val createWindow = CreateTorrentWindow()

    fun openCreateTorrent(source: String? = null, keep: Set<String>? = null, resume: Boolean = false) {
        fr.lillite.partage.core.Journal.action("créer un torrent")
        createWindow.open(source, keep, resume)
    }

    fun closeCreateTorrent() = createWindow.close()

    private val createPrefs by lazy { app.getSharedPreferences("creer-torrent", android.content.Context.MODE_PRIVATE) }

    /** The last choices of the creation screen (CT-21). */
    fun createMemory(): CreateTorrentMemory = CreateTorrentMemory.fromJson(createPrefs.getString("choix", null))

    fun saveCreateMemory(m: CreateTorrentMemory) { createPrefs.edit { putString("choix", m.toJson()) } }

    /**
     * The real path of a file or folder given by Android's pickers or by another app (CT-6, CT-8),
     * null when it has none on the phone (a cloud provider, an app's private file).
     */
    fun pathOf(uri: android.net.Uri): String? = runCatching { rawPathOf(uri) }.getOrNull()?.let { p ->
        // the real place (« .. » and links resolved), never one of the app's own folders
        val canonical = runCatching { java.io.File(p).canonicalPath }.getOrNull() ?: return@let null
        val own = listOfNotNull(app.applicationInfo.dataDir, app.filesDir.parent, app.cacheDir.absolutePath, app.getExternalFilesDir(null)?.parent, app.obbDir?.absolutePath)
            .mapNotNull { runCatching { java.io.File(it).canonicalPath }.getOrNull() }
        canonical.takeUnless { SharedPaths.isSystemPlace(it) || SharedPaths.isPrivateToApp(it, own) }
    }

    /** [pathOf] off the main thread (a media provider is asked through a query), then [done] on it. */
    fun resolvePath(uri: android.net.Uri, done: (String?) -> Unit) {
        viewModelScope.launch { done(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { pathOf(uri) }) }
    }

    private fun rawPathOf(uri: android.net.Uri): String? = runCatching {
        val primary = android.os.Environment.getExternalStorageDirectory().absolutePath
        when {
            uri.scheme == "file" -> uri.path
            uri.authority == SharedPaths.STORAGE_AUTHORITY -> {
                val id = if (android.provider.DocumentsContract.isTreeUri(uri) && !android.provider.DocumentsContract.isDocumentUri(app, uri))
                    android.provider.DocumentsContract.getTreeDocumentId(uri)
                else android.provider.DocumentsContract.getDocumentId(uri)
                SharedPaths.fromDocumentId(id, primary)
            }
            uri.authority == "com.android.providers.downloads.documents" ->
                android.provider.DocumentsContract.getDocumentId(uri).let { if (it.startsWith("raw:")) SharedPaths.fromDocumentId(it, primary) else null }
            uri.authority == "media" || uri.authority == "com.android.providers.media.documents" -> mediaPath(uri)
            else -> null
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun mediaPath(uri: android.net.Uri): String? {
        val target = if (uri.authority == "com.android.providers.media.documents") {
            val (type, id) = android.provider.DocumentsContract.getDocumentId(uri).split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            val base = when (type) {
                "image" -> android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                "video" -> android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                "audio" -> android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                else -> android.provider.MediaStore.Files.getContentUri("external")
            }
            android.content.ContentUris.withAppendedId(base, id.toLongOrNull() ?: return null)
        } else uri
        return app.contentResolver.query(target, arrayOf(android.provider.MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    /** Files shared from another app → the creation window with them (CT-6). Read off the main thread. */
    fun createFromShared(uris: List<android.net.Uri>) {
        viewModelScope.launch {
            val paths = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { uris.map { pathOf(it) } }
            val found = paths.filterNotNull()
            when {
                found.size != uris.size -> say(appText(R.string.zf_mvm_ces_fichiers_ont))
                found.size == 1 -> { cancelShare(); openCreateTorrent(found.first()) }
                else -> {
                    val folder = fr.lillite.partage.bittorrent.CreateRules.commonFolder(found)
                    if (folder == null) say(appText(R.string.zf_mvm_choisis_fichiers_meme))
                    else { cancelShare(); openCreateTorrent(folder, found.toSet()) }
                }
            }
        }
    }

    val rss get() = engines.rss

    /** Adds a feed (sealing a private address takes the Keystore: off the main thread), then [done] on screen. */
    fun addRssFeed(url: String, name: String, minutes: Int, account: Boolean, done: () -> Unit) {
        viewModelScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engines.rss.addFeed(url, name, minutes, account = account) }
            done()
        }
    }

    /** A private feed's address pasted again (sealed off the main thread). */
    fun setRssAddress(f: fr.lillite.partage.search.RssFeed, url: String, done: () -> Unit) {
        viewModelScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engines.rss.setAddress(f, url) }
            done()
        }
    }

    /** Whether the user is signed in on [site] (an access kept in the app's page) or entered one of its keys. */
    fun siteConnected(site: fr.lillite.partage.search.cardigann.CardigannCatalog.Site): Boolean {
        fun hostOf(u: String?) = u?.substringAfter("://")?.substringBefore('/')?.removePrefix("www.")
        val hosts = site.links.mapNotNull(::hostOf).toSet()
        return siteAccesses.value.any { it.host.removePrefix("www.") in hosts } ||
            engines.sites.secrets.value[site.id].orEmpty().values.any { it.isNotBlank() }
    }

    /** Sites with an account that are on, with whether the user is connected: their latest uploads can become a feed. */
    fun accountSitesForRss(readMissing: Boolean = true): List<Pair<fr.lillite.partage.search.cardigann.CardigannCatalog.Site, Boolean>> {
        val on = engines.sites.enabledIds()
        return engines.sites.sites(readMissing).filter { it.needsAccount && it.id in on }.map { it to siteConnected(it) }.sortedWith(compareBy({ !it.second }, { it.first.name.lowercase() }))
    }

    fun refreshRss() {
        ensureRunning()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _message.value = runCatching { engines.checkRss(force = true) }
                .fold({ if (it.isEmpty()) appText(R.string.zf_mvm_flux_jour) else appText(R.string.zf_mvm_ajoutes_regles) + it.joinToString(", ") }, { appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) })
        }
    }
    fun resetCreation() { _creation.value = Creation() }

    /** Writes the created .torrent where the user chose (a content:// address from the system picker). */
    fun saveCreated(uri: android.net.Uri) {
        val bytes = _creation.value.result ?: return
        _message.value = runCatching { app.contentResolver.openToReplace(uri)?.use { it.write(bytes) } ?: error(appText(R.string.zf_mvm_ecriture_impossible)) }
            .fold({ appText(R.string.zf_mvm_fichier_torrent_enregistre) }, { appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) })
    }

    fun loadIpFilter(url: String) {
        viewModelScope.launch {
            _message.value = runCatching { bt.loadIpFilter(url) }.fold({ appText(R.string.zf_mvm_filtre_plages_chargees, it) }, { appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) })
        }
    }

    fun setIpFilterText(text: String) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _message.value = runCatching { bt.setIpFilter(text) }.fold({ appText(R.string.zf_mvm_filtre_plages, it) }, { appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) })
        }
    }

    // ---- Community (eMule step 8) ----

    val friends get() = engines.ed2k.community.friends
    val conversations get() = engines.ed2k.community.conversations
    val metClients get() = engines.ed2k.metClients.clients
    val ircState: kotlinx.coroutines.flow.StateFlow<fr.lillite.partage.ed2k.IrcState> get() = engines.irc.state
    fun ircReconnect() { background { engines.applyEmuleIrc(force = true) } }
    fun ircDisconnect() { background { engines.leaveEmuleIrc() } }
    fun ircSay(target: String, text: String) { background { engines.irc.say(target, text) } }
    fun ircJoin(channel: String) { background { engines.irc.join(channel) } }
    fun ircPart(name: String) { background { engines.irc.part(name) } }
    fun ircList() { background { engines.irc.list() } }
    fun ircRead(name: String) { engines.irc.markRead(name) }
    val clientNotes get() = engines.ed2k.metClients.notes
    fun setClientNote(key: String, text: String) = background { engines.ed2k.metClients.setNote(key, text) }
    fun clearMetClients() = background { engines.ed2k.metClients.clear() }
    val directoryMembers get() = engines.ed2k.directory.members
    val directoryState get() = engines.ed2k.directory.state
    /** [quiet]: the refresh made on opening the directory (VF-23) shows no message. */
    fun directoryRefresh(quiet: Boolean = false) {
        app.io.launch {
            runCatching { engines.ed2k.directoryRefresh(auto = quiet) }
                .onSuccess { if (it.isEmpty() && !quiet) _message.value = appText(R.string.zf_mvm_personne_annuaire_instant) }
                .onFailure { if (!quiet) _message.value = appText(R.string.zf_mvm_annuaire) + (it.message ?: appText(R.string.zf_mvm_erreur)) }
        }
    }
    fun directoryRandom(): fr.lillite.partage.ed2k.DirectoryEntry? = engines.ed2k.directory.random()

    /** RS-143: where receiving a member's public eMule index is (null: none since the last one was read). */
    val ed2kPull get() = engines.ed2kPulls.state

    /** RS-143: receives [m]'s public eMule index into ours; only when the user asks, one member at a time. */
    fun pullEd2kIndex(m: fr.lillite.partage.ed2k.DirectoryEntry) {
        if (!engines.ed2kPulls.start(m)) _message.value = appText(R.string.index_emule_echange_deja)
    }
    fun stopEd2kPull() = engines.ed2kPulls.stop()
    fun clientCredit(userHash: String): fr.lillite.partage.ed2k.Credit = engines.ed2k.creditOf(userHash)
    val remoteFiles get() = engines.ed2k.community.browse

    fun addFriend(name: String, host: String, port: Int) = background { engines.ed2k.community.addFriend(name, host, port) }
    fun removeFriend(key: String) = engines.ed2k.community.removeFriend(key)
    fun setFriendSlot(key: String, on: Boolean) = engines.ed2k.community.setFriendSlot(key, on)
    fun sendMessage(host: String, port: Int, name: String, text: String, to: String? = null) = background { engines.ed2k.community.sendMessage(host, port, name, text, to) }
    fun answerCaptcha(key: String, answer: String) = background { engines.ed2k.community.answerCaptcha(key, answer) }
    fun askShared(host: String, port: Int, name: String, userHash: String? = null) = background { engines.ed2k.community.askShared(host, port, name, userHash) }
    /** Asks the last client again (VF-15). */
    fun retryRemoteFiles() = background { engines.ed2k.community.retryBrowse() }
    fun clearRemoteFiles() = engines.ed2k.community.clearBrowse()

    /** Bans an eMule client (by user hash and address) for [hours]: no exchange at all with it. */
    fun ed2kBanClient(userHash: String?, address: String?, name: String, hours: Int) {
        if (userHash == null && address == null) return
        background {
            engines.ed2k.bans.ban(userHash, address, name, "banni à la main", hours * 3_600_000L)
            _message.value = appText(R.string.zf_mvm_banni_pendant, name, hours)
        }
    }
    fun markRead(key: String) = engines.ed2k.community.markRead(key)
    fun forgetConversation(key: String) = engines.ed2k.community.forget(key)
    fun spamBlocked(): Int = engines.ed2k.community.spamBlocked
    val spamMessages: kotlinx.coroutines.flow.StateFlow<List<fr.lillite.partage.ed2k.SpamMessage>> get() = engines.ed2k.community.spam
    fun notSpam(m: fr.lillite.partage.ed2k.SpamMessage) = background { engines.ed2k.community.notSpam(m.key, m) }
    fun replyToSpam(m: fr.lillite.partage.ed2k.SpamMessage, text: String) = background { engines.ed2k.community.replyToSpam(m.key, text, m) }
    fun deleteSpam(key: String, time: Long) = background { engines.ed2k.community.deleteSpam(key, time) }
    fun clearSpam() = background { engines.ed2k.community.clearSpam() }
    fun commentsFor(md4Hex: String): List<fr.lillite.partage.ed2k.FileComment> = engines.ed2k.community.commentsFor(md4Hex)

    // ---- Instant messaging (lot M) ----

    private val _openChat = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** The conversation shown full screen ("" = the list of conversations), null: none. */
    val openChat: kotlinx.coroutines.flow.StateFlow<String?> = _openChat
    fun openChat(key: String?) { _openChat.value = key }

    private val _shareToFriend = kotlinx.coroutines.flow.MutableStateFlow<List<android.net.Uri>>(emptyList())
    /** Files shared to the app from another one, waiting for the user to pick who gets them (CF-26). */
    val shareToFriend: kotlinx.coroutines.flow.StateFlow<List<android.net.Uri>> = _shareToFriend
    fun proposeShare(uris: List<android.net.Uri>) {
        viewModelScope.launch {
            val mine = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { uris.filter { ownFile(it) }.toSet() }
            if (mine.isNotEmpty()) say(appText(R.string.partage_fichier_interne))
            _shareToFriend.value = uris - mine
        }
    }

    /**
     * A file of the app's private folders (settings, conversations, keys), named by another app that could
     * not read it itself: never sent. A finished download comes through the app's provider instead.
     */
    private fun ownFile(uri: android.net.Uri): Boolean {
        if (uri.scheme != "file") return false
        val path = runCatching { java.io.File(uri.path.orEmpty()).canonicalPath }.getOrNull() ?: return true
        val own = listOfNotNull(app.applicationInfo.dataDir, app.applicationInfo.deviceProtectedDataDir)
            .mapNotNull { runCatching { java.io.File(it).canonicalPath }.getOrNull() }
        return SharedPaths.isSystemPlace(path) || SharedPaths.isPrivateToApp(path, own)
    }

    /** The names of files to send, as their provider tells them: shown before a friend is chosen. */
    suspend fun sharedNames(uris: List<android.net.Uri>): List<String> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { uris.map { fr.lillite.partage.core.chat.ChatCodec.safeName(nameOf(it)) } }

    private fun nameOf(u: android.net.Uri): String = runCatching {
        app.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: u.lastPathSegment?.substringAfterLast('/') ?: "fichier"

    private val _defaultDisplayAsked = MutableStateFlow(false)

    /** « Affichage par défaut » asked from outside the app (AF-25), waiting for the user's answer. */
    val defaultDisplayAsked: StateFlow<Boolean> = _defaultDisplayAsked.asStateFlow()
    fun askDefaultDisplay() { _defaultDisplayAsked.value = true }
    fun keepDisplay() { _defaultDisplayAsked.value = false }
    fun defaultDisplay() {
        _defaultDisplayAsked.value = false
        update { it.copy(display = DisplaySettings()) }
        copyMessage(appText(R.string.up_mainactivity_affichage_remis_defaut))
    }
    fun cancelShare() { _shareToFriend.value = emptyList() }

    /** A web link tapped in a message: its real address is shown and confirmed before the browser opens. */
    data class WebLink(val url: String, val host: String)
    private val _webLink = kotlinx.coroutines.flow.MutableStateFlow<WebLink?>(null)
    val webLink: kotlinx.coroutines.flow.StateFlow<WebLink?> = _webLink
    fun confirmWebLink(url: String, host: String) { _webLink.value = WebLink(url, host) }
    fun closeWebLink() { _webLink.value = null }

    val blocked get() = engines.ed2k.community.blocked
    val trustedList get() = engines.ed2k.community.trustedList
    val spamStats get() = engines.ed2k.community.spamStats
    fun learnedCounts(): Pair<Int, Int> = engines.ed2k.community.learnedCounts()
    fun resetLearning() = background { engines.ed2k.community.resetLearning(); _message.value = appText(R.string.zf_mvm_filtre_appris_repart) }
    fun block(key: String) = background { engines.ed2k.community.block(key) }
    fun unblock(key: String) = background { engines.ed2k.community.unblock(key) }
    fun setTrusted(key: String, on: Boolean) = background { engines.ed2k.community.setTrusted(key, on) }
    fun markSpam(key: String) = background { engines.ed2k.community.markSpam(key); _message.value = appText(R.string.zf_mvm_mis_dossier_spam) }
    fun resend(key: String, id: Long) = background { engines.ed2k.community.resend(key, id) }
    fun searchMessages(q: String) = engines.ed2k.community.searchMessages(q)
    fun exportConversation(key: String): String = engines.ed2k.community.export(key)
    fun editFriend(key: String, f: (fr.lillite.partage.ed2k.Friend) -> fr.lillite.partage.ed2k.Friend) = background { engines.ed2k.community.editFriend(key, f) }
    fun sendToRoom(room: String, text: String) = background { engines.ed2k.community.sendToRoom(room, text) }

    /** Copies the picked files into the attachments folder, then sends them with [text]. */
    fun sendWithFiles(host: String, port: Int, name: String, text: String, uris: List<android.net.Uri>, room: String? = null, to: String? = null) {
        app.io.launch {
            runCatching {
                val dir = engines.ed2k.attachmentDir.apply { mkdirs() }
                val files = uris.take(fr.lillite.partage.core.chat.Attachment.MAX_PER_MESSAGE).map { u -> copyIn(u, dir) }
                engines.ed2k.sendWithFiles(host, port, name, text, files, room, to)
            }.onFailure { _message.value = appText(R.string.zf_mvm_envoi_impossible) + (it.message ?: appText(R.string.zf_mvm_erreur)) }
        }
    }

    private fun copyIn(u: android.net.Uri, dir: java.io.File): java.io.File {
        require(!ownFile(u)) { appText(R.string.partage_fichier_interne) }
        val cr = app.contentResolver
        val safe = fr.lillite.partage.core.chat.ChatCodec.safeName(nameOf(u))
        var f = java.io.File(dir, safe)
        var n = 1
        while (f.exists()) { f = java.io.File(dir, safe.substringBeforeLast('.') + " ($n)" + (safe.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" })); n++ }
        // a copy cut short (phone full) is not left in the folder of the files sent
        runCatching { cr.openInputStream(u)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } } }.onFailure { f.delete() }.getOrThrow()
        return f
    }

    /** Fetches an attachment from its sender (it starts as a source). */
    fun downloadAttachment(c: fr.lillite.partage.ed2k.Conversation, a: fr.lillite.partage.core.chat.Attachment) {
        app.io.launch {
            runCatching { engines.ed2k.downloadAttachment(c.host, c.port, a) }
                .onSuccess { _message.value = appText(R.string.zf_mvm_telechargement_lance_onglet, a.name) }
                .onFailure { _message.value = appText(R.string.zf_mvm_piece_jointe) + (it.message ?: appText(R.string.zf_mvm_erreur)) }
        }
    }

    /** Opens an attachment that is on the phone: one we sent, or one fully downloaded. */
    fun openAttachment(a: fr.lillite.partage.core.chat.Attachment) {
        app.io.launch {
            val sent = engines.ed2k.shared.get(a.hash.lowercase())?.source?.path?.let { java.io.File(it) }?.takeIf { it.isFile }
            val got = engines.ed2k.downloads.value.firstOrNull { it.id.equals(a.hash, true) && it.finished }?.let { d -> runCatching { engines.ed2k.previewFile(d.id) }.getOrNull() }
            val f = sent ?: got
            if (f == null) _message.value = appText(R.string.zf_mvm_encore_telephone_appuie, a.name)
            else if (!FinishedFiles.open(app, f)) _message.value = appText(R.string.zf_mvm_aucune_appli_sait)
        }
    }

    /** Where an attachment stands here: on the phone, being downloaded (percent), or not yet. */
    fun attachmentProgress(a: fr.lillite.partage.core.chat.Attachment): Int? {
        if (engines.ed2k.shared.get(a.hash.lowercase()) != null) return 100
        val d = engines.ed2k.downloads.value.firstOrNull { it.id.equals(a.hash, true) } ?: return null
        return if (d.finished) 100 else if (d.size > 0) (d.done * 100 / d.size).toInt() else 0
    }

    /** A shared file seen and served by friends only (CF-25). */
    fun isFriendsOnly(md4: String): Boolean = engines.ed2k.community.privateFiles.allowed(md4)?.contains(fr.lillite.partage.ed2k.PrivateFiles.FRIENDS) == true
    fun setFriendsOnly(md4: String, on: Boolean) = background { engines.ed2k.setFriendsOnly(md4, on) }

    /** Directory: hide a member, report a spammer (blocked here; shared when the user allows it). */
    fun hideMember(userHash: String) = updateEmule { it.copy(directoryHidden = (it.directoryHidden + userHash).distinct()) }
    fun unhideMember(userHash: String) = updateEmule { it.copy(directoryHidden = it.directoryHidden - userHash) }
    fun reportMember(userHash: String) {
        updateEmule { it.copy(directoryHidden = (it.directoryHidden + userHash).distinct(), spamReports = (it.spamReports + userHash).distinct().takeLast(fr.lillite.partage.ed2k.Directory.MAX_REPORTS)) }
        block(userHash)
        _message.value = appText(R.string.zf_mvm_membre_masque_bloque) + if (settings.value.emule.sharedSpamList) appText(R.string.zf_mvm_ton_signalement_partage) else ""
    }
    fun joinRoom(name: String) {
        val r = fr.lillite.partage.ed2k.Directory.word(name)
        if (r.length < 2) { _message.value = appText(R.string.zf_mvm_nom_salon_trop); return }
        updateEmule { it.copy(directoryRooms = (it.directoryRooms + r).distinct().take(fr.lillite.partage.ed2k.Directory.MAX_ROOMS)) }
        openChat(engines.ed2k.community.roomKey(r))
    }
    fun leaveRoom(name: String) = updateEmule { it.copy(directoryRooms = it.directoryRooms - fr.lillite.partage.ed2k.Directory.word(name)) }

    /** Reads an eMule collection (binary or text) from a file the user picked (ED-63). */
    suspend fun readCollection(uri: android.net.Uri): fr.lillite.partage.ed2k.Ed2kCollection? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val bytes = app.contentResolver.openInputStream(uri)!!.use { it.readUpTo(16 shl 20) }
            val name = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: appText(R.string.zf_mvm_collection)
            fr.lillite.partage.ed2k.Ed2kCollection.parse(bytes, name)
        }.onFailure { _message.value = appText(R.string.zf_mvm_collection_illisible) + (it.message ?: appText(R.string.zf_mvm_erreur)) }.getOrNull()
    }

    /** Writes the shared files [md4s] as a collection (text form, which eMule reads) into [uri]. */
    fun writeCollection(uri: android.net.Uri, md4s: List<String>) {
        app.io.launch {
            _message.value = runCatching {
                val byHash = engines.ed2k.shared.files.value.associateBy { it.known.md4Hex.lowercase() }
                val files = md4s.mapNotNull { byHash[it.lowercase()]?.known }.map {
                    fr.lillite.partage.ed2k.CollectionFile(it.name, it.size, it.md4Hex.lowercase(), it.aichBase32)
                }
                require(files.isNotEmpty()) { appText(R.string.zf_mvm_aucun_fichier) }
                app.contentResolver.openToReplace(uri)!!.use { it.write(fr.lillite.partage.ed2k.Ed2kCollection("Partage P2P", "", files).toText().toByteArray()) }
                appText(R.string.zf_mvm_collection_fichier_enregistree, files.size)
            }.getOrElse { appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur)) }
        }
    }

    // ---- Statistics and log (eMule step 8) ----

    fun ed2kStats(): fr.lillite.partage.ed2k.StatsSnapshot = engines.ed2k.stats.snapshot()

    suspend fun clientSoftware(): Map<String, Int> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { engines.ed2k.clientSoftware() }.getOrDefault(emptyMap()) }

    suspend fun softwareTraffic(): List<fr.lillite.partage.ed2k.SoftwareTraffic> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { engines.ed2k.softwareTraffic() }.getOrDefault(emptyList()) }

    private var lastCpu = 0L to 0L

    /** The app's memory (Java + native, MiB) and CPU use (% of one core) since the last call. */
    fun appLoad(): Pair<Long, Int> {
        val rt = Runtime.getRuntime()
        val mem = (rt.totalMemory() - rt.freeMemory() + android.os.Debug.getNativeHeapAllocatedSize()) / 1_048_576
        val cpu = android.os.Process.getElapsedCpuTime()
        val wall = android.os.SystemClock.elapsedRealtime()
        val (c0, w0) = lastCpu
        lastCpu = cpu to wall
        val pct = if (w0 == 0L || wall <= w0) 0 else ((cpu - c0) * 100 / (wall - w0)).toInt().coerceAtLeast(0)
        return mem to pct
    }

    /** The latest eMule lines of the app's log (all categories). */
    fun emuleLog(): List<String> = fr.lillite.partage.core.Journal.recent().filter { it.contains("] eMule") }

    // ---- Upload mods (eMule step 8) ----

    fun setPowerShare(md4Hex: String, on: Boolean) = updateEmule {
        it.copy(powerShare = if (on) it.powerShare + md4Hex.lowercase() else it.powerShare - md4Hex.lowercase())
    }

    fun setReleaseBonus(md4Hex: String, on: Boolean) = updateEmule {
        it.copy(releaseFiles = if (on) it.releaseFiles + md4Hex.lowercase() else it.releaseFiles - md4Hex.lowercase())
    }

    fun spreadOf(md4Hex: String): IntArray? = runCatching { engines.ed2k.spreadOf(md4Hex) }.getOrNull()

    // ---- Lot S (socle) ----

    private val _goTab = MutableStateFlow<String?>(null)
    /** A tab another screen asked to show (dashboard, universal search). */
    val goTab: StateFlow<String?> = _goTab.asStateFlow()
    fun goTo(tab: String) {
        jumpTo(tab)
        _goTab.value = tab
    }

    /** OA-93: the places left by links; « Retour » goes back through them. */
    val nav = fr.lillite.partage.nav.Navigator(settings.value.startTab.takeIf { it in Tabs.ALL } ?: Tabs.HOME)
    private val _arrival = MutableStateFlow<fr.lillite.partage.nav.Arrival?>(null)

    /** A tab just shown by a link, as it was left. */
    val arrival: StateFlow<fr.lillite.partage.nav.Arrival?> = _arrival.asStateFlow()
    fun arrivalSeen(seen: fr.lillite.partage.nav.Arrival) { _arrival.compareAndSet(seen, null) }

    /** OA-93: a link shows [tab]: the place left is remembered. Réglages opens at its list, the other tabs as they were left. */
    fun jumpTo(tab: String) {
        val jump = nav.leave(tab)
        val from = jump.from ?: return
        if (tab == Tabs.SETTINGS) _settingsPage.value = fr.lillite.partage.nav.PageAsk("", null, from, jump.keep)
        else _arrival.value = fr.lillite.partage.nav.Arrival(tab, from, jump.keep)
    }

    // ---- Files (lot F) ----

    /** A page of the Home tab to open: « transferts » or « fichiers ». */
    private val _homePage = MutableStateFlow<fr.lillite.partage.nav.PageAsk?>(null)
    val homePage: StateFlow<fr.lillite.partage.nav.PageAsk?> = _homePage.asStateFlow()
    fun openHomePage(p: String) {
        val jump = nav.leave(Tabs.HOME)
        _homePage.value = fr.lillite.partage.nav.PageAsk(p, null, jump.from, jump.keep)
        _goTab.value = Tabs.HOME
    }
    fun homePageShown() { _homePage.value = null }

    val trashItems get() = engines.files.trash.items
    val extracting get() = engines.files.work
    val verdicts get() = engines.files.verdicts

    /** PN-13: the finished files not copied to the user's folder, by path. */
    val failedCopies get() = FinishedFiles.failedCopies(app).list

    /** Those being copied now. */
    val runningCopies get() = FinishedFiles.failedCopies(app).running

    // in the app's own scope: a copy of several GB goes on when the page is left
    fun retryCopy(path: String) {
        app.io.launch { runCatching { FinishedFiles.retryCopy(app, path, settings.value.emule.finishedFolder) } }
    }
    val schedules get() = engines.schedules.list

    suspend fun library(): List<fr.lillite.partage.files.Library.Item> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fr.lillite.partage.files.Library.scan(engines) }

    suspend fun space(): fr.lillite.partage.files.Library.Space =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fr.lillite.partage.files.Library.space(engines, engines.files.trash) }

    /**
     * Moves a finished file or folder to the trash (CF-47). A torrent's own file or folder: the
     * torrent leaves the list first (its files are kept, then trashed), so nothing breaks.
     */
    suspend fun trash(f: java.io.File): fr.lillite.partage.files.Trash.Item? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val whole = engines.torrent.torrents.value.firstOrNull { java.io.File(it.savePath, it.name).absolutePath == f.absolutePath }
        if (whole != null) {
            runCatching { engines.torrent.remove(whole.id, false) }
            kotlinx.coroutines.delay(1_500)
        }
        // one file of a torrent: the torrent lets go of it first, else it stops on an error for all its files
        if (whole == null && f.isFile) runCatching { engines.torrent.releaseFile(f.absolutePath) }
        val item = engines.files.trash.put(f)
        if (item == null) {
            runCatching { engines.torrent.takeBack(f.absolutePath) }
            _message.value = appText(R.string.zf_mvm_impossible_mettre_corbeille, f.name)
        } else {
            runCatching { engines.ed2k.shared.rescan() }
        }
        item
    }

    fun restore(item: fr.lillite.partage.files.Trash.Item) {
        app.io.launch {
            engines.files.heldArchives.forget(item.from)
            val f = engines.files.trash.restore(item)
            if (f != null && !item.folder && f.absolutePath == item.from) runCatching { engines.torrent.takeBack(item.from) }
            _message.value = if (f != null) appText(R.string.zf_mvm_restaure, f.name) else appText(R.string.zf_mvm_restauration_impossible2)
            runCatching { engines.ed2k.shared.rescan() }
        }
    }

    fun eraseFromTrash(item: fr.lillite.partage.files.Trash.Item) { app.io.launch { engines.files.trash.erase(item) } }
    fun emptyTrash() { app.io.launch { engines.files.trash.empty() } }

    suspend fun extract(f: java.io.File, password: CharArray?) = engines.files.extract(f, password)
    suspend fun scanVirus(f: java.io.File) = engines.files.scan(f)

    fun openFile(f: java.io.File) { if (!FinishedFiles.open(app, f)) _message.value = appText(R.string.zf_mvm_aucune_appli_sait) }

    fun shareFile(f: java.io.File) = runCatching {
        val uri = androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".fichiers", f)
        val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType(FinishedFiles.mime(f.name))
            .putExtra(android.content.Intent.EXTRA_STREAM, uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        app.startActivity(android.content.Intent.createChooser(i, appText(R.string.zf_mvm_partager)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { _message.value = appText(R.string.zf_mvm_partage_impossible, it.message) }

    fun schedule(t: TransferInfo, at: Long?, wifi: Boolean) {
        background { engines.schedules.set(fr.lillite.partage.files.StartSchedules.Schedule(t.network, t.id, t.name, at, wifi)) }
    }
    fun cancelSchedule(t: TransferInfo) { background { engines.schedules.cancel(t.network, t.id) } }

    /** Fingerprints of a file the user picked (CF-51): eD2k and AICH from the eMule engine, the others in one read. */
    data class Prints(val name: String, val size: Long, val r: fr.lillite.partage.core.files.Fingerprint.Result, val ed2k: String?, val aich: String?)

    suspend fun fingerprints(uri: android.net.Uri, progress: (Long) -> Unit): Prints = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val cr = app.contentResolver
        val name = cr.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "fichier"
        val r = cr.openInputStream(uri)!!.use { fr.lillite.partage.core.files.Fingerprint.of(it, progress = progress) }
        val ed = runCatching {
            cr.openFileDescriptor(uri, "r")!!.use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).channel.use { ch -> fr.lillite.partage.ed2k.Ed2kHasher.hash(ch, r.size) }
            }
        }.getOrNull()
        Prints(name, r.size, r, ed?.md4Hex, ed?.aichBase32)
    }

    var virusTotalKey: String?
        get() = engines.fileKeys.virusTotal
        set(v) { engines.fileKeys.virusTotal = v }

    // Built-in update (lot N).
    val updater get() = app.updater
    fun checkUpdate() { viewModelScope.launch { app.updater.check() } }
    fun downloadUpdate(r: fr.lillite.partage.update.Updater.Release, a: fr.lillite.partage.update.Updater.Asset) {
        viewModelScope.launch { app.updater.download(r, a) }
    }
    /** The separate RAR extension (UnRAR): installed, signed by another key, or missing. */
    fun rarExtension(): fr.lillite.partage.files.RarExtension.State = engines.files.rar.state()
    fun installRarExtension() { viewModelScope.launch { app.updater.installExtension() } }
    fun installRarUnchecked() { viewModelScope.launch { app.updater.installUnchecked(fr.lillite.partage.update.Updater.Extension.RAR) } }
    fun openRarExtensionAbout() { runCatching { app.startActivity(engines.files.rar.aboutIntent()) } }

    /** The update window (shown by itself in the app): closed with « Plus tard » until the app is opened again. */
    private val _updateWindowClosed = MutableStateFlow(false)
    val updateWindowClosed: StateFlow<Boolean> = _updateWindowClosed
    /** True once the user pressed « Télécharger et installer » in the window: its failures are then shown there. */
    private val _updateFromWindow = MutableStateFlow(false)
    val updateFromWindow: StateFlow<Boolean> = _updateFromWindow
    fun checkUpdateOnOpen() { viewModelScope.launch { app.updater.checkOnOpen() } }
    fun updateLater() { _updateWindowClosed.value = true }
    /** « Masquer » during a download or an installation: the window comes back if it fails or needs the user. */
    private val _updateWindowHidden = MutableStateFlow(false)
    val updateWindowHidden: StateFlow<Boolean> = _updateWindowHidden
    fun hideUpdateWindow() { _updateWindowHidden.value = true }
    fun ignoreUpdate(tag: String) { app.updater.ignore(tag); _updateWindowClosed.value = true }
    fun downloadAndInstallUpdate(r: fr.lillite.partage.update.Updater.Release, a: fr.lillite.partage.update.Updater.Asset) {
        _updateFromWindow.value = true
        _updateWindowHidden.value = false
        viewModelScope.launch { app.updater.downloadAndInstall(r, a) }
    }

    fun installUpdate(f: java.io.File) { viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { app.updater.install(f) } }

    private val _settingsPage = MutableStateFlow<fr.lillite.partage.nav.PageAsk?>(null)

    /** A settings page (empty: the list, with its query typed in its search field) asked by a link. */
    val settingsPage: StateFlow<fr.lillite.partage.nav.PageAsk?> = _settingsPage.asStateFlow()

    /**
     * Opens Réglages on [page], a route of the page register (OA-5, OA-90): its own id or an old
     * alias. A route nobody knows opens the settings list instead of an empty page, and is logged.
     */
    fun openSettings(page: String?, query: String = "") {
        // OA-19, OA-20, OA-90: a page of a network now opens in its tab, sub-tab Réglages or Outils
        page?.let { fr.lillite.partage.nav.PageRegistry.networkPlace(it) }?.let { np ->
            openNetworkPage(np.tab, np.sub, if (np.root) null else page, query)
            return
        }
        val known = page == null || fr.lillite.partage.nav.PageRegistry.resolve(page) != null
        if (!known) fr.lillite.partage.core.Journal.w("Réglages", "page inconnue : $page, liste des réglages ouverte")
        val jump = nav.leave(Tabs.SETTINGS)
        // asked just after another link that did not open yet: the place left is the first one's
        val first = _settingsPage.value?.takeIf { jump.from == null }
        _settingsPage.value = fr.lillite.partage.nav.PageAsk((if (known) page else null).orEmpty(), query, jump.from ?: first?.from, first?.keep ?: jump.keep)
        _goTab.value = Tabs.SETTINGS
    }
    fun settingsPageShown() { _settingsPage.value = null }

    /** « Rechercher partout » asked open (OA-36): [query] typed in, [scope] the network it is limited to (null: the whole app). */
    data class FindAsk(val query: String, val scope: String?, val serial: Long, val filters: List<String> = emptyList(), val tab: String? = null, val steps: Int = 0)
    private var findSerial = 0L
    private val _findAsk = MutableStateFlow<FindAsk?>(null)
    val findAsk: StateFlow<FindAsk?> = _findAsk.asStateFlow()
    fun openFind(query: String = "", scope: String? = null, filters: List<String> = emptyList()) {
        _findReturn.value = null
        _findAsk.value = FindAsk(query, scope, ++findSerial, filters)
    }
    fun findClosed() { _findAsk.value = null }

    private val _findReturn = MutableStateFlow<FindAsk?>(null)

    /** OA-31: the search a result was opened from; « Retour » on its page opens it again, with the same input. */
    val findReturn: StateFlow<FindAsk?> = _findReturn.asStateFlow()
    fun findOpened(query: String, scope: String?, filters: List<String>) { _findReturn.value = FindAsk(query, scope, ++findSerial, filters, steps = nav.steps) }
    fun findReturnUsed() { _findReturn.value = null }

    /** The tab the result opened: another tab shown later forgets the return. */
    fun findReturnAt(tab: String) { _findReturn.value = _findReturn.value?.copy(tab = tab) }

    /** The page changed by the user (another tab, page or sub-page): « Retour » no longer leads to the search. */
    fun findPageChanged(tab: String) { _findReturn.value?.tab?.let { if (it != tab) _findReturn.value = null } }

    /** A page asked in a network tab (OA-19, OA-20): [route] null for the sub-tab itself; [from] and [keep]: see `Navigator.Jump`. */
    data class NetworkPage(val tab: String, val sub: String, val route: String?, val query: String, val from: String?, val serial: Long, val keep: Boolean)
    private val _networkPage = MutableStateFlow<NetworkPage?>(null)
    val networkPage: StateFlow<NetworkPage?> = _networkPage.asStateFlow()
    private var networkSerial = 0L

    /** The tab shown now: a page opened from another tab goes back to it (OA-90). */
    val tabNow: String get() = nav.tab
    fun openNetworkPage(tab: String, sub: String, route: String? = null, query: String = "") {
        // Recherche and Flux have no sub-tab of pages: the place asked there is a window over them
        val jump = nav.leave(tab, sub.takeIf { tab == Tabs.TORRENTS || tab == Tabs.EMULE })
        _networkPage.value = NetworkPage(tab, sub, route, query, jump.from, ++networkSerial, jump.keep)
        _goTab.value = tab
    }
    private val _goBack = MutableStateFlow<String?>(null)

    /** A tab to go back to (OA-90, OA-93), without recording the page left as the one to come back to. */
    val goBack: StateFlow<String?> = _goBack.asStateFlow()

    /** Back to a [place] of the history (`Navigator`); nothing when a page of the bar was chosen since. */
    fun goBackTo(place: String) { if (nav.backTo(place)) _goBack.value = nav.tab }
    fun goBackShown() { _goBack.value = null }
    fun networkPageShown(serial: Long) { if (_networkPage.value?.serial == serial) _networkPage.value = null }
    fun tabShown() { _goTab.value = null }

    private val clipPrefs by lazy { app.getSharedPreferences("presse-papiers", android.content.Context.MODE_PRIVATE) }
    private val _clipLink = MutableStateFlow<String?>(null)
    /** A magnet or ed2k link found in the clipboard, offered once (CF-31). */
    val clipLink: StateFlow<String?> = _clipLink.asStateFlow()

    /** Looks at the clipboard text when the app comes back to the front; the same text is never offered twice. */
    fun checkClipboard(text: CharSequence?, force: Boolean = false) {
        // [force]: asked by the « Ajouter le lien copié » tile (CF-73), even if already offered or the option is off.
        if ((!force && !settings.value.clipboardLinks) || text.isNullOrBlank() || text.length > 64 * 1024) return
        val link = CLIP_LINK.find(text)?.value?.trimEnd('.', ',', ';', ')', ']', '"', '\'') ?: run {
            if (force) _message.value = appText(R.string.zf_mvm_aucun_lien_presse)
            return
        }
        val sig = link.hashCode().toString() + ":" + link.length
        if (!force && clipPrefs.getString("dernier", null) == sig) return
        clipPrefs.edit { putString("dernier", sig) }
        if (fr.lillite.partage.core.Links.parse(link) == null) return
        _clipLink.value = link
    }
    fun dismissClip() { _clipLink.value = null }

    /** Adds the clipboard link: magnet to the add screen, ed2k with a preset (or the add dialog's defaults). */
    fun acceptClip(preset: AddPreset?) {
        val link = _clipLink.value ?: return
        _clipLink.value = null
        if (link.startsWith("magnet:", ignoreCase = true)) { openAddLink(link); return }
        val parsed = fr.lillite.partage.core.Links.parse(link)
        if (parsed is fr.lillite.partage.core.ParsedLink.Ed2kFile) ed2kAdd(listOf(link), optionsOf(preset))
        else download(link)
    }

    fun optionsOf(p: AddPreset?): fr.lillite.partage.ed2k.AddOptions =
        if (p == null) fr.lillite.partage.ed2k.AddOptions()
        else fr.lillite.partage.ed2k.AddOptions(
            category = p.category,
            priority = p.priority?.let { n -> fr.lillite.partage.ed2k.Ed2kPriority.entries.firstOrNull { it.name == n } },
            paused = p.paused, sequential = p.sequential,
        )

    fun savePreset(p: AddPreset) = updateEmule { e -> e.copy(addPresets = (e.addPresets.filterNot { it.name == p.name } + p).take(20)) }
    fun removePreset(name: String) = updateEmule { e -> e.copy(addPresets = e.addPresets.filterNot { it.name == name }) }

    /** Free space where downloads land, bytes. */
    fun freeSpace(): Long = runCatching {
        // what Android can really give, clearable caches included
        val sm = app.getSystemService(android.os.storage.StorageManager::class.java)
        sm.getAllocatableBytes(sm.getUuidForPath(engines.downloadRoot))
    }.getOrElse { runCatching { engines.downloadRoot.usableSpace }.getOrDefault(0L) }
    fun totalSpace(): Long = runCatching { engines.downloadRoot.totalSpace }.getOrDefault(0L)

    /** AL-2: true once the first launch is over: the activity then asks for the permissions still missing, once. */
    val askPermissions = MutableStateFlow(false)

    /** AL-2: the permissions already answered in the assistant: a refusal there is not asked again when it closes. */
    val permissionsAnswered = mutableSetOf<String>()

    /**
     * « Passer » or « Commencer ». AL-1: the first time, the networks start here, as at any other
     * opening (nothing did before the app was left and opened again). « Revoir l'assistant » on an
     * app already in use starts nothing and asks nothing: networks stopped by hand stay stopped.
     */
    fun finishOnboarding() {
        val first = fr.lillite.partage.nav.AppTour.ID !in settings.value.tourSeen
        update { it.copy(onboardingDone = true, newsSeen = WhatsNew.titles(app), tourSeen = it.tourSeen + fr.lillite.partage.nav.AppTour.ID) }
        if (!first) return
        startOnOpen()
        askPermissions.value = true
    }

    /** OA-76: the tour of the reorganisation shown (or skipped); « Revoir la visite guidée » shows it again. */
    fun tourDone() = update { it.copy(tourSeen = it.tourSeen + fr.lillite.partage.nav.AppTour.ID) }
    fun tourAgain() = update { it.copy(tourSeen = it.tourSeen - fr.lillite.partage.nav.AppTour.ID) }

    /** OA-75, OA-76: « Y aller »: a tab, a page of the register, or « Rechercher partout ». */
    fun goToTarget(target: String) {
        when {
            target == fr.lillite.partage.nav.NewsLinks.FIND -> openFind()
            target.startsWith("tab:") -> goTo(target.removePrefix("tab:"))
            target.startsWith("route:") -> openSettings(target.removePrefix("route:"))
        }
    }
    /** The sections that came with the installed version, marked « Nouveau » in the history until the next update. */
    val newsFresh: Set<String> = app.prefs.settings.value.let { WhatsNew.fresh(app, it.newsSeen, it.onboardingDone) }
    fun newsShown(titles: List<String>) = update { it.copy(newsSeen = (it.newsSeen + titles).distinct()) }

    private companion object {
        val CLIP_LINK = Regex("(magnet:\\?[^\\s<>\"]+|ed2k://\\|[^\\s<>\"]+)", RegexOption.IGNORE_CASE)
        const val MAX_SEARCH_TABS = 8
        /** Longest wait for titles still coming in, once « Chercher les fichiers » is touched (OE-26). */
        const val TITLES_WAIT_MS = 3_000L
        /** Results loaded before the user moves through the pages: three pages of 20, the sources' first pages give more. */
        const val INITIAL_DEMAND = 60
    }
}

/** RS-111: the most the user may keep free after an import of a list (GB, and % of the storage). */
internal const val IMPORT_MIN_FREE_GB_MAX = 50
internal const val IMPORT_PERCENT_MAX = 50

/** RS-104: the highest daily cap of the enrichment. */
internal const val ENRICH_PER_DAY_MAX = 1_000_000

/** RS-109: the largest index size offered (torrents). */
internal const val INDEX_MAX_TORRENTS_MAX = 50_000_000

/** RS-103: the longest pace of the updates of the lists (days). */
internal const val LIST_UPDATE_DAYS_MAX = 365
