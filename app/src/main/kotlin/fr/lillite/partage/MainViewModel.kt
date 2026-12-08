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

    fun download(hit: MergedHit) = download(hit.best.link, hit.title)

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
