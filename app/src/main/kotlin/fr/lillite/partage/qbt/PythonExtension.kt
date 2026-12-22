package fr.lillite.partage.qbt

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.os.ParcelFileDescriptor
import fr.lillite.partage.R
import fr.lillite.partage.core.Journal
import fr.lillite.partage.python.contrat.PythonContract
import fr.lillite.partage.python.contrat.ResultLine
import fr.lillite.partage.search.SearchDownloads
import fr.lillite.partage.search.qbt.QbtPlugin
import fr.lillite.partage.search.qbt.QbtRunner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * The Python extension seen from the app (LD-39): a separate app, without Internet, that runs
 * qBittorrent search plugins. Talks to it through [PythonContract] only, and makes every request a
 * plugin asks for through [QbtHttpBridge], with the app's own protections.
 *
 * One connection is kept while searches run, and a minute after (Python stays warm between two
 * searches); it is opened again on the next search if the extension stopped meanwhile.
 */
class PythonExtension(
    private val context: Context,
    /** Time a plugin gets for one search (qBittorrent gives none: a stuck plugin waits forever there). */
    private val searchMs: Long = SEARCH_MS,
) : QbtRunner {

    sealed interface State {
        /** Not installed; [supported] false on a phone without a 64-bit processor (Python 3.15 needs one). */
        data class Missing(val supported: Boolean) : State

        /** Installed, but signed by another key: it would refuse us, and we it. */
        data object OtherKey : State

        data class Ready(val version: String) : State
    }

    @Suppress("DEPRECATION")
    fun state(): State {
        val pm = context.packageManager
        val info = runCatching { pm.getPackageInfo(PythonContract.PACKAGE, 0) }.getOrNull() ?: return State.Missing(supported())
        if (pm.checkSignatures(context.packageName, PythonContract.PACKAGE) != PackageManager.SIGNATURE_MATCH) return State.OtherKey
        return State.Ready(info.versionName ?: "?")
    }

    val ready: Boolean get() = state() is State.Ready

    /** The extension itself could not be reached (missing, stopped, silent): not a verdict on a plugin. */
    class Unavailable(message: String, cause: Throwable? = null) : IOException(message, cause)

    private val link = PythonLink(context, PythonContract.ACTION) { ready }

    /**
     * Plugins the user allowed this phone and the local network run in a process of their own: a
     * plugin without that permission never shares a Python with one that has it.
     */
    private val local = PythonLink(context, PythonContract.ACTION_LOCAL) { ready }

    private fun linkFor(plugin: QbtPlugin) = if (plugin.localNetwork) local else link

    /** The extension's own page: what it is, and the licences of Python and Chaquopy. */
    fun aboutIntent(): Intent = Intent().setComponent(ComponentName(PythonContract.PACKAGE, "${PythonContract.PACKAGE}.AboutActivity"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * What the extension says of itself: its Python version; throws when it cannot start Python, or
     * when it speaks another version of [PythonContract] (it, or the app, needs updating).
     */
    suspend fun hello(): String {
        val done = CompletableDeferred<Bundle>()
        val b = link.exchange(PythonContract.MSG_HELLO, START_MS, {}, done) { _, m -> done.complete(Bundle(m.data)) }
        val problem = b.getString(PythonContract.KEY_ERROR)
            ?: context.getString(R.string.qbt_err_protocole).takeIf { b.getInt(PythonContract.KEY_PROTOCOL) != PythonContract.PROTOCOL }
            ?: context.getString(R.string.qbt_err_muette).takeIf { !b.getBoolean(PythonContract.KEY_READY) }
        if (problem != null) throw IOException(problem)
        return b.getString(PythonContract.KEY_PYTHON) ?: "?"
    }

    /** What a plugin is, as the extension reads it by loading it. */
    data class Checked(val name: String, val site: String, val categories: List<String>, val downloads: Boolean)

    suspend fun check(file: String, code: String): Checked {
        val done = CompletableDeferred<Bundle>()
        val b = link.exchange(PythonContract.MSG_CHECK, START_MS + MARGIN_MS, {
            putString(PythonContract.KEY_FILE, file)
            putLong(PythonContract.KEY_TIMEOUT_MS, START_MS)
        }, done, QbtHttpBridge(QbtPlugin(file = file, name = file, site = "", sha256 = "", size = code.length, origin = fr.lillite.partage.search.qbt.QbtOrigin.FILE)), code) { _, m ->
            done.complete(Bundle(m.data))
        }
        b.getString(PythonContract.KEY_ERROR)?.let { throw IOException(it) }
        return Checked(
            name = b.getString(PythonContract.KEY_NAME).orEmpty().ifBlank { file.removeSuffix(".py") },
            site = b.getString(PythonContract.KEY_SITE).orEmpty(),
            // empty: the plugin has no categories (nova2 then searches it without one)
            categories = b.getStringArray(PythonContract.KEY_CATEGORIES)?.toList().orEmpty(),
            downloads = b.getBoolean(PythonContract.KEY_DOWNLOADS),
        )
    }

    /** A plugin was refused after its top level ran in the shared Python: a clean process for the next one. */
    fun reset() {
        link.reset()
        local.reset()
    }

    override suspend fun search(plugin: QbtPlugin, code: String, words: String, category: String, hit: (ResultLine) -> Unit) {
        val done = CompletableDeferred<Bundle>()
        val b = linkFor(plugin).exchange(PythonContract.MSG_SEARCH, searchMs + MARGIN_MS, {
            putString(PythonContract.KEY_FILE, plugin.file)
            putString(PythonContract.KEY_QUERY, words)
            putString(PythonContract.KEY_CATEGORY, category)
            putLong(PythonContract.KEY_TIMEOUT_MS, searchMs)
        }, done, QbtHttpBridge(plugin), code) { call, m ->
            when (m.what) {
                PythonContract.MSG_HIT -> onHit(call, m, done, hit)
                PythonContract.MSG_DONE -> done.complete(Bundle(m.data))
            }
        }
        b.getString(PythonContract.KEY_LOG)?.let { Journal.i(TAG, "${plugin.name} : ${it.takeLast(LOG_IN_JOURNAL)}") }
        b.getString(PythonContract.KEY_ERROR)?.let { throw IOException(it) }
    }

    /** One result; past [PythonContract.MAX_HITS] the search ends with an error (a plugin flooding the app). */
    private fun onHit(call: PythonLink.Call, m: Message, done: CompletableDeferred<Bundle>, hit: (ResultLine) -> Unit) {
        if (call.hits.incrementAndGet() > PythonContract.MAX_HITS) {
            done.completeExceptionally(IOException(context.resources.getQuantityString(R.plurals.qbt_err_trop_resultats, PythonContract.MAX_HITS, PythonContract.MAX_HITS)))
            return
        }
        m.data.getString(PythonContract.KEY_LINE)?.takeIf { it.length <= PythonContract.MAX_LINE }?.let { ResultLine.parse(it) }?.let(hit)
    }

    override suspend fun download(plugin: QbtPlugin, code: String, url: String): SearchDownloads.Result {
        val done = CompletableDeferred<Bundle>()
        val b = linkFor(plugin).exchange(PythonContract.MSG_DOWNLOAD, DOWNLOAD_MS + MARGIN_MS, {
            putString(PythonContract.KEY_FILE, plugin.file)
            putString(PythonContract.KEY_URL, url)
            putLong(PythonContract.KEY_TIMEOUT_MS, DOWNLOAD_MS)
        }, done, QbtHttpBridge(plugin), code) { _, m ->
            if (m.what == PythonContract.MSG_DOWNLOAD || m.what == PythonContract.MSG_DONE) done.complete(Bundle(m.data))
        }
        val pipe = pipeIn(b)
        b.getString(PythonContract.KEY_ERROR)?.let {
            pipe?.close()
            throw IOException(it)
        }
        b.getString(PythonContract.KEY_LINK)?.takeIf { it.startsWith("magnet:", true) }?.let {
            pipe?.close()
            return SearchDownloads.Result.Magnet(it)
        }
        val bytes = pipe?.let { p -> withContext(Dispatchers.IO) { ParcelFileDescriptor.AutoCloseInputStream(p).use { readTorrent(it, context.getString(R.string.qbt_err_trop_gros)) } } }
            ?.takeIf { it.isNotEmpty() } ?: throw IOException(context.getString(R.string.qbt_err_rien))
        return SearchDownloads.Result.Torrent(bytes)
    }

    internal companion object {
        const val TAG = "Extensions qBittorrent"

        /** Starting Python the first time takes a few seconds on a slow phone. */
        const val START_MS = 60_000L

        const val SEARCH_MS = 90_000L
        const val DOWNLOAD_MS = 60_000L
        const val MARGIN_MS = 30_000L
        const val LOG_IN_JOURNAL = 600

        fun supported(): Boolean = Build.SUPPORTED_64_BIT_ABIS.any { it == "arm64-v8a" || it == "x86_64" }
    }
}

@Suppress("DEPRECATION")
private fun pipeIn(b: Bundle): ParcelFileDescriptor? =
    b.apply { classLoader = ParcelFileDescriptor::class.java.classLoader }.getParcelable(PythonContract.KEY_PIPE)

/** The .torrent the extension writes, at most [PythonContract.MAX_BODY] bytes. */
private fun readTorrent(input: java.io.InputStream, tooBig: String): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
        if (out.size() > PythonContract.MAX_BODY) throw IOException(tooBig)
    }
    return out.toByteArray()
}
