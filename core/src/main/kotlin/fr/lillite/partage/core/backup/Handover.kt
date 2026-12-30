package fr.lillite.partage.core.backup

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.net.WhileOpen
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Moving to a new phone (CF-65) and syncing two devices (CF-90) over the home Wi-Fi: the old
 * phone shows a QR code with its address, a one-time token and a random 256-bit key; the new
 * one reads it and fetches everything. Nothing leaves the local network; every byte is
 * encrypted (AES-256-GCM, 1 MiB chunks, see [sendEncrypted]) with the key of the QR code, which
 * never goes over the network. The offer belongs to the first device that uses it (any other
 * address, or a wrong token, closes it) and ends after [Server.ttlMs], at « /fin », or when closed.
 */
object Handover {
    const val SCHEME = "partagep2p"
    private const val CHUNK = 1 shl 20

    data class Offer(val host: String, val port: Int, val token: String, val key: ByteArray, val mode: String) {
        /** The link of the QR code: « partagep2p://passage?h=…&p=…&t=…&k=…&m=… ». */
        fun link(): String {
            fun e(s: String) = URLEncoder.encode(s, "UTF-8")
            return "$SCHEME://passage?h=${e(host)}&p=$port&t=${e(token)}&k=${e(b64(key))}&m=${e(mode)}"
        }

        companion object {
            fun parse(link: String): Offer? = runCatching {
                if (!link.startsWith("$SCHEME://passage?")) return null
                val q = link.substringAfter('?').split('&').associate { val (k, v) = it.split('=', limit = 2); k to URLDecoder.decode(v, "UTF-8") }
                val host = q["h"]!!
                // Only a local address: a QR code never sends the phone's data anywhere else.
                require(isLocal(host)) { Texts.get("handover.notLocal") }
                Offer(host, q["p"]!!.toInt(), q["t"]!!, unb64(q["k"]!!).also { require(it.size == 32) }, q["m"] ?: "move")
            }.getOrNull()
        }
    }

    /** One file of the offer: [name] is a key (« sauvegarde », « transferts/… »), never a path on the other side. */
    data class Item(val name: String, val size: Long)

    /** A literal local address only (never a name: no DNS, nothing that could point elsewhere later). */
    fun isLocal(host: String): Boolean = runCatching {
        require(host.matches(Regex("[0-9.]+")) || host.contains(':'))
        val a = InetAddress.getByName(host)
        a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress ||
            (a is java.net.Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC)
    }.getOrDefault(false)

    fun newKey(random: SecureRandom = SecureRandom()) = ByteArray(32).also(random::nextBytes)
    fun newToken(random: SecureRandom = SecureRandom()) = b64(ByteArray(18).also(random::nextBytes))

    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun unb64(s: String) = Base64.getUrlDecoder().decode(s)

    /**
     * Each stream starts with 8 random bytes in clear: nonce = those bytes + the chunk number, so
     * two streams never share a nonce under the key (several requests, both directions). Every
     * chunk is [len 4][last 1][ciphertext+tag], with the stream's kind, the chunk number and the
     * « last » mark authenticated: a changed, reordered or cut stream fails, never half-trusted.
     */
    private fun nonce(prefix: ByteArray, chunk: Int) = ByteArray(12).also { n ->
        prefix.copyInto(n, 0, 0, 8)
        for (i in 0 until 4) n[8 + i] = (chunk ushr (24 - 8 * i)).toByte()
    }

    private fun aad(stream: String, chunk: Int, last: Boolean) = "$stream|$chunk|${if (last) 1 else 0}".toByteArray()

    /** Writes [input] encrypted, chunk by chunk, the last one marked. [stream] names what it is (« liste », « f:3 », « envoi:fusion »). */
    fun sendEncrypted(key: ByteArray, stream: String, input: InputStream, out: OutputStream, random: SecureRandom = SecureRandom()) {
        val prefix = ByteArray(8).also(random::nextBytes)
        out.write(prefix)
        var cur = ByteArray(CHUNK); var next = ByteArray(CHUNK)
        fun fill(b: ByteArray): Int { var n = 0; while (n < CHUNK) { val r = input.read(b, n, CHUNK - n); if (r < 0) break; n += r }; return n }
        var n = fill(cur)
        var chunk = 0
        while (true) {
            // Read ahead one chunk to know whether this one is the last.
            val m = if (n == CHUNK) fill(next) else 0
            val last = m == 0
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(prefix, chunk)))
            c.updateAAD(aad(stream, chunk, last))
            val enc = c.doFinal(cur, 0, n)
            out.write(int(enc.size)); out.write(if (last) 1 else 0); out.write(enc)
            if (last) break
            chunk++
            val t = cur; cur = next; next = t; n = m
        }
        out.flush()
    }

    /** Reads what [sendEncrypted] wrote into [out], at most [max] bytes; anything changed or cut fails. */
    fun receiveEncrypted(key: ByteArray, stream: String, input: InputStream, out: OutputStream, max: Long = Long.MAX_VALUE): Long {
        val din = DataInputStream(input)
        val prefix = ByteArray(8); din.readFully(prefix)
        var chunk = 0; var total = 0L
        while (true) {
            val len = din.readInt()
            require(len in 16..(CHUNK + 16)) { Texts.get("handover.damaged") }
            val last = when (din.readUnsignedByte()) { 0 -> false; 1 -> true; else -> error(Texts.get("handover.damaged")) }
            val enc = ByteArray(len); din.readFully(enc)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(prefix, chunk)))
            c.updateAAD(aad(stream, chunk, last))
            val plain = c.doFinal(enc)
            total += plain.size
            require(total <= max) { Texts.get("handover.tooMuch") }
            out.write(plain)
            if (last) return total
            chunk++
        }
    }

    private fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    /**
     * The old phone's side. [items] and [open] give what is offered; [receive] (sync only) takes
     * what the other device sends back. A wrong token closes the offer at once (no guessing).
     */
    class Server(
        private val items: () -> List<Item>,
        private val open: (String) -> InputStream?,
        private val receive: ((String, ByteArray) -> Unit)? = null,
        bind: InetAddress? = null,
        val ttlMs: Long = 15 * 60_000L,
        private val now: () -> Long = System::currentTimeMillis,
    ) : AutoCloseable {
        val key = newKey()
        val token = newToken()
        private val socket = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(bind, 0)) }
        val port: Int get() = socket.localPort
        private val started = now()

        @Volatile var served = 0; private set

        @Volatile var closed = false; private set

        /** Called with each item sent, for the progress on screen. */
        @Volatile var onSent: ((String, Long) -> Unit)? = null

        /** Called when the other device says it has everything (« /fin »): the offer is closed. */
        @Volatile var onFinished: (() -> Unit)? = null

        /** The one device this offer serves: the first that shows the right token. */
        @Volatile private var client: InetAddress? = null

        private val thread = Thread({ loop() }, "passage").apply { isDaemon = true; start() }

        fun offer(host: String, mode: String) = Offer(host, port, token, key, mode)

        private fun loop() {
            while (!closed) {
                val s = WhileOpen.next("Passage vers un autre téléphone", { closed || socket.isClosed }) { socket.accept() } ?: break
                if (now() - started > ttlMs) { close(); runCatching { s.close() }; break }
                Thread { runCatching { s.use { serve(it) } } }.apply { isDaemon = true }.start()
            }
        }

        private fun serve(s: Socket) {
            s.soTimeout = 60_000
            val inp = BufferedInputStream(s.getInputStream())
            val line = readLine(inp)
            val parts = line.split(' ')
            if (parts.size < 3) return
            val (method, path) = parts[0] to parts[1]
            var len = 0L
            while (true) { val h = readLine(inp); if (h.isEmpty()) break; if (h.startsWith("content-length:", true)) len = h.substringAfter(':').trim().toLong() }
            val q = path.substringAfter('?', "").split('&').filter { it.contains('=') }.associate { val (k, v) = it.split('=', limit = 2); k to URLDecoder.decode(v, "UTF-8") }
            val out = s.getOutputStream()
            val from = s.inetAddress
            val ok = q["t"] == token && synchronized(this) { (client ?: from.also { client = it }) == from }
            if (!ok) {
                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush()
                close() // a wrong token or a second device ends the offer: nothing can be guessed nor shared
                return
            }
            val route = path.substringBefore('?')
            when {
                method == "GET" && route == "/liste" -> {
                    val list = items().joinToString("\n") { "${it.size}\t${it.name}" }
                    header(out)
                    sendEncrypted(key, "liste", list.toByteArray().inputStream(), out)
                }

                method == "GET" && route == "/f" -> {
                    val name = q["n"] ?: return
                    val all = items()
                    val i = all.indexOfFirst { it.name == name }
                    if (i < 0) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
                    val src = open(name) ?: return
                    header(out)
                    src.use { sendEncrypted(key, "f:$i", it, out) }
                    served++
                    onSent?.invoke(name, all[i].size)
                }

                method == "POST" && route == "/envoi" && receive != null -> {
                    val name = q["n"] ?: return
                    require(len in 0..BackupArchive.MAX_BYTES)
                    val bo = java.io.ByteArrayOutputStream()
                    receiveEncrypted(key, "envoi:$name", inp, bo, BackupArchive.MAX_BYTES)
                    receive.invoke(name, bo.toByteArray())
                    out.write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush()
                }

                route == "/fin" -> {
                    out.write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush()
                    close()
                    onFinished?.invoke()
                }

                else -> out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
            }
        }

        private fun header(out: OutputStream) {
            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n\r\n".toByteArray())
        }

        override fun close() { closed = true; runCatching { socket.close() } }
    }

    private fun readLine(inp: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val c = inp.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) sb.append(c.toChar())
            require(sb.length < 8192) { Texts.get("handover.lineTooLong") }
        }
        return sb.toString()
    }

    /** The new phone's side. */
    class Client(private val offer: Offer, private val timeoutMs: Int = 30_000) {
        private fun request(method: String, route: String, extra: String = "", body: ((OutputStream) -> Unit)? = null): Pair<Socket, InputStream> {
            val s = Socket()
            s.connect(InetSocketAddress(offer.host, offer.port), timeoutMs)
            s.soTimeout = timeoutMs
            val out = s.getOutputStream()
            out.write("$method $route?t=${URLEncoder.encode(offer.token, "UTF-8")}$extra HTTP/1.1\r\nHost: ${offer.host}\r\nConnection: close\r\n\r\n".toByteArray())
            body?.invoke(out)
            out.flush()
            val inp = BufferedInputStream(s.getInputStream())
            val status = readLine(inp)
            if (!status.contains(" 200") && !status.contains(" 204")) { s.close(); error(Texts.get("handover.refused", status)) }
            while (readLine(inp).isNotEmpty()) { /* headers */ }
            return s to inp
        }

        fun list(): List<Item> {
            val (s, inp) = request("GET", "/liste")
            s.use {
                val bo = java.io.ByteArrayOutputStream()
                receiveEncrypted(offer.key, "liste", inp, bo, 16L * 1024 * 1024)
                return bo.toString("UTF-8").lines().filter { it.isNotBlank() }.map { l -> Item(l.substringAfter('\t'), l.substringBefore('\t').toLongOrNull() ?: 0) }
            }
        }

        /** Fetches [item] into [out] (number [index] in [list]'s order). */
        fun fetch(item: Item, index: Int, out: OutputStream): Long {
            val (s, inp) = request("GET", "/f", "&n=" + URLEncoder.encode(item.name, "UTF-8"))
            // Never more than announced: the list said how big each item is.
            s.use { return receiveEncrypted(offer.key, "f:$index", inp, out, item.size) }
        }

        fun fetchToFile(item: Item, index: Int, target: File): Long {
            target.parentFile?.mkdirs()
            val tmp = File(target.path + ".passage")
            val n = tmp.outputStream().use { fetch(item, index, it) }
            if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
            return n
        }

        /** Sync (CF-90): sends [bytes] back under [name]. */
        fun send(name: String, bytes: ByteArray) {
            val (s, _) = request("POST", "/envoi", "&n=" + URLEncoder.encode(name, "UTF-8")) { out -> sendEncrypted(offer.key, "envoi:$name", bytes.inputStream(), out) }
            s.close()
        }

        /** Tells the other device that everything arrived: it closes its offer. */
        fun finish() {
            runCatching { request("GET", "/fin").first.close() }
        }
    }
}
