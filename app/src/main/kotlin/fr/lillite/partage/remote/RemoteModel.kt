package fr.lillite.partage.remote

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.lillite.partage.SeedboxStore
import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxRefused
import fr.lillite.partage.search.seedbox.remote.RemoteClient
import fr.lillite.partage.search.seedbox.remote.RemoteFile
import fr.lillite.partage.search.seedbox.remote.RemotePeer
import fr.lillite.partage.search.seedbox.remote.RemotePolling
import fr.lillite.partage.search.seedbox.remote.RemoteRefusals
import fr.lillite.partage.search.seedbox.remote.RemoteStatus
import fr.lillite.partage.search.seedbox.remote.RemoteTorrent
import fr.lillite.partage.search.seedbox.remote.RemoteTracker
import fr.lillite.partage.search.seedbox.remote.Remotes
import fr.lillite.partage.search.seedbox.remote.UntrustedCertificate
import fr.lillite.partage.search.seedbox.remote.untrustedIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * LE-37..LE-40, LE-44: the page « Clients distants ». The clients are the qBittorrent and
 * Transmission entries of the Seedbox list; the list of the chosen one is read every 2 s, and only
 * while the page is on screen ([visible]); a client that refuses the password is not asked again
 * by itself ([RemoteRefusals]).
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
        /** The client refused the password or this phone: nothing is asked until the user does. */
        val refused: Boolean = false,
        /** LE-44: a certificate to trust, or that changed. */
        val untrusted: UntrustedCertificate? = null,
        val loading: Boolean = false,
        /** The file priorities the client knows (qBittorrent has no « low »). */
        val priorities: List<fr.lillite.partage.search.seedbox.remote.RemotePriority> = fr.lillite.partage.search.seedbox.remote.RemotePriority.entries,
    )

    private val _view = MutableStateFlow(View())
    val view: StateFlow<View> = _view.asStateFlow()

    private val refusals = RemoteRefusals.shared
    private val polling = RemotePolling(refusals)

    @Volatile private var onScreen = false
    private var poll: Job? = null
    private var client: Pair<SeedboxConfig, RemoteClient>? = null

    /** The client for [id], made again when its settings (address, password, pin) changed. */
    @Synchronized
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
        onScreen = on
        if (on) {
            restart()
        } else {
            poll?.cancel()
            poll = null
        }
    }

    /** « Réessayer »: asked again now, even after a refusal. */
    fun retry() {
        store.list.value.firstOrNull { it.id == _view.value.id }?.let(refusals::forget)
        _view.update { it.copy(error = null, refused = false, loading = true) }
        restart()
    }

    private fun restart() {
        poll?.cancel()
        val id = _view.value.id ?: clients.value.firstOrNull()?.id ?: return
        if (_view.value.id == null) _view.value = View(id = id, loading = true)
        poll = viewModelScope.launch(Dispatchers.IO) {
            // a client removed from the Seedbox list: nothing of it stays on screen
            val c = store.list.value.firstOrNull { it.id == id } ?: return@launch _view.update { v -> if (v.id == id) View() else v }
            // a certificate to accept stops the reading until the user answers; another client chosen or this one removed too
            polling.run(c, { refresh(id) }) { _view.value.untrusted == null && _view.value.id == id }
            // refused now, before, or to an action or to the watch of finished downloads
            _view.update { it.refusedBy(id, refusals.of(c)) }
        }
    }

    /** One reading shown on the page; its error, or null. */
    private suspend fun refresh(id: String): Throwable? {
        // a client removed from the Seedbox list: nothing of it stays on screen
        val c = clientOf(id)
        if (c == null) {
            _view.update { v -> if (v.id == id) View() else v }
            return null
        }
        return runCatching { c.status() to c.torrents() }
            .onSuccess { (st, list) -> _view.update { v -> if (v.id == id) v.copy(status = st, torrents = list, error = null, refused = false, untrusted = null, loading = false, priorities = c.priorities) else v } }
            .onFailure { e ->
                if (e is CancellationException) throw e
                _view.update { v -> if (v.id == id) v.copy(error = e.message ?: e.javaClass.simpleName, refused = e is SeedboxRefused, untrusted = untrustedIn(e), loading = false) else v }
            }
            .exceptionOrNull()
    }

    /** LE-44: the user trusts the certificate shown; only that one is accepted from now on. */
    fun trust(fingerprint: String) {
        val id = _view.value.id ?: return
        val c = store.list.value.firstOrNull { it.id == id } ?: return
        store.save(c.copy(certPin = fingerprint))
        _view.update { it.copy(untrusted = null, error = null, loading = true) }
        restart()
    }

    fun dismissCertificate() {
        _view.update { it.copy(untrusted = null) }
    }

    /** One action on the chosen client, then the list read again; [done] gets the error, or null. */
    fun act(done: (String?) -> Unit = {}, what: suspend RemoteClient.() -> Unit) {
        val id = _view.value.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val c = clientOf(id) ?: return@launch
            val cfg = store.list.value.firstOrNull { it.id == id } ?: return@launch
            val wasRefused = refusals.of(cfg) != null
            val failure = runCatching { c.what() }.exceptionOrNull()
            val error = failure?.let { it.message ?: it.javaClass.simpleName }
            if (refusals.note(cfg, failure)) {
                // refused: said on the page, not asked a second time
                _view.update { it.refusedBy(id, refusals.of(cfg)) }
            } else if (!wasRefused || failure == null) {
                val troubled = wasRefused || _view.value.error != null
                val again = refresh(id)
                refusals.note(cfg, again)
                // it answers again: the list follows again now
                if (again == null && troubled) withContext(Dispatchers.Main) { if (onScreen) restart() }
            }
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
        /** A .torrent bigger than this is refused (the biggest real ones are a few MiB). */
        const val MAX_TORRENT = 16 * 1024 * 1024

        /** The error of a refused file, translated by the page. */
        const val TOO_BIG = "trop-gros"
    }
}

/** [why] the client [id] refused, shown with its button; unchanged when it did not, or when another one is shown. */
internal fun RemoteModel.View.refusedBy(id: String, why: String?): RemoteModel.View =
    if (why == null || this.id != id) this else copy(error = why, refused = true, loading = false)

/** LE-45: the option of the chosen client. */
fun RemoteModel.setNotify(on: Boolean) {
    val id = view.value.id ?: return
    store.list.value.firstOrNull { it.id == id }?.let { store.save(it.copy(notifyFinished = on)) }
}

fun RemoteModel.addMagnet(magnet: String, paused: Boolean, done: (String?) -> Unit) =
    act(done) { addMagnet(magnet.trim(), fr.lillite.partage.search.seedbox.SendOptions(paused = paused)) }

/** LE-39: a .torrent picked on the phone: its shown name, at most [RemoteModel.MAX_TORRENT] bytes, read off the main thread. */
fun RemoteModel.addTorrentFile(context: android.content.Context, uri: android.net.Uri, paused: Boolean, done: (String?) -> Unit) = act(done) {
    val r = context.contentResolver
    val name = r.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: "fichier.torrent"
    val bytes = r.openInputStream(uri)?.use { input ->
        val b = input.readNBytesCompat(RemoteModel.MAX_TORRENT + 1)
        if (b.size > RemoteModel.MAX_TORRENT) error(RemoteModel.TOO_BIG)
        b
    } ?: error(RemoteModel.TOO_BIG)
    addTorrent(bytes, name, fr.lillite.partage.search.seedbox.SendOptions(paused = paused))
}

/** At most [n] bytes (InputStream.readNBytes needs Android 13). */
private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(BUFFER)
    while (out.size() < n) {
        val k = read(buf, 0, minOf(buf.size, n - out.size()))
        if (k < 0) break
        out.write(buf, 0, k)
    }
    return out.toByteArray()
}

private const val BUFFER = 8192

fun RemoteModel.setPriority(hash: String, index: Int, p: fr.lillite.partage.search.seedbox.remote.RemotePriority, done: (String?) -> Unit) =
    act(done) { setPriority(hash, listOf(index), p) }
