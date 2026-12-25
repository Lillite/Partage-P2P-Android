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

        /** One daemon thread for the deadlines of the device authentication (#287). */
        private val AUTH_TIMER = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "cast-auth-delai").apply { isDaemon = true } }

        const val SENDER = "sender-0"
        const val RECEIVER = "receiver-0"
        const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
        const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        const val RECEIVER_NS = "urn:x-cast:com.google.cast.receiver"
        const val MEDIA = "urn:x-cast:com.google.cast.media"
        private const val PING_S = 5L
        private const val TIMEOUT_MS = 15_000L
        private const val CONNECT_MS = 8_000
        private const val AUTH_MS = 5_000
        private const val AUTH_HARD_MS = 8_000L

        /**
         * #287: the device authentication challenge, sent before anything else as Chromium does. Silence for
         * [AUTH_MS] is a receiver that does not take part; a hard deadline closes the socket after
         * [AUTH_HARD_MS] (a receiver that drips its answer cannot hold the thread); only frames of the deviceauth namespace are read (real receivers send nothing else
         * before CONNECT). An unreadable answer on that namespace is a false proof; a closed connection
         * is an error.
         */
        @Suppress("ReturnCount") // each way a receiver answers the challenge is one proof
        internal fun prove(s: SSLSocket, roots: List<java.security.cert.X509Certificate>): CastTrust.Proof {
            val peer = s.session.peerCertificates.firstOrNull() as? java.security.cert.X509Certificate ?: return CastTrust.Proof.False("pas de certificat")
            val nonce = CastDeviceAuth.nonce()
            val before = s.soTimeout
            val timedOut = java.util.concurrent.atomic.AtomicBoolean()
            val guard = AUTH_TIMER.schedule({
                timedOut.set(true)
                runCatching { s.close() }
            }, AUTH_HARD_MS, TimeUnit.MILLISECONDS)
            return try {
                s.soTimeout = AUTH_MS
                CastMessage.writeBinary(s.outputStream, SENDER, RECEIVER, CastDeviceAuth.NAMESPACE, CastDeviceAuth.challenge(nonce))
                val input = DataInputStream(s.inputStream)
                var answer: ByteArray? = null
                while (answer == null) {
                    val frame = CastMessage.frame(input)
                    val fields = runCatching { CastDeviceAuth.Proto.fields(frame) }.getOrNull() ?: return CastTrust.Proof.False("message illisible pendant l'authentification")
                    val ns = (fields[4]?.firstOrNull() as? ByteArray)?.toString(Charsets.UTF_8)
                    if (ns != CastDeviceAuth.NAMESPACE) continue
                    answer = CastMessage.binary(frame).second ?: return CastTrust.Proof.False("réponse d'authentification sans contenu binaire")
                }
                val reply = CastDeviceAuth.reply(answer)
                if (reply.error != null) return CastTrust.Proof.None("la télé ne s'authentifie pas (erreur ${reply.error})")
                CastTrust.Proof.Valid(CastDeviceAuth.verify(reply, nonce, peer, roots = roots))
            } catch (e: CastDeviceAuth.Refused) {
                CastTrust.Proof.False(e.message.orEmpty())
            } catch (e: java.net.SocketTimeoutException) {
                CastTrust.Proof.None("pas de réponse d'authentification (${e.message})")
            } catch (e: java.io.IOException) {
                // the deadline closed the socket: silence, as above; otherwise the receiver closed or broke the connection
                if (timedOut.get()) throw java.io.IOException("pas de réponse d'authentification à temps", e)
                throw e
            } finally {
                guard.cancel(false)
                if (!timedOut.get()) runCatching { s.soTimeout = before }
            }
        }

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
                trust.check(s.session, prove(s, trust.roots))
                s.soTimeout = 0
                return CastChannel(s, onMessage, onClosed).also { ok = true }
            } finally {
                // whatever stops it (refused pin, bad port, timeout), the socket is not left open
                if (!ok) runCatching { raw.close() }
            }
        }
    }
}
