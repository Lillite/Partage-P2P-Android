package fr.lillite.partage.qbt

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import fr.lillite.partage.core.Journal
import fr.lillite.partage.python.contrat.PythonContract
import fr.lillite.partage.python.contrat.ResultLine
import fr.lillite.partage.search.SearchDownloads
import fr.lillite.partage.search.qbt.QbtPlugin
import fr.lillite.partage.search.qbt.QbtRunner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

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

    /** The extension's own page: what it is, and the licences of Python and Chaquopy. */
    fun aboutIntent(): Intent = Intent().setComponent(ComponentName(PythonContract.PACKAGE, "${PythonContract.PACKAGE}.AboutActivity"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    // ---- connection ----

    private class Link(val to: Messenger, val connection: ServiceConnection)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    @Volatile private var link: Link? = null

    private var idle: Job? = null
    private val ids = AtomicLong(System.nanoTime())
    private val calls = ConcurrentHashMap<Long, (Message) -> Unit>()
    private val bridges = ConcurrentHashMap<Long, QbtHttpBridge>()

    private val thread = HandlerThread("extension-python").apply { start() }
    private val replies = Messenger(object : Handler(thread.looper) {
        override fun handleMessage(msg: Message) = receive(Message.obtain(msg))
    })

    private fun receive(msg: Message) {
        val data = msg.data
        val id = data.getLong(PythonContract.KEY_ID)
        if (msg.what == PythonContract.MSG_HTTP) {
            val bridge = bridges[id]
            val back = msg.replyTo ?: return
            val request = Bundle(data)
            scope.launch {
                val answer = bridge?.answer(request) ?: Bundle().apply { putString(PythonContract.KEY_ERROR, "recherche terminée") }
                answer.putLong(PythonContract.KEY_ID, id)
                answer.putInt(PythonContract.KEY_REQUEST, request.getInt(PythonContract.KEY_REQUEST))
                runCatching { back.send(Message.obtain(null, PythonContract.MSG_HTTP).apply { this.data = answer }) }
                QbtHttpBridge.closeSent(answer)
            }
            return
        }
        calls[id]?.invoke(msg)
    }

    private suspend fun connect(): Link = lock.withLock {
        idle?.cancel()
        link?.let { return it }
        if (!ready) throw IOException("l'extension Python n'est pas installée")
        val connected = CompletableDeferred<Messenger?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) { connected.complete(binder?.let { Messenger(it) }) }
            override fun onServiceDisconnected(name: ComponentName?) = lost()
            override fun onBindingDied(name: ComponentName?) = lost()
            override fun onNullBinding(name: ComponentName?) { connected.complete(null) }
        }
        val intent = Intent(PythonContract.ACTION).setPackage(PythonContract.PACKAGE)
        if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) throw IOException("l'extension Python ne répond pas")
        val to = runCatching { withTimeout(CONNECT_MS) { connected.await() } }.getOrNull()
        if (to == null) {
            runCatching { context.unbindService(connection) }
            throw IOException("l'extension Python ne répond pas")
        }
        Link(to, connection).also { link = it }
    }

    /** The extension stopped (out of time, out of memory, updated): every call in flight learns it. */
    private fun lost() {
        val l = link
        link = null
        l?.let { runCatching { context.unbindService(it.connection) } }
        val gone = Message.obtain(null, GONE)
        calls.values.toList().forEach { it(gone) }
    }

    private fun release() {
        if (calls.isNotEmpty()) return
        idle?.cancel()
        idle = scope.launch {
            delay(IDLE_MS)
            lock.withLock {
                if (calls.isEmpty()) link?.let { l -> link = null; runCatching { context.unbindService(l.connection) } }
            }
        }
    }

    /**
     * Sends [what] and gives every message about this request to [onMessage] until [done]
     * completes; [bridge] answers the requests the plugin makes meanwhile (its own cookies, its own count).
     */
    private suspend fun <T> exchange(
        what: Int,
        timeoutMs: Long,
        fill: Bundle.() -> Unit,
        done: CompletableDeferred<T>,
        bridge: QbtHttpBridge? = null,
        onMessage: (Message) -> Unit,
    ): T {
        val id = ids.incrementAndGet()
        bridge?.let { bridges[id] = it }
        val call: (Message) -> Unit = { m -> if (m.what == GONE) done.completeExceptionally(IOException("l'extension Python s'est arrêtée")) else onMessage(m) }
        calls[id] = call
        try {
            fun message() = Message.obtain(null, what).apply { replyTo = replies; data = Bundle().apply { putLong(PythonContract.KEY_ID, id); fill() } }
            // a connection to an extension that just stopped (out of time, updated) fails once: a new one is opened
            var l = connect()
            if (runCatching { l.to.send(message()) }.isFailure) {
                // this call never reached the old process: it is not ended with the others
                calls.remove(id)
                lost()
                calls[id] = call
                l = connect()
                if (runCatching { l.to.send(message()) }.isFailure) {
                    lost()
                    throw IOException("l'extension Python ne répond pas")
                }
            }
            return try {
                withTimeout(timeoutMs) { done.await() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // out of time, or the search was closed: tell the extension, so that it stops the plugin
                runCatching { l.to.send(Message.obtain(null, PythonContract.MSG_CANCEL).apply { data = Bundle().apply { putLong(PythonContract.KEY_ID, id) } }) }
                throw if (e is kotlinx.coroutines.TimeoutCancellationException) IOException("l'extension Python ne répond plus", e) else e
            }
        } finally {
            calls.remove(id)
            bridges.remove(id)?.close()
            release()
        }
    }

    /** What the extension says of itself: its Python version; throws when it cannot start Python. */
    suspend fun hello(): String {
        val done = CompletableDeferred<Bundle>()
        val b = exchange(PythonContract.MSG_HELLO, START_MS, {}, done) { done.complete(Bundle(it.data)) }
        b.getString(PythonContract.KEY_ERROR)?.let { throw IOException(it) }
        return b.getString(PythonContract.KEY_PYTHON) ?: "?"
    }

    /** What a plugin is, as the extension reads it by loading it. */
    data class Checked(val name: String, val site: String, val categories: List<String>, val downloads: Boolean)

    suspend fun check(file: String, code: String): Checked {
        val done = CompletableDeferred<Bundle>()
        val b = exchange(PythonContract.MSG_CHECK, START_MS, {
            putString(PythonContract.KEY_FILE, file)
            putString(PythonContract.KEY_CODE, code)
        }, done) { done.complete(Bundle(it.data)) }
        b.getString(PythonContract.KEY_ERROR)?.let { throw IOException(it) }
        return Checked(
            name = b.getString(PythonContract.KEY_NAME).orEmpty().ifBlank { file.removeSuffix(".py") },
            site = b.getString(PythonContract.KEY_SITE).orEmpty(),
            categories = b.getStringArray(PythonContract.KEY_CATEGORIES)?.toList()?.ifEmpty { null } ?: listOf("all"),
            downloads = b.getBoolean(PythonContract.KEY_DOWNLOADS),
        )
    }

    override suspend fun search(plugin: QbtPlugin, code: String, words: String, category: String, hit: (ResultLine) -> Unit) {
        val done = CompletableDeferred<Bundle>()
        val b = exchange(PythonContract.MSG_SEARCH, searchMs + MARGIN_MS, {
            putString(PythonContract.KEY_FILE, plugin.file)
            putString(PythonContract.KEY_CODE, code)
            putString(PythonContract.KEY_QUERY, words)
            putString(PythonContract.KEY_CATEGORY, category)
            putLong(PythonContract.KEY_TIMEOUT_MS, searchMs)
        }, done, QbtHttpBridge(plugin)) { m ->
            when (m.what) {
                PythonContract.MSG_HIT -> m.data.getString(PythonContract.KEY_LINE)?.let { ResultLine.parse(it) }?.let(hit)
                PythonContract.MSG_DONE -> done.complete(Bundle(m.data))
            }
        }
        b.getString(PythonContract.KEY_LOG)?.let { Journal.i(TAG, "${plugin.name} : ${it.takeLast(LOG_IN_JOURNAL)}") }
        b.getString(PythonContract.KEY_ERROR)?.let { throw IOException(it) }
    }

    override suspend fun download(plugin: QbtPlugin, code: String, url: String): SearchDownloads.Result {
        val done = CompletableDeferred<Bundle>()
        val b = exchange(PythonContract.MSG_DOWNLOAD, DOWNLOAD_MS + MARGIN_MS, {
            putString(PythonContract.KEY_FILE, plugin.file)
            putString(PythonContract.KEY_CODE, code)
            putString(PythonContract.KEY_URL, url)
            putLong(PythonContract.KEY_TIMEOUT_MS, DOWNLOAD_MS)
        }, done, QbtHttpBridge(plugin)) { m -> if (m.what == PythonContract.MSG_DOWNLOAD || m.what == PythonContract.MSG_DONE) done.complete(Bundle(m.data)) }
        b.getString(PythonContract.KEY_ERROR)?.let { throw IOException(it) }
        b.getString(PythonContract.KEY_LINK)?.takeIf { it.startsWith("magnet:", true) }?.let { return SearchDownloads.Result.Magnet(it) }
        val bytes = b.getByteArray(PythonContract.KEY_BODY)?.takeIf { it.isNotEmpty() } ?: throw IOException("l'extension n'a rien téléchargé")
        return SearchDownloads.Result.Torrent(bytes)
    }

    private companion object {
        const val TAG = "Extensions qBittorrent"
        const val GONE = -1
        const val CONNECT_MS = 15_000L

        /** Starting Python the first time takes a few seconds on a slow phone. */
        const val START_MS = 60_000L

        const val SEARCH_MS = 90_000L
        const val DOWNLOAD_MS = 60_000L
        const val MARGIN_MS = 30_000L
        const val IDLE_MS = 60_000L
        const val LOG_IN_JOURNAL = 600

        fun supported(): Boolean = Build.SUPPORTED_64_BIT_ABIS.any { it == "arm64-v8a" || it == "x86_64" }
    }
}
