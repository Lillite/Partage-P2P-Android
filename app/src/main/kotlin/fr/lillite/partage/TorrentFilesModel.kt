package fr.lillite.partage

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.search.SearchDownloads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * « Enregistrer le .torrent », « Partager le .torrent » and « Copier le magnet » for any torrent the
 * user touches: a search result, a feed item, a link opened from another app, the add screen, a
 * torrent of the list. Only additions: downloading in the app works exactly as before.
 *
 * A magnet has no file: its metadata is asked to peers (DHT, trackers), exactly like the add screen
 * does, then the .torrent is written with the magnet's trackers and web seeds.
 *
 * Held by its own view model (one per activity) so that every screen and the host in the root share
 * it without touching the main view model.
 */
class TorrentFilesModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PartageApp
    private val engines get() = app.engines

    enum class Goal { SAVE, SHARE, MAGNET, SEEDBOX }

    /** A .torrent ready to be written somewhere. */
    class Ready(val bytes: ByteArray, val info: TorrentFiles.Info)

    sealed interface Step {
        /** Getting the file: from the site, or from peers for a magnet ([fromPeers]). */
        data class Fetching(val label: String, val fromPeers: Boolean, val sending: Boolean = false) : Step
        /** A private torrent about to leave the device: the user confirms first. */
        class Warn(val ready: Ready?, val magnet: String?, val goal: Goal, val label: String) : Step
        /** The host opens the system's « Enregistrer sous » picker, then calls [write]. */
        class Save(val ready: Ready) : Step
        /** The host opens Android's share sheet with this file. */
        class Share(val file: File, val info: TorrentFiles.Info) : Step
        /** The host opens the folder picker, then calls [writeMany]. */
        class SaveMany(val ids: List<String>) : Step
        /** The host shows the seedboxes to send to: a .torrent ([ready]) or a magnet. */
        class Seedbox(val ready: Ready?, val magnet: String?, val label: String) : Step
    }

    private val _step = MutableStateFlow<Step?>(null)
    val step: StateFlow<Step?> = _step.asStateFlow()
    /** A site asks for a human check (Cloudflare…): the host opens the same page as « Télécharger » does. */
    private val _verify = MutableStateFlow<String?>(null)
    val verify: StateFlow<String?> = _verify.asStateFlow()
    fun verifyShown() { _verify.value = null }
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    private var job: Job? = null
    // What the open picker is for: kept apart from the step so that the picker opens only once.
    private var picking: Ready? = null
    private var pickingMany: List<String>? = null

    fun messageShown() { _message.value = null }

    /** A link as found on any screen: magnet, .torrent address, or a result's page on a site. */
    fun fromLink(link: String, label: String?, goal: Goal) {
        val l = link.trim()
        val magnet = (Links.parse(l) as? ParsedLink.Magnet)
        // A seedbox takes the magnet itself: nothing to ask peers here.
        if (goal == Goal.SEEDBOX && magnet != null) {
            _step.value = Step.Seedbox(null, magnet.raw, label ?: magnet.name.orEmpty())
            return
        }
        // Copying a magnet needs nothing from the network.
        if (goal == Goal.MAGNET && magnet != null) {
            if (magnet.trackers.any(TorrentFiles::isPersonalTracker)) _step.value = Step.Warn(null, magnet.raw, goal, label ?: magnet.name.orEmpty())
            else copy(magnet.raw, sensitive = false)
            return
        }
        run(label ?: magnet?.name ?: "Torrent", fromPeers = magnet != null, goal) { bytesOf(l, goal) }
    }

    /** A .torrent already in hand (the add screen once its file list is known). [magnet]: its trackers are added. */
    fun fromBytes(bytes: ByteArray, magnet: String?, goal: Goal) {
        run("Torrent", fromPeers = false, goal) { withMagnetTrackers(bytes, magnet) }
    }

    /** A torrent of the list, from the file the engine keeps (or rebuilds from its resume data). */
    fun fromTransfer(id: String, label: String, goal: Goal) {
        run(label, fromPeers = false, goal) {
            engines.torrent.exportTorrent(id)
                ?: error(appText(R.string.rq_torrentfilesmodel_fichier_torrent_encore))
        }
    }

    /** Several torrents of the list at once, into a folder the user picks. */
    fun manyTransfers(ids: Collection<String>) {
        if (ids.isNotEmpty()) _step.value = Step.SaveMany(ids.toList())
    }

    /** A page that resolved to a magnet when only the magnet was asked: no need to ask peers for the file. */
    private class MagnetOnly(val magnet: ParsedLink.Magnet) : Exception()

    private fun run(label: String, fromPeers: Boolean, goal: Goal, get: suspend () -> ByteArray) {
        job?.cancel()
        _step.value = Step.Fetching(label, fromPeers)
        // A magnet may need BitTorrent running: started here, on the main thread, while the app is in front.
        if (fromPeers && goal != Goal.MAGNET && goal != Goal.SEEDBOX) runCatching { TransferService.start(app) }
        job = viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { get() }
                val ready = Ready(bytes, TorrentFiles.inspect(bytes))
                proceed(ready, goal, warned = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: MagnetOnly) {
                if (goal == Goal.SEEDBOX) { _step.value = Step.Seedbox(null, e.magnet.raw, label); return@launch }
                if (e.magnet.trackers.any(TorrentFiles::isPersonalTracker)) _step.value = Step.Warn(null, e.magnet.raw, goal, label)
                else { _step.value = null; copy(e.magnet.raw, sensitive = false) }
            } catch (e: fr.lillite.partage.core.NeedsVerification) {
                _step.value = null
                _message.value = e.message
                _verify.value = e.url
            } catch (e: Exception) {
                // Never the raw error in the log or on screen: it may hold a .torrent address with its passkey.
                val why = Journal.redact(e.message ?: e.javaClass.simpleName)
                Journal.w(TAG, "Fichier .torrent impossible : $why")
                _step.value = null
                _message.value = appText(R.string.rq_torrentfilesmodel_fichier_torrent_impossible, why)
            }
        }
    }

    /** Runs inside [job], so « Annuler » also stops writing the file to share. */
    private suspend fun proceed(ready: Ready, goal: Goal, warned: Boolean) {
        val personal = ready.info.isPersonal
        // Saving on the device or sending to one's own seedbox: the normal use of a private torrent.
        if (personal && !warned && goal != Goal.SAVE && goal != Goal.SEEDBOX) {
            _step.value = Step.Warn(ready, null, goal, ready.info.name)
            return
        }
        when (goal) {
            Goal.SAVE -> _step.value = Step.Save(ready)
            Goal.SEEDBOX -> _step.value = Step.Seedbox(ready, null, ready.info.name)
            Goal.MAGNET -> { _step.value = null; copy(ready.info.magnet(), personal) }
            Goal.SHARE -> {
                val file = try {
                    withContext(Dispatchers.IO) { shareFile(ready) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _step.value = null
                    _message.value = appText(R.string.rq_torrentfilesmodel_partage_impossible, Journal.redact(e.message ?: appText(R.string.rq_torrentfilesmodel_erreur)))
                    return
                }
                _step.value = Step.Share(file, ready.info)
            }
        }
    }

    /** The user read the private-torrent warning and goes on. */
    fun confirmWarning() {
        val w = _step.value as? Step.Warn ?: return
        when {
            w.ready != null -> {
                // The warning leaves the screen at once: a second tap does nothing.
                _step.value = Step.Fetching(w.label, fromPeers = false)
                job?.cancel()
                job = viewModelScope.launch { proceed(w.ready, w.goal, warned = true) }
            }
            w.magnet != null -> { _step.value = null; copy(w.magnet, sensitive = true) }
            else -> _step.value = null
        }
    }

    // ---- Seedbox ----

    val seedboxes: SeedboxStore get() = app.seedboxes

    /** Sends the torrent of the current step to the ticked seedboxes; one message per seedbox. */
    fun sendToSeedboxes(targets: List<fr.lillite.partage.search.seedbox.SeedboxConfig>, options: (fr.lillite.partage.search.seedbox.SeedboxConfig) -> fr.lillite.partage.search.seedbox.SendOptions) {
        val s = _step.value as? Step.Seedbox ?: return
        if (targets.isEmpty()) return
        _step.value = Step.Fetching(s.label, fromPeers = false, sending = true)
        seedboxes.used(targets.map { it.id })
        job?.cancel()
        job = viewModelScope.launch {
            val lines = targets.map { c ->
                val r = runCatching {
                    val client = fr.lillite.partage.search.seedbox.Seedboxes.client(c)
                    if (s.ready != null) client.sendTorrent(s.ready.bytes, s.ready.info.fileName, options(c))
                    else client.sendMagnet(s.magnet!!, options(c))
                }
                r.exceptionOrNull()?.let { if (it is CancellationException) throw it }
                r.fold(
                    {
                        when (it) {
                            fr.lillite.partage.search.seedbox.SendResult.Duplicate -> appText(R.string.rq_torrentfilesmodel_deja_present, c.name)
                            fr.lillite.partage.search.seedbox.SendResult.AddedWithoutLabel -> appText(R.string.rq_torrentfilesmodel_envoye_etiquette_non, c.name)
                            fr.lillite.partage.search.seedbox.SendResult.Added -> appText(R.string.rq_torrentfilesmodel_envoye, c.name)
                        }
                    },
                    { appText(R.string.rq_torrentfilesmodel_nom_raison, c.name, Journal.redact(it.message ?: appText(R.string.rq_torrentfilesmodel_echec))) },
                ).also { Journal.i(TAG, "Seedbox ${c.kind.label} : $it") }
            }
            ensureActive()
            _step.value = null
            _message.value = lines.joinToString("\n")
        }
    }

    fun cancel() {
        job?.cancel()
        _step.value = null
    }

    /** The share sheet was opened (or could not be). */
    fun shared() { _step.value = null }

    /** The host opened the picker of the current step: its result comes to [write] or [writeMany]. */
    fun pickerOpened() {
        when (val s = _step.value) {
            is Step.Save -> picking = s.ready
            is Step.SaveMany -> pickingMany = s.ids
            else -> return
        }
        _step.value = null
    }

    /** Called with the place the user picked in « Enregistrer sous ». */
    fun write(uri: Uri?) {
        val ready = picking ?: (_step.value as? Step.Save)?.ready ?: return
        picking = null
        if (_step.value is Step.Save) _step.value = null
        if (uri == null) return
        viewModelScope.launch {
            _message.value = runCatching {
                withContext(Dispatchers.IO) {
                    val out = runCatching { app.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
                        ?: app.contentResolver.openOutputStream(uri, "w") ?: error(appText(R.string.rq_torrentfilesmodel_emplacement_refuse))
                    out.use { it.write(ready.bytes) }
                }
            }.fold(
                {
                    appText(R.string.rq_torrentfilesmodel_fichier_torrent_enregistre) + ready.info.fileName +
                        if (ready.info.isPersonal) appText(R.string.rq_torrentfilesmodel_torrent_prive_cle) else ""
                },
                { appText(R.string.rq_torrentfilesmodel_enregistrement_impossible, Journal.redact(it.message ?: appText(R.string.rq_torrentfilesmodel_erreur))) },
            )
        }
    }

    /** Called with the folder the user picked for several torrents. */
    fun writeMany(tree: Uri?) {
        val ids = pickingMany ?: (_step.value as? Step.SaveMany)?.ids ?: return
        pickingMany = null
        if (_step.value is Step.SaveMany) _step.value = null
        if (tree == null) return
        viewModelScope.launch {
            val (ok, failed) = withContext(Dispatchers.IO) {
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                var ok = 0
                val failed = mutableListOf<String>()
                ids.forEach { id ->
                    runCatching {
                        val bytes = engines.torrent.exportTorrent(id) ?: error(appText(R.string.rq_torrentfilesmodel_encore_liste_fichiers))
                        val name = TorrentFiles.inspect(bytes).fileName
                        val doc = DocumentsContract.createDocument(app.contentResolver, parent, MIME, name) ?: error(appText(R.string.rq_torrentfilesmodel_dossier_refuse))
                        app.contentResolver.openOutputStream(doc, "w")!!.use { it.write(bytes) }
                    }.onSuccess { ok++ }.onFailure { failed += id.take(8) + " (" + Journal.redact(it.message ?: appText(R.string.rq_torrentfilesmodel_erreur)) + ")" }
                }
                ok to failed
            }
            _message.value = appText(R.string.rq_torrentfilesmodel_fichier_torrent_enregistre2, ok) +
                if (failed.isNotEmpty()) appText(R.string.rq_torrentfilesmodel_impossible, failed.size) + failed.take(3).joinToString() else ""
        }
    }

    private suspend fun bytesOf(link: String, goal: Goal): ByteArray {
        if (SearchDownloads.handles(link)) {
            return when (val r = SearchDownloads.resolve(link)) {
                is SearchDownloads.Result.Torrent -> r.bytes
                is SearchDownloads.Result.Magnet -> bytesOf(r.uri, goal)
            }
        }
        return when (val p = Links.parse(link)) {
            is ParsedLink.Magnet -> {
                if (goal == Goal.MAGNET || goal == Goal.SEEDBOX) throw MagnetOnly(p)
                if (!engines.started) engines.start()
                val preview = engines.torrent.fetchMetadata(p.raw, timeoutSeconds = 120)
                    ?: error(appText(R.string.rq_torrentfilesmodel_aucun_pair_encore))
                TorrentFiles.complete(preview.torrentBytes, p.trackers, p.webSeeds)
            }
            is ParsedLink.TorrentUrl -> engines.torrent.fetchTorrent(p.url)
            else -> error(appText(R.string.rq_torrentfilesmodel_lien_torrent))
        }
    }

    private fun withMagnetTrackers(bytes: ByteArray, magnet: String?): ByteArray {
        val m = magnet?.let { Links.parse(it) as? ParsedLink.Magnet } ?: return bytes
        return TorrentFiles.complete(bytes, m.trackers, m.webSeeds)
    }

    private fun shareFile(ready: Ready): File {
        val dir = File(app.cacheDir, "partage/torrents").apply { mkdirs() }
        // Only the last shared files are kept: the share target has read them by then.
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 3_600_000 }?.forEach { it.deleteTree() }
        // One folder per torrent: two torrents with the same name never overwrite each other.
        val own = File(dir, ready.info.v1Hash ?: ready.info.v2Hash ?: "torrent").apply { mkdirs() }
        return File(own, ready.info.fileName).apply { writeBytes(ready.bytes) }
    }

    /** [sensitive]: the magnet holds a personal key, hidden from the clipboard preview (Android 13+). */
    private fun copy(magnet: String, sensitive: Boolean) {
        val clip = ClipData.newPlainText("magnet", magnet)
        if (sensitive && android.os.Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        _message.value = appText(R.string.rq_torrentfilesmodel_lien_magnet_copie)
    }

    companion object {
        const val MIME = "application/x-bittorrent"
        private const val TAG = "Torrent"
    }
}
