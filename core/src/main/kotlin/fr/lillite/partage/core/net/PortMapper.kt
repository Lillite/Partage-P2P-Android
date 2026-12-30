package fr.lillite.partage.core.net

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.net.UpnpSoap.portArgs
import fr.lillite.partage.core.net.UpnpSoap.services
import fr.lillite.partage.core.net.UpnpSoap.soap
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.security.SecureRandom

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

    /**
     * CX-34: the addresses this phone had on this box, the most recent last: a UPnP rule named
     * after the app that points to one of them is ours (left by an old address) and may be replaced.
     */
    fun clients(key: String): List<String> = emptyList()
    fun addClient(key: String, address: String) {}

    /** Kept while the process lives. */
    class InMemory : MethodMemory {
        private val map = java.util.concurrent.ConcurrentHashMap<String, MapMethod>()
        private val none = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, method: MapMethod) { map[key] = method; none.remove(key) }
        override fun putNone(key: String) { if (map[key] == null) none += key }
        override fun isNone(key: String) = key in none
        private val addresses = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
        override fun clients(key: String) = addresses[key].orEmpty()
        override fun addClient(key: String, address: String) {
            addresses.compute(key) { _, old -> withClient(old.orEmpty(), address) }
        }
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
                    val known = v == NONE || k.startsWith(CLIENTS) || runCatching { MapMethod.valueOf(v) }.isSuccess
                    if (k.isNotEmpty() && known) m[k] = v
                }
            }
            m
        }

        @Synchronized override fun get(key: String): MapMethod? = map[key]?.takeIf { it != NONE }?.let { MapMethod.valueOf(it) }

        @Synchronized override fun put(key: String, method: MapMethod) = store(key, method.name)

        @Synchronized override fun putNone(key: String) { if (get(key) == null) store(key, NONE) }

        @Synchronized override fun isNone(key: String) = map[key] == NONE

        @Synchronized override fun clients(key: String): List<String> =
            map[CLIENTS + key]?.split(',')?.filter { it.isNotBlank() }.orEmpty()

        @Synchronized override fun addClient(key: String, address: String) {
            store(CLIENTS + key, withClient(clients(key), address).joinToString(","))
        }

        private fun store(key: String, value: String) {
            if (map[key] == value) return
            map.remove(key); map[key] = value
            // methods and phone addresses are bounded apart: the addresses never push a box out
            val client = key.startsWith(CLIENTS)
            while (map.keys.count { it.startsWith(CLIENTS) == client } > max) map.remove(map.keys.first { it.startsWith(CLIENTS) == client })
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = java.io.File(file.path + ".tmp")
                val lines = map.entries.map { it.key.replace('\n', ' ').replace('\t', ' ') + "\t" + it.value }
                tmp.writeText(lines.joinToString(separator = "\n", postfix = "\n"))
                if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            }
        }

        private companion object {
            const val NONE = "AUCUNE"
            const val CLIENTS = "adresses|"
        }
    }

    companion object {
        /** At most this many past addresses of the phone are kept per box. */
        const val MAX_CLIENTS = 8

        /** [old] with [address] moved or added last, cut to [MAX_CLIENTS]. */
        fun withClient(old: List<String>, address: String): List<String> =
            (old.filter { it != address } + address).takeLast(MAX_CLIENTS)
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
    /** CX-34: a UPnP port already forwarded to another device: the next free public port is taken. */
    private val moveOnConflict: () -> Boolean = { true },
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

    /**
     * DG-36: box without an IPv6 firewall service, until when it is not searched again: each port and
     * each address used to wait for the same 2.5 s search, one after the other.
     */
    @Volatile private var noFw6: Triple<String, Long, String>? = null

    /** DG-36: box that did not answer the last search for that service. */
    @Volatile private var silentFw6: String? = null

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
    fun forgetBox() { igd = null; igdOf = null; discoveryFailed = null; noFw6 = null; silentFw6 = null }

    /** CX-35: a new try on a box that did not answer: the cached « nothing found » is dropped, the rest kept. */
    fun forgetFailures() { discoveryFailed = null; noFw6 = null; silentFw6 = null; noUpnpUntil.clear() }

    /**
     * Several ports at once (CX-10): each request runs on its own thread, so the box's answers
     * overlap instead of adding up. Results come back in the order of [requests].
     */
    fun mapAll(requests: List<Pair<MapProtocol, Int>>, lifetimeSeconds: Long = 7200, externals: Map<Pair<MapProtocol, Int>, Int> = emptyMap()): List<MapResult> {
        // CX-34: a public port moved last time is asked first (our own rule there is renewed, not left behind)
        fun one(p: MapProtocol, port: Int) = map(p, port, lifetimeSeconds, externals[p to port] ?: port)
        if (requests.size <= 1) return requests.map { (p, port) -> one(p, port) }
        // The first discovery is shared: without it each thread would search the box on its own.
        val results = arrayOfNulls<MapResult>(requests.size)
        val threads = requests.mapIndexed { i, (p, port) ->
            Thread({ results[i] = runCatching { one(p, port) }.getOrElse { MapResult.Failed(listOf(it.toString())) } }, "carte-port-$port").apply { isDaemon = true; start() }
        }
        threads.forEach { it.join() }
        return results.map { it ?: MapResult.Failed(listOf("interrompu")) }
    }

    /**
     * Opens [internalPort] on the box. [externalPort] is the public port asked: the same by
     * default, or the one the box gave last time (a renewal keeps a port moved by CX-34 or CX-36).
     */
    fun map(protocol: MapProtocol, internalPort: Int, lifetimeSeconds: Long = 7200, externalPort: Int = internalPort): MapResult {
        require(internalPort in 1..65535 && externalPort in 1..65535)
        val gw = gateway() ?: return MapResult.Failed(listOf(Texts.get("net.portmap.noGateway")))
        val reasons = mutableListOf<String>()
        val key = boxKey(gw)
        val tried = mutableSetOf<MapMethod>()
        val order = order(gw)
        if (order.isEmpty()) return MapResult.Failed(listOf(Texts.get("net.portmap.allOff")))
        for (method in order) {
            tried += method
            val r = runCatching {
                when (method) {
                    MapMethod.PCP -> sameExternal(externalPort) { pcp(gw, protocol, internalPort, it, lifetimeSeconds) }
                    MapMethod.NAT_PMP -> sameExternal(externalPort) { natPmp(gw, protocol, internalPort, it, lifetimeSeconds) }
                    MapMethod.UPNP -> upnpAdd(gw, protocol, internalPort, lifetimeSeconds, externalPort, moveOnConflict())
                }
            }
            r.onSuccess { return checked(gw, key, method, it, lifetimeSeconds, reasons, tried) }
            val why = r.exceptionOrNull()?.let { (it as? MappingException)?.message ?: it.javaClass.simpleName + (it.message?.let { m -> " : $m" } ?: "") }
            reasons += "${method.label} : $why"
        }
        memory.putNone(key)
        log(Texts.get("net.portmap.failed", internalPort, protocol.name) + reasons.joinToString(" · "))
        return MapResult.Failed(reasons)
    }

    /** CX-37: a « yes » from the box, checked before it counts (see [confirm] and [natFallback]). */
    private fun checked(gw: InetAddress, key: String, method: MapMethod, m: PortMapping, lifetime: Long, reasons: MutableList<String>, tried: Set<MapMethod>): MapResult.Mapped {
        if (method != MapMethod.UPNP) return mapped(key, confirm(gw, m, lifetime))
        val has = upnpHas(m)
        // UPnP said yes but shows no such rule: NAT-PMP or PCP may still really forward (the other way round)
        val nat = if (has == false) natFallback(gw, m, lifetime, reasons, tried) else null
        return mapped(key, nat ?: m.copy(confirmed = has == true))
    }

    private fun mapped(key: String, m: PortMapping): MapResult.Mapped {
        memory.put(key, m.method)
        log(
            Texts.get("net.portmap.opened", m.method.label, m.internalPort, m.protocol.name, m.externalPort) +
                (m.alsoBy?.let { Texts.get("net.portmap.alsoYes", it.label) } ?: "") +
                if (m.confirmed) Texts.get("net.portmap.seenOnBox") else Texts.get("net.portmap.unconfirmed"),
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
        // the same public port as the NAT answer, never moved: one rule, the one the box forwards
        val u = runCatching { upnpAdd(gw, m.protocol, m.internalPort, lifetime, m.externalPort, move = false) }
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
    private fun natFallback(gw: InetAddress, u: PortMapping, lifetime: Long, reasons: MutableList<String>, tried: Set<MapMethod>): PortMapping? {
        val (p, port, ext) = Triple(u.protocol, u.internalPort, u.externalPort)
        // the ones already tried before UPnP said no: not asked twice
        for (method in listOf(MapMethod.NAT_PMP, MapMethod.PCP).filter { it in methods() } - tried) {
            val r = runCatching {
                sameExternal(ext) { if (method == MapMethod.NAT_PMP) natPmp(gw, p, port, it, lifetime) else pcp(gw, p, port, it, lifetime) }
            }
            // the UPnP rule (asked at [ext]) is closed with this one only when both are on the same public port
            r.getOrNull()?.let { return if (it.externalPort == ext) it.copy(alsoBy = MapMethod.UPNP) else it }
            reasons += "${method.label} : " + (r.exceptionOrNull()?.message ?: Texts.get("net.portmap.failure"))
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
            m.alsoBy == MapMethod.UPNP -> m.copy(method = MapMethod.UPNP)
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
                WhileOpen.next("Annonces de la box", s::isClosed) { s.receive(pkt) } ?: break
                runCatching { announced(pkt.address, buf.copyOf(pkt.length)) }
            }
        }, "annonces-box").apply { isDaemon = true; start() }
        AutoCloseable { s.close() }
    }.onFailure { log(Texts.get("net.portmap.announcesNotHeard", port, it.message)) }.getOrNull()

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
            log(Texts.get("net.portmap.boxRestarted", method.label, prev!![0], epoch))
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
            r.onSuccess { log(Texts.get("net.portmap.pcpFirewallOpen", address.hostAddress, port, protocol.name)); return PinholeResult.Opened(it) }
            reasons += "PCP (${gw.hostAddress}) : " + why(r.exceptionOrNull())
        }
        if (existing == null || existing.method == MapMethod.UPNP) {
            val r = runCatching { upnpPinhole(protocol, address, port, lifetimeSeconds, existing?.uniqueId) }
            r.onSuccess { log(Texts.get("net.portmap.upnpFirewallOpen", address.hostAddress, port, protocol.name)); return PinholeResult.Opened(it) }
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
            log(Texts.get("net.portmap.firewallClosed", h.method.label, h.address.hostAddress, h.port, h.protocol.name))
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
                ?: throw MappingException(Texts.get("net.portmap.noAnswer"))
            val result = res[3].toInt() and 0xFF
            if (result != 0) throw MappingException(PCP_ERRORS[result]?.let { Texts.get(it) } ?: Texts.get("net.portmap.error.code", result))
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
            throw MappingException(if (status["FirewallEnabled"] == "0") Texts.get("net.portmap.firewallAlreadyOpen") else Texts.get("net.portmap.firewallForbidden"))
        }
        val out = soap(dev, "AddPinhole", listOf(
            "RemoteHost" to "", "RemotePort" to "0",
            "InternalClient" to client.hostAddress.substringBefore('%'), "InternalPort" to port.toString(),
            "Protocol" to p.iana.toString(), "LeaseTime" to lease.toString(),
        ))
        val id = out["UniqueID"]?.takeIf { it.isNotBlank() } ?: throw MappingException(Texts.get("net.portmap.noUniqueId"))
        return Pinhole(p, client, port, MapMethod.UPNP, lease, id)
    }

    private fun discoverFw6(): Igd {
        val gw = gateway() ?: throw MappingException(Texts.get("net.portmap.noBox"))
        val key = boxKey(gw)
        noFw6?.takeIf { it.first == key && System.currentTimeMillis() < it.second }?.let { throw MappingException(it.third) }
        fun none(text: String): Nothing {
            noFw6 = Triple(key, System.currentTimeMillis() + NO_FW6_MS, text)
            throw MappingException(text)
        }
        val locations = ssdpSearch(listOf(
            "urn:schemas-upnp-org:service:WANIPv6FirewallControl:1",
            "urn:schemas-upnp-org:device:InternetGatewayDevice:2",
        ))
        if (locations.isEmpty()) {
            // one lost packet is no proof: believed at the second silence in a row
            if (silentFw6 == key) none(Texts.get("net.portmap.noUpnp"))
            silentFw6 = key
            throw MappingException(Texts.get("net.portmap.noUpnp"))
        }
        silentFw6 = null
        var described = false
        for ((loc, host) in localHosts(locations).sortedByDescending { it.second == gw }) {
            runCatching {
                val (base, services) = services(loc)
                described = true
                val ctl = services.firstOrNull { it.first.startsWith("urn:schemas-upnp-org:service:WANIPv6FirewallControl:") } ?: return@runCatching null
                val control = URI(base).resolve(ctl.second).toString()
                if (!isLocal(InetAddress.getByName(URI(control).host))) return@runCatching null
                val local = DatagramSocket().use { it.connect(InetSocketAddress(host, 9)); it.localAddress }
                Igd(control, ctl.first, local)
            }.getOrNull()?.let { return it }
        }
        // a description that could not be read says nothing of the box
        if (described) none(Texts.get("net.portmap.noFirewallControl"))
        throw MappingException(Texts.get("net.portmap.noFirewallControl"))
    }

    /** The descriptions served by a machine of the local network, with its address. */
    private fun localHosts(locations: Collection<String>): List<Pair<String, InetAddress>> = locations.mapNotNull { loc ->
        runCatching { InetAddress.getByName(URI(loc).host) }.getOrNull()?.takeIf { isLocal(it) }?.let { loc to it }
    }

    /** Removes a mapping; failures are ignored (the lease expires anyway). */
    fun unmap(m: PortMapping) {
        val gw = gateway() ?: return
        // a fresh mapper (or one that forgot the box) finds this box's control point again
        if (igd == null) runCatching { igdOf?.takeIf { it.first == boxKey(gw) }?.let { igd = it.second } }
        runCatching {
            when (m.method) {
                MapMethod.PCP -> pcp(gw, m.protocol, m.internalPort, m.externalPort, 0)
                MapMethod.NAT_PMP -> natPmp(gw, m.protocol, m.internalPort, 0, 0)
                MapMethod.UPNP -> igd?.let { soap(it, "DeletePortMapping", portArgs(m.externalPort, m.protocol)) }
            }
            log(Texts.get("net.portmap.closed", m.method.label, m.internalPort, m.protocol.name))
        }
        // CX-37: the other method that also said yes is closed too
        // (asked at the same public port, see [confirm] and [natFallback])
        m.alsoBy?.takeIf { it != m.method }?.let { unmap(m.copy(method = it, alsoBy = null)) }
    }

    /**
     * CX-36: NAT-PMP and PCP may give another public port than the one suggested. The same is
     * asked once more (the box often frees it on a second request); otherwise its answer stands
     * and eMule announces that public port (see Ed2kEngine.advertisedTcpPort).
     */
    private fun sameExternal(wanted: Int, ask: (Int) -> PortMapping): PortMapping {
        val first = ask(wanted)
        if (first.externalPort == wanted || first.externalPort == 0) return first
        log(Texts.get("net.portmap.otherPortGiven", first.method.label, first.externalPort, wanted))
        val again = runCatching { ask(wanted) }.getOrNull() ?: return first
        if (again.externalPort != wanted) log(Texts.get("net.portmap.otherPortKept", again.method.label, again.externalPort, again.internalPort, again.protocol.name))
        return again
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
                ?: throw MappingException(Texts.get("net.portmap.noAnswer"))
            val b = ByteBuffer.wrap(res)
            sawEpoch(boxKey(gw), b.getInt(8).toLong() and 0xFFFFFFFFL, MapMethod.PCP)
            val result = res[3].toInt() and 0xFF
            if (result != 0) throw MappingException(PCP_ERRORS[result]?.let { Texts.get(it) } ?: Texts.get("net.portmap.error.code", result))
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
                ?: throw MappingException(Texts.get("net.portmap.noAnswer"))
            val b = ByteBuffer.wrap(res)
            sawEpoch(boxKey(gw), b.getInt(4).toLong() and 0xFFFFFFFFL, MapMethod.NAT_PMP)
            val result = b.getShort(2).toInt() and 0xFFFF
            if (result != 0) throw MappingException(NATPMP_ERRORS[result]?.let { Texts.get(it) } ?: Texts.get("net.portmap.error.code", result))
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

    private fun upnpAdd(gw: InetAddress, p: MapProtocol, port: Int, lifetime: Long, external: Int = port, move: Boolean = false): PortMapping {
        val key = boxKey(gw)
        val cached = igdOf?.takeIf { it.first == key }?.second
        if (cached != null) {
            // A box that restarted may have moved its control URL: one fresh discovery, then give up.
            runCatching { return upnpAddOn(cached, key, p, port, lifetime, external, move) }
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
        return upnpAddOn(dev, key, p, port, lifetime, external, move)
    }

    private fun upnpAddOn(dev: Igd, key: String, p: MapProtocol, port: Int, lifetime: Long, external: Int, move: Boolean): PortMapping {
        var ext = external
        var moved = 0
        var lease: Long? = null
        while (lease == null) {
            try {
                lease = upnpAddAt(dev, p, port, ext, lifetime)
            } catch (e: MappingException) {
                if (e.upnpCode != CONFLICT) throw sameOnly(e, port)
                if (ownStaleRule(dev, key, p, ext)) {
                    // CX-34: our own rule, left by an old address of the phone: replaced
                    log(Texts.get("net.portmap.staleRule", ext, p.name))
                    runCatching { soap(dev, "DeletePortMapping", portArgs(ext, p)) }
                    lease = replaced(dev, p, port, ext, lifetime)
                    if (lease == null) ext = nextAfterConflict(p, ext, moved++, move)
                } else {
                    ext = nextAfterConflict(p, ext, moved++, move)
                }
            }
        }
        memory.addClient(key, dev.localAddress.hostAddress)
        val addr = runCatching { soap(dev, "GetExternalIPAddress", emptyList())["NewExternalIPAddress"] }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
        return PortMapping(p, port, ext, addr, MapMethod.UPNP, lease)
    }

    /** CX-34: our rule made again after its removal; null when the box still says 718 (it refused the removal). */
    private fun replaced(dev: Igd, p: MapProtocol, port: Int, ext: Int, lifetime: Long): Long? = try {
        upnpAddAt(dev, p, port, ext, lifetime)
    } catch (e: MappingException) {
        if (e.upnpCode != CONFLICT) throw e
        null
    }

    /** CX-34: a box that wants the same public and local port (724) cannot move it: said plainly. */
    private fun sameOnly(e: MappingException, port: Int): MappingException =
        if (e.upnpCode != SAME_PORT_REQUIRED) e
        else MappingException(Texts.get("net.portmap.samePortRequired", port), SAME_PORT_REQUIRED)

    /** CX-34: public port [ext] is another device's: the next one, unless moving is off or [moved] reached the limit. */
    private fun nextAfterConflict(p: MapProtocol, ext: Int, moved: Int, move: Boolean): Int {
        // only the TCP port is announced (CX-36): a moved UDP port would hold a public port for nothing
        val why = when {
            p != MapProtocol.TCP -> Texts.get("net.portmap.onlyTcpMoves")
            !move -> Texts.get("net.portmap.moveOff")
            moved >= MOVE_TRIES -> Texts.get("net.portmap.nextOnesToo", MOVE_TRIES)
            else -> null
        }
        if (why != null) throw MappingException(Texts.get("net.portmap.conflict", ext, why), CONFLICT)
        val next = nextPort(ext)
        log(Texts.get("net.portmap.tryNext", ext, p.name, next))
        return next
    }

    /** One AddPortMapping of public [ext] to local [port]; the lease the box took (0 when it takes only permanent ones). */
    private fun upnpAddAt(dev: Igd, p: MapProtocol, port: Int, ext: Int, lifetime: Long): Long {
        fun add(lease: Long) = soap(dev, "AddPortMapping", portArgs(ext, p) + listOf(
            "NewInternalPort" to port.toString(),
            "NewInternalClient" to dev.localAddress.hostAddress,
            "NewEnabled" to "1",
            "NewPortMappingDescription" to description,
            "NewLeaseDuration" to lease.toString(),
        ))
        try {
            add(lifetime)
            return lifetime
        } catch (e: MappingException) {
            // 725 OnlyPermanentLeasesSupported: older routers want lease 0.
            if (e.upnpCode != 725) throw e
            add(0)
            return 0
        }
    }

    /**
     * CX-34: the rule already on public [ext] is ours: named after the app and pointing to an
     * address this phone has or had on this box. Another device's rule is never touched.
     */
    private fun ownStaleRule(dev: Igd, key: String, p: MapProtocol, ext: Int): Boolean {
        val r = runCatching { soap(dev, "GetSpecificPortMappingEntry", portArgs(ext, p)) }.getOrNull() ?: return false
        val client = r["NewInternalClient"]
        val ours = r["NewPortMappingDescription"]?.startsWith(description) == true
        val port = r["NewInternalPort"]?.toIntOrNull()
        return when {
            client == null || !ours -> false

            client == dev.localAddress.hostAddress -> true

            client !in memory.clients(key) -> false

            // an old address of ours the box may have given to another phone with the app: a live TCP
            // listener there means its rule is in use, and it is left alone
            else -> p != MapProtocol.TCP || port == null || !listening(client, port)
        }
    }

    /** A TCP listener answers at [host]:[port] within [PROBE_MS] (CX-34). */
    private fun listening(host: String, port: Int): Boolean = runCatching {
        java.net.Socket().use { it.connect(InetSocketAddress(InetAddress.getByName(host), port), PROBE_MS) }
        true
    }.getOrDefault(false)

    private fun discover(gw: InetAddress): Igd {
        val locations = ssdpSearch(listOf("urn:schemas-upnp-org:device:InternetGatewayDevice:2", "urn:schemas-upnp-org:device:InternetGatewayDevice:1"))
        if (locations.isEmpty()) throw MappingException(Texts.get("net.portmap.noUpnp"))
        // Only a device on the local network may be asked: never follow a location to the Internet.
        val candidates = locations.mapNotNull { loc ->
            val host = runCatching { InetAddress.getByName(URI(loc).host) }.getOrNull() ?: return@mapNotNull null
            if (!isLocal(host)) null else loc to host
        }.sortedByDescending { it.second == gw }
        var last: Throwable? = null
        for ((loc, host) in candidates) {
            runCatching { return describe(loc, host) }.onFailure { last = it }
        }
        throw (last as? MappingException) ?: MappingException(Texts.get("net.portmap.noCompatibleUpnp") + (last?.message?.let { " ($it)" } ?: ""))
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
        }.minByOrNull { it.first } ?: throw MappingException(Texts.get("net.portmap.noPortControl"))
        val control = URI(base).resolve(found.third).toString()
        val controlHost = InetAddress.getByName(URI(control).host)
        if (!isLocal(controlHost)) throw MappingException(Texts.get("net.portmap.controlNotLocal"))
        val local = DatagramSocket().use { it.connect(InetSocketAddress(host, 9)); it.localAddress }
        return Igd(control, found.second, local)
    }

    class MappingException(message: String, val upnpCode: Int? = null) : Exception(message)

    companion object {
        /** UPnP NoSuchEntryInArray: the box has no rule for this port. */
        private const val NO_SUCH_ENTRY = 714

        /** UPnP ConflictInMappingEntry: the public port is already forwarded (CX-34). */
        private const val CONFLICT = 718

        /** UPnP SamePortValuesRequired: the box takes only the same public and local port (CX-34). */
        private const val SAME_PORT_REQUIRED = 724

        /** CX-34: how long a local address is given to answer before its rule is taken as ours. */
        private const val PROBE_MS = 300

        /** CX-34: public ports tried after a conflict, at most. */
        const val MOVE_TRIES = 10

        /** The next public port after [port], above the reserved ones. */
        internal fun nextPort(port: Int): Int = if (port >= 65535) 1024 else port + 1

        /** Seconds after which an epoch that did not move marks a box whose counter is frozen (CX-32). */
        private const val FROZEN_AFTER_S = 10L

        /** An announced counter more than this ahead of the box's own is not believed (CX-32). */
        private const val EPOCH_AHEAD_S = 60L

        /** How long a box found without UPnP is not searched again when checking a NAT-PMP or PCP « yes ». */
        private const val NO_UPNP_MS = 30 * 60_000L

        /** DG-36: long enough for every port and address of one pass, short enough to see a box setting changed. */
        private const val NO_FW6_MS = 2 * 60_000L

        /** PCP server anycast address (RFC 7723), for when the IPv6 router is not known. */
        val PCP_ANYCAST6: InetAddress = InetAddress.getByName("2001:1::1")

        /** PCP result codes (RFC 6887) and the key of their words in [Texts]. */
        private val PCP_ERRORS = mapOf(
            1 to "net.portmap.error.version", 2 to "net.portmap.error.refused", 3 to "net.portmap.error.malformed",
            4 to "net.portmap.error.opcode", 7 to "net.portmap.error.option", 8 to "net.portmap.error.badOption",
            9 to "net.portmap.error.network", 10 to "net.portmap.error.resources", 11 to "net.portmap.error.protocol",
            12 to "net.portmap.error.quota", 13 to "net.portmap.error.inUse", 14 to "net.portmap.error.address",
        )

        /** NAT-PMP result codes (RFC 6886) and the key of their words in [Texts]. */
        private val NATPMP_ERRORS = mapOf(
            1 to "net.portmap.error.version", 2 to "net.portmap.error.refused", 3 to "net.portmap.error.natNetwork",
            4 to "net.portmap.error.resources", 5 to "net.portmap.error.opcode",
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
