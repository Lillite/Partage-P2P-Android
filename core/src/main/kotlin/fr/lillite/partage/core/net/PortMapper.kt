package fr.lillite.partage.core.net

import fr.lillite.partage.core.readUpTo
import java.io.ByteArrayInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

enum class MapProtocol(internal val natPmpOp: Int, internal val iana: Int) { TCP(2, 6), UDP(1, 17) }

enum class MapMethod(val label: String) { PCP("PCP"), NAT_PMP("NAT-PMP"), UPNP("UPnP") }

/** A port the router forwards to this device. */
data class PortMapping(
    val protocol: MapProtocol,
    val internalPort: Int,
    val externalPort: Int,
    /** Public address reported by the router; null when it did not say. */
    val externalAddress: InetAddress?,
    val method: MapMethod,
    /** Lease in seconds; 0 means permanent (some UPnP routers only accept that). */
    val lifetimeSeconds: Long,
    val obtainedAtMillis: Long = System.currentTimeMillis(),
) {
    /** When to ask again: half the lease, as RFC 6886 and 6887 recommend. */
    fun renewAtMillis(): Long =
        if (lifetimeSeconds <= 0) Long.MAX_VALUE else obtainedAtMillis + lifetimeSeconds * 500
}

sealed interface MapResult {
    data class Mapped(val mapping: PortMapping) : MapResult
    /** Every method failed; one human-readable reason per method tried. */
    data class Failed(val reasons: List<String>) : MapResult
}

/**
 * Opens ports on the home router, without any third-party library: PCP (RFC 6887) first,
 * then NAT-PMP (RFC 6886), then UPnP IGD (WANIPConnection / WANPPPConnection).
 *
 * Calls block (a few seconds at most per method): run them off the main thread.
 * The gateway comes from the caller, because Android hides /proc/net/route from apps;
 * on a desktop JVM [defaultGateway] reads it.
 */
class PortMapper(
    private val gateway: () -> InetAddress? = ::defaultGateway,
    private val description: String = "Partage P2P",
    /** PCP and NAT-PMP share this port; changed only by tests. */
    private val natPort: Int = 5351,
    /** Where SSDP searches go; changed only by tests (a unicast fake). */
    private val ssdpTarget: InetSocketAddress = InetSocketAddress("239.255.255.250", 1900),
    private val log: (String) -> Unit = {},
) {
    private val random = SecureRandom()

    /** Upnp control point found by the last successful discovery, reused for renewals and removal. */
    @Volatile private var igd: Igd? = null

    fun map(protocol: MapProtocol, internalPort: Int, lifetimeSeconds: Long = 7200): MapResult {
        require(internalPort in 1..65535)
        val gw = gateway() ?: return MapResult.Failed(listOf("Aucune box détectée (pas de passerelle sur ce réseau)"))
        val reasons = mutableListOf<String>()
        for (method in MapMethod.entries) {
            val r = runCatching {
                when (method) {
                    MapMethod.PCP -> pcp(gw, protocol, internalPort, internalPort, lifetimeSeconds)
                    MapMethod.NAT_PMP -> natPmp(gw, protocol, internalPort, internalPort, lifetimeSeconds)
                    MapMethod.UPNP -> upnpAdd(gw, protocol, internalPort, lifetimeSeconds)
                }
            }
            r.onSuccess { log("${method.label} : port $internalPort ${protocol.name} ouvert (externe ${it.externalPort})"); return MapResult.Mapped(it) }
            val why = r.exceptionOrNull()?.let { (it as? MappingException)?.message ?: it.javaClass.simpleName + (it.message?.let { m -> " : $m" } ?: "") }
            reasons += "${method.label} : $why"
        }
        log("Ouverture du port $internalPort ${protocol.name} impossible · " + reasons.joinToString(" · "))
        return MapResult.Failed(reasons)
    }

    /**
     * NAT-PMP on a given gateway, the way VPN providers forward a port (Proton VPN: gateway
     * 10.2.0.1, internal port 1, external 0, 60 s lease, renewed before it ends): the
     * public port it gives is the one to listen on.
     */
    fun natPmpOn(gw: InetAddress, protocol: MapProtocol, internalPort: Int, suggestedExternal: Int, lifetimeSeconds: Long): PortMapping =
        natPmp(gw, protocol, internalPort, suggestedExternal, lifetimeSeconds)

    /** Removes a mapping; failures are ignored (the lease expires anyway). */
    fun unmap(m: PortMapping) {
        val gw = gateway() ?: return
        runCatching {
            when (m.method) {
                MapMethod.PCP -> pcp(gw, m.protocol, m.internalPort, m.externalPort, 0)
                MapMethod.NAT_PMP -> natPmp(gw, m.protocol, m.internalPort, 0, 0)
                MapMethod.UPNP -> igd?.let { soap(it, "DeletePortMapping", portArgs(m.externalPort, m.protocol)) }
            }
            log("${m.method.label} : port ${m.internalPort} ${m.protocol.name} refermé")
        }
    }

    // ---------------- PCP (RFC 6887) ----------------

    private fun pcp(gw: InetAddress, p: MapProtocol, internal: Int, suggested: Int, lifetime: Long): PortMapping {
        DatagramSocket().use { s ->
            s.connect(InetSocketAddress(gw, natPort))
            val client = s.localAddress
            val nonce = ByteArray(12).also(random::nextBytes)
            val req = ByteBuffer.allocate(60)
            req.put(2).put(1).putShort(0).putInt(lifetime.toInt())
            req.put(mapped(client))
            req.put(nonce).put(p.iana.toByte()).put(0).putShort(0)
            req.putShort(internal.toShort()).putShort(suggested.toShort())
            req.put(ByteArray(16)) // no suggested external address: all zeros
            val res = exchange(s, req.array(), minLength = 60) { r -> r[0].toInt() == 2 && r[1].toInt() and 0xFF == 0x81 && r.copyOfRange(24, 36).contentEquals(nonce) }
                ?: throw MappingException("pas de réponse")
            val b = ByteBuffer.wrap(res)
            val result = res[3].toInt() and 0xFF
            if (result != 0) throw MappingException(PCP_ERRORS[result] ?: "erreur $result")
            val life = b.getInt(4).toLong() and 0xFFFFFFFFL
            val ext = b.getShort(42).toInt() and 0xFFFF
            val addr = unmapped(res.copyOfRange(44, 60))
            return PortMapping(p, internal, ext, addr, MapMethod.PCP, life)
        }
    }

    // ---------------- NAT-PMP (RFC 6886) ----------------

    private fun natPmp(gw: InetAddress, p: MapProtocol, internal: Int, suggested: Int, lifetime: Long): PortMapping {
        DatagramSocket().use { s ->
            s.connect(InetSocketAddress(gw, natPort))
            val external = exchange(s, byteArrayOf(0, 0), minLength = 12) { it[0].toInt() == 0 && it[1].toInt() and 0xFF == 128 }
                ?.let { r -> if (r[3].toInt() == 0) InetAddress.getByAddress(r.copyOfRange(8, 12)) else null }
            val req = ByteBuffer.allocate(12).put(0).put(p.natPmpOp.toByte()).putShort(0)
                .putShort(internal.toShort()).putShort(suggested.toShort()).putInt(lifetime.toInt()).array()
            val res = exchange(s, req, minLength = 16) { it[0].toInt() == 0 && it[1].toInt() and 0xFF == 128 + p.natPmpOp }
                ?: throw MappingException("pas de réponse")
            val b = ByteBuffer.wrap(res)
            val result = b.getShort(2).toInt() and 0xFFFF
            if (result != 0) throw MappingException(NATPMP_ERRORS[result] ?: "erreur $result")
            return PortMapping(p, internal, b.getShort(10).toInt() and 0xFFFF, external, MapMethod.NAT_PMP, b.getInt(12).toLong() and 0xFFFFFFFFL)
        }
    }

    /** Sends [req] up to 3 times (250, 500, 1000 ms) and returns the first answer [accept] takes. */
    private fun exchange(s: DatagramSocket, req: ByteArray, minLength: Int, accept: (ByteArray) -> Boolean): ByteArray? {
        val buf = ByteArray(1100)
        var wait = 250
        repeat(3) {
            s.send(DatagramPacket(req, req.size))
            val until = System.currentTimeMillis() + wait
            while (true) {
                val left = until - System.currentTimeMillis()
                if (left <= 0) break
                s.soTimeout = left.toInt()
                val pkt = DatagramPacket(buf, buf.size)
                try { s.receive(pkt) } catch (_: SocketTimeoutException) { break } catch (_: java.net.PortUnreachableException) { return null }
                val data = buf.copyOf(pkt.length)
                if (data.size >= minLength && accept(data)) return data
            }
            wait *= 2
        }
        return null
    }

    // ---------------- UPnP IGD ----------------

    private class Igd(val controlUrl: String, val serviceType: String, val localAddress: InetAddress)

    private fun upnpAdd(gw: InetAddress, p: MapProtocol, port: Int, lifetime: Long): PortMapping {
        val dev = igd ?: discover(gw).also { igd = it }
        fun add(lease: Long) = soap(dev, "AddPortMapping", portArgs(port, p) + listOf(
            "NewInternalPort" to port.toString(),
            "NewInternalClient" to dev.localAddress.hostAddress,
            "NewEnabled" to "1",
            "NewPortMappingDescription" to description,
            "NewLeaseDuration" to lease.toString(),
        ))
        var lease = lifetime
        try {
            add(lease)
        } catch (e: MappingException) {
            // 725 OnlyPermanentLeasesSupported: older routers want lease 0.
            if (e.upnpCode != 725) throw e
            lease = 0
            add(lease)
        }
        val ext = runCatching { soap(dev, "GetExternalIPAddress", emptyList())["NewExternalIPAddress"] }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
        return PortMapping(p, port, port, ext, MapMethod.UPNP, lease)
    }

    private fun portArgs(port: Int, p: MapProtocol) =
        listOf("NewRemoteHost" to "", "NewExternalPort" to port.toString(), "NewProtocol" to p.name)

    private fun discover(gw: InetAddress): Igd {
        val locations = LinkedHashSet<String>()
        DatagramSocket().use { s ->
            for (st in listOf("urn:schemas-upnp-org:device:InternetGatewayDevice:2", "urn:schemas-upnp-org:device:InternetGatewayDevice:1")) {
                val msg = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\n\r\n".toByteArray()
                s.send(DatagramPacket(msg, msg.size, ssdpTarget))
            }
            val until = System.currentTimeMillis() + 2_500
            val buf = ByteArray(2048)
            while (true) {
                val left = until - System.currentTimeMillis()
                if (left <= 0) break
                s.soTimeout = left.toInt()
                val pkt = DatagramPacket(buf, buf.size)
                try { s.receive(pkt) } catch (_: SocketTimeoutException) { break }
                val text = String(buf, 0, pkt.length, Charsets.ISO_8859_1)
                text.lineSequence().firstOrNull { it.startsWith("location:", ignoreCase = true) }
                    ?.substringAfter(':')?.trim()?.let(locations::add)
            }
        }
        if (locations.isEmpty()) throw MappingException("aucun routeur UPnP n'a répondu")
        // Only a device on the local network may be asked: never follow a location to the Internet.
        val candidates = locations.mapNotNull { loc ->
            val host = runCatching { InetAddress.getByName(URI(loc).host) }.getOrNull() ?: return@mapNotNull null
            if (!isLocal(host)) null else loc to host
        }.sortedByDescending { it.second == gw }
        var last: Throwable? = null
        for ((loc, host) in candidates) {
            runCatching { return describe(loc, host) }.onFailure { last = it }
        }
        throw (last as? MappingException) ?: MappingException("aucun routeur UPnP compatible" + (last?.message?.let { " ($it)" } ?: ""))
    }

    private fun describe(location: String, host: InetAddress): Igd {
        val xml = http(location, null, null)
        val doc = secureXml(xml)
        val base = doc.getElementsByTagName("URLBase").item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() } ?: location
        val services = doc.getElementsByTagName("service")
        val found = (0 until services.length).mapNotNull { i ->
            val e = services.item(i) as Element
            val type = e.getElementsByTagName("serviceType").item(0)?.textContent?.trim() ?: return@mapNotNull null
            val ctl = e.getElementsByTagName("controlURL").item(0)?.textContent?.trim() ?: return@mapNotNull null
            val rank = when {
                type.startsWith("urn:schemas-upnp-org:service:WANIPConnection:2") -> 0
                type.startsWith("urn:schemas-upnp-org:service:WANIPConnection:1") -> 1
                type.startsWith("urn:schemas-upnp-org:service:WANPPPConnection:1") -> 2
                else -> return@mapNotNull null
            }
            Triple(rank, type, ctl)
        }.minByOrNull { it.first } ?: throw MappingException("le routeur ne propose pas l'ouverture de ports")
        val control = URI(base).resolve(found.third).toString()
        val controlHost = InetAddress.getByName(URI(control).host)
        if (!isLocal(controlHost)) throw MappingException("adresse de contrôle hors du réseau local")
        val local = DatagramSocket().use { it.connect(InetSocketAddress(host, 9)); it.localAddress }
        return Igd(control, found.second, local)
    }

    private fun soap(dev: Igd, action: String, args: List<Pair<String, String>>): Map<String, String> {
        val body = buildString {
            append("<?xml version=\"1.0\"?>\r\n<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>")
            append("<u:$action xmlns:u=\"${dev.serviceType}\">")
            args.forEach { (k, v) -> append("<$k>").append(escape(v)).append("</$k>") }
            append("</u:$action></s:Body></s:Envelope>")
        }
        val reply = http(dev.controlUrl, body, "\"${dev.serviceType}#$action\"")
        val doc = secureXml(reply)
        val all = doc.getElementsByTagName("*")
        return (0 until all.length).associate { i -> all.item(i).let { (it.localName ?: it.nodeName).substringAfter(':') to it.textContent.trim() } }
    }

    private fun http(url: String, body: String?, soapAction: String?): ByteArray {
        fr.lillite.partage.core.LocalHosts.requireSecure(URI(url))
        val c = URI(url).toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
        c.connectTimeout = 3_000
        c.readTimeout = 5_000
        c.instanceFollowRedirects = false
        try {
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                c.setRequestProperty("SOAPAction", soapAction)
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val bytes = stream?.use { it.readUpTo(256 * 1024) } ?: ByteArray(0)
            if (code !in 200..299) {
                val err = runCatching { secureXml(bytes).getElementsByTagName("errorCode").item(0)?.textContent?.trim()?.toInt() }.getOrNull()
                throw MappingException(UPNP_ERRORS[err] ?: "réponse HTTP $code" + (err?.let { " (erreur UPnP $it)" } ?: ""), err)
            }
            return bytes
        } finally {
            c.disconnect()
        }
    }

    private fun secureXml(bytes: ByteArray) = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        isExpandEntityReferences = false
    }.newDocumentBuilder().parse(ByteArrayInputStream(bytes))

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    class MappingException(message: String, val upnpCode: Int? = null) : Exception(message)

    companion object {
        private val PCP_ERRORS = mapOf(
            1 to "version non prise en charge", 2 to "refusé par la box", 3 to "requête invalide",
            4 to "opération non prise en charge", 7 to "option non prise en charge", 8 to "option invalide",
            9 to "erreur réseau de la box", 10 to "plus de ressources sur la box", 11 to "protocole non pris en charge",
            12 to "quota de la box atteint", 13 to "port déjà utilisé", 14 to "adresse externe indisponible",
        )
        private val NATPMP_ERRORS = mapOf(
            1 to "version non prise en charge", 2 to "refusé par la box", 3 to "panne réseau de la box",
            4 to "plus de ressources sur la box", 5 to "opération non prise en charge",
        )
        private val UPNP_ERRORS = mapOf(
            606 to "action non autorisée", 714 to "aucune redirection de ce port", 715 to "adresse distante non prise en charge",
            716 to "port externe non pris en charge", 718 to "port déjà redirigé vers un autre appareil",
            724 to "port interne et externe doivent être égaux", 725 to "baux permanents seulement",
        )

        private fun mapped(a: InetAddress): ByteArray = when (a) {
            is Inet4Address -> ByteArray(10) + byteArrayOf(-1, -1) + a.address
            else -> a.address
        }

        private fun unmapped(b: ByteArray): InetAddress? = runCatching {
            if (b.all { it.toInt() == 0 }) return null
            val v4 = (0 until 10).all { b[it].toInt() == 0 } && b[10].toInt() == -1 && b[11].toInt() == -1
            InetAddress.getByAddress(if (v4) b.copyOfRange(12, 16) else b)
        }.getOrNull()

        /** Private, link-local or loopback: the only places a router description may come from. */
        fun isLocal(a: InetAddress): Boolean =
            a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress ||
                (a.address.size == 16 && (a.address[0].toInt() and 0xFE) == 0xFC) // IPv6 ULA fc00::/7

        /** Default IPv4 gateway from /proc/net/route (desktop Linux); null when unreadable (Android). */
        fun defaultGateway(): InetAddress? = runCatching {
            java.io.File("/proc/net/route").readLines().drop(1).map { it.trim().split(Regex("\\s+")) }
                .firstOrNull { it.size > 2 && it[1] == "00000000" && it[2] != "00000000" }
                ?.let { cols ->
                    val v = cols[2].toLong(16)
                    InetAddress.getByAddress(byteArrayOf((v and 0xFF).toByte(), (v shr 8 and 0xFF).toByte(), (v shr 16 and 0xFF).toByte(), (v shr 24 and 0xFF).toByte()))
                }
        }.getOrNull()
    }
}
