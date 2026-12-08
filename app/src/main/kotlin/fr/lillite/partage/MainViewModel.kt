package fr.lillite.partage

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSnapshot
import fr.lillite.partage.core.TransferInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PartageApp
    val engines get() = app.engines
    val settings get() = app.prefs.settings
    val link get() = app.link
    val transfers: StateFlow<List<TransferInfo>> get() = app.engines.transfers
    val torrentStatus get() = app.engines.torrent.status
    val ed2kStatus get() = app.engines.ed2k.status

    private val _search = MutableStateFlow<SearchSnapshot?>(null)
    val search: StateFlow<SearchSnapshot?> = _search.asStateFlow()
    private var searchJob: Job? = null

    /** A link or file opened from another app, waiting for the user's confirmation. */
    sealed interface Pending {
        val label: String
        data class Link(val link: String, override val label: String) : Pending
        class Torrent(val bytes: ByteArray, override val label: String) : Pending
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
    )

    private val _addRequest = MutableStateFlow<AddRequest?>(null)
    val addRequest: StateFlow<AddRequest?> = _addRequest.asStateFlow()
    private var metadataJob: Job? = null

    /** Opens the add screen for a magnet or a .torrent address; the files appear once the metadata arrives. */
    fun openAddLink(link: String, label: String? = null) {
        val parsed = fr.lillite.partage.core.Links.parse(link.trim())
        if (parsed !is fr.lillite.partage.core.ParsedLink.Magnet && parsed !is fr.lillite.partage.core.ParsedLink.TorrentUrl) {
            download(link, label)
            return
        }
        ensureRunning()
        val name = label ?: (parsed as? fr.lillite.partage.core.ParsedLink.Magnet)?.name ?: "Torrent"
        val magnet = (parsed as? fr.lillite.partage.core.ParsedLink.Magnet)?.raw
        _addRequest.value = AddRequest(magnet = magnet, label = name, loading = true)
        metadataJob?.cancel()
        metadataJob = viewModelScope.launch {
            val result = runCatching {
                if (!engines.started) engines.start()
                if (magnet != null) engines.torrent.fetchMetadata(magnet, timeoutSeconds = 90)
                else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    engines.torrent.preview(engines.torrent.fetchTorrent((parsed as fr.lillite.partage.core.ParsedLink.TorrentUrl).url))
                }
            }
            _addRequest.value = _addRequest.value?.copy(
                preview = result.getOrNull(),
                loading = false,
                error = result.exceptionOrNull()?.message
                    ?: if (result.getOrNull() == null) "Aucun pair n'a encore envoyé la liste des fichiers. Vous pouvez ajouter le torrent quand même." else null,
            )
        }
    }

    fun openAddFile(bytes: ByteArray) {
        ensureRunning()
        _addRequest.value = runCatching { engines.torrent.preview(bytes) }.fold(
            { AddRequest(magnet = null, label = it.name, preview = it) },
            { AddRequest(magnet = null, label = "Fichier .torrent", error = it.message ?: "Fichier invalide") },
        )
    }

    fun cancelAdd() {
        metadataJob?.cancel()
        _addRequest.value = null
    }

    fun confirmAdd(opts: fr.lillite.partage.bittorrent.AddOptions) {
        val r = _addRequest.value ?: return
        metadataJob?.cancel()
        _addRequest.value = null
        viewModelScope.launch {
            _message.value = runCatching {
                if (!engines.started) engines.start()
                when {
                    r.magnet != null -> engines.torrent.addMagnet(r.magnet, opts)
                    r.preview != null -> engines.torrent.addTorrentBytesEx(r.preview.torrentBytes, opts)
                    else -> error("Rien à ajouter")
                }
            }.fold(
                { if (it.duplicate) "Déjà présent : trackers fusionnés" else "Ajouté : " + r.label },
                { "Échec : " + (it.message ?: "erreur") },
            )
        }
    }

    val torrents get() = engines.torrent.torrents
    val bt get() = engines.torrent
    fun defaultSavePath(): String = engines.btDownloadDir.absolutePath
    fun copyMessage(text: String) { _message.value = text }

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun ensureRunning() {
        TransferService.start(app)
    }

    fun search(text: String, category: Category) {
        if (text.isBlank()) return
        ensureRunning()
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            engines.search().run(SearchQuery(text.trim(), category)).collect { _search.value = it }
        }
    }

    fun cancelSearch() { searchJob?.cancel() }

    fun download(hit: MergedHit) = openAddLink(hit.best.link, hit.title)

    fun download(link: String, label: String? = null) {
        ensureRunning()
        viewModelScope.launch {
            _message.value = runCatching { engines.download(link) }
                .fold({ "Ajouté : " + (label ?: "téléchargement") }, { "Échec : " + (it.message ?: "erreur") })
        }
    }

    fun addTorrentFile(bytes: ByteArray) {
        ensureRunning()
        viewModelScope.launch {
            _message.value = runCatching { engines.addTorrentFile(bytes) }
                .fold({ "Torrent ajouté" }, { "Échec : " + (it.message ?: "erreur") })
        }
    }

    fun pause(t: TransferInfo) = engines.engineFor(t).pause(t.id)
    fun resume(t: TransferInfo) = engines.engineFor(t).resume(t.id)
    fun remove(t: TransferInfo, deleteFiles: Boolean) = engines.engineFor(t).remove(t.id, deleteFiles)

    fun update(change: (UserSettings) -> UserSettings) {
        app.prefs.update(change)
        engines.applySettings()
    }

    fun btSettings(): fr.lillite.partage.bittorrent.BtSettings = engines.btSettings()

    fun updateBt(change: (fr.lillite.partage.bittorrent.BtSettings) -> fr.lillite.partage.bittorrent.BtSettings) =
        update { it.copy(bt = change(it.bt ?: engines.btSettings())) }

    fun messageShown() { _message.value = null }
}
