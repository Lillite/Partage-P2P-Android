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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The page « Extensions de recherche qBittorrent » (LD-39): what it shows and what it does. */
class QbtPluginsModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PartageApp
    private val store: QbtPlugins get() = app.engines.qbt
    val plugins: StateFlow<List<QbtPlugin>> get() = store.plugins
    val install: StateFlow<Updater.ExtensionState> get() = app.updater.pythonExtension

    fun extensionState(): PythonExtension.State = store.extension.state()

    fun aboutIntent() = store.extension.aboutIntent()

    fun installExtension() { viewModelScope.launch { app.updater.installExtension(Updater.Extension.PYTHON) } }

    /** Python's version, once the extension answered (null while unknown or when it cannot start). */
    private val _python = MutableStateFlow<String?>(null)
    val python: StateFlow<String?> = _python.asStateFlow()

    fun askPython() {
        if (!store.extension.ready) return
        viewModelScope.launch { _python.value = runCatching { store.extension.hello() }.getOrNull() }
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

    private fun prepare(block: suspend () -> QbtPlugins.Candidate) {
        _pending.value = Pending.Checking
        viewModelScope.launch { _pending.value = runCatching { block() }.fold({ Pending.Ask(it) }, { Pending.Refused(it) }) }
    }

    fun confirm() {
        val ask = _pending.value as? Pending.Ask ?: return
        store.install(ask.candidate)
        _pending.value = null
    }

    fun dismiss() { _pending.value = null }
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
