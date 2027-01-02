package fr.lillite.partage.ed2k

import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A minimal eD2k server on 127.0.0.1 for tests: login (high ID), status, welcome
 * message, an announced server list, and sources from [sources] (by file hash).
 */
class FakeEd2kServer(
    val name: String,
    private val announce: ByteArray? = null,
    private val sources: (String) -> List<Pair<ByteArray, Int>> = { listOf(byteArrayOf(10, 1, 2, 3) to 4662) },
    bind: InetAddress = InetAddress.getLoopbackAddress(),
    /** Announces obfuscation (TCP flag 0x400) and answers OP_GETSOURCES_OBFU with this user hash. */
    private val obfuscatedSourceHash: ByteArray? = null,
    /** Low ID to give a client by its address (null: high ID 10.10.10.10); enables callbacks. */
    private val lowIdFor: (InetAddress) -> Int? = { null },
    /** Keyword searches: this many pages of [searchPageSize] files, the next one on OP_QUERY_MORE_RESULT. */
    private val searchPages: Int = 0,
    private val searchPageSize: Int = 20,
    /** First number of the files it finds (two servers with other numbers have other files). */
    private val fileBase: Int = 0,
    /** OP_GETSOURCES answered from [sources] too (by default it gives 10.1.2.3:4662 only). */
    private val plainSources: Boolean = false,
    /** 0: a free port; else this one (a server back where it was). */
    port: Int = 0,
    /** Introduces two low IDs (TM-1): 0x60 answered, 0x9F read on the TCP port + 4. */
    private val holePunch: Boolean = false,
) : AutoCloseable {
    /** Where each low ID's 0x9F came from, by address; and the punches asked (requester, target). */
    val udpEndpoints = ConcurrentHashMap<InetAddress, java.net.InetSocketAddress>()
    val punches = CopyOnWriteArrayList<Pair<Int, Int>>()
    private var udp: java.net.DatagramSocket? = null
    /** Searches (0x16) and « more » requests (0x21) received. */
    val searches = java.util.concurrent.atomic.AtomicInteger()
    val moreRequests = java.util.concurrent.atomic.AtomicInteger()

    /** RS-185: takes the searches without a word. */
    @Volatile var mute = false
    /** Logged-on clients: ID → (output stream, address, listen port). */
    private class Login(val out: OutputStream, val ip: InetAddress, val port: Int)
    private val logged = ConcurrentHashMap<Int, Login>()
    /** OP_CALLBACKREQUEST received (low IDs asked for) and relayed. */
    val callbacks = CopyOnWriteArrayList<Int>()

    /** What became of each OP_CALLBACKREQUEST, timestamped, for the test reports (#289). */
    val callbackLog = CopyOnWriteArrayList<String>()
    private val server = ServerSocket().apply {
        reuseAddress = true
        bind(java.net.InetSocketAddress(bind, port), 10)
    }
    val port get() = server.localPort
    val logins = java.util.concurrent.atomic.AtomicInteger()
    /** TCP port each login announced, in order (CX-36: the public one). */
    val loginPorts = CopyOnWriteArrayList<Int>()
    val sourceRequests = ConcurrentHashMap.newKeySet<String>()
    /** Opcodes received, in order ("zlib:15" for a compressed OP_OFFERFILES). */
    val packets = CopyOnWriteArrayList<String>()
    /** Number of files in the last OP_OFFERFILES. */
    @Volatile var offered = -1

    /** OP_OFFERFILES received, by any login. */
    val offers = java.util.concurrent.atomic.AtomicInteger()

    /** SV-37: this server closes each login, after this message when it is not empty. */
    @Volatile var refusal: String? = null

    /** CX-41: from now on nothing is answered (a link dead somewhere on the way). */
    @Volatile var silent = false

    /** Like a server that answers OP_GETSERVERLIST once at most, or never (false): no answer to the probes. */
    @Volatile var answersServerList = true

    /** Server lists still to send (a real server may answer the request once only). */
    @Volatile var listAnswersLeft = Int.MAX_VALUE
    private val clients = CopyOnWriteArrayList<Socket>()
    @Volatile private var closed = false

    init {
        if (holePunch) {
            val s = java.net.DatagramSocket(java.net.InetSocketAddress(bind, server.localPort + 4)).also { udp = it }
            Thread({
                while (!closed) {
                    val p = java.net.DatagramPacket(ByteArray(2048), 2048)
                    runCatching { s.receive(p) }.onFailure { return@Thread }
                    if (p.length >= 18 && p.data[0] == 0xE3.toByte() && p.data[1] == 0x9F.toByte()) udpEndpoints[p.address] = java.net.InetSocketAddress(p.address, p.port)
                }
            }, "fake-$name-udp").apply { isDaemon = true; start() }
        }
        Thread({
            while (!closed) {
                val c = runCatching { server.accept() }.getOrNull() ?: break
                clients += c
                Thread({ serve(c) }, "fake-$name").apply { isDaemon = true; start() }
            }
        }, "fake-$name-accept").apply { isDaemon = true; start() }
    }

    private fun send(out: OutputStream, opcode: Int, body: ByteBuffer.() -> Unit) {
        val b = ByteBuffer.allocate(65536).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0xE3.toByte()).putInt(0).put(opcode.toByte()); b.body()
        b.putInt(1, b.position() - 5)
        out.write(b.array(), 0, b.position()); out.flush()
    }

    /** OP_SEARCHRESULT for page [page] (count, files with name and size tags, « more » flag). */
    private fun sendSearchPage(out: OutputStream, page: Int) = if (mute) Unit else send(out, 0x33) {
        val n = if (page < searchPages) searchPageSize else 0
        putInt(n)
        for (i in 0 until n) {
            val k = fileBase + page * searchPageSize + i
            put(ByteBuffer.allocate(16).putInt(0x5EA4C000 + k).putInt(k).putLong(0x0123456789L).array()) // file hash
            putInt(0x0A0A0A0A).putShort(4662) // client ID and port
            putInt(2) // tags
            val name = "film $k.avi".toByteArray()
            put(0x02).putShort(1).put(0x01).putShort(name.size.toShort()).put(name) // FT_FILENAME
            put(0x03).putShort(1).put(0x02).putInt(700_000_000) // FT_FILESIZE
        }
        put(if (page + 1 < searchPages) 1 else 0)
    }

    /** OP_FOUNDSOURCES for [hash]: 10.1.2.3:4662, or [sources] with [plainSources]. */
    private fun plainSourcesTo(out: OutputStream, hash: ByteArray) {
        val hex = hash.joinToString("") { "%02x".format(it) }
        sourceRequests += hex
        val list = if (plainSources) sources(hex) else listOf(byteArrayOf(10, 1, 2, 3) to 4662)
        send(out, 0x42) { put(hash).put(list.size.toByte()); for ((ip, port) in list) put(ip).putShort(port.toShort()) }
    }

    /** SV-37: closes [c] after the message, when this server refuses. */
    private fun refuse(c: Socket, out: OutputStream): Boolean {
        val why = refusal ?: return false
        if (why.isNotEmpty()) send(out, 0x38) { val m = why.toByteArray(); putShort(m.size.toShort()).put(m) }
        c.close()
        return true
    }

    private fun serve(c: Socket) = runCatching {
        val input = DataInputStream(c.getInputStream())
        val out = c.getOutputStream()
        var searchPage = 0
        while (true) {
            val proto = input.readUnsignedByte()
            if (proto != 0xE3 && proto != 0xD4 && proto != 0xC5) return@runCatching
            val len = Integer.reverseBytes(input.readInt())
            if (len !in 1..2_000_000) return@runCatching
            val data = ByteArray(len).also { input.readFully(it) }
            if (proto == 0xD4) packets += "zlib:" + "%02x".format(data[0].toInt() and 0xFF)
            if (proto == 0xE3) packets += "%02x".format(data[0].toInt() and 0xFF)
            // not eD2k, or a dead link (silent): the packets go nowhere, nothing comes back
            if (proto != 0xE3 || silent) continue
            when (data[0].toInt() and 0xFF) {
                // OP_GETSERVERLIST (the ping): OP_SERVERSTATUS
                0x14 -> if (answersServerList && listAnswersLeft-- > 0) send(out, 0x34) { putInt(1234).putInt(56789) }

                0x01 -> { // OP_LOGINREQUEST: hash, ID, port, tags
                    logins.incrementAndGet()
                    val port = ByteBuffer.wrap(data, 21, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                    loginPorts += port
                    if (refuse(c, out)) return@runCatching
                    val low = lowIdFor(c.inetAddress)
                    val id = low ?: 0x0A0A0A0A
                    logged[id] = Login(out, c.inetAddress, port)
                    send(out, 0x38) { val m = "Bienvenue sur $name".toByteArray(); putShort(m.size.toShort()).put(m) }
                    send(out, 0x40) { putInt(id).putInt((if (obfuscatedSourceHash != null) 0x400 else 0) or (if (holePunch) 0x121000 else 0)).putInt(0) } // OP_IDCHANGE, high ID
                    send(out, 0x34) { putInt(1234).putInt(56789) } // OP_SERVERSTATUS
                    announce?.let { a -> send(out, 0x32) { put(1).put(a).putShort(4661) } } // OP_SERVERLIST
                }

                0x16 -> { searches.incrementAndGet(); searchPage = 0; sendSearchPage(out, 0) } // OP_SEARCHREQUEST

                0x21 -> { moreRequests.incrementAndGet(); sendSearchPage(out, ++searchPage) } // OP_QUERY_MORE_RESULT

                // OP_OFFERFILES (an empty one may also be aMule's keep-alive, after one ping interval)
                0x15 -> {
                    offered = ByteBuffer.wrap(data, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    offers.incrementAndGet()
                }

                0x19 -> { // OP_GETSOURCES
                    plainSourcesTo(out, data.copyOfRange(1, 17))
                }

                0x23 -> { // OP_GETSOURCES_OBFU: hash + size (u32, or 0 + u64)
                    val hash = data.copyOfRange(1, 17)
                    sourceRequests += hash.joinToString("") { "%02x".format(it) }
                    packets += "obfu"
                    val list = sources(hash.joinToString("") { "%02x".format(it) })
                    send(out, 0x44) { // OP_FOUNDSOURCES_OBFU
                        put(hash).put(list.size.toByte())
                        for ((ip, port) in list) {
                            put(ip).putShort(port.toShort())
                            val h = obfuscatedSourceHash
                            if (h != null) put(0x83.toByte()).put(h) else put(0)
                        }
                    }
                }

                0x1C -> callback(out, ByteBuffer.wrap(data, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int)

                0x60 -> if (holePunch) punch(out, ByteBuffer.wrap(data, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int)

                else -> Unit
            }
        }
    }

    /** ed2k-server's hole punch: 0x37 to the target, then 0x61 to both (30 bytes, the requester dials). */
    private fun punch(out: OutputStream, target: Int) {
        val me = logged.entries.firstOrNull { it.value.out === out } ?: return
        punches += me.key to target
        val other = logged[target]
        val mine = udpEndpoints[me.value.ip]
        val its = other?.let { udpEndpoints[it.ip] }
        if (other == null || mine == null || its == null) { synchronized(out) { send(out, 0x62) { putInt(target).put(2) } }; return }
        synchronized(other.out) { send(other.out, 0x37) { put(mine.address.address).putShort(mine.port.toShort()).putInt(me.key).put(0) } }
        fun info(to: Login, at: java.net.InetSocketAddress, l: Login, id: Int, role: Int) = synchronized(to.out) {
            send(to.out, 0x61) { put(at.address.address).putShort(l.port.toShort()).putShort(at.port.toShort()).put(ByteArray(16)).put(role.toByte()).putInt(id).put(0) }
        }
        // ed2k-server sends each answer three times: at once, then after 1.2 and 3 s
        Thread({
            for (wait in longArrayOf(0, 1_200, 1_800)) {
                Thread.sleep(wait)
                runCatching {
                    info(me.value, its, other, target, 0)
                    info(other, mine, me.value, me.key, 1)
                }
            }
        }, "faux-serveur-0x61").apply { isDaemon = true }.start()
    }

    /** A server message (OP_SERVERMESSAGE) to everyone logged in. */
    fun say(text: String) = logged.values.forEach { l -> synchronized(l.out) { send(l.out, 0x38) { val m = text.toByteArray(); putShort(m.size.toShort()).put(m) } } }

    fun dropClients() { clients.forEach { runCatching { it.close() } }; clients.clear() }

    override fun close() { closed = true; runCatching { server.close() }; runCatching { udp?.close() }; dropClients() }

    /** OP_CALLBACKREQUEST <ID 4>: tell that low ID to connect to the asker. */
    private fun callback(out: OutputStream, id: Int) {
        callbacks += id
        val asker = logged.values.firstOrNull { it.out === out }
        val target = logged[id]
        if (target == null || asker == null) {
            callbackLog += "${java.time.LocalTime.now()} rappel de $id refusé (" + (if (target == null) "ID inconnue" else "demandeur inconnu") + ")"
            send(out, 0x36) { putInt(id) } // OP_CALLBACK_FAIL
        } else {
            callbackLog += "${java.time.LocalTime.now()} rappel de $id relayé vers ${target.ip.hostAddress} (demandé par ${asker.ip.hostAddress}:${asker.port})"
            synchronized(target.out) { send(target.out, 0x35) { put(asker.ip.address).putShort(asker.port.toShort()) } } // OP_CALLBACKREQUESTED
        }
    }
}

