package fr.lillite.partage.qbt

import android.content.Context
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.python.contrat.PluginVersions
import fr.lillite.partage.python.contrat.ResultLine
import fr.lillite.partage.search.SearchDownloads
import fr.lillite.partage.search.qbt.QbtCatalog
import fr.lillite.partage.search.qbt.QbtCode
import fr.lillite.partage.search.qbt.QbtOrigin
import fr.lillite.partage.search.qbt.QbtPlugin
import fr.lillite.partage.search.qbt.QbtPluginSource
import fr.lillite.partage.search.qbt.QbtRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * The qBittorrent plugins the user installed (LD-39): their code in the app's own files, what
 * they are, and the user's choices. Nothing is installed without the user seeing first what the
 * plugin is, where it comes from and its SHA-256 ([prepare], then [install]).
 */
class QbtPlugins(private val context: Context, val extension: PythonExtension) {
    private val dir = File(context.filesDir, "extensions-qbittorrent").apply { mkdirs() }
    private val codeDir = File(dir, "code").apply { mkdirs() }
    private val index = File(dir, "extensions.json")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val serializer = ListSerializer(QbtPlugin.serializer())

    private val _plugins = MutableStateFlow(
        runCatching { index.takeIf { it.isFile }?.let { json.decodeStored(serializer, it.readText(), it) } }.getOrNull().orEmpty().filter { File(codeDir, it.file).isFile },
    )
    val plugins: StateFlow<List<QbtPlugin>> = _plugins.asStateFlow()

    /** Why the list could not be written, or null: it stays right in memory, for the next write. */
    private fun save(list: List<QbtPlugin>): Throwable? =
        synchronized(this) {
            _plugins.value = list.sortedBy { it.name.lowercase() }
            runCatching { index.writeTextAtomically(json.encodeToString(serializer, _plugins.value)) }
                .onFailure { Journal.w(TAG, "Liste des extensions non enregistrée", it) }.exceptionOrNull()
        }

    /** Codes already read, by file: one copy in memory per plugin, shared by every search. */
    private val codes = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun code(file: String): String? = codes[file] ?: runCatching { File(codeDir, file).readText() }.getOrNull()?.also { codes[file] = it }

    /** A plugin ready to be installed: what the user is shown before saying yes. */
    data class Candidate(val plugin: QbtPlugin, val code: String, val replaces: QbtPlugin?)

    /**
     * Checks [bytes] (our checks, then the extension loads it and says what it is), without
     * installing anything. Throws an [IOException] that says why it is refused.
     */
    suspend fun prepare(file: String, bytes: ByteArray, origin: QbtOrigin, sourceUrl: String?): Candidate = withContext(Dispatchers.IO) {
        val ok = when (val v = QbtCode.check(file, bytes)) {
            is QbtCode.Verdict.Refused -> throw Refused(v.reason)
            is QbtCode.Verdict.Ok -> v
        }
        if (!extension.ready) throw PythonExtension.Unavailable(context.getString(fr.lillite.partage.R.string.qbt_err_absente))
        val info = try {
            extension.check(file, ok.code)
        } catch (e: PythonExtension.Unavailable) {
            throw e
        } catch (e: IOException) {
            // its top level ran in the shared Python: a clean process for the next one
            extension.reset()
            throw RefusedByPython(e.message.orEmpty(), e)
        }
        val old = _plugins.value.firstOrNull { it.file == file }
        Candidate(
            QbtPlugin(
                file = file, name = info.name, site = info.site, version = ok.header.version, authors = ok.header.authors,
                categories = info.categories, downloads = info.downloads, sha256 = ok.sha256, size = bytes.size,
                origin = origin, sourceUrl = sourceUrl, enabled = old?.enabled ?: true, localNetwork = old?.localNetwork ?: false,
                installed = System.currentTimeMillis(),
            ),
            ok.code, old,
        )
    }

    /** Installs (or updates) [c], once the user said yes. */
    fun install(c: Candidate) {
        val f = File(codeDir, c.plugin.file)
        val oldCode = code(c.plugin.file)
        f.writeTextAtomically(c.code)
        codes[c.plugin.file] = c.code
        synchronized(this) {
            val before = _plugins.value
            save(before.filter { it.file != c.plugin.file } + c.plugin)?.let { why ->
                // gone at the next start: refused now, and what was there before comes back
                _plugins.value = before
                if (oldCode == null) {
                    codes.remove(c.plugin.file)
                    f.delete()
                } else {
                    codes[c.plugin.file] = oldCode
                    runCatching { f.writeTextAtomically(oldCode) }
                }
                throw IOException(why.message, why)
            }
        }
        Journal.i(TAG, "${c.plugin.name} ${c.plugin.version.orEmpty()} installée (${c.plugin.origin}, SHA-256 ${c.plugin.sha256.take(12)}…)")
    }

    fun remove(file: String) {
        File(codeDir, file).delete()
        codes.remove(file)
        synchronized(this) { save(_plugins.value.filter { it.file != file }) }
    }

    fun setEnabled(file: String, on: Boolean) { change(file) { it.copy(enabled = on) } }

    fun setLocalNetwork(file: String, on: Boolean) { change(file) { it.copy(localNetwork = on) } }

    /** Read, changed and written under one lock: parallel searches and the user's switches never undo each other. */
    private fun change(file: String, f: (QbtPlugin) -> QbtPlugin) {
        synchronized(this) { save(_plugins.value.map { if (it.file == file) f(it) else it }) }
    }

    private fun noteError(file: String, error: String?) {
        synchronized(this) {
            val p = _plugins.value.firstOrNull { it.file == file } ?: return
            if (p.lastError != error) change(file) { it.copy(lastError = error) }
        }
    }

    /** The newer version of each installed plugin in [catalog] (same file name, same origin). */
    fun updates(catalog: List<QbtCatalog.Entry>): Map<String, QbtCatalog.Entry> = _plugins.value.mapNotNull { p ->
        if (p.origin != QbtOrigin.OFFICIAL && p.origin != QbtOrigin.UNOFFICIAL) return@mapNotNull null
        val e = catalog.firstOrNull { it.file == p.file && it.origin == p.origin && (p.sourceUrl == null || it.download == p.sourceUrl || p.origin == QbtOrigin.OFFICIAL) }
            ?: return@mapNotNull null
        if (PluginVersions.newer(e.version, p.version)) p.file to e else null
    }.toMap()

    /** Runs the plugins through the extension, and keeps each one's last error for its line. */
    private val runner = object : QbtRunner {
        override suspend fun search(plugin: QbtPlugin, code: String, words: String, category: String, hit: (ResultLine) -> Unit) {
            try {
                extension.search(plugin, code, words, category, hit)
                noteError(plugin.file, null)
            } catch (e: IOException) {
                noteError(plugin.file, e.message)
                throw e
            }
        }

        override suspend fun download(plugin: QbtPlugin, code: String, url: String): SearchDownloads.Result =
            extension.download(plugin, code, url)
    }

    /** One search source per enabled plugin, while the extension is installed. */
    fun sources(): List<QbtPluginSource> {
        if (_plugins.value.none { it.enabled } || !extension.ready) return emptyList()
        return _plugins.value.filter { it.enabled }.mapNotNull { p -> code(p.file)?.let { QbtPluginSource(p, it, runner) } }
    }

    /** Our checks refused the file (the screen says why in the user's language). */
    class Refused(val reason: QbtCode.Reason) : IOException(reason.name)

    /** The extension could not load it (a Python error, a missing module): [why] as Python says it. */
    class RefusedByPython(val why: String, cause: Throwable? = null) : IOException(why, cause)

    companion object {
        private const val TAG = "Extensions qBittorrent"
    }
}
