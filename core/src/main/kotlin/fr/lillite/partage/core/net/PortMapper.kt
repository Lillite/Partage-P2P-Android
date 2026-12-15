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
    /**
     * CX-37: the box showed the rule exists (UPnP GetSpecificPortMappingEntry). A NAT-PMP or PCP
     * « yes » alone is not proof: some boxes answer yes and forward nothing.
     */
    val confirmed: Boolean = false,
    /** CX-37: the other method that also opened this port (NAT-PMP or PCP before UPnP), whose lease is left to expire. */
    val alsoBy: MapMethod? = null,
) {
    /** When to ask again: half the lease, as RFC 6886 and 6887 recommend. */
    fun renewAtMillis(): Long =
        if (lifetimeSeconds <= 0) Long.MAX_VALUE else obtainedAtMillis + lifetimeSeconds * 500
}

/**
 * A hole in the router's IPv6 firewall: no address translation in IPv6, but most boxes drop
 * unsolicited incoming connections unless the app asks (UPnP WANIPv6FirewallControl or PCP).
 */
data class Pinhole(
    val protocol: MapProtocol,
    val address: java.net.Inet6Address,
    val port: Int,
    val method: MapMethod,
    val lifetimeSeconds: Long,
    /** UPnP's UniqueID, used to renew and delete; null for PCP. */
    val uniqueId: String? = null,
    val obtainedAtMillis: Long = System.currentTimeMillis(),
) {
    fun renewAtMillis(): Long = obtainedAtMillis + lifetimeSeconds.coerceAtLeast(60) * 500
}

sealed interface PinholeResult {
    data class Opened(val pinhole: Pinhole) : PinholeResult
    data class Failed(val reasons: List<String>) : PinholeResult
}

/**
 * What [PortMapper] remembers about each box: the method that opened a port there (CX-9).
 * The key is the box (gateway address and network); the value one [MapMethod].
 */
interface MethodMemory {
    fun get(key: String): MapMethod?
    fun put(key: String, method: MapMethod)

    /** Every method failed on this box last time (CX-7: the first login does not wait for it). */
    fun putNone(key: String) {}
    fun isNone(key: String): Boolean = false

    /** Kept while the process lives. */
    class InMemory : MethodMemory {
        private val map = java.util.concurrent.ConcurrentHashMap<String, MapMethod>()
        private val none = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, method: MapMethod) { map[key] = method; none.remove(key) }
        override fun putNone(key: String) { if (map[key] == null) none += key }
        override fun isNone(key: String) = key in none
    }

    /**
     * Kept in a small text file ("key<TAB>METHOD" per line), at most [max] boxes, the most
     * recent last; written atomically so a kill never leaves half a file.
     */
    class InFile(private val file: java.io.File, private val max: Int = 64) : MethodMemory {
        /** Box → method name, or [NONE] when nothing worked there. */
        private val map: LinkedHashMap<String, String> by lazy {
            val m = LinkedHashMap<String, String>()
            runCatching {
                if (file.isFile) file.readLines().forEach { line ->
                    val k = line.substringBeforeLast('\t', "")
                    val v = line.substringAfterLast('\t')
                    if (k.isNotEmpty() && (v == NONE || runCatching { MapMethod.valueOf(v) }.isSuccess)) m[k] = v
                }
            }
            m
        }

        @Synchronized override fun get(key: String): MapMethod? = map[key]?.takeIf { it != NONE }?.let { MapMethod.valueOf(it) }

        @Synchronized override fun put(key: String, method: MapMethod) = store(key, method.name)

        @Synchronized override fun putNone(key: String) { if (get(key) == null) store(key, NONE) }

        @Synchronized override fun isNone(key: String) = map[key] == NONE

        private fun store(key: String, value: String) {
            if (map[key] == value) return
            map.remove(key); map[key] = value
            while (map.size > max) map.remove(map.keys.first())
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = java.io.File(file.path + ".tmp")
                val lines = map.entries.map { it.key.replace('\n', ' ').replace('\t', ' ') + "\t" + it.value }
                tmp.writeText(lines.joinToString(separator = "\n", postfix = "\n"))
                if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            }
        }

        private companion object { const val NONE = "AUCUNE" }
    }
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
    /**
     * Which method worked on which box (CX-9): tried first next time, the others stay as fallbacks.
     * Shared with the caller so it can outlive the mapper (a file in the app's data).
     */
    val memory: MethodMemory = MethodMemory.InMemory(),
    /** Tells two networks with the same gateway address apart (another Wi-Fi at 192.168.1.1); null = gateway only. */
    private val networkKey: () -> String? = { null },
    /** CX-31: the methods the user left on; the others are never asked (not even to check a « yes »). */
    private val methods: () -> Set<MapMethod> = { MapMethod.entries.toSet() },
) {
    private val random = SecureRandom()

    /** Upnp control point found by the last successful discovery, reused for renewals and removal. */
    @Volatile private var igd: Igd? = null

    /** [igd] with the box it belongs to (CX-10), read and written together: another network never reuses the old box's control URL. */
    @Volatile private var igdOf: Pair<String, Igd>? = null

    /** CX-37: boxes where the check of a NAT-PMP or PCP « yes » found no UPnP, until when it is not searched again. */
    private val noUpnpUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * CX-32: the box restarted (its NAT-PMP or PCP epoch went back): what it forwarded is gone.
     * Called with the box key, from the thread that saw it; keep it short (set a flag).
     */
    @Volatile var onBoxRestart: ((String) -> Unit)? = null

    /** CX-32: last epoch each box gave (seconds since its start) and when, to see it go back. */
    private val epochs = java.util.concurrent.ConcurrentHashMap<String, LongArray>()
    private val frozenEpoch = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * PCP nonce per mapping (RFC 6887, 11.2): a renewal or a removal must carry the nonce of the
     * request that created the mapping, or the box answers « not authorised ».
     */
    private val pcpNonces = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    /** Box where the last discovery found nothing, and when: the other ports of the same series do not search again. */
    @Volatile private var discoveryFailed: Triple<String, Long, Throwable>? = null

    /** Key of the box behind [gw] on the current network (CX-9). */
    fun boxKey(gw: InetAddress): String = gw.hostAddress + (networkKey()?.let { "|$it" } ?: "")

    /** Methods in the order to try on this box: the one that worked last time first (CX-9). */
    fun order(gw: InetAddress): List<MapMethod> {
        val on = methods()
        val all = MapMethod.entries.filter { it in on }
        val known = memory.get(boxKey(gw))?.takeIf { it in on } ?: return all
        return listOf(known) + all.filter { it != known }
    }

    /** Nothing opened a port on the current box last time (CX-7): no reason to wait for it. */
    fun boxWithoutMapping(): Boolean = gateway()?.let { memory.isNone(boxKey(it)) } ?: true

    /** The phone changed network (CX-2): the old box's UPnP control point is forgotten. */
    fun forgetBox() { igd = null; igdOf = null; discoveryFailed = null }

    /** CX-35: a new try on a box that did not answer: the cached « nothing found » is dropped, the rest kept. */
    fun forgetFailures() { discoveryFailed = null; noUpnpUntil.clear() }

    /**
     * Several ports at once (CX-10): each request runs on its own thread, so the box's answers
     * overlap instead of adding up. Results come back in the order of [requests].
     */
    fun mapAll(requests: List<Pair<MapProtocol, Int>>, lifetimeSeconds: Long = 7200): List<MapResult> {
        if (requests.size <= 1) return requests.map { (p, port) -> map(p, port, lifetimeSeconds) }
        // The first discovery is shared: without it each thread would search the box on its own.
        val results = arrayOfNulls<MapResult>(requests.size)
        val threads = requests.mapIndexed { i, (p, port) ->
            Thread({ results[i] = runCatching { map(p, port, lifetimeSeconds) }.getOrElse { MapResult.Failed(listOf(it.toString())) } }, "carte-port-$port").apply { isDaemon = true; start() }
        }
        threads.forEach { it.join() }
        return results.map { it ?: MapResult.Failed(listOf("interrompu")) }
    }

    fun map(protocol: MapProtocol, internalPort: Int, lifetimeSeconds: Long = 7200): MapResult {
        require(internalPort in 1..65535)
        val gw = gateway() ?: return MapResult.Failed(listOf("Aucune box détectée (pas de passerelle sur ce réseau)"))
        val reasons = mutableListOf<String>()
        val key = boxKey(gw)
        val tried = mutableSetOf<MapMethod>()
        val order = order(gw)
        if (order.isEmpty()) return MapResult.Failed(listOf("Toutes les méthodes d'ouverture sont coupées dans les réglages"))
        for (method in order) {
            tried += method
            val r = runCatching {
                when (method) {
                    MapMethod.PCP -> pcp(gw, protocol, internalPort, internalPort, lifetimeSeconds)
                    MapMethod.NAT_PMP -> natPmp(gw, protocol, internalPort, internalPort, lifetimeSeconds)
                    MapMethod.UPNP -> upnpAdd(gw, protocol, internalPort, lifetimeSeconds)
                }
            }
            r.onSuccess { return checked(gw, key, method, it, lifetimeSeconds, reasons, tried) }
            val why = r.exceptionOrNull()?.let { (it as? MappingException)?.message ?: it.javaClass.simpleName + (it.message?.let { m -> " : $m" } ?: "") }
            reasons += "${method.label} : $why"
        }
        memory.putNone(key)
        log("Ouverture du port $internalPort ${protocol.name} impossible · " + reasons.joinToString(" · "))
        return MapResult.Failed(reasons)
    }

    /** CX-37: a « yes » from the box, checked before it counts (see [confirm] and [natFallback]). */
    private fun checked(gw: InetAddress, key: String, method: MapMethod, m: PortMapping, lifetime: Long, reasons: MutableList<String>, tried: Set<MapMethod>): MapResult.Mapped {
        if (method != MapMethod.UPNP) return mapped(key, confirm(gw, m, lifetime))
        val has = upnpHas(m)
        // UPnP said yes but shows no such rule: NAT-PMP or PCP may still really forward (the other way round)
        val nat = if (has == false) natFallback(gw, m.protocol, m.internalPort, lifetime, reasons, tried) else null
        return mapped(key, nat ?: m.copy(confirmed = has == true))
    }

    private fun mapped(key: String, m: PortMapping): MapResult.Mapped {
        memory.put(key, m.method)
        log(
            "${m.method.label} : port ${m.internalPort} ${m.protocol.name} ouvert (externe ${m.externalPort})" +
                (m.alsoBy?.let { " ; ${it.label} avait aussi dit oui" } ?: "") +
                if (m.confirmed) ", règle vue sur la box" else ", sans confirmation par la box",
        )
        return MapResult.Mapped(m)
    }

    /**
     * CX-37: a NAT-PMP or PCP « yes » is checked with UPnP when the box has it: the port is asked
     * there too, then read back (GetSpecificPortMappingEntry). A UPnP rule is read back as well.
     * Without UPnP the NAT answer stands, marked as not confirmed.
     */
    private fun confirm(gw: InetAddress, m: PortMapping, lifetime: Long): PortMapping {
        val key = boxKey(gw)
        // a box without UPnP is not searched again for half an hour (the search waits 2.5 s)
        if (MapMethod.UPNP !in methods() || (noUpnpUntil[key] ?: 0L) > System.currentTimeMillis()) return m
        val u = runCatching { upnpAdd(gw, m.protocol, m.internalPort, lifetime) }
            .onFailure { e -> if (e !is MappingException || e.upnpCode == null) noUpnpUntil[key] = System.currentTimeMillis() + NO_UPNP_MS }
            .getOrNull() ?: return m
        return when (upnpHas(u)) {
            true -> u.copy(confirmed = true, alsoBy = m.method, externalAddress = u.externalAddress ?: m.externalAddress)

            // the box cannot be read back: both were asked (and are again at each renewal, which
            // goes through here); the first answer stays the one remembered
            null -> m.copy(alsoBy = MapMethod.UPNP)

            false -> m
        }
    }

    /**
     * The UPnP rule for [m] read back from the box: true when it points to this device, false
     * when the box says it has no such rule (714) or another one, null when it cannot be read.
     */
    private fun upnpHas(m: PortMapping): Boolean? {
        val dev = igd ?: return null
        val answer = runCatching { soap(dev, "GetSpecificPortMappingEntry", portArgs(m.externalPort, m.protocol)) }
        answer.exceptionOrNull()?.let { return if ((it as? MappingException)?.upnpCode == NO_SUCH_ENTRY) false else null }
        val r = answer.getOrThrow()
        val port = r["NewInternalPort"]?.toIntOrNull() ?: return null
        val client = r["NewInternalClient"]
        val enabled = r["NewEnabled"]
        return port == m.internalPort && (client == null || client == dev.localAddress.hostAddress) &&
            (enabled == null || enabled == "1" || enabled.equals("true", true))
    }

    /** NAT-PMP then PCP, after a UPnP « yes » the box does not show: the first that answers, not confirmed. */
    private fun natFallback(gw: InetAddress, p: MapProtocol, port: Int, lifetime: Long, reasons: MutableList<String>, tried: Set<MapMethod>): PortMapping? {
        // the ones already tried before UPnP said no: not asked twice
        for (method in listOf(MapMethod.NAT_PMP, MapMethod.PCP).filter { it in methods() } - tried) {
            val r = runCatching {
                if (method == MapMethod.NAT_PMP) natPmp(gw, p, port, port, lifetime) else pcp(gw, p, port, port, lifetime)
            }
            r.getOrNull()?.let { return it.copy(alsoBy = MapMethod.UPNP) }
            reasons += "${method.label} : " + (r.exceptionOrNull()?.message ?: "échec")
        }
        return null
    }

    /**
     * CX-33: is [m] still on the box? UPnP rules are read back (GetSpecificPortMappingEntry, one
     * local request): false when the box lost it. NAT-PMP and PCP have no read-back (their
     * restart shows in the epoch, see [checkEpoch]): null, like a box that cannot be read.
     */
    fun stillMapped(m: PortMapping): Boolean? {
        if (MapMethod.UPNP !in methods()) return null
        val upnp = when {
            m.method == MapMethod.UPNP -> m
            m.alsoBy == MapMethod.UPNP -> m.copy(method = MapMethod.UPNP, externalPort = m.internalPort)
            else -> return null
        }
        if (igd == null) runCatching { gateway()?.let { gw -> igdOf?.takeIf { it.first == boxKey(gw) }?.let { igd = it.second } } }
        return upnpHas(upnp)
    }

    /**
     * CX-32: asks the box its epoch (NAT-PMP external address request, else PCP ANNOUNCE): one
     * small local packet. True when the box restarted since the last answer ([onBoxRestart]
     * is called), false when not, null when it did not answer.
     */
    fun checkEpoch(): Boolean? {
        val gw = gateway() ?: return null
        val key = boxKey(gw)
        val on = methods()
        // CX-31: a method turned off is not asked, not even for its epoch
        if (MapMethod.NAT_PMP !in on && MapMethod.PCP !in on) return null
        val (epoch, method) = runCatching {
            DatagramSocket().use { s ->
                s.connect(InetSocketAddress(gw, natPort))
                val nat = if (MapMethod.NAT_PMP !in on) null else exchange(s, byteArrayOf(0, 0), minLength = 12) { it[0].toInt() == 0 && it[1].toInt() and 0xFF == 128 }
                nat?.let { (ByteBuffer.wrap(it).getInt(4).toLong() and 0xFFFFFFFFL) to MapMethod.NAT_PMP }
                    ?: if (MapMethod.PCP !in on) null else exchange(s, pcpAnnounce(s.localAddress), minLength = 24) { it[0].toInt() == 2 && it[1].toInt() and 0xFF == 0x80 }
                        ?.let { (ByteBuffer.wrap(it).getInt(8).toLong() and 0xFFFFFFFFL) to MapMethod.PCP }
            }
        }.getOrNull() ?: return null
        return sawEpoch(key, epoch, method)
    }

    /**
     * CX-32: an unsolicited announcement (RFC 6886 3.2.1, RFC 6887 14.1.3) sent by the box to
     * 224.0.0.1:5350 when it starts or its address changes. Only the current gateway is believed.
     */
    fun announced(from: InetAddress, data: ByteArray) {
        val gw = gateway() ?: return
        if (from != gw) return
        val (epoch, method) = when {
            data.size >= 12 && data[0].toInt() == 0 && data[1].toInt() and 0xFF == 128 ->
                (ByteBuffer.wrap(data).getInt(4).toLong() and 0xFFFFFFFFL) to MapMethod.NAT_PMP

            data.size >= 24 && data[0].toInt() == 2 && data[1].toInt() and 0xFF == 0x80 ->
                (ByteBuffer.wrap(data).getInt(8).toLong() and 0xFFFFFFFFL) to MapMethod.PCP

            else -> return
        }
        // the source address is no proof (any device of the network can forge it): a counter far
        // ahead of the box's is not recorded, so a forged high value cannot prepare a false restart
        val prev = epochs[boxKey(gw) + "|" + method.name]
        if (prev != null && epoch > prev[0] + (System.nanoTime() / 1_000_000 - prev[1]) / 1000 + EPOCH_AHEAD_S) return
        sawEpoch(boxKey(gw), epoch, method)
    }

    /**
     * CX-32: listens for the box's announcements on [port] (5350, the all-hosts group 224.0.0.1)
     * on a daemon thread until closed. Where the port is taken or the system drops multicast,
     * the restart is still seen by [checkEpoch] and at each renewal.
     */
    fun listenAnnouncements(port: Int = 5350): AutoCloseable? = runCatching {
        val s = java.net.MulticastSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
        }
        runCatching { s.joinGroup(InetSocketAddress(InetAddress.getByName("224.0.0.1"), 0), null) }
        Thread({
            val buf = ByteArray(1100)
            while (!s.isClosed) {
                val pkt = DatagramPacket(buf, buf.size)
                try { s.receive(pkt) } catch (_: java.io.IOException) { break }
                runCatching { announced(pkt.address, buf.copyOf(pkt.length)) }
            }
        }, "annonces-box").apply { isDaemon = true; start() }
        AutoCloseable { s.close() }
    }.onFailure { log("Annonces de la box non écoutées (port $port) : ${it.message}") }.getOrNull()

    /**
     * Records the [epoch] a box gave (RFC 6886 3.6, RFC 6887 8.5): when it is lower than the last
     * one plus 7/8 of the time since, minus 2 s, the box lost its state. True then.
     */
    internal fun sawEpoch(key: String, epoch: Long, method: MapMethod, now: Long = System.nanoTime() / 1_000_000): Boolean {
        // NAT-PMP and PCP may be two programs on the box, each with its own counter
        val k = key + "|" + method.name
        val prev = if (k in frozenEpoch) null else epochs.put(k, longArrayOf(epoch, now))
        val elapsed = prev?.let { (now - it[1]).coerceAtLeast(0) / 1000 } ?: 0
        // a box whose counter never moves (some answer 0 forever) says nothing about restarts
        if (prev != null && epoch == prev[0] && elapsed >= FROZEN_AFTER_S) frozenEpoch += k
        val restarted = prev != null && epoch != prev[0] && epoch + 2 < prev[0] + elapsed * 7 / 8
        if (restarted) {
            log("Box redémarrée (compteur ${method.label} revenu de ${prev!![0]} à $epoch s) : ports à rouvrir")
            runCatching { onBoxRestart?.invoke(key) }
        }
        return restarted
    }

    private fun pcpAnnounce(client: InetAddress): ByteArray =
        ByteBuffer.allocate(24).put(2).put(0).putShort(0).putInt(0).put(mapped(client)).array()

    /**
     * NAT-PMP on a given gateway, the way VPN providers forward a port (Proton VPN: gateway
     * 10.2.0.1, internal port 1, external 0, 60 s lease, renewed before it ends): the
     * public port it gives is the one to listen on.
     */
    fun natPmpOn(gw: InetAddress, protocol: MapProtocol, internalPort: Int, suggestedExternal: Int, lifetimeSeconds: Long): PortMapping =
        natPmp(gw, protocol, internalPort, suggestedExternal, lifetimeSeconds)

    /**
     * Opens [port] in the router's IPv6 firewall for [address] (one of this device's global
     * IPv6 addresses): PCP first (to [gateway6], else the PCP anycast address 2001:1::1, RFC 7723),
     * then UPnP IGD 2 (WANIPv6FirewallControl). [existing] renews a hole instead of opening a new one.
     */
    fun openPinhole(
        protocol: MapProtocol, address: java.net.Inet6Address, port: Int, lifetimeSeconds: Long = 7200,
        gateway6: InetAddress? = null, existing: Pinhole? = null,
    ): PinholeResult {
        require(port in 1..65535)
        val reasons = mutableListOf<String>()
        val pcpTargets = listOfNotNull(gateway6, PCP_ANYCAST6).distinct()
        if (existing == null || existing.method == MapMethod.PCP) for (gw in pcpTargets) {
            val r = runCatching { pcp6(gw, protocol, address, port, lifetimeSeconds) }
            r.onSuccess { log("PCP : pare-feu IPv6 ouvert pour [${address.hostAddress}]:$port ${protocol.name}"); return PinholeResult.Opened(it) }
            reasons += "PCP (${gw.hostAddress}) : " + why(r.exceptionOrNull())
        }
        if (existing == null || existing.method == MapMethod.UPNP) {
            val r = runCatching { upnpPinhole(protocol, address, port, lifetimeSeconds, existing?.uniqueId) }
            r.onSuccess { log("UPnP : pare-feu IPv6 ouvert pour [${address.hostAddress}]:$port ${protocol.name}"); return PinholeResult.Opened(it) }
            reasons += "UPnP : " + why(r.exceptionOrNull())
        }
        log("Pare-feu IPv6 : [${address.hostAddress}]:$port ${protocol.name} non ouvert · " + reasons.joinToString(" · "))
        return PinholeResult.Failed(reasons)
    }

    /** Closes a hole; failures are ignored (it expires with its lease). */
    fun closePinhole(h: Pinhole, gateway6: InetAddress? = null) {
        runCatching {
            when (h.method) {
                MapMethod.PCP -> pcp6(gateway6 ?: PCP_ANYCAST6, h.protocol, h.address, h.port, 0)
                MapMethod.UPNP -> h.uniqueId?.let { id -> fw6()?.let { soap(it, "DeletePinhole", listOf("UniqueID" to id)) } }
                MapMethod.NAT_PMP -> Unit
            }
            log("${h.method.label} : pare-feu IPv6 refermé pour [${h.address.hostAddress}]:${h.port} ${h.protocol.name}")
        }
    }

    private fun why(t: Throwable?) = t?.let { (it as? MappingException)?.message ?: it.javaClass.simpleName + (it.message?.let { m -> " : $m" } ?: "") } ?: "?"

    /** PCP MAP for an IPv6 address: the suggested external address is the address itself (a pinhole). */
    private fun pcp6(gw: InetAddress, p: MapProtocol, client: java.net.Inet6Address, port: Int, lifetime: Long): Pinhole {
        DatagramSocket(InetSocketAddress(client, 0)).use { s ->
            s.connect(InetSocketAddress(gw, natPort))
            val nonce = pcpNonces.getOrPut("${client.hostAddress}|6${p.name}:$port") { ByteArray(12).also(random::nextBytes) }
            val req = ByteBuffer.allocate(60)
            req.put(2).put(1).putShort(0).putInt(lifetime.toInt())
            req.put(client.address)
            req.put(nonce).put(p.iana.toByte()).put(0).putShort(0)
            req.putShort(port.toShort()).putShort(port.toShort())
            req.put(client.address)
            val res = exchange(s, req.array(), minLength = 60) { r -> r[0].toInt() == 2 && r[1].toInt() and 0xFF == 0x81 && r.copyOfRange(24, 36).contentEquals(nonce) }
                ?: throw MappingException("pas de réponse")
            val result = res[3].toInt() and 0xFF
            if (result != 0) throw MappingException(PCP_ERRORS[result] ?: "erreur $result")
            val life = ByteBuffer.wrap(res).getInt(4).toLong() and 0xFFFFFFFFL
            return Pinhole(p, client, port, MapMethod.PCP, life)
        }
    }

    /** UPnP control point of WANIPv6FirewallControl, found once (null when the router has none). */
    @Volatile private var fw6Cache: Igd? = null

    private fun fw6(): Igd? = fw6Cache

    private fun upnpPinhole(p: MapProtocol, client: java.net.Inet6Address, port: Int, lifetime: Long, renewId: String?): Pinhole {
        val dev = fw6Cache ?: discoverFw6().also { fw6Cache = it }
        val lease = lifetime.coerceIn(1, 86_400)
        if (renewId != null) {
            runCatching { soap(dev, "UpdatePinhole", listOf("UniqueID" to renewId, "NewLeaseTime" to lease.toString())) }
                .onSuccess { return Pinhole(p, client, port, MapMethod.UPNP, lease, renewId) }
        }
        val status = runCatching { soap(dev, "GetFirewallStatus", emptyList()) }.getOrNull()
        if (status?.get("InboundPinholeAllowed") == "0") {
            throw MappingException(if (status["FirewallEnabled"] == "0") "pare-feu IPv6 déjà ouvert (rien à faire)" else "la box interdit l'ouverture du pare-feu IPv6 (réglage de la box)")
        }
        val out = soap(dev, "AddPinhole", listOf(
            "RemoteHost" to "", "RemotePort" to "0",
            "InternalClient" to client.hostAddress.substringBefore('%'), "InternalPort" to port.toString(),
            "Protocol" to p.iana.toString(), "LeaseTime" to lease.toString(),
        ))
        val id = out["UniqueID"]?.takeIf { it.isNotBlank() } ?: throw MappingException("la box n'a pas donné d'identifiant")
        return Pinhole(p, client, port, MapMethod.UPNP, lease, id)
    }

    private fun discoverFw6(): Igd {
        val gw = gateway() ?: throw MappingException("aucune box détectée")
        val locations = ssdpSearch(listOf(
            "urn:schemas-upnp-org:service:WANIPv6FirewallControl:1",
            "urn:schemas-upnp-org:device:InternetGatewayDevice:2",
        ))
        if (locations.isEmpty()) throw MappingException("aucun routeur UPnP n'a répondu")
        val candidates = locations.mapNotNull { loc ->
            val host = runCatching { InetAddress.getByName(URI(loc).host) }.getOrNull() ?: return@mapNotNull null
            if (!isLocal(host)) null else loc to host
        }.sortedByDescending { it.second == gw }
        for ((loc, host) in candidates) {
            runCatching {
                val (base, services) = services(loc)
                val ctl = services.firstOrNull { it.first.startsWith("urn:schemas-upnp-org:service:WANIPv6FirewallControl:") } ?: return@runCatching null
                val control = URI(base).resolve(ctl.second).toString()
                if (!isLocal(InetAddress.getByName(URI(control).host))) return@runCatching null
                val local = DatagramSocket().use { it.connect(InetSocketAddress(host, 9)); it.localAddress }
                Igd(control, ctl.first, local)
            }.getOrNull()?.let { return it }
        }
        throw MappingException("la box ne propose pas l'ouverture du pare-feu IPv6 (UPnP IGD 2)")
    }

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
        // CX-37: the other method that also said yes is closed too
        m.alsoBy?.takeIf { it != m.method }?.let { unmap(m.copy(method = it, alsoBy = null, externalPort = m.internalPort)) }
    }

    // ---------------- PCP (RFC 6887) ----------------

    private fun pcp(gw: InetAddress, p: MapProtocol, internal: Int, suggested: Int, lifetime: Long): PortMapping {
        DatagramSocket().use { s ->
            s.connect(InetSocketAddress(gw, natPort))
            val client = s.localAddress
            val nonce = pcpNonces.getOrPut("${client.hostAddress}|${p.name}:$internal") { ByteArray(12).also(random::nextBytes) }
            val req = ByteBuffer.allocate(60)
            req.put(2).put(1).putShort(0).putInt(lifetime.toInt())
            req.put(mapped(client))
            req.put(nonce).put(p.iana.toByte()).put(0).putShort(0)
            req.putShort(internal.toShort()).putShort(suggested.toShort())
            req.put(ByteArray(16)) // no suggested external address: all zeros
            val res = exchange(s, req.array(), minLength = 60) { r -> r[0].toInt() == 2 && r[1].toInt() and 0xFF == 0x81 && r.copyOfRange(24, 36).contentEquals(nonce) }
                ?: throw MappingException("pas de réponse")
            val b = ByteBuffer.wrap(res)
            sawEpoch(boxKey(gw), b.getInt(8).toLong() and 0xFFFFFFFFL, MapMethod.PCP)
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
            sawEpoch(boxKey(gw), b.getInt(4).toLong() and 0xFFFFFFFFL, MapMethod.NAT_PMP)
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
        val key = boxKey(gw)
        val cached = igdOf?.takeIf { it.first == key }?.second
        if (cached != null) {
            // A box that restarted may have moved its control URL: one fresh discovery, then give up.
            runCatching { return upnpAddOn(cached, p, port, lifetime) }
                .onFailure { if (it is MappingException && it.upnpCode != null) throw it }
        }
        val dev = synchronized(this) {
            igdOf?.takeIf { it.first == key && it.second !== cached }?.second ?: run {
                // the ports asked together share one discovery, even when it finds nothing
                discoveryFailed?.let { (k, at, e) -> if (k == key && System.currentTimeMillis() - at < 30_000) throw e }
                runCatching { discover(gw) }
                    .onFailure { discoveryFailed = Triple(key, System.currentTimeMillis(), it) }
                    .getOrThrow()
                    .also { igd = it; igdOf = key to it; discoveryFailed = null }
            }
        }
        return upnpAddOn(dev, p, port, lifetime)
    }

    private fun upnpAddOn(dev: Igd, p: MapProtocol, port: Int, lifetime: Long): PortMapping {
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
        val locations = ssdpSearch(listOf("urn:schemas-upnp-org:device:InternetGatewayDevice:2", "urn:schemas-upnp-org:device:InternetGatewayDevice:1"))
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

    /** SSDP M-SEARCH for each search target; the LOCATION of every answer within 2.5 s. */
    private fun ssdpSearch(targets: List<String>): Set<String> {
        val locations = LinkedHashSet<String>()
        DatagramSocket().use { s ->
            for (st in targets) {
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
        return locations
    }

    /** Base URL and (serviceType, controlURL) of every service a device description lists. */
    private fun services(location: String): Pair<String, List<Pair<String, String>>> {
        val doc = secureXml(http(location, null, null))
        val base = doc.getElementsByTagName("URLBase").item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() } ?: location
        val services = doc.getElementsByTagName("service")
        return base to (0 until services.length).mapNotNull { i ->
            val e = services.item(i) as Element
            val type = e.getElementsByTagName("serviceType").item(0)?.textContent?.trim() ?: return@mapNotNull null
            val ctl = e.getElementsByTagName("controlURL").item(0)?.textContent?.trim() ?: return@mapNotNull null
            type to ctl
        }
    }

    private fun describe(location: String, host: InetAddress): Igd {
        val (base, all) = services(location)
        val found = all.mapNotNull { (type, ctl) ->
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
        /** UPnP NoSuchEntryInArray: the box has no rule for this port. */
        private const val NO_SUCH_ENTRY = 714

        /** Seconds after which an epoch that did not move marks a box whose counter is frozen (CX-32). */
        private const val FROZEN_AFTER_S = 10L

        /** An announced counter more than this ahead of the box's own is not believed (CX-32). */
        private const val EPOCH_AHEAD_S = 60L

        /** How long a box found without UPnP is not searched again when checking a NAT-PMP or PCP « yes ». */
        private const val NO_UPNP_MS = 30 * 60_000L

        /** PCP server anycast address (RFC 7723), for when the IPv6 router is not known. */
        val PCP_ANYCAST6: InetAddress = InetAddress.getByName("2001:1::1")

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
            // WANIPv6FirewallControl
            701 to "plus de place pour d'autres ouvertures", 702 to "pare-feu IPv6 coupé (rien à faire)",
            703 to "la box interdit l'ouverture du pare-feu IPv6 (réglage de la box)", 704 to "ouverture inconnue",
            705 to "protocole non pris en charge", 706 to "port interne obligatoire", 709 to "aucun trafic reçu",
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
