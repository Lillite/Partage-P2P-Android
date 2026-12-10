package fr.lillite.partage.core.backup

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
 * encrypted (AES-256-GCM, 1 MiB chunks, chunk number in the nonce) with the key of the QR code,
 * which never goes over the network. The offer ends after [Server.ttlMs] or when closed.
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
                require(isLocal(host)) { "adresse hors du réseau local" }
                Offer(host, q["p"]!!.toInt(), q["t"]!!, unb64(q["k"]!!).also { require(it.size == 32) }, q["m"] ?: "move")
            }.getOrNull()
        }
    }

    /** One file of the offer: [name] is a key (« sauvegarde », « transferts/… »), never a path on the other side. */
    data class Item(val name: String, val size: Long)

    fun isLocal(host: String): Boolean = runCatching {
        val a = InetAddress.getByName(host)
        a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress ||
            (a is java.net.Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC)
    }.getOrDefault(false)

    fun newKey(random: SecureRandom = SecureRandom()) = ByteArray(32).also(random::nextBytes)
    fun newToken(random: SecureRandom = SecureRandom()) = b64(ByteArray(18).also(random::nextBytes))

    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun unb64(s: String) = Base64.getUrlDecoder().decode(s)

    private fun nonce(file: Int, chunk: Long) = ByteArray(12).also { n ->
        for (i in 0 until 4) n[i] = (file ushr (24 - 8 * i)).toByte()
        for (i in 0 until 8) n[4 + i] = (chunk ushr (56 - 8 * i)).toByte()
    }

    /** Writes [input] encrypted, chunk by chunk: [len 4][ciphertext+tag], then a zero length. */
    fun sendEncrypted(key: ByteArray, fileNo: Int, input: InputStream, out: OutputStream) {
        val buf = ByteArray(CHUNK)
        var chunk = 0L
        while (true) {
            var n = 0
            while (n < CHUNK) { val r = input.read(buf, n, CHUNK - n); if (r < 0) break; n += r }
            if (n == 0) break
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(fileNo, chunk++)))
            val enc = c.doFinal(buf, 0, n)
            out.write(int(enc.size)); out.write(enc)
            if (n < CHUNK) break
        }
        out.write(int(0)); out.flush()
    }

    /** Reads what [sendEncrypted] wrote into [out]; a changed or cut stream fails, never half-trusted. */
    fun receiveEncrypted(key: ByteArray, fileNo: Int, input: InputStream, out: OutputStream): Long {
        val din = DataInputStream(input)
        var chunk = 0L; var total = 0L
        while (true) {
            val len = din.readInt()
            if (len == 0) return total
            require(len in 17..(CHUNK + 16)) { "flux abîmé" }
            val enc = ByteArray(len); din.readFully(enc)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(fileNo, chunk++)))
            val plain = c.doFinal(enc)
            out.write(plain); total += plain.size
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

        private val thread = Thread({ loop() }, "passage").apply { isDaemon = true; start() }

        fun offer(host: String, mode: String) = Offer(host, port, token, key, mode)

        private fun loop() {
            while (!closed) {
                val s = runCatching { socket.accept() }.getOrNull() ?: break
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
            if (q["t"] != token) {
                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush()
                close() // one wrong token ends the offer: nothing can be guessed
                return
            }
            val route = path.substringBefore('?')
            when {
                method == "GET" && route == "/liste" -> {
                    val list = items().joinToString("\n") { "${it.size}\t${it.name}" }
                    header(out)
                    sendEncrypted(key, 0, list.toByteArray().inputStream(), out)
                }
                method == "GET" && route == "/f" -> {
                    val name = q["n"] ?: return
                    val all = items()
                    val i = all.indexOfFirst { it.name == name }
                    if (i < 0) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
                    val src = open(name) ?: return
                    header(out)
                    src.use { sendEncrypted(key, i + 1, it, out) }
                    served++
                    onSent?.invoke(name, all[i].size)
                }
                method == "POST" && route == "/envoi" && receive != null -> {
                    val name = q["n"] ?: return
                    require(len in 0..BackupArchive.MAX_BYTES)
                    val bo = java.io.ByteArrayOutputStream()
                    receiveEncrypted(key, -1, inp, bo)
                    receive.invoke(name, bo.toByteArray())
                    out.write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush()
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
            require(sb.length < 8192) { "ligne trop longue" }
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
            if (!status.contains(" 200") && !status.contains(" 204")) { s.close(); error("Refusé par l'autre appareil ($status)") }
            while (readLine(inp).isNotEmpty()) { /* headers */ }
            return s to inp
        }

        fun list(): List<Item> {
            val (s, inp) = request("GET", "/liste")
            s.use {
                val bo = java.io.ByteArrayOutputStream()
                receiveEncrypted(offer.key, 0, inp, bo)
                return bo.toString("UTF-8").lines().filter { it.isNotBlank() }.map { l -> Item(l.substringAfter('\t'), l.substringBefore('\t').toLongOrNull() ?: 0) }
            }
        }

        /** Fetches [item] into [out] (number [index] in [list]'s order). */
        fun fetch(item: Item, index: Int, out: OutputStream): Long {
            val (s, inp) = request("GET", "/f", "&n=" + URLEncoder.encode(item.name, "UTF-8"))
            s.use { return receiveEncrypted(offer.key, index + 1, inp, out) }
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
            val (s, _) = request("POST", "/envoi", "&n=" + URLEncoder.encode(name, "UTF-8")) { out -> sendEncrypted(offer.key, -1, bytes.inputStream(), out) }
            s.close()
        }
    }
}
