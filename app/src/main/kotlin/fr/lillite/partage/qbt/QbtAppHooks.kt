package fr.lillite.partage.qbt

import android.content.Context
import fr.lillite.partage.Engines
import fr.lillite.partage.TransferService
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.qbtapi.QbtHooks
import fr.lillite.partage.bittorrent.qbtapi.QbtPaths
import fr.lillite.partage.bittorrent.qbtapi.QbtPluginInfo
import fr.lillite.partage.bittorrent.qbtapi.QbtPluginOps
import fr.lillite.partage.bittorrent.qbtapi.QbtRss
import fr.lillite.partage.bittorrent.qbtapi.QbtSearch
import fr.lillite.partage.bittorrent.qbtapi.QbtSearchJobs
import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.core.Journal
import fr.lillite.partage.search.qbt.QbtCatalog
import fr.lillite.partage.search.qbt.QbtOrigin
import fr.lillite.partage.search.qbt.QbtPluginSource
import fr.lillite.partage.webui.WebUiSecrets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking // used on the web server's own thread for each connection only
import java.io.File

/**
 * What only the app knows, for the qBittorrent API (LE-15, LE-16, LE-23): its settings saved when
 * a client changes one, the transfer service stopped by app/shutdown, its RSS and its search with
 * the Python plugins of lot 3c, the API key that a client may ask for (app/rotateAPIKey).
 */
class QbtAppHooks(
    private val context: Context,
    private val engines: Engines,
    private val secrets: WebUiSecrets,
    stateDir: File,
    private val scope: CoroutineScope,
    override val launchTime: Long,
) : QbtHooks {
    override fun shutdown() {
        Journal.i(TAG, "Service de transfert arrêté par app/shutdown")
        TransferService.stopAll(context)
    }

    override val userSettings: BtSettings get() = engines.btSettings()

    override fun changeUserSettings(change: (BtSettings) -> BtSettings) {
        engines.btSettings() // a first launch without saved settings writes the phone's profile
        engines.prefs.update { s -> s.copy(bt = s.bt?.let(change)) }
        // read back at once by the client; the rest (ports, servers) may wait for a network starting again
        engines.applyBitTorrent()
        scope.launch(Dispatchers.IO) { runCatching { engines.applySettings() }.onFailure { Journal.w(TAG, "Réglages non appliqués", it) } }
    }

    override val privateDirs: List<File> = listOf(context.dataDir)

    override val openDirs: List<File> get() = listOf(engines.downloadRoot)

    override fun saveFolderChanged(path: String) {
        engines.prefs.update { it.copy(btFolder = path) }
        engines.refreshFolders()
    }

    override val rss: QbtRss = QbtRssBridge(
        engines.rss,
        stateDir,
        { scope.launch { runCatching { engines.checkRss(force = true) } } },
        { QbtPaths.folder(it, privateDirs, engines.btDownloadDir, openDirs) },
    )

    override val search: QbtSearch = QbtSearchJobs(engines::qbtSearch, PluginOps(engines), scope)

    override fun rotateApiKey(): String = secrets.rotateApiKey()

    override fun deleteApiKey() = secrets.deleteApiKey()

    /** search/plugins and its changes on the app's sources and its Python plugins (ADMIN right only). */
    private class PluginOps(private val engines: Engines) : QbtPluginOps {
        private val plugins get() = engines.qbt

        override fun list(): List<QbtPluginInfo> = engines.qbtSearchSources().map { (src, on) ->
            val p = (src as? QbtPluginSource)?.plugin
            QbtPluginInfo(
                name = src.name,
                fullName = p?.name ?: src.name,
                url = p?.site.orEmpty(),
                version = p?.version.orEmpty(),
                enabled = on,
                categories = p?.categories ?: listOf("all"),
            )
        }

        // the API answers on the web server's own thread for this connection
        override fun install(sources: List<String>) = runBlocking {
            sources.forEach { url ->
                if (!url.startsWith("https://")) throw HttpError(400, "Seules les adresses https:// sont acceptées : $url")
                val file = url.substringAfterLast('/').substringBefore('?')
                val c = plugins.prepare(file, QbtCatalog.fetchCode(url), QbtOrigin.LINK, url)
                plugins.install(c)
                Journal.i(TAG, "Extension ${c.plugin.name} installée par search/installPlugin")
            }
        }

        override fun uninstall(names: List<String>) = names.forEach { n ->
            val p = plugins.plugins.value.firstOrNull { it.name == n || it.file == n } ?: throw HttpError(409, "Extension introuvable : $n")
            plugins.remove(p.file)
        }

        override fun enable(names: List<String>, on: Boolean) {
            names.forEach { n -> plugins.plugins.value.firstOrNull { it.name == n || it.file == n }?.let { plugins.setEnabled(it.file, on) } }
            // the app's own switch for every source, plugins included (Réseaux et sources)
            engines.prefs.update { it.copy(disabledSources = if (on) it.disabledSources - names.toSet() else it.disabledSources + names) }
        }

        // the API answers on the web server's own thread for this connection
        override fun update() = runBlocking {
            val catalog = runCatching { QbtCatalog.fetchOfficial() }.getOrDefault(emptyList()) + runCatching { QbtCatalog.fetchUnofficial() }.getOrDefault(emptyList())
            plugins.updates(catalog).forEach { (file, e) ->
                runCatching { plugins.install(plugins.prepare(file, QbtCatalog.fetchCode(e.download), e.origin, e.download)) }
                    .onFailure { Journal.w(TAG, "Mise à jour de $file impossible : ${it.message}") }
            }
        }
    }

    private companion object {
        const val TAG = "Interface web"
    }
}
