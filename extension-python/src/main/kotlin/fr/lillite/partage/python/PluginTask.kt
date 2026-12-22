/*
 * Copyright 2026 The Partage P2P authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package fr.lillite.partage.python

import android.os.Bundle
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import fr.lillite.partage.python.contrat.PythonContract
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * One search or download of one plugin, as Python sees it (partage_runner calls these methods by
 * name: keep them, proguard-rules.pro keeps them too). Everything a plugin does outside of Python
 * goes through here: its results, its requests (to the app, which makes them), its error output.
 */
class PluginTask(
    val id: Long,
    private val app: Messenger,
    /** Where the app answers the requests: the service's own messenger. */
    private val service: Messenger,
    /** Time it gets once it really starts ([begin]): waiting for a worker or for Python to start does not count. */
    private val timeoutMs: Long,
) {
    /** When this task must stop (epoch ms): past it every call says « stop ». */
    @Volatile var deadline: Long = System.currentTimeMillis() + timeoutMs + START_LIMIT_MS
        private set

    fun begin() { deadline = System.currentTimeMillis() + timeoutMs }

    /** Told to stop: by the app (cancelled, nothing to report) or by the watchdog (out of time). */
    @Volatile private var stopped = false

    @Volatile private var byApp = false

    private val requests = AtomicInteger()
    private val waiting = ConcurrentHashMap<Int, CompletableFuture<Bundle>>()
    private val log = StringBuilder()

    @Volatile var magnet: String? = null
        private set

    @Volatile var torrent: ByteArray? = null
        private set

    fun cancelled(): Boolean = stopped || System.currentTimeMillis() > deadline

    /** Ran out of its time (and was not cancelled by the app first): an error to report. */
    val late: Boolean get() = !byApp && System.currentTimeMillis() > deadline

    /** The app cancelled it: it ends without an error. */
    val cancelledByApp: Boolean get() = byApp

    /** Stops it: [app] true when the app asked (closed search), false for the watchdog (out of time). */
    fun cancel(app: Boolean) {
        if (app) byApp = true
        stopped = true
        waiting.values.forEach { it.complete(Bundle.EMPTY) }
    }

    fun hit(line: String) {
        if (cancelled()) return
        send(PythonContract.MSG_HIT) { putString(PythonContract.KEY_LINE, line) }
    }

    fun magnet(uri: String) { magnet = uri }

    fun torrent(bytes: ByteArray) {
        require(bytes.size <= PythonContract.MAX_BODY) { "fichier .torrent trop gros" }
        torrent = bytes
    }

    fun log(text: String) {
        synchronized(log) {
            log.append(text)
            if (log.length > PythonContract.MAX_LOG * 2) log.delete(0, log.length - PythonContract.MAX_LOG)
        }
    }

    /** The end of what the plugin wrote to its error output. */
    val logTail: String get() = synchronized(log) { log.takeLast(PythonContract.MAX_LOG).toString() }

    /** A request of the plugin, made by the app; blocks this Python thread until it answers. */
    fun http(url: String, method: String, headers: Array<String>?, body: ByteArray?): HttpAnswer {
        val n = requests.incrementAndGet()
        val refused = when {
            cancelled() -> "recherche arrêtée"
            n > PythonContract.MAX_REQUESTS -> "trop de requêtes pour une seule recherche (${PythonContract.MAX_REQUESTS})"
            body != null && body.size > PythonContract.MAX_POST -> "données envoyées trop grosses"
            else -> null
        }
        if (refused != null) return HttpAnswer.failed(url, refused)
        val reply = CompletableFuture<Bundle>()
        waiting[n] = reply
        return try {
            // registered first: a cancel() from now on completes it, never left waiting to the deadline
            if (cancelled()) return HttpAnswer.failed(url, "recherche arrêtée")
            answerOf(url, ask(n, url, method, headers, body, reply))
        } finally {
            waiting.remove(n)
        }
    }

    private fun ask(n: Int, url: String, method: String, headers: Array<String>?, body: ByteArray?, reply: CompletableFuture<Bundle>): Bundle {
        val bodyPipe = body?.let { pipeOf(it) }
        val sent = send(PythonContract.MSG_HTTP, replyTo = service) {
            putInt(PythonContract.KEY_REQUEST, n)
            putString(PythonContract.KEY_URL, url)
            putString(PythonContract.KEY_METHOD, method)
            putStringArray(PythonContract.KEY_HEADERS, headers ?: emptyArray())
            bodyPipe?.let { putParcelable(PythonContract.KEY_BODY_PIPE, it) }
        }
        // our copy of the read end: the app has its own once sent
        bodyPipe?.let { runCatching { it.close() } }
        if (!sent) return failure("l'appli ne répond plus")
        val left = (deadline - System.currentTimeMillis()).coerceAtLeast(1)
        return try { reply.get(left, TimeUnit.MILLISECONDS) } catch (_: TimeoutException) { failure("délai dépassé") }
    }

    /** The app's answer to request [PythonContract.KEY_REQUEST]; one nobody waits for any more has its pipe closed. */
    fun answer(b: Bundle) {
        val reply = waiting.remove(b.getInt(PythonContract.KEY_REQUEST))
        if (reply == null || !reply.complete(b)) closePipe(b)
    }

    fun send(what: Int, replyTo: Messenger? = null, fill: Bundle.() -> Unit = {}): Boolean = runCatching {
        app.send(Message.obtain(null, what).apply {
            this.replyTo = replyTo
            data = Bundle().apply {
                putLong(PythonContract.KEY_ID, id)
                fill()
            }
        })
    }.isSuccess
}

/** What the app answered, as Python reads it. */
private fun answerOf(url: String, b: Bundle): HttpAnswer {
    if (b.isEmpty) return HttpAnswer.failed(url, "recherche arrêtée")
    b.getString(PythonContract.KEY_ERROR)?.let { return HttpAnswer.failed(url, it) }
    val read = runCatching { bodyOf(b) }
    read.exceptionOrNull()?.let { e ->
        return HttpAnswer.failed(url, if (e is IllegalArgumentException) e.message ?: "page illisible" else "page coupée (${e.javaClass.simpleName})")
    }
    return HttpAnswer(
        status = b.getInt(PythonContract.KEY_STATUS),
        reason = b.getString(PythonContract.KEY_REASON),
        url = b.getString(PythonContract.KEY_URL) ?: url,
        headers = b.getStringArray(PythonContract.KEY_HEADERS) ?: emptyArray(),
        body = read.getOrNull(),
        error = null,
    )
}

private fun failure(why: String) = Bundle().apply { putString(PythonContract.KEY_ERROR, why) }

/** The read end of an answer nobody reads: closed, so that the app's writer stops at once. */
@Suppress("DEPRECATION")
internal fun closePipe(b: Bundle) {
    runCatching {
        b.classLoader = ParcelFileDescriptor::class.java.classLoader
        b.getParcelable<ParcelFileDescriptor>(PythonContract.KEY_PIPE)?.close()
    }
}

/** The body the app writes into the pipe of its answer, at most [PythonContract.MAX_BODY] bytes. */
@Suppress("DEPRECATION")
private fun bodyOf(b: Bundle): ByteArray {
    val pipe = b.apply { classLoader = ParcelFileDescriptor::class.java.classLoader }.getParcelable<ParcelFileDescriptor>(PythonContract.KEY_PIPE)
        ?: return ByteArray(0)
    return ParcelFileDescriptor.AutoCloseInputStream(pipe).use { readAtMost(it, PythonContract.MAX_BODY) }
}

internal fun readAtMost(s: InputStream, max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (true) {
        val r = s.read(buf)
        if (r < 0) break
        out.write(buf, 0, r)
        require(out.size() <= max) { "trop gros (plus de ${max / 1024} Ko)" }
    }
    return out.toByteArray()
}

/** A request's answer, as Python reads it (getStatus(), getBody()…: keep these names). */
class HttpAnswer(
    val status: Int,
    val reason: String?,
    val url: String,
    val headers: Array<String>,
    val body: ByteArray?,
    val error: String?,
) {
    companion object {
        fun failed(url: String, why: String) = HttpAnswer(0, null, url, emptyArray(), null, why)
    }
}

/**
 * Time a task may wait before it really starts (its code read, a free worker, Python started):
 * the watchdog bounds that wait too, without counting it against the plugin's own time.
 */
private const val START_LIMIT_MS = 120_000L
