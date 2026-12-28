package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.Serializable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.zip.ZipException

// Lot 3b, security (LD-26 to LD-31). Pure pieces and the NAT-PMP client.

/**
 * LD-26: peers that take and never give, on top of the « excessive download » rule that already
 * exists ([BtSettings.banOverDownloaders]). Off by default. The careful rule of the project holds:
 * a peer that ever sent us one byte is a source and is never banned.
 */
object LeechRule {
    /**
     * Client names or id prefixes of clients known to download without ever uploading to other
     * BitTorrent clients (offline download services). Compared without case on the client name.
     */
    val KNOWN = listOf("xunlei", "thunder", "-xl0", "-sd0", "-xf", "-qd", "qqdownload", "dandanplay", "dt/torrent", "offline download", "-bn0")

    enum class Why(private val labelKey: String) {
        KNOWN_CLIENT("bt.btSecurity.clientConnuJamais"),
        PROGRESS_BACKWARDS("bt.btSecurity.progressionAnnonceeRecule"),
        IMPOSSIBLE_PROGRESS("bt.btSecurity.progressionImpossibleAnnonce"),
        ;

        val label: String get() = Texts.get(labelKey)
    }

    /** What we know of one peer at two moments. */
    data class Seen(
        val client: String,
        val progress: Float,
        /** Bytes it sent us. */
        val gaveUs: Long,
        /** Bytes we sent it. */
        val tookFromUs: Long,
    )

    /**
     * Null: keep the peer. [before] is the same peer a while ago (null at the first look);
     * [torrentSize] the size of what is shared.
     */
    fun judge(now: Seen, before: Seen?, torrentSize: Long): Why? = when {
        now.gaveUs > 0 -> null

        KNOWN.any { it in now.client.lowercase() } && now.tookFromUs > 0 -> Why.KNOWN_CLIENT

        before != null && now.progress + 0.01f < before.progress -> Why.PROGRESS_BACKWARDS

        // claims to have grown by more than it could have got from the whole swarm in that time is
        // not knowable; what is knowable: it says it has all, yet keeps taking from us
        before != null && saysCompleteYetTakes(now, before, torrentSize) -> Why.IMPOSSIBLE_PROGRESS

        else -> null
    }

    private fun saysCompleteYetTakes(now: Seen, before: Seen, torrentSize: Long): Boolean =
        torrentSize > 0 && now.progress >= 1f && takesStill(now, before, torrentSize)

    private fun takesStill(now: Seen, before: Seen, torrentSize: Long): Boolean =
        now.tookFromUs > torrentSize / 10 && now.tookFromUs > before.tookFromUs
}

/** LD-27: the user's own list of banned clients, as regular expressions on the client name. */
object ClientBans {
    /** The patterns that compile, the others are reported by [invalid]. */
    fun compile(patterns: List<String>): List<Regex> = patterns.mapNotNull { p ->
        p.trim().takeIf { it.isNotEmpty() }?.let { runCatching { Regex(it, RegexOption.IGNORE_CASE) }.getOrNull() }
    }

    fun invalid(patterns: List<String>): List<String> = patterns.filter { p ->
        p.isNotBlank() && runCatching { Regex(p.trim()) }.isFailure
    }

    fun banned(client: String, rules: List<Regex>): Boolean = client.isNotBlank() && rules.any { it.containsMatchIn(client) }
}

/** LD-28: peers kept out by country (the GeoIP base of the app, IPv4 and IPv6). */
@Serializable
data class CountryFilter(
    val mode: Mode = Mode.OFF,
    /** ISO 3166 codes, upper case (« FR », « US »). */
    val countries: Set<String> = emptySet(),
) {
    enum class Mode(private val labelKey: String) {
        OFF("bt.btSecurity.aucun"),
        BLOCK("bt.btSecurity.bloquerCesPays"),
        ONLY("bt.btSecurity.autoriserCesPays"),
        ;

        val label: String get() = Texts.get(labelKey)
    }

    /**
     * Countries whose address ranges go to the IP filter, among [known] (every code of the base).
     * An address of no known country (local network, new range) is never blocked.
     */
    fun blocked(known: Set<String>): Set<String> = when (mode) {
        Mode.OFF -> emptySet()
        Mode.BLOCK -> countries.map { it.uppercase() }.toSet() intersect known
        Mode.ONLY -> if (countries.isEmpty()) emptySet() else known - countries.map { it.uppercase() }.toSet()
    }

    fun allows(country: String?): Boolean = when {
        country == null -> true
        mode == Mode.BLOCK -> country.uppercase() !in countries.map { it.uppercase() }
        mode == Mode.ONLY -> countries.isEmpty() || country.uppercase() in countries.map { it.uppercase() }
        else -> true
    }
}

/** LD-29: several block lists, merged without duplicates. */
object Blocklists {
    private const val HOUR_MS = 3_600_000L

    /** Ranges of every list, sorted and merged where they touch or overlap. */
    fun merge(lists: List<List<IpRange>>): List<IpRange> {
        val v4 = ArrayList<IpRange>()
        val v6 = ArrayList<IpRange>()
        lists.flatten().forEach { (if (it.first.address.size == 4) v4 else v6) += it }
        return mergeOne(v4) + mergeOne(v6)
    }

    /** The ranges after a refresh: when a list did not come ([complete] false), those already [known] still block. */
    fun refreshed(known: List<IpRange>, got: List<List<IpRange>>, complete: Boolean): List<IpRange> =
        merge(if (complete) got else got + listOf(known))

    /**
     * How long to leave the sites alone after these [failures], in milliseconds. One that answered with something
     * else than a list (quota reached, page moved) is not asked again every five minutes; a network that was
     * down is no reason to wait. When [some] lists came all the same, they are not fetched again before a
     * quarter of the delay between two refreshes ([every]).
     */
    fun pauseAfter(failures: List<Throwable>, some: Boolean, every: Long): Long = when {
        failures.isEmpty() -> 0
        some -> (every / 4).coerceAtLeast(HOUR_MS)
        failures.any { it !is IOException || it is ZipException } -> HOUR_MS
        else -> 0
    }

    private fun mergeOne(ranges: List<IpRange>): List<IpRange> {
        if (ranges.isEmpty()) return emptyList()
        val sorted = ranges.sortedWith { a, b -> IpFilterParser.compare(a.first, b.first) }
        val out = ArrayList<IpRange>()
        var cur = sorted.first()
        for (r in sorted.drop(1)) {
            val touches = IpFilterParser.compare(r.first, next(cur.last) ?: cur.last) <= 0
            cur = if (touches) {
                if (IpFilterParser.compare(r.last, cur.last) > 0) IpRange(cur.first, r.last) else cur
            } else {
                out += cur
                r
            }
        }
        out += cur
        return out
    }

    /** The address just after [a], null after the last one. */
    private fun next(a: InetAddress): InetAddress? {
        val b = a.address.clone()
        for (i in b.indices.reversed()) {
            val v = (b[i].toInt() and 0xFF) + 1
            b[i] = v.toByte()
            if (v <= 0xFF) return InetAddress.getByAddress(b)
        }
        return null
    }

    /** Count of addresses covered (IPv4 only, for the screen). */
    fun ipv4Count(ranges: List<IpRange>): Long = ranges.filter { it.first.address.size == 4 }.sumOf {
        ByteBuffer.wrap(it.last.address).int.toLong().and(0xFFFFFFFFL) - ByteBuffer.wrap(it.first.address).int.toLong().and(0xFFFFFFFFL) + 1
    }
}

/** LD-30: everything stops when the chosen network interface (a VPN) goes away. */
object VpnGuard {
    enum class State { OFF, UP, DOWN }

    /**
     * [chosen] is the interface BitTorrent is bound to ([BtSettings.networkInterface], empty = any);
     * [present] the interfaces that are up now. Only a named interface can go away.
     */
    fun state(enabled: Boolean, chosen: String, present: Set<String>): State = when {
        !enabled || chosen.isBlank() -> State.OFF
        chosen.split(',').map { clean(it) }.filter { it.isNotEmpty() }.all { it in present } -> State.UP
        else -> State.DOWN
    }

    /**
     * A name (« tun0 ») or an address (« 10.2.0.2 », « [fd00::2] ») as the interface list gives
     * it: brackets, a port (« tun0:6881 ») and a zone (« %wlan0 ») are taken off.
     */
    internal fun clean(entry: String): String {
        val t = entry.trim()
        if (t.startsWith("[")) return t.substringAfter('[').substringBefore(']').substringBefore('%')
        // one colon: a name or an IPv4 address with a port; several: a bare IPv6 address
        return (if (t.count { it == ':' } == 1) t.substringBefore(':') else t).substringBefore('%')
    }
}

/** LD-31: NAT-PMP (RFC 6886) port mapping asked of a VPN gateway (the way Proton VPN forwards a port). */
object NatPmp {
    const val PORT = 5351

    /** Request « map a port »: [udp] or TCP, [internal] port, [external] suggested (0 = any), lifetime in seconds. */
    fun request(udp: Boolean, internal: Int, external: Int, lifetime: Int): ByteArray = ByteBuffer.allocate(12)
        .put(0).put(if (udp) 1 else 2).putShort(0)
        .putShort(internal.toShort()).putShort(external.toShort()).putInt(lifetime).array()

    data class Mapping(val udp: Boolean, val internal: Int, val external: Int, val lifetime: Int)

    /** The answer, or the error: result code 0 is success (RFC 6886 section 3.5). */
    fun parse(answer: ByteArray, length: Int = answer.size): Result<Mapping> {
        if (length < 16) return Result.failure(IllegalArgumentException(Texts.get("bt.btSecurity.reponseNatPmp")))
        val b = ByteBuffer.wrap(answer, 0, length)
        val version = b.get().toInt()
        val op = b.get().toInt() and 0xFF
        val code = b.short.toInt() and 0xFFFF
        b.int // seconds since the gateway started
        if (version != 0 || (op != 129 && op != 130)) return Result.failure(IllegalArgumentException(Texts.get("bt.btSecurity.reponseNatPmp2")))
        if (code != 0) return Result.failure(IllegalStateException(Texts.get("bt.btSecurity.passerelleRefuseCode", code)))
        val internal = b.short.toInt() and 0xFFFF
        val external = b.short.toInt() and 0xFFFF
        val life = b.int
        return Result.success(Mapping(op == 129, internal, external, life))
    }

    /**
     * Asks [gateway] for a mapping, retrying as RFC 6886 says (250 ms, then twice as long), 4 tries.
     */
    fun map(gateway: String, udp: Boolean, internal: Int, external: Int, lifetime: Int, port: Int = PORT): Result<Mapping> = runCatching {
        DatagramSocket().use { s ->
            val to = InetSocketAddress(InetAddress.getByName(gateway), port)
            val req = request(udp, internal, external, lifetime)
            var wait = 250
            repeat(4) {
                s.send(DatagramPacket(req, req.size, to))
                s.soTimeout = wait
                val buf = ByteArray(32)
                val p = DatagramPacket(buf, buf.size)
                val got = runCatching { s.receive(p) }.isSuccess
                // only the gateway's answer to this very request (op 128 + 1 for UDP, + 2 for TCP)
                val fromGateway = got && (p.address == to.address && p.port == port)
                val mine = fromGateway && p.length >= 2 && (buf[1].toInt() and 0xFF) == 128 + (if (udp) 1 else 2)
                if (mine) return@runCatching parse(buf, p.length).getOrThrow()
                wait *= 2
            }
            error(Texts.get("bt.btSecurity.passerelleRepondNat", gateway))
        }
    }

    /** Seconds before renewing a mapping of [lifetime] seconds (at half of it, as RFC 6886 advises). */
    fun renewIn(lifetime: Int): Int = (lifetime / 2).coerceAtLeast(15)
}
