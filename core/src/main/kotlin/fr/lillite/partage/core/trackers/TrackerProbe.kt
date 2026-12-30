package fr.lillite.partage.core.trackers

import fr.lillite.partage.core.LocalHosts
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.readUpTo
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.security.SecureRandom

/**
 * Tests a tracker the polite way: one announce of a random torrent that nobody has, then the
 * « stopped » announce. An honest open tracker answers with no peer; one that gives peers for a
 * torrent that does not exist invents them. Used by our GitHub robot for the whole catalogue, and
 * by the phone only for trackers it found itself.
 */
object TrackerProbe {
    private val random = SecureRandom()
    private const val UDP_PROTOCOL_ID = 0x41727101980L
    /** Our client, as libtorrent announces it in the app (honest, stable). */
    private const val PEER_ID_PREFIX = "-LT2100-"
    private const val USER_AGENT = "libtorrent/2.1.0.0"

    /** Words of a tracker's refusal that mean « only torrents registered here ». */
    private val REGISTERED = Regex("(?i)unregistered|not registered|torrent not found|unknown torrent|not authori[sz]ed|whitelist|not allowed|access denied|forbidden|invalid info_hash|info_hash not found|requested download is not authorized")

    data class Options(
        val timeoutMs: Int = 6_000,
        /** Tries per UDP message (BEP 15 asks for retries; we keep it short and polite). */
        val udpTries: Int = 2,
        /** DNS TXT records of a name (BEP 34); null when the platform has no TXT lookup. */
        val txt: ((String) -> List<String>)? = null,
        val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
        /** I2P's HTTP proxy (our robot runs i2pd): HTTP trackers inside I2P are tested through it. */
        val i2pHttpProxy: java.net.Proxy? = null,
        /** Tests only: trackers on this machine. */
        val allowLocal: Boolean = false,
        /**
         * The app's BitTorrent proxy: HTTP trackers are tested through it, UDP ones are not tested
         * (they cannot go through it, and going beside it would show the user's address).
         */
        val proxy: java.net.Proxy = java.net.Proxy.NO_PROXY,
    )

    fun probe(url: String, o: Options = Options()): ProbeResult {
        val t = TrackerUrl.parse(url) ?: return ProbeResult(ProbeResult.Verdict.NOT_TESTED, detail = Texts.get("tracker.probe.badAddress"))
        // before the name is asked; not tested is not a failure of the tracker
        fr.lillite.partage.core.net.NetGuard.why()?.let { return ProbeResult(ProbeResult.Verdict.NOT_TESTED, detail = it) }
        if (t.family == TrackerFamily.I2P_HTTP && o.i2pHttpProxy != null) {
            return runCatching { probeHttp(t, o, o.i2pHttpProxy) }.getOrElse { ProbeResult(ProbeResult.Verdict.NO_ANSWER, detail = it.message?.take(120)) }
        }
        if (t.family.isI2p || t.family == TrackerFamily.YGGDRASIL || t.family.isWebTorrent) {
            return ProbeResult(ProbeResult.Verdict.NOT_TESTED, detail = Texts.get("tracker.probe.elsewhere", t.family))
        }
        if (o.proxy != java.net.Proxy.NO_PROXY) {
            // nothing resolved here: the proxy resolves the name
            if (t.scheme == "udp") return ProbeResult(ProbeResult.Verdict.NOT_TESTED, detail = Texts.get("tracker.probe.udpProxy"))
            return runCatching { probeHttp(t, o, o.proxy) }.getOrElse { ProbeResult(ProbeResult.Verdict.NO_ANSWER, detail = it.message?.take(120)) }
        }
        val name = t.host.trim('[', ']')
        val addrs = runCatching { o.resolve(name) }.getOrElse { return ProbeResult(ProbeResult.Verdict.NO_ANSWER, detail = Texts.get("tracker.probe.unknownName")) }
        if (addrs.isEmpty()) return ProbeResult(ProbeResult.Verdict.NO_ANSWER, detail = Texts.get("tracker.probe.unknownName"))
        val ips = addrs.map { it.hostAddress }
        if (!o.allowLocal && addrs.any(::isReserved)) return ProbeResult(ProbeResult.Verdict.LOCAL_ADDRESS, ips = ips)
        if (!t.ipv4Literal && !t.ipv6Literal && o.txt != null && bep34Denies(t, runCatching { o.txt.invoke(name) }.getOrDefault(emptyList()))) {
            return ProbeResult(ProbeResult.Verdict.BEP34_DENY, ips = ips)
        }
        val has4 = addrs.any { it is Inet4Address }
        val has6 = addrs.any { it is Inet6Address }
        val r = runCatching {
            if (t.scheme == "udp") probeUdp(addrs, t.port, o) else probeHttp(t, o, pinned = addrs)
        }.getOrElse { ProbeResult(ProbeResult.Verdict.NO_ANSWER, detail = it.message?.take(120)) }
        return r.copy(ips = ips, ipv4 = r.ipv4 ?: if (!has4) false else null, ipv6 = r.ipv6 ?: if (!has6) false else null)
    }

    /** BEP 34: « BITTORRENT » alone denies every tracker on the name; otherwise only listed ports run one. */
    fun bep34Denies(t: TrackerUrl, records: List<String>): Boolean {
        val rec = records.map { it.trim().trim('"') }.firstOrNull { it.split(' ').firstOrNull() == "BITTORRENT" } ?: return false
        val words = rec.split(' ').drop(1)
        val ports = words.mapNotNull { w ->
            val proto = w.substringBefore(':', "")
            val port = w.substringAfter(':', "").toIntOrNull()
            if (port != null && (proto == "UDP" || proto == "TCP")) proto to port else null
        }
        if (ports.isEmpty()) return true
        val proto = if (t.scheme == "udp") "UDP" else "TCP"
        return ports.none { it.first == proto && it.second == t.port }
    }

    /** Addresses a public tracker never has: local network, loopback, reserved, CGNAT, multicast. */
    fun isReserved(a: InetAddress): Boolean {
        if (LocalHosts.isLocalAddress(a) || a.isAnyLocalAddress || a.isMulticastAddress) return true
        val b = a.address
        if (a is Inet4Address) {
            val x = b[0].toInt() and 0xFF; val y = b[1].toInt() and 0xFF
            return x == 0 || x == 127 || (x == 100 && y in 64..127) || (x == 169 && y == 254) ||
                (x == 192 && y == 0 && (b[2].toInt() and 0xFF) == 0) || (x == 198 && y in 18..19) || x >= 240
        }
        if (a is Inet6Address) {
            // Documentation prefix 2001:db8::/32.
            return (b[0].toInt() and 0xFF) == 0x20 && (b[1].toInt() and 0xFF) == 0x01 && (b[2].toInt() and 0xFF) == 0x0d && (b[3].toInt() and 0xFF) == 0xb8
        }
        return false
    }

    private fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }

    private fun peerId(): ByteArray = PEER_ID_PREFIX.toByteArray() + ByteArray(12).also {
        val digits = "0123456789abcdefghijklmnopqrstuvwxyz"
        for (i in it.indices) it[i] = digits[random.nextInt(digits.length)].code.toByte()
    }

    private fun probeUdp(addrs: List<InetAddress>, port: Int, o: Options): ProbeResult {
        // IPv4 first (our robot has no IPv6), then IPv6.
        val ordered = addrs.sortedBy { if (it is Inet4Address) 0 else 1 }.take(3)
        var last: ProbeResult? = null
        for (a in ordered) {
            val r = runCatching { probeUdpOne(InetSocketAddress(a, port), o) }
                .getOrElse { ProbeResult(ProbeResult.Verdict.NO_ANSWER, detail = it.message?.take(80)) }
            val family4 = a is Inet4Address
            val withFamily = if (family4) r.copy(ipv4 = r.verdict != ProbeResult.Verdict.NO_ANSWER) else r.copy(ipv6 = r.verdict != ProbeResult.Verdict.NO_ANSWER)
            if (r.verdict != ProbeResult.Verdict.NO_ANSWER) return withFamily
            last = withFamily
        }
        return last ?: ProbeResult(ProbeResult.Verdict.NO_ANSWER)
    }

    private fun probeUdpOne(to: InetSocketAddress, o: Options): ProbeResult {
        fr.lillite.partage.core.net.NetGuard.check()
        DatagramSocket().use { s ->
            s.soTimeout = (o.timeoutMs / o.udpTries).coerceAtLeast(1_000)
            val t0 = System.nanoTime()
            val tx = random.nextInt()
            val connect = ByteBuffer.allocate(16).putLong(UDP_PROTOCOL_ID).putInt(0).putInt(tx).array()
            val reply = exchange(s, to, connect, o.udpTries) ?: return ProbeResult(ProbeResult.Verdict.NO_ANSWER, detail = Texts.get("tracker.probe.noUdpAnswer"))
            val rb = ByteBuffer.wrap(reply)
            if (reply.size < 8) return ProbeResult(ProbeResult.Verdict.PARKED, detail = Texts.get("tracker.probe.udpShort"))
            val action = rb.int; val rtx = rb.int
            if (rtx != tx) return ProbeResult(ProbeResult.Verdict.PARKED, detail = Texts.get("tracker.probe.udpForeign"))
            if (action == 3) return refusal(String(reply, 8, reply.size - 8, Charsets.UTF_8))
            if (action != 0 || reply.size < 16) return ProbeResult(ProbeResult.Verdict.PARKED, detail = Texts.get("tracker.probe.udpInvalid"))
            val conn = rb.long
            val latency = ((System.nanoTime() - t0) / 1_000_000).toInt()
            val hash = randomBytes(20)
            val pid = peerId()
            val key = random.nextInt()
            fun announce(event: Int, want: Int): ByteArray {
                val atx = random.nextInt()
                return ByteBuffer.allocate(98).putLong(conn).putInt(1).putInt(atx).put(hash).put(pid)
                    .putLong(0).putLong(1).putLong(0).putInt(event).putInt(0).putInt(key).putInt(want).putShort(6881.toShort()).array()
            }
            val ann = announce(2, 50)
            val atx = ByteBuffer.wrap(ann, 12, 4).int
            val ar = exchange(s, to, ann, o.udpTries) ?: return ProbeResult(ProbeResult.Verdict.NO_ANSWER, detail = Texts.get("tracker.probe.announceNoAnswer"))
            val ab = ByteBuffer.wrap(ar)
            if (ar.size < 8) return ProbeResult(ProbeResult.Verdict.PARKED, detail = Texts.get("tracker.probe.announceShort"))
            val aAction = ab.int; val aTx = ab.int
            if (aTx != atx) return ProbeResult(ProbeResult.Verdict.PARKED, detail = Texts.get("tracker.probe.announceForeign"))
            if (aAction == 3) return refusal(String(ar, 8, ar.size - 8, Charsets.UTF_8))
            if (aAction != 1 || ar.size < 20) return ProbeResult(ProbeResult.Verdict.PARKED, detail = Texts.get("tracker.probe.announceInvalid"))
            ab.int // interval
            val leechers = ab.int; val seeders = ab.int
            val peers = (ar.size - 20) / (if (to.address is Inet6Address) 18 else 6)
            // Polite: tell the tracker we are gone.
            runCatching { s.send(DatagramPacket(announce(3, 0).let { it }, 98, to)) }
            return verdictForRandomTorrent(seeders, leechers, peers, latency)
        }
    }

    private fun exchange(s: DatagramSocket, to: InetSocketAddress, msg: ByteArray, tries: Int): ByteArray? {
        val buf = ByteArray(2048)
        repeat(tries) {
            s.send(DatagramPacket(msg, msg.size, to))
            val p = DatagramPacket(buf, buf.size)
            try {
                while (true) {
                    s.receive(p)
                    if (p.address == to.address && p.port == to.port) return buf.copyOf(p.length)
                }
            } catch (_: SocketTimeoutException) {
                // next try
            }
        }
        return null
    }

    /**
     * Nobody has a random torrent. We count as one leecher; seeds, or peers other than one
     * (ourselves, which some trackers send back), are invented.
     */
    fun verdictForRandomTorrent(seeders: Int, leechers: Int, peers: Int, latencyMs: Int): ProbeResult =
        if (seeders > 0 || peers > 1 || (peers == 1 && leechers > 1)) {
            ProbeResult(ProbeResult.Verdict.FAKE_PEERS, latencyMs, detail = Texts.get("tracker.probe.fakePeers", seeders, leechers, peers))
        } else {
            ProbeResult(ProbeResult.Verdict.OK, latencyMs)
        }

    private fun refusal(message: String): ProbeResult {
        val m = message.trim().take(160)
        return if (REGISTERED.containsMatchIn(m)) ProbeResult(ProbeResult.Verdict.REGISTERED_ONLY, detail = m)
        else ProbeResult(ProbeResult.Verdict.REGISTERED_ONLY, detail = Texts.get("tracker.probe.registeredOnly", m))
    }

    private fun pct(b: ByteArray): String = buildString { b.forEach { append('%').append(String.format("%02X", it.toInt() and 0xFF)) } }

    /**
     * [pinned]: the addresses checked by [probe] (none reserved). Plain HTTP connects to one of
     * them, not to a new lookup of the name, which could now answer with an address of the local
     * network (DNS rebinding; addresses come from peers through tracker exchange). HTTPS needs the
     * name for its certificate: a rebound name cannot show one, so nothing is sent there.
     */
    private fun probeHttp(t: TrackerUrl, o: Options, proxy: java.net.Proxy? = null, pinned: List<InetAddress> = emptyList()): ProbeResult {
        val hash = randomBytes(20)
        val pid = peerId()
        fun query(event: String, want: Int) =
            "?info_hash=${pct(hash)}&peer_id=${pct(pid)}&port=6881&uploaded=0&downloaded=0&left=1&corrupt=0&key=${Integer.toHexString(random.nextInt())}&event=$event&numwant=$want&compact=1&no_peer_id=1"
        var target = URI(t.url + query("started", 50))
        val t0 = System.nanoTime()
        var hops = 0
        while (true) {
            val pin = pinned.sortedBy { if (it is Inet4Address) 0 else 1 }.firstOrNull()
            if (proxy == null && pin != null && target.scheme == "http") {
                val r = PinnedHttp.get(pin, target, o.timeoutMs, USER_AGENT)
                if (r.code in 300..399) {
                    val next = r.location?.let { target.resolve(it) } ?: return ProbeResult(ProbeResult.Verdict.PARKED, detail = Texts.get("tracker.probe.emptyRedirect"))
                    if (!next.host.equals(target.host, true) || ++hops > 2) return ProbeResult(ProbeResult.Verdict.PARKED, detail = Texts.get("tracker.probe.redirects", next.host))
                    target = next
                    continue
                }
                val latency = ((System.nanoTime() - t0) / 1_000_000).toInt()
                val v = readAnnounce(r.code, r.contentType, r.body)
                if (v.second == null) return v.first
                runCatching { PinnedHttp.get(pin, URI(t.url + query("stopped", 0)), o.timeoutMs, USER_AGENT) }
                val (seeders, leechers, peers) = v.second!!
                return verdictForRandomTorrent(seeders, leechers, peers, latency)
            }
            val c = fr.lillite.partage.core.net.NetGuard.open(target.toURL(), proxy)
            c.connectTimeout = o.timeoutMs; c.readTimeout = o.timeoutMs
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", USER_AGENT)
            c.setRequestProperty("Accept-Encoding", "identity")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val next = c.getHeaderField("Location")?.let { target.resolve(it) }
                        ?: return ProbeResult(ProbeResult.Verdict.PARKED, detail = Texts.get("tracker.probe.emptyRedirect"))
                    if (!next.host.equals(target.host, true) || ++hops > 2) return ProbeResult(ProbeResult.Verdict.PARKED, detail = Texts.get("tracker.probe.redirects", next.host))
                    target = next
                    continue
                }
                val stream = if (code >= 400) c.errorStream else c.inputStream
                val body = stream?.use { it.readUpTo(64 * 1024) } ?: ByteArray(0)
                val latency = ((System.nanoTime() - t0) / 1_000_000).toInt()
                val v = readAnnounce(code, c.contentType, body)
                if (v.second == null) return v.first
                val (seeders, leechers, peers) = v.second!!
                runCatching { stop(t, query("stopped", 0), o, proxy) }
                return verdictForRandomTorrent(seeders, leechers, peers, latency)
            } finally {
                c.disconnect()
            }
        }
    }

    /** An announce reply: (verdict, null) when it says nothing more, or (_, seeders, leechers, peers). */
    private fun readAnnounce(code: Int, contentType: String?, body: ByteArray): Pair<ProbeResult, Triple<Int, Int, Int>?> {
        val type = contentType.orEmpty().lowercase()
        if (body.isEmpty()) return ProbeResult(ProbeResult.Verdict.NO_ANSWER, detail = Texts.get("tracker.probe.httpEmpty", code)) to null
        if ("html" in type || body.first() == '<'.code.toByte() || body.first() == '{'.code.toByte()) {
            return ProbeResult(ProbeResult.Verdict.PARKED, detail = Texts.get("tracker.probe.httpPage", code)) to null
        }
        val d = runCatching { MiniBencode.decode(body) as? Map<*, *> }.getOrNull()
            ?: return ProbeResult(if (code >= 400) ProbeResult.Verdict.NO_ANSWER else ProbeResult.Verdict.PARKED, detail = Texts.get("tracker.probe.httpNotBt", code)) to null
        (d["failure reason"] as? ByteArray)?.let { return refusal(String(it, Charsets.UTF_8)) to null }
        val seeders = (d["complete"] as? Long)?.toInt() ?: 0
        val leechers = (d["incomplete"] as? Long)?.toInt() ?: 0
        val peers = when (val p = d["peers"]) {
            is ByteArray -> p.size / 6
            is List<*> -> p.size
            else -> 0
        } + ((d["peers6"] as? ByteArray)?.size?.div(18) ?: 0)
        return ProbeResult(ProbeResult.Verdict.OK) to Triple(seeders, leechers, peers)
    }

    private fun stop(t: TrackerUrl, q: String, o: Options, proxy: java.net.Proxy?) {
        val u = URI(t.url + q).toURL()
        val c = fr.lillite.partage.core.net.NetGuard.open(u, proxy)
        c.connectTimeout = o.timeoutMs; c.readTimeout = o.timeoutMs; c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", USER_AGENT)
        try { c.inputStream.use { it.readUpTo(16 * 1024) } } finally { c.disconnect() }
    }
}

/** Just enough bencoding to read a tracker's reply. */
internal object MiniBencode {
    fun decode(b: ByteArray): Any {
        val p = intArrayOf(0)
        val v = value(b, p, 0)
        return v
    }

    private fun value(b: ByteArray, p: IntArray, depth: Int): Any {
        require(depth < 16 && p[0] < b.size)
        return when (val c = b[p[0]].toInt().toChar()) {
            'i' -> { p[0]++; val e = find(b, p[0], 'e'); val n = String(b, p[0], e - p[0]).toLong(); p[0] = e + 1; n }
            'l' -> { p[0]++; val l = ArrayList<Any>(); while (b[p[0]].toInt().toChar() != 'e') l += value(b, p, depth + 1); p[0]++; l }
            'd' -> {
                p[0]++; val m = LinkedHashMap<String, Any>()
                while (b[p[0]].toInt().toChar() != 'e') {
                    val k = value(b, p, depth + 1) as ByteArray
                    m[String(k, Charsets.ISO_8859_1)] = value(b, p, depth + 1)
                }
                p[0]++; m
            }
            in '0'..'9' -> {
                val colon = find(b, p[0], ':')
                val n = String(b, p[0], colon - p[0]).toInt()
                require(n >= 0 && colon + 1 + n <= b.size)
                p[0] = colon + 1 + n
                b.copyOfRange(colon + 1, colon + 1 + n)
            }
            else -> throw IllegalArgumentException("octet $c")
        }
    }

    private fun find(b: ByteArray, from: Int, ch: Char): Int {
        var i = from
        while (i < b.size && b[i].toInt().toChar() != ch) i++
        require(i < b.size && i - from < 24 || ch == 'e' && i < b.size)
        return i
    }
}
