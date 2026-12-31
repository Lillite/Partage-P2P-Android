package fr.lillite.partage.qbt

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.lillite.partage.PartageApp
import fr.lillite.partage.python.contrat.PythonContract
import fr.lillite.partage.search.qbt.QbtCatalog
import fr.lillite.partage.search.qbt.QbtOrigin
import fr.lillite.partage.search.qbt.QbtPlugin
import fr.lillite.partage.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The page « Extensions de recherche qBittorrent » (LD-39): what it shows and what it does. */
class QbtPluginsModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PartageApp
    private val store: QbtPlugins get() = app.engines.qbt
    val plugins: StateFlow<List<QbtPlugin>> get() = store.plugins
    val install: StateFlow<Updater.ExtensionState> get() = app.updater.pythonExtension

    /** The extension's state, looked up away from the main thread (the package manager is a binder call). */
    private val _state = MutableStateFlow<PythonExtension.State?>(null)
    val state: StateFlow<PythonExtension.State?> = _state.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                val now = runCatching { store.extension.state() }.getOrNull()
                if (now != _state.value) {
                    _state.value = now
                    // on the main thread, like a retry: one question at a time
                    if (now is PythonExtension.State.Ready) withContext(Dispatchers.Main) { askPython() }
                }
                kotlinx.coroutines.delay(STATE_EVERY_MS)
            }
        }
    }

    fun aboutIntent() = store.extension.aboutIntent()

    fun installUnchecked() { viewModelScope.launch { app.updater.installUnchecked(Updater.Extension.PYTHON) } }
    fun installExtension() { viewModelScope.launch { app.updater.installExtension(Updater.Extension.PYTHON) } }

    /** Python as the extension answers: starting, its version, or why it does not start (with a retry). */
    sealed interface PythonCheck {
        data object Starting : PythonCheck
        data class Ok(val version: String) : PythonCheck
        data class Failed(val why: String) : PythonCheck
    }

    private val _python = MutableStateFlow<PythonCheck>(PythonCheck.Starting)
    val python: StateFlow<PythonCheck> = _python.asStateFlow()

    /** The one question in flight: a new one (retry, extension ready again) replaces it, never races it. */
    private var asking: kotlinx.coroutines.Job? = null

    fun askPython() {
        asking?.cancel()
        _python.value = PythonCheck.Starting
        asking = viewModelScope.launch {
            // bounded as a whole (connection, a process still ending, Python's first start): the page
            // never waits without end, it says why and offers to try again (#206)
            val answer = runCatching { kotlinx.coroutines.withTimeout(HELLO_LIMIT_MS) { store.extension.hello() } }
            val e = answer.exceptionOrNull()
            // replaced by a newer question, or the page closed: nothing to show
            if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            _python.value = answer.fold(
                { PythonCheck.Ok(it) },
                {
                    val why = if (it is kotlinx.coroutines.TimeoutCancellationException) app.getString(fr.lillite.partage.R.string.qbt_err_plus) else it.message
                    PythonCheck.Failed(why ?: it.javaClass.simpleName)
                },
            )
        }
    }

    /** Installed plugins with a newer version in the catalogues; null until looked for. */
    private val _updates = MutableStateFlow<Map<String, QbtCatalog.Entry>?>(null)
    val updates: StateFlow<Map<String, QbtCatalog.Entry>?> = _updates.asStateFlow()

    fun lookForUpdates() {
        viewModelScope.launch {
            val all = runCatching { QbtCatalog.fetchOfficial() }.getOrDefault(emptyList()) +
                runCatching { QbtCatalog.fetchUnofficial() }.getOrDefault(emptyList())
            _updates.value = store.updates(all)
        }
    }

    fun setEnabled(p: QbtPlugin, on: Boolean) = store.setEnabled(p.file, on)

    fun setLocalNetwork(p: QbtPlugin, on: Boolean) = store.setLocalNetwork(p.file, on)

    fun remove(p: QbtPlugin) = store.remove(p.file)

    companion object {
        const val STATE_EVERY_MS = 2_000L

        /** Python's first start (assets unpacked on a slow phone) + the connection + a margin. */
        const val HELLO_LIMIT_MS = PythonExtension.START_MS + PythonLink.CONNECT_MS + PythonLink.DEATH_WAIT_MS + PythonLink.AFTER_DEATH_MS + 15_000L
    }
}

/** Adding a plugin (LD-39): the catalogues, a file, an address; always through the consent dialog. */
class QbtAddModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PartageApp
    private val store: QbtPlugins get() = app.engines.qbt

    sealed interface Catalog {
        data object Loading : Catalog
        data class Shown(val entries: List<QbtCatalog.Entry>) : Catalog
        data class Failed(val why: String) : Catalog
    }

    private val _catalog = MutableStateFlow<Catalog?>(null)
    val catalog: StateFlow<Catalog?> = _catalog.asStateFlow()

    fun openCatalog(origin: QbtOrigin) {
        _catalog.value = Catalog.Loading
        viewModelScope.launch {
            _catalog.value = runCatching {
                if (origin == QbtOrigin.OFFICIAL) QbtCatalog.fetchOfficial() else QbtCatalog.fetchUnofficial()
            }.fold({ Catalog.Shown(it) }, { Catalog.Failed(it.message ?: it.javaClass.simpleName) })
        }
    }

    fun closeCatalog() { _catalog.value = null }

    sealed interface Pending {
        data object Checking : Pending
        data class Ask(val candidate: QbtPlugins.Candidate) : Pending
        data class Refused(val error: Throwable) : Pending
    }

    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending.asStateFlow()

    fun fromCatalog(e: QbtCatalog.Entry) {
        val file = e.file ?: return
        prepare { store.prepare(file, QbtCatalog.fetchCode(e.download), e.origin, e.download) }
    }

    /** An address typed by the user: HTTPS, ending with a « .py » name; false when refused at once. */
    fun fromAddress(text: String): Boolean {
        val url = text.trim().toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return false
        val file = url.pathSegments.lastOrNull()?.takeIf { PythonContract.validFile(it) } ?: return false
        prepare { store.prepare(file, QbtCatalog.fetchCode(url.toString()), QbtOrigin.LINK, url.toString()) }
        return true
    }

    fun fromFile(uri: Uri) {
        prepare {
            val cr = app.contentResolver
            val name = withContext(Dispatchers.IO) {
                cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            } ?: uri.lastPathSegment?.substringAfterLast('/') ?: ""
            val bytes = withContext(Dispatchers.IO) {
                cr.openInputStream(uri)?.use { it.readNBytesCompat(PythonContract.MAX_CODE + 1) } ?: ByteArray(0)
            }
            store.prepare(name, bytes, QbtOrigin.FILE, null)
        }
    }

    private var job: kotlinx.coroutines.Job? = null

    private fun prepare(block: suspend () -> QbtPlugins.Candidate) {
        job?.cancel()
        _pending.value = Pending.Checking
        job = viewModelScope.launch {
            val outcome = runCatching { block() }
            // closed or replaced meanwhile: nothing pops up later, nothing overwrites the newer one
            if (!isActive || _pending.value != Pending.Checking) return@launch
            _pending.value = outcome.fold({ Pending.Ask(it) }, { Pending.Refused(it) })
        }
    }

    fun confirm() {
        val ask = _pending.value as? Pending.Ask ?: return
        // a phone that is full says so in the window, like any other refusal
        _pending.value = runCatching { store.install(ask.candidate) }.fold({ null }, {
            // loaded to be shown, not installed: it leaves Python, as when the window is closed
            store.extension.reset()
            Pending.Refused(it)
        })
    }

    /** Closed without installing: the check in progress stops; a plugin already loaded to be shown leaves Python. */
    fun dismiss() {
        val was = _pending.value
        job?.cancel()
        _pending.value = null
        if (was is Pending.Ask || was == Pending.Checking) store.extension.reset()
    }
}

/** InputStream.readNBytes only exists from Android 13. */
private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
