package fr.lillite.partage.remote

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.lillite.partage.SeedboxStore
import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.remote.RemoteClient
import fr.lillite.partage.search.seedbox.remote.RemoteFile
import fr.lillite.partage.search.seedbox.remote.RemotePeer
import fr.lillite.partage.search.seedbox.remote.RemoteStatus
import fr.lillite.partage.search.seedbox.remote.RemoteTorrent
import fr.lillite.partage.search.seedbox.remote.RemoteTracker
import fr.lillite.partage.search.seedbox.remote.Remotes
import fr.lillite.partage.search.seedbox.remote.UntrustedCertificate
import fr.lillite.partage.search.seedbox.remote.untrustedIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * LE-37..LE-40, LE-44: the page « Clients distants ». The clients are the qBittorrent and
 * Transmission entries of the Seedbox list; the list of the chosen one is read every 2 s, and only
 * while the page is on screen ([visible]).
 */
class RemoteModel(application: Application) : AndroidViewModel(application) {
    val store: SeedboxStore = SeedboxStore.shared(application)

    val clients: StateFlow<List<SeedboxConfig>> = store.list.map { l -> l.filter { it.kind in Remotes.DRIVEN } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, store.list.value.filter { it.kind in Remotes.DRIVEN })

    /** What the page shows for the chosen client. */
    data class View(
        val id: String? = null,
        val status: RemoteStatus? = null,
        val torrents: List<RemoteTorrent> = emptyList(),
        val error: String? = null,
        /** LE-44: a certificate to trust, or that changed. */
        val untrusted: UntrustedCertificate? = null,
        val loading: Boolean = false,
    )

    private val _view = MutableStateFlow(View())
    val view: StateFlow<View> = _view.asStateFlow()

    private var poll: Job? = null
    private var client: Pair<SeedboxConfig, RemoteClient>? = null

    /** The client for [id], made again when its settings (address, password, pin) changed. */
    private fun clientOf(id: String): RemoteClient? {
        val c = store.list.value.firstOrNull { it.id == id } ?: return null
        client?.let { (cfg, rc) -> if (cfg == c) return rc }
        return Remotes.client(c)?.also { client = c to it }
    }

    fun choose(id: String) {
        if (_view.value.id == id) return
        _view.value = View(id = id, loading = true)
        restart()
    }

    /** The page is on screen (true) or not: the list is only read while it is. */
    fun visible(on: Boolean) {
        if (on) {
            restart()
        } else {
            poll?.cancel()
            poll = null
        }
    }

    private fun restart() {
        poll?.cancel()
        val id = _view.value.id ?: clients.value.firstOrNull()?.id ?: return
        if (_view.value.id == null) _view.value = View(id = id, loading = true)
        poll = viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                refresh(id)
                // a certificate to accept stops the reading until the user answers
                if (_view.value.untrusted != null) break
                delay(REFRESH_MS)
            }
        }
    }

    private suspend fun refresh(id: String) {
        val c = clientOf(id) ?: return
        runCatching { c.status() to c.torrents() }
            .onSuccess { (st, list) -> if (_view.value.id == id) _view.value = _view.value.copy(status = st, torrents = list, error = null, untrusted = null, loading = false) }
            .onFailure { e ->
                if (e is CancellationException) throw e
                if (_view.value.id == id) _view.value = _view.value.copy(error = e.message ?: e.javaClass.simpleName, untrusted = untrustedIn(e), loading = false)
            }
    }

    /** LE-44: the user trusts the certificate shown; only that one is accepted from now on. */
    fun trust(fingerprint: String) {
        val id = _view.value.id ?: return
        val c = store.list.value.firstOrNull { it.id == id } ?: return
        store.save(c.copy(certPin = fingerprint))
        _view.value = _view.value.copy(untrusted = null, error = null, loading = true)
        restart()
    }

    fun dismissCertificate() {
        _view.value = _view.value.copy(untrusted = null)
    }

    fun setNotify(on: Boolean) {
        val id = _view.value.id ?: return
        store.list.value.firstOrNull { it.id == id }?.let { store.save(it.copy(notifyFinished = on)) }
    }

    /** One action on the chosen client, then the list read again; [done] gets the error, or null. */
    fun act(done: (String?) -> Unit = {}, what: suspend RemoteClient.() -> Unit) {
        val id = _view.value.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val c = clientOf(id) ?: return@launch
            val error = runCatching { c.what() }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
            refresh(id)
            withContext(Dispatchers.Main) { done(error) }
        }
    }

    /** LE-40: the detail of one torrent. */
    data class Detail(val files: List<RemoteFile>, val trackers: List<RemoteTracker>, val peers: List<RemotePeer>)

    fun detail(hash: String, done: (Result<Detail>) -> Unit) {
        val id = _view.value.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val c = clientOf(id)
            val r = runCatching { c ?: error("client absent") }.mapCatching { Detail(it.files(hash), it.trackers(hash), it.peers(hash)) }
            withContext(Dispatchers.Main) { done(r) }
        }
    }

    override fun onCleared() {
        poll?.cancel()
    }

    companion object {
        /** LE-38: every 2 s while the page is visible. */
        const val REFRESH_MS = 2_000L
    }
}

fun RemoteModel.addMagnet(magnet: String, paused: Boolean, done: (String?) -> Unit) =
    act(done) { addMagnet(magnet.trim(), fr.lillite.partage.search.seedbox.SendOptions(paused = paused)) }

fun RemoteModel.addTorrent(bytes: ByteArray, name: String, paused: Boolean, done: (String?) -> Unit) =
    act(done) { addTorrent(bytes, name, fr.lillite.partage.search.seedbox.SendOptions(paused = paused)) }

fun RemoteModel.setPriority(hash: String, index: Int, p: fr.lillite.partage.search.seedbox.remote.RemotePriority, done: (String?) -> Unit) =
    act(done) { setPriority(hash, listOf(index), p) }
