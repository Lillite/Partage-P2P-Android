package fr.lillite.partage.core.cast

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

/**
 * LG-13: one TLS connection to a Chromecast (port 8009): frames in and out, the heartbeat the
 * receiver needs every 5 s, and the requests that wait for their answer by requestId.
 */
class CastChannel(
    private val socket: SSLSocket,
    private val onMessage: (CastMessage, JsonObject) -> Unit,
    private val onClosed: (Throwable?) -> Unit,
) : AutoCloseable {
    private val out = socket.getOutputStream()
    private val writeLock = Any()
    private val ids = AtomicInteger(1)
    private val waiting = ConcurrentHashMap<Int, CompletableFuture<JsonObject>>()

    private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "cast-pouls").apply { isDaemon = true } }

    @Volatile private var open = true

    init {
        Thread({ readLoop() }, "cast-lecture").apply { isDaemon = true }.start()
        timer.scheduleWithFixedDelay({ runCatching { send(SENDER, RECEIVER, HEARTBEAT, """{"type":"PING"}""") } }, PING_S, PING_S, TimeUnit.SECONDS)
    }

    fun send(source: String, destination: String, namespace: String, payload: String) {
        check(open) { "connexion à la télé fermée" }
        synchronized(writeLock) { CastMessage.write(out, CastMessage(source, destination, namespace, payload)) }
    }

    /** Sends [body] (a JSON object without requestId) and waits for the answer that carries its id. */
    fun request(destination: String, namespace: String, body: JsonObject, timeoutMs: Long = TIMEOUT_MS): JsonObject {
        val id = ids.getAndIncrement()
        val f = CompletableFuture<JsonObject>()
        waiting[id] = f
        try {
            send(SENDER, destination, namespace, JsonObject(body + ("requestId" to JsonPrimitive(id))).toString())
            return f.get(timeoutMs, TimeUnit.MILLISECONDS)
        } finally {
            waiting.remove(id)
        }
    }

    private fun readLoop() {
        val input = DataInputStream(socket.getInputStream())
        var why: Throwable? = null
        try {
            while (open) {
                val m = CastMessage.read(input)
                runCatching { Json.parseToJsonElement(m.payload).jsonObject }.getOrNull()?.let { o -> take(m, o) }
            }
        } catch (e: java.io.IOException) {
            why = e
        } finally {
            val was = open
            close()
            if (was) onClosed(why)
        }
    }

    private fun take(m: CastMessage, o: JsonObject) {
        if (m.namespace == HEARTBEAT && o["type"]?.jsonPrimitive?.content == "PING") {
            send(SENDER, m.source, HEARTBEAT, """{"type":"PONG"}""")
            return
        }
        o["requestId"]?.jsonPrimitive?.intOrNull?.let { id -> waiting.remove(id)?.complete(o) }
        onMessage(m, o)
    }

    override fun close() {
        open = false
        timer.shutdownNow()
        runCatching { socket.close() }
        waiting.values.forEach { it.completeExceptionally(java.io.IOException("connexion à la télé fermée")) }
        waiting.clear()
    }

    companion object {
        const val PORT = 8009
        const val SENDER = "sender-0"
        const val RECEIVER = "receiver-0"
        const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
        const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        const val RECEIVER_NS = "urn:x-cast:com.google.cast.receiver"
        const val MEDIA = "urn:x-cast:com.google.cast.media"
        private const val PING_S = 5L
        private const val TIMEOUT_MS = 15_000L
        private const val CONNECT_MS = 8_000

        /** Opens the TLS connection to [host] (its certificate checked by [trust]) and the channel on it. */
        fun open(
            host: String,
            port: Int,
            trust: CastTrust,
            sockets: javax.net.SocketFactory,
            onMessage: (CastMessage, JsonObject) -> Unit,
            onClosed: (Throwable?) -> Unit,
        ): CastChannel {
            val raw = sockets.createSocket()
            var ok = false
            try {
                raw.connect(InetSocketAddress(host, port), CONNECT_MS)
                // a host that takes TCP and says nothing in TLS must not hold the thread
                raw.soTimeout = CONNECT_MS
                val s = trust.context().socketFactory.createSocket(raw, host, port, true) as SSLSocket
                s.startHandshake()
                trust.check(s.session)
                s.soTimeout = 0
                return CastChannel(s, onMessage, onClosed).also { ok = true }
            } finally {
                // whatever stops it (refused pin, bad port, timeout), the socket is not left open
                if (!ok) runCatching { raw.close() }
            }
        }
    }
}
