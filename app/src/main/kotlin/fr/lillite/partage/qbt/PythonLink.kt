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
import fr.lillite.partage.core.BackgroundErrors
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
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The connection to the Python extension (LD-39): one binding kept while requests run, and a
 * minute after; every message of a request goes to that request only, and a notice about an old
 * process never touches the current one. [PythonExtension] says what to ask.
 */
internal class PythonLink(private val context: Context, private val action: String, private val ready: () -> Boolean) {

    class Link(val to: Messenger, val connection: ServiceConnection) {
        /** Set when this process is known to be going away (killed for a stuck plugin, reset, disconnected). */
        @Volatile var dead = false
        val unbound = java.util.concurrent.atomic.AtomicBoolean()

        /** Completed once unbound: a new binding made before would reuse this very process. */
        val released = CompletableDeferred<Unit>()

        /** #344: completed when the extension's process behind [to] is gone (its binder died). */
        val died = CompletableDeferred<Unit>()

        init {
            // a binder already dead completes at once
            runCatching { to.binder.linkToDeath({ died.complete(Unit) }, 0) }.onFailure { died.complete(Unit) }
        }
    }

    /** One request in flight: the connection it went through, what to do with each message of it. */
    class Call(val link: Link, val handler: (Message) -> Unit) {
        val hits = java.util.concurrent.atomic.AtomicInteger()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Extensions qBittorrent"))
    private val lock = Mutex()

    @Volatile private var link: Link? = null

    private var idle: Job? = null
    private val ids = AtomicLong(System.nanoTime())
    private val calls = ConcurrentHashMap<Long, Call>()

    /** Retired links still bound while their last calls run. */
    private val retiring = java.util.concurrent.CopyOnWriteArrayList<Link>()

    /** #344: links unbound whose process has not yet been seen to die. */
    private val ending = java.util.concurrent.CopyOnWriteArrayList<Link>()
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
        val back = msg.replyTo ?: return QbtHttpBridge.closeBody(request)
        val bridge = bridges[id]?.takeIf { call != null }
        scope.launch {
            val answer = bridge?.answer(request) ?: Bundle().apply {
                QbtHttpBridge.closeBody(request)
                putString(PythonContract.KEY_ERROR, "recherche terminée")
            }
            answer.putLong(PythonContract.KEY_ID, id)
            answer.putInt(PythonContract.KEY_REQUEST, request.getInt(PythonContract.KEY_REQUEST))
            val sent = runCatching { back.send(Message.obtain(null, PythonContract.MSG_HTTP).apply { this.data = answer }) }
            QbtHttpBridge.closeSent(answer)
            // an answer the binder could not carry: a short one, so that the plugin does not wait for its deadline
            if (sent.isFailure) {
                val short = Bundle().apply {
                    putLong(PythonContract.KEY_ID, id)
                    putInt(PythonContract.KEY_REQUEST, request.getInt(PythonContract.KEY_REQUEST))
                    putString(PythonContract.KEY_ERROR, "réponse trop grosse pour être transmise")
                }
                runCatching { back.send(Message.obtain(null, PythonContract.MSG_HTTP).apply { this.data = short }) }
            }
        }
    }

    /**
     * The current connection, or a new one; [register] runs under the lock, so that no reset or
     * last call elsewhere unbinds the link between choosing it and recording the call on it.
     */
    private suspend fun connect(register: (Link) -> Unit): Link = lock.withLock {
        idle?.cancel()
        link?.takeIf { !it.dead }?.let { return it.also(register) }
        link?.let { retire(it) }
        // Android keeps one instance of a service: while the retired process is still bound (its last
        // searches end), binding again would land in it. Waited for, bounded by those calls' own time.
        retiring.removeAll { it.unbound.get() }
        retiring.toList().forEach { runCatching { withTimeout(RETIRE_WAIT_MS) { it.released.await() } } }
        retiring.clear()
        // #344: the extension's process ends just after its service (onDestroy); a binding made in
        // between lands in the dying process, which Android then counts as a crash and holds every later
        // binding for a restart delay. So the new binding waits for the old process to be gone (one bound
        // for all, it dies within milliseconds), then a moment for Android to learn it too (its own notice
        // of the death is separate from ours).
        val gone = ending.toList()
        if (gone.isNotEmpty()) {
            withTimeoutOrNull(DEATH_WAIT_MS) { gone.forEach { it.died.await() } }
            ending.removeAll(gone)
            delay(AFTER_DEATH_MS)
        }
        if (!ready()) throw PythonExtension.Unavailable(context.getString(R.string.qbt_err_absente))
        val connected = CompletableDeferred<Messenger?>()
        var made: Link? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) { connected.complete(binder?.let { Messenger(it) }) }
            override fun onServiceDisconnected(name: ComponentName?) { made?.let { lost(it) } }
            override fun onBindingDied(name: ComponentName?) { made?.let { lost(it) } }
            override fun onNullBinding(name: ComponentName?) { connected.complete(null) }
        }
        val intent = Intent(action).setPackage(PythonContract.PACKAGE)
        if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) throw PythonExtension.Unavailable(context.getString(R.string.qbt_err_muette))
        val to = runCatching { withTimeout(CONNECT_MS) { connected.await() } }.getOrNull()
        if (to == null) {
            runCatching { context.unbindService(connection) }
            throw PythonExtension.Unavailable(context.getString(R.string.qbt_err_muette))
        }
        Link(to, connection).also {
            made = it
            link = it
            register(it)
        }
    }

    /** Forgets [l] (and unbinds it) if it is still the current connection. */
    private fun drop(l: Link) {
        l.dead = true
        if (link === l) link = null
        unbind(l)
    }

    private fun unbind(l: Link) {
        if (l.unbound.compareAndSet(false, true)) {
            if (!l.died.isCompleted) ending += l
            runCatching { context.unbindService(l.connection) }
        }
        l.released.complete(Unit)
    }

    /**
     * No new request goes to [l] (its process is about to stop); it stays bound while requests sent
     * through it run, so that they finish, and is unbound with the last one.
     */
    private fun retire(l: Link) {
        l.dead = true
        if (link === l) link = null
        if (calls.values.none { it.link === l }) unbind(l) else retiring += l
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
                // the extension's process ends with its last binding: the next request gets a fresh Python
                if (calls.isEmpty()) {
                    link?.let { l ->
                        link = null
                        unbind(l)
                    }
                }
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
        var through: Link? = null
        try {
            val l = send(id, what, fill, code, done, onMessage)
            through = l
            var answered = false
            return try {
                // our own limit only (a caller's shorter limit cancels us without making the extension stuck)
                val result = withTimeoutOrNull(timeoutMs) { done.await() }
                if (result == null && !done.isCompleted) {
                    // #344: an extension past even our margin is stuck: no new request goes to it, and we
                    // unbind it with its last call, so that its process ends with its service, not while bound
                    l.dead = true
                    throw PythonExtension.Unavailable(context.getString(R.string.qbt_err_plus))
                }
                done.await().also { answered = true }
            } finally {
                // out of time, closed, failed, or ended by the app (too many results): the extension stops the plugin
                if (!answered) runCatching { l.to.send(Message.obtain(null, PythonContract.MSG_CANCEL).apply { data = Bundle().apply { putLong(PythonContract.KEY_ID, id) } }) }
            }
        } finally {
            calls.remove(id)
            bridges.remove(id)?.close()
            through?.takeIf { it.dead && calls.values.none { c -> c.link === it } }?.let(::unbind)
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
            val l = connect { through ->
                lateinit var call: Call
                call = Call(through) { m ->
                    if (m.what == GONE) done.completeExceptionally(PythonExtension.Unavailable(context.getString(R.string.qbt_err_arretee))) else onMessage(call, m)
                }
                calls[id] = call
            }
            val message = Message.obtain(null, what).apply {
                replyTo = replies
                data = Bundle().apply {
                    putLong(PythonContract.KEY_ID, id)
                    code?.let { putParcelable(PythonContract.KEY_CODE_PIPE, scope.pipeOf(it.toByteArray())) }
                    fill()
                }
            }
            val sent = runCatching { l.to.send(message) }
            closeCode(message.data)
            val e = sent.exceptionOrNull() ?: return l
            calls.remove(id)
            // too big for the binder: this request's own error, the extension is fine
            if (e is android.os.TransactionTooLargeException) throw java.io.IOException(context.getString(R.string.qbt_err_trop_gros_binder), e)
            if (e !is android.os.DeadObjectException || attempt == 1) {
                if (e is android.os.DeadObjectException) lost(l)
                throw PythonExtension.Unavailable(context.getString(R.string.qbt_err_muette), e)
            }
            lost(l)
        }
        error("unreachable")
    }

    /** A plugin was refused after its top level ran in the shared Python: a clean process for the next one. */
    fun reset() {
        val l = link ?: return
        // marked first: no request is sent any more to the process that is about to stop
        l.dead = true
        // #344: we unbind ourselves once its calls end, so that the process ends with its service
        // (a process killed while we are bound would be a crash, and Android would hold our next binding)
        val m = Message.obtain(null, PythonContract.MSG_RESET).apply { data = Bundle().apply { putBoolean(PythonContract.KEY_UNBINDS, true) } }
        runCatching { l.to.send(m) }
        scope.launch { lock.withLock { retire(l) } }
    }

    internal companion object {
        const val TAG = "Extensions qBittorrent"
        const val GONE = -1
        const val CONNECT_MS = 15_000L
        const val IDLE_MS = 60_000L

        /** #344: at most this long for the old process to be gone before binding again (it takes milliseconds). */
        const val DEATH_WAIT_MS = 5_000L

        /** #344: Android learns of a death on its own path; this moment lets it before we bind again. */
        const val AFTER_DEATH_MS = 200L

        /** At most the longest call (a download through a slow plugin): a stuck one is killed by then anyway. */
        const val RETIRE_WAIT_MS = 11 * 60_000L
    }
}

/** Our copy of the code pipe's read end, once sent (the extension has its own). */
@Suppress("DEPRECATION")
private fun closeCode(b: Bundle) {
    runCatching { b.getParcelable<ParcelFileDescriptor>(PythonContract.KEY_CODE_PIPE)?.close() }
}

/** The read end of a pipe [bytes] are written to (on this scope) while the extension reads. */
internal fun CoroutineScope.pipeOf(bytes: ByteArray): ParcelFileDescriptor {
    val (read, write) = ParcelFileDescriptor.createPipe()
    launch { runCatching { ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(bytes) } } }
    return read
}
