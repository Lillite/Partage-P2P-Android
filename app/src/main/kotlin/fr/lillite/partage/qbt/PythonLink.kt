package fr.lillite.partage.qbt

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import fr.lillite.partage.R
import fr.lillite.partage.core.Journal
import fr.lillite.partage.python.contrat.PythonContract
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The connection to the Python extension (LD-39): one binding kept while requests run, and a
 * minute after; every message of a request goes to that request only, and a notice about an old
 * process never touches the current one. [PythonExtension] says what to ask.
 */
internal class PythonLink(private val context: Context, private val ready: () -> Boolean) {

    class Link(val to: Messenger, val connection: ServiceConnection) {
        /** Set when this process is known to be going away (killed for a stuck plugin, disconnected). */
        @Volatile var dead = false
    }

    /** One request in flight: the connection it went through, what to do with each message of it. */
    class Call(val link: Link, val handler: (Message) -> Unit) {
        val hits = java.util.concurrent.atomic.AtomicInteger()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    @Volatile private var link: Link? = null

    private var idle: Job? = null
    private val ids = AtomicLong(System.nanoTime())
    private val calls = ConcurrentHashMap<Long, Call>()
    private val bridges = ConcurrentHashMap<Long, QbtHttpBridge>()

    private val thread = HandlerThread("extension-python").apply { start() }
    private val replies = Messenger(object : Handler(thread.looper) {
        override fun handleMessage(msg: Message) {
            // a message we cannot read (another version of the extension, a plugin playing with the
            // binder) is dropped: it never takes the app down
            runCatching { receive(Message.obtain(msg)) }.onFailure { Journal.w(TAG, "Message illisible de l'extension Python : ${it.message}") }
        }
    })

    private fun receive(msg: Message) {
        val data = msg.data
        val id = data.getLong(PythonContract.KEY_ID)
        val call = calls[id]
        if (msg.what == PythonContract.MSG_HTTP) {
            answerRequest(id, call, msg, Bundle(data))
            return
        }
        if (call == null) return
        // the extension is being stopped (a plugin that would not stop): the next request opens a new one
        if (data.getBoolean(PythonContract.KEY_RESTART)) call.link.dead = true
        call.handler(msg)
    }

    /** A plugin's request, made by the bridge of its own search only (a number we gave and still wait on). */
    private fun answerRequest(id: Long, call: Call?, msg: Message, request: Bundle) {
        val back = msg.replyTo ?: return
        val bridge = bridges[id]?.takeIf { call != null }
        scope.launch {
            val answer = bridge?.answer(request) ?: Bundle().apply { putString(PythonContract.KEY_ERROR, "recherche terminée") }
            answer.putLong(PythonContract.KEY_ID, id)
            answer.putInt(PythonContract.KEY_REQUEST, request.getInt(PythonContract.KEY_REQUEST))
            runCatching { back.send(Message.obtain(null, PythonContract.MSG_HTTP).apply { this.data = answer }) }
            QbtHttpBridge.closeSent(answer)
        }
    }

    private suspend fun connect(): Link = lock.withLock {
        idle?.cancel()
        link?.takeIf { !it.dead }?.let { return it }
        link?.let { drop(it) }
        if (!ready()) throw PythonExtension.Unavailable(context.getString(R.string.qbt_err_absente))
        val connected = CompletableDeferred<Messenger?>()
        var made: Link? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) { connected.complete(binder?.let { Messenger(it) }) }
            override fun onServiceDisconnected(name: ComponentName?) { made?.let { lost(it) } }
            override fun onBindingDied(name: ComponentName?) { made?.let { lost(it) } }
            override fun onNullBinding(name: ComponentName?) { connected.complete(null) }
        }
        val intent = Intent(PythonContract.ACTION).setPackage(PythonContract.PACKAGE)
        if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) throw PythonExtension.Unavailable(context.getString(R.string.qbt_err_muette))
        val to = runCatching { withTimeout(CONNECT_MS) { connected.await() } }.getOrNull()
        if (to == null) {
            runCatching { context.unbindService(connection) }
            throw PythonExtension.Unavailable(context.getString(R.string.qbt_err_muette))
        }
        Link(to, connection).also { made = it; link = it }
    }

    /** Forgets [l] (and unbinds it) if it is still the current connection. */
    private fun drop(l: Link) {
        l.dead = true
        if (link === l) link = null
        runCatching { context.unbindService(l.connection) }
    }

    /**
     * The extension behind [l] stopped (out of time, out of memory, updated): the calls sent through
     * it learn it. A late notice about an older connection touches neither the current one nor its calls.
     */
    private fun lost(l: Link) {
        drop(l)
        val gone = Message.obtain(null, GONE)
        calls.values.filter { it.link === l }.forEach { it.handler(gone) }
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
     * completes; [bridge] answers the requests the plugin makes meanwhile (its own cookies, its own
     * count); [code], when given, goes through a pipe.
     */
    suspend fun <T> exchange(
        what: Int,
        timeoutMs: Long,
        fill: Bundle.() -> Unit,
        done: CompletableDeferred<T>,
        bridge: QbtHttpBridge? = null,
        code: String? = null,
        onMessage: (Call, Message) -> Unit,
    ): T {
        val id = ids.incrementAndGet()
        bridge?.let { bridges[id] = it }
        try {
            val l = send(id, what, fill, code, done, onMessage)
            return try {
                withTimeout(timeoutMs) { done.await() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // out of time, or the search was closed: tell the extension, so that it stops the plugin
                runCatching { l.to.send(Message.obtain(null, PythonContract.MSG_CANCEL).apply { data = Bundle().apply { putLong(PythonContract.KEY_ID, id) } }) }
                throw if (e is kotlinx.coroutines.TimeoutCancellationException) PythonExtension.Unavailable(context.getString(R.string.qbt_err_plus), e) else e
            }
        } finally {
            calls.remove(id)
            bridges.remove(id)?.close()
            release()
        }
    }

    /**
     * Sends the request; a connection to a process that just died (killed for a stuck plugin,
     * updated) is replaced once. A request too big for the binder is that request's error only.
     */
    private suspend fun <T> send(
        id: Long,
        what: Int,
        fill: Bundle.() -> Unit,
        code: String?,
        done: CompletableDeferred<T>,
        onMessage: (Call, Message) -> Unit,
    ): Link {
        repeat(2) { attempt ->
            val l = connect()
            lateinit var call: Call
            call = Call(l) { m ->
                if (m.what == GONE) done.completeExceptionally(PythonExtension.Unavailable(context.getString(R.string.qbt_err_arretee))) else onMessage(call, m)
            }
            calls[id] = call
            val message = Message.obtain(null, what).apply {
                replyTo = replies
                data = Bundle().apply {
                    putLong(PythonContract.KEY_ID, id)
                    code?.let { putParcelable(PythonContract.KEY_CODE_PIPE, pipeOf(it.toByteArray())) }
                    fill()
                }
            }
            val sent = runCatching { l.to.send(message) }
            closeCode(message.data)
            val e = sent.exceptionOrNull() ?: return l
            calls.remove(id)
            if (e !is android.os.DeadObjectException || attempt == 1) {
                if (e is android.os.DeadObjectException) lost(l)
                throw PythonExtension.Unavailable(context.getString(R.string.qbt_err_muette), e)
            }
            lost(l)
        }
        error("unreachable")
    }

    /** The read end of a pipe [bytes] are written to while the extension reads. */
    fun pipeOf(bytes: ByteArray): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createPipe()
        scope.launch { runCatching { ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(bytes) } } }
        return read
    }

    /** A plugin was refused after its top level ran in the shared Python: a clean process for the next one. */
    fun reset() {
        val l = link ?: return
        // marked first: no request is sent any more to the process that is about to stop
        l.dead = true
        runCatching { l.to.send(Message.obtain(null, PythonContract.MSG_RESET)) }
    }

    private companion object {
        const val TAG = "Extensions qBittorrent"
        const val GONE = -1
        const val CONNECT_MS = 15_000L
        const val IDLE_MS = 60_000L
    }
}

/** Our copy of the code pipe's read end, once sent (the extension has its own). */
@Suppress("DEPRECATION")
private fun closeCode(b: Bundle) {
    runCatching { b.getParcelable<ParcelFileDescriptor>(PythonContract.KEY_CODE_PIPE)?.close() }
}
