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
 * never goes over the network. The offer belongs to the first device that proves it read the code
 * (any other is refused) and ends [Server.ttlMs] after that device's last sign of life, at « /fin »,
 * or when closed. What is asked is encrypted too ([HandoverRequest], PN-1); a device with an earlier
 * version of the app still asks with the token, and is served as before.
 */
object Handover {
    const val SCHEME = "partagep2p"
    private const val CHUNK = 1 shl 20

    /** What this version speaks: 2 = encrypted requests, 3 = pieces of files (PN-25). Written in the link; an earlier version ignores it. */
    const val VERSION = 3

    /** From this version on, a passage goes on where it was cut. */
    const val PIECES = 3

    data class Offer(val host: String, val port: Int, val token: String, val key: ByteArray, val mode: String, val version: Int = VERSION) {
        /** The link of the QR code: « partagep2p://passage?h=…&p=…&t=…&k=…&m=…&v=… ». */
        fun link(): String {
            fun e(s: String) = URLEncoder.encode(s, "UTF-8")
            return "$SCHEME://passage?h=${e(host)}&p=$port&t=${e(token)}&k=${e(b64(key))}&m=${e(mode)}" + if (version > 1) "&v=$version" else ""
        }

        companion object {
            fun parse(link: String): Offer? = runCatching {
                if (!link.startsWith("$SCHEME://passage?")) return null
                val q = link.substringAfter('?').split('&').associate { val (k, v) = it.split('=', limit = 2); k to URLDecoder.decode(v, "UTF-8") }
                val host = q["h"]!!
                // Only a local address: a QR code never sends the phone's data anywhere else.
                require(isLocal(host)) { Texts.get("handover.notLocal") }
                Offer(host, q["p"]!!.toInt(), q["t"]!!, unb64(q["k"]!!).also { require(it.size == 32) }, q["m"] ?: "move", q["v"]?.toIntOrNull() ?: 1)
            }.getOrNull()
        }
    }

    /**
     * One file of the offer: [name] is a key (« sauvegarde », « transferts/… »), never a path on the other side.
     * [stamp] changes when the file does (its date there); 0 = not said.
     */
    data class Item(val name: String, val size: Long, val stamp: Long = 0)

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
     * The old phone's side. The items are asked with « apart » when the other phone takes the big parts
     * of the backup as files of their own (PN-15). [items] and [open] give what is offered; [receive] (sync only) takes
     * what the other device sends back. A request without the proof that the code was read is refused.
     */
    class Server(
        private val items: (apart: Boolean) -> List<Item>,
        private val open: (String) -> InputStream?,
        private val receive: ((String, ByteArray) -> Unit)? = null,
        private var bind: InetAddress? = null,
        /** Without a sign of life of the other device for that long, the offer ends. */
        val ttlMs: Long = 15 * 60_000L,
        /** However lively the other device, the offer ends. */
        private val maxMs: Long = 12 * 3600_000L,
        // not the clock on the wall, which may be set back
        private val now: () -> Long = { System.nanoTime() / 1_000_000 },
        private val checkMs: Long = 1_000,
    ) : AutoCloseable {
        val key = newKey()
        val token = newToken()
        @Volatile private var socket = listening(bind, 0)
        val port: Int get() = socket.localPort
        private val started = now()

        /** When the device this offer serves last asked for, or took, anything. */
        @Volatile private var lastSeen = started

        /** How many items the other device has: sent whole, or kept from a passage that was cut. */
        val served: Int get() = already + sent.size

        private val sent = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        @Volatile private var already = 0

        @Volatile var closed = false; private set

        /** The other device said it has everything. */
        @Volatile var finished = false; private set

        /** The offer ended by itself: nobody came, or the other device went away. */
        @Volatile var expired = false; private set

        /** Called with each item sent, for the progress on screen. */
        @Volatile var onSent: ((String, Long) -> Unit)? = null

        /** Called when the other device says it has everything (« /fin »): the offer is closed. */
        @Volatile var onFinished: (() -> Unit)? = null

        /** Called when the offer ends by itself (see [expired]). */
        @Volatile var onExpired: (() -> Unit)? = null

        /** The one device this offer serves: the first that proves it read the code. */
        @Volatile private var client: InetAddress? = null

        /** The name that device gave itself: after a cut it may come back from another address. */
        private var device: String? = null

        /** Encrypted requests already served: one heard on the way and sent again is refused. */
        private val seen = HashSet<String>()

        /** Connections being served, cut when the offer ends. */
        private val active = java.util.concurrent.ConcurrentHashMap.newKeySet<Socket>()

        private val thread = Thread({ loop() }, "passage").apply { isDaemon = true; start() }
        private val watch = Thread({ watch() }, "passage-duree").apply { isDaemon = true; start() }

        fun offer(host: String, mode: String) = Offer(host, port, token, key, mode)

        private fun listening(at: InetAddress?, port: Int) = ServerSocket().apply {
            reuseAddress = true
            try {
                bind(InetSocketAddress(at, port))
            } catch (e: java.io.IOException) {
                close()
                throw e
            }
        }

        /**
         * Listens again, at [address] when this phone came back to the network under another one. The key
         * and the other device stay; the port too, when it is free. False when it is not possible now.
         */
        fun move(address: InetAddress? = bind): Boolean = synchronized(this) {
            if (closed) return false
            val before = socket
            val port = before.localPort
            // the same address and port are free only once the old socket is closed
            runCatching { before.close() }
            val next = runCatching { listening(address, port) }.recoverCatching { listening(address, 0) }.getOrNull() ?: return false
            bind = address
            socket = next
            true
        }

        private fun loop() {
            var failures = 0
            while (!closed) {
                val now = socket
                val s = WhileOpen.next("Passage vers un autre téléphone", { closed || now.isClosed }) {
                    try {
                        now.accept().also { failures = 0 }
                    } catch (e: java.io.IOException) {
                        // Android ends the sockets of an address the phone lost, for good: another one is needed
                        if (++failures >= DEAD_AFTER && !now.isClosed && move()) failures = 0
                        throw e
                    }
                }
                if (s == null) {
                    // moved, or lost its address: [move] is asked again
                    if (!closed && socket === now) Thread.sleep(checkMs).also { move() }
                    continue
                }
                active += s
                if (closed || !welcome(s)) {
                    end(s)
                    continue
                }
                Thread { try { runCatching { s.use { serve(it) } } } finally { active -= s } }.apply { isDaemon = true }.start()
            }
        }

        /** The device this offer serves is always let in; no other address takes every connection for itself. */
        private fun welcome(s: Socket): Boolean = s.inetAddress == client ||
            active.count { it.inetAddress == s.inetAddress } <= MAX_PER_ADDRESS && active.count { it.inetAddress != client } <= MAX_CONNECTIONS

        private fun end(s: Socket) {
            active -= s
            runCatching { s.close() }
        }

        private fun watch() {
            while (!closed) {
                val t = now()
                if (t - lastSeen > ttlMs || t - started > maxMs) {
                    if (finish()) {
                        expired = true
                        onExpired?.invoke()
                    }
                    return
                }
                Thread.sleep(checkMs)
            }
        }

        @Volatile private var apart = false

        /** What the other device was told: it asks by this list, whatever changed since. */
        @Volatile private var told: List<Item>? = null

        private fun listed(asked: String): String {
            apart = asked == APART || asked == APART_PIECES
            val all = items(apart)
            told = all
            return all.joinToString("\n") { if (asked == APART_PIECES) "${it.size}\t${it.stamp}\t${it.name}" else "${it.size}\t${it.name}" }
        }

        /** The item asked for (empty: none), or null for a request to refuse. */
        private fun asked(method: String, route: String, q: Map<String, String>, from: InetAddress): String? {
            val sealed = q["a"]
            val name = if (sealed != null) {
                HandoverRequest.open(key, method, route, sealed)
            } else {
                // an earlier version of the app
                q["n"].orEmpty().takeIf { java.security.MessageDigest.isEqual(q["t"].orEmpty().toByteArray(), token.toByteArray()) }
            } ?: return null
            val who = q["d"]?.let { HandoverRequest.open(key, DEVICE, "", it) }
            return name.takeIf { mine(from, who, sealed) }
        }

        /** Whether the device at [from], named [who], is the one this offer serves. */
        @Synchronized private fun mine(from: InetAddress, who: String?, sealed: String?): Boolean {
            val known = client
            val same = known == null || known == from || sealed != null && who != null && who == device
            if (!same || sealed != null && !seen.add(sealed)) return false
            if (known == null) device = who
            client = from
            return true
        }

        private fun serve(s: Socket) {
            s.soTimeout = HEAD_MS
            val inp = BufferedInputStream(s.getInputStream())
            // a request comes at once: what drips keeps no place
            val slow = Thread {
                runCatching {
                    Thread.sleep(HEAD_MS.toLong())
                    end(s)
                }
            }.apply { isDaemon = true }
            slow.start()
            val line = readLine(inp)
            val parts = line.split(' ')
            if (parts.size < 3) return
            val (method, path) = parts[0] to parts[1]
            var len = 0L
            while (true) { val h = readLine(inp); if (h.isEmpty()) break; if (h.startsWith("content-length:", true)) len = h.substringAfter(':').trim().toLong() }
            slow.interrupt()
            s.soTimeout = BODY_MS
            val q = path.substringAfter('?', "").split('&').filter { it.contains('=') }.associate { val (k, v) = it.split('=', limit = 2); k to URLDecoder.decode(v, "UTF-8") }
            val route = path.substringBefore('?')
            val name = asked(method, route, q, s.inetAddress)
            if (name == null) {
                val out = s.getOutputStream()
                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush()
                return
            }
            lastSeen = now()
            // what is taken shows the other device is there: a long file never ends the offer
            val out = object : java.io.FilterOutputStream(s.getOutputStream()) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    out.write(b, off, len)
                    lastSeen = now()
                }
            }
            when {
                method == "GET" && route == "/liste" -> {
                    val list = listed(name)
                    header(out)
                    sendEncrypted(key, "liste", list.toByteArray().inputStream(), out)
                }

                method == "GET" && route == "/f" -> {
                    val (i, item) = offered(name) ?: return missing(out)
                    val src = opened(name) ?: return missing(out)
                    header(out)
                    src.use { sendEncrypted(key, "f:$i", it, out) }
                    gone(item)
                }

                // PN-25: a piece of a file, for a passage that goes on where it was cut
                method == "GET" && route == "/r" -> piece(name, out) { i, piece, src ->
                    sendEncrypted(key, "r:$i:${piece.from}", src, out)
                    if (piece.from + piece.length == piece.item.size) gone(piece.item)
                }

                // PN-25: what the blocks of a file are here, to send again only those that changed
                method == "GET" && route == "/h" -> piece(name, out) { i, piece, src ->
                    sendEncrypted(key, "h:$i:${piece.from}", Blocks.hashes(src, piece.length).inputStream(), out)
                }

                method == "GET" && route == "/deja" -> {
                    already = name.toIntOrNull()?.coerceIn(0, told?.size ?: 0) ?: 0
                    done(out)
                }

                method == "POST" && route == "/envoi" && receive != null && name.isNotEmpty() -> {
                    require(len in 0..BackupArchive.MAX_BYTES)
                    val bo = java.io.ByteArrayOutputStream()
                    receiveEncrypted(key, "envoi:$name", inp, bo, BackupArchive.MAX_BYTES)
                    receive.invoke(name, bo.toByteArray())
                    done(out)
                }

                route == "/fin" -> {
                    done(out)
                    active -= s // its answer still goes out
                    if (finish(byPeer = true)) onFinished?.invoke()
                }

                else -> missing(out)
            }
        }

        private fun offered(name: String): IndexedValue<Item>? =
            (told ?: items(apart).also { told = it }).withIndex().firstOrNull { it.value.name == name }

        /** Null when the file cannot be read: said at once, the other device does not wait for it. */
        private fun opened(name: String): InputStream? = runCatching { open(name) }.getOrNull()

        private fun gone(item: Item) {
            if (sent.add(item.name)) onSent?.invoke(item.name, item.size)
        }

        private fun piece(asked: String, out: OutputStream, send: (Int, Piece, InputStream) -> Unit) {
            val (from, length, name) = asked.split(' ', limit = 3).takeIf { it.size == 3 } ?: return missing(out)
            val (i, item) = offered(name) ?: return missing(out)
            val piece = Piece(item, from.toLongOrNull() ?: -1, length.toLongOrNull() ?: -1)
            if (!piece.valid) return missing(out)
            val src = opened(name) ?: return missing(out)
            src.use {
                Blocks.skip(it, piece.from)
                header(out)
                send(i, piece, Blocks.limited(it, piece.length))
            }
        }

        private fun missing(out: OutputStream) = out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())

        private fun done(out: OutputStream) {
            out.write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n".toByteArray())
            out.flush()
        }

        private fun header(out: OutputStream) {
            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n\r\n".toByteArray())
        }

        /** Ends the offer and what it was sending; true for the one call that ended it. */
        private fun finish(byPeer: Boolean = false): Boolean {
            synchronized(this) {
                if (closed) return false
                finished = byPeer
                closed = true
            }
            runCatching { socket.close() }
            active.forEach { runCatching { it.close() } }
            return true
        }

        override fun close() { finish() }
    }

    /** Asked with the list by a version that takes the big parts of the backup apart; an earlier one ignores it. */
    private const val APART = "a-part"

    /** The same, from a version that takes pieces of files: each item comes with its [Item.stamp]. */
    private const val APART_PIECES = "a-part-morceaux"

    /** What the name a device gives itself is sealed for: never a request. */
    private const val DEVICE = "APPAREIL"

    /** So many failures in a row: the listening socket is dead. */
    private const val DEAD_AFTER = 5

    private class Piece(val item: Item, val from: Long, val length: Long) {
        val valid get() = from >= 0 && length >= 0 && length <= item.size - from
    }
    private const val MAX_CONNECTIONS = 64
    private const val MAX_PER_ADDRESS = 8
    private const val HEAD_MS = 10_000
    private const val BODY_MS = 60_000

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

    /** The new phone's side. [device]: the name this phone gives itself, the same when it comes back. */
    class Client(offer: Offer, private val timeoutMs: Int = 30_000, private val device: String = newToken()) {
        /** Changes when the code is read again: the other phone came back under another address. */
        @Volatile var offer: Offer = offer

        /** How many requests the other phone answered: a failure after that is not one of the network alone. */
        @Volatile var answered = 0; private set

        val pieces: Boolean get() = offer.version >= PIECES

        private fun request(method: String, route: String, name: String = "", body: ((OutputStream) -> Unit)? = null): Pair<Socket, InputStream> {
            val offer = offer
            val asked = if (offer.version > 1) {
                "a=" + HandoverRequest.seal(offer.key, method, route, name) + "&d=" + HandoverRequest.seal(offer.key, DEVICE, "", device)
            } else {
                // the other device has an earlier version of the app
                "t=" + URLEncoder.encode(offer.token, "UTF-8") + if (name.isEmpty()) "" else "&n=" + URLEncoder.encode(name, "UTF-8")
            }
            val s = Socket()
            try {
                s.connect(InetSocketAddress(offer.host, offer.port), timeoutMs)
                s.soTimeout = timeoutMs
                val out = s.getOutputStream()
                val lines = listOf("$method $route?$asked HTTP/1.1", "Host: ${offer.host}", "Connection: close", "", "")
                out.write(lines.joinToString("\r\n").toByteArray())
                body?.invoke(out)
                out.flush()
                val inp = BufferedInputStream(s.getInputStream())
                val status = readLine(inp)
                // cut before its answer
                if (status.isEmpty()) throw java.io.EOFException(Texts.get("handover.refused", status))
                check(status.contains(" 200") || status.contains(" 204")) { Texts.get("handover.refused", status) }
                while (readLine(inp).isNotEmpty()) { /* headers */ }
                answered++
                return s to inp
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                runCatching { s.close() }
                throw e
            }
        }

        fun list(): List<Item> {
            val (s, inp) = request("GET", "/liste", if (pieces) APART_PIECES else if (offer.version > 1) APART else "")
            s.use {
                val bo = java.io.ByteArrayOutputStream()
                receiveEncrypted(offer.key, "liste", inp, bo, 16L * 1024 * 1024)
                return bo.toString("UTF-8").lines().filter { it.isNotBlank() }.map { l ->
                    val rest = l.substringAfter('\t')
                    val size = l.substringBefore('\t').toLongOrNull() ?: 0
                    if (pieces) Item(rest.substringAfter('\t'), size, rest.substringBefore('\t').toLongOrNull() ?: 0) else Item(rest, size)
                }
            }
        }

        /** PN-25: [length] bytes of [item] from [from], into [out]. */
        fun piece(item: Item, index: Int, from: Long, length: Long, out: OutputStream) {
            val (s, inp) = request("GET", "/r", "$from $length ${item.name}")
            val got = s.use { receiveEncrypted(offer.key, "r:$index:$from", inp, out, length) }
            check(got == length) { Texts.get("handover.damaged") }
        }

        /** PN-25: the hashes of the blocks of [item] on the other phone, over [length] bytes from [from] (see [Blocks]). */
        fun hashes(item: Item, index: Int, from: Long, length: Long): ByteArray {
            val (s, inp) = request("GET", "/h", "$from $length ${item.name}")
            val bo = java.io.ByteArrayOutputStream()
            s.use { receiveEncrypted(offer.key, "h:$index:$from", inp, bo, Blocks.hashedSize(length)) }
            return bo.toByteArray().also { check(it.size.toLong() == Blocks.hashedSize(length)) { Texts.get("handover.damaged") } }
        }

        /** PN-25: tells how many items are here already, for what the other phone shows. */
        fun already(count: Int) {
            request("GET", "/deja", "$count").first.close()
        }

        /** Fetches [item] into [out] (number [index] in [list]'s order). */
        fun fetch(item: Item, index: Int, out: OutputStream): Long {
            val (s, inp) = request("GET", "/f", item.name)
            // Never more than announced: the list said how big each item is.
            s.use { return receiveEncrypted(offer.key, "f:$index", inp, out, item.size) }
        }

        /** Fetches [item] into [target], a file of this passage only (see [Arrivals]), flushed to the disk. */
        fun fetchToFile(item: Item, index: Int, target: File): Long = java.io.FileOutputStream(target).use { out ->
            fetch(item, index, out).also { runCatching { out.fd.sync() } }
        }

        /** Sync (CF-90): sends [bytes] back under [name]. */
        fun send(name: String, bytes: ByteArray) {
            val (s, _) = request("POST", "/envoi", name) { out -> sendEncrypted(offer.key, "envoi:$name", bytes.inputStream(), out) }
            s.close()
        }

        /** Tells the other device that everything arrived: it closes its offer. */
        fun finish(): Boolean = (1..FINISH_TRIES).any { n ->
            if (n > 1) Thread.sleep(FINISH_PAUSE_MS)
            runCatching { request("GET", "/fin").first.close() }.isSuccess
        }
    }

    private const val FINISH_TRIES = 10
    private const val FINISH_PAUSE_MS = 1_000L
}
