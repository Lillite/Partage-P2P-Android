package fr.lillite.partage.core.trackers

import fr.lillite.partage.core.PrivateTrackers
import java.net.IDN
import java.net.URI

/** The network a tracker is reached through, which decides when it may be used. */
enum class TrackerFamily {
    /** UDP tracker on the public Internet (BEP 15). */
    UDP,
    HTTP,
    HTTPS,
    /** WebTorrent tracker over an encrypted WebSocket: only for torrents with WebTorrent on. */
    WSS,
    /** WebTorrent tracker over a plain WebSocket. */
    WS,
    /** Tracker inside I2P (.i2p), HTTP: only for torrents in I2P mode. */
    I2P_HTTP,
    /** Tracker inside I2P (.i2p), UDP (I2P datagrams). */
    I2P_UDP,
    /** Tracker inside Yggdrasil (200::/7): only when a Yggdrasil route exists on the device. */
    YGGDRASIL;

    val isI2p: Boolean get() = this == I2P_HTTP || this == I2P_UDP
    val isWebTorrent: Boolean get() = this == WSS || this == WS
}

/**
 * A tracker address in a single canonical spelling, so the same tracker found in ten lists is
 * counted once. Two spellings of one service share the same [key].
 */
data class TrackerUrl(
    /** The address handed to the BitTorrent engine. */
    val url: String,
    /** Identity of the service: UDP ignores the path, HTTP(S) and WebSocket do not. */
    val key: String,
    val scheme: String,
    val host: String,
    val port: Int,
    val path: String,
    val family: TrackerFamily,
) {
    /** True for an IPv6 literal ("[2a03:…]"), which only works on a network with IPv6. */
    val ipv6Literal: Boolean get() = host.startsWith("[")
    /** True for an IPv4 literal. */
    val ipv4Literal: Boolean get() = IPV4.matches(host)

    companion object {
        /** Longest address accepted, as the BitTorrent engine and most lists do. */
        const val MAX_LENGTH = 300

        /**
         * Names of I2P open trackers and their .b32.i2p address, from i2psnark (the I2P project's
         * BitTorrent client, SnarkManager.KNOWN_OPENTRACKERS, read on 9 Dec. 2026).
         */
        val I2P_B32: Map<String, String> = mapOf(
            "tracker.welterde.i2p" to "cfmqlafjfmgkzbt4r3jsfyhgsr5abgxryl6fnz3d3y5a365di5aa.b32.i2p",
            "opentracker.dg2.i2p" to "w7tpbzncbcocrqtwwm3nezhnnsw4ozadvi2hmvzdhrqzfxfum7wa.b32.i2p",
            "tracker.thebland.i2p" to "s5ikrdyjwbcgxmqetxb3nyheizftms7euacuub2hic7defkh3xhq.b32.i2p",
            "psi.i2p" to "avviiexdngd32ccoy4kuckvc3mkf53ycvzbz6vz75vzhv4tbpk5a.b32.i2p",
            "opentracker.psi.i2p" to "vmow3h54yljn7zvzbqepdddt5fmygijujycod2q6yznpy2rrzuwa.b32.i2p",
            "tracker.killyourtv.i2p" to "5mpvzxfbd4rtped3c7ln4ddw52e7i7t56s36ztky4ustxtxrjdpa.b32.i2p",
            "opendiftracker.i2p" to "bikpeyxci4zuyy36eau5ycw665dplun4yxamn7vmsastejdqtfoq.b32.i2p",
            "tracker.crypthost.i2p" to "ri5a27ioqd4vkik72fawbcryglkmwyy4726uu5j3eg6zqh2jswfq.b32.i2p",
            "opentracker.r4sas.i2p" to "punzipidirfqspstvzpj6gb4tkuykqp6quurj6e23bgxcxhdoe7q.b32.i2p",
            "opentracker.skank.i2p" to "by7luzwhx733fhc5ug2o75dcaunblq2ztlshzd7qvptaoa73nqua.b32.i2p",
            "opentracker.simp.i2p" to "wc4sciqgkceddn6twerzkfod6p2npm733p7z3zwsjfzhc4yulita.b32.i2p",
            "opentracker.eeptorrent.i2p" to "bjnkpy2rpwwlyjgmxeolt2cnp7h4oe437mtd54hb3pve3gmjqp5a.b32.i2p",
            "omitracker.i2p" to "a5ruhsktpdhfk5w46i6yf6oqovgdlyzty7ku6t5yrrpf4qedznjq.b32.i2p",
            "tracker.insulaocculta.i2p" to "2rv2kch37xsn2fqdz6huyevq76njop4inumscnspklh3ufo7mkwa.b32.i2p",
        )

        private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
        private val SCHEMES = setOf("udp", "http", "https", "wss", "ws")

        private fun defaultPort(scheme: String): Int = when (scheme) {
            "http", "ws" -> 80
            "https", "wss" -> 443
            else -> -1
        }

        /**
         * The canonical form of [raw], or null when it is not a usable public tracker address:
         * unknown scheme, no host, bad port, too long, a private site's tracker, or credentials in the address.
         */
        fun parse(raw: String): TrackerUrl? {
            val s = raw.trim().trimStart('﻿').substringBefore('#').trim()
            if (s.isEmpty() || s.length > MAX_LENGTH || s.any { it.isWhitespace() || it.code < 0x20 }) return null
            // A private site's tracker (known domain or personal key): never collected, never added elsewhere.
            if (PrivateTrackers.isPrivateTracker(s)) return null
            val u = runCatching { URI(s) }.getOrNull() ?: return null
            val scheme = u.scheme?.lowercase() ?: return null
            if (scheme !in SCHEMES) return null
            if (u.rawUserInfo != null) return null
            // java.net.URI leaves the host empty for internationalised names: read the authority.
            val authority = u.rawAuthority ?: return null
            if ('@' in authority) return null
            val (rawHost, rawPort) = when {
                u.host != null -> u.host to u.port
                authority.startsWith("[") -> return null
                else -> authority.substringBeforeLast(':') to (authority.substringAfterLast(':', "").toIntOrNull() ?: if (':' in authority) return null else -1)
            }
            var host = canonicalHost(rawHost) ?: return null
            val port = if (rawPort == -1) defaultPort(scheme) else rawPort
            if (port !in 1..65535) return null
            val query = u.rawQuery
            // A query on a public tracker is either a personal key (refused above) or noise.
            if (query != null && query.isNotEmpty()) return null
            var path = u.rawPath.orEmpty().replace(Regex("/{2,}"), "/").trimEnd('/')
            val i2p = host.endsWith(".i2p")
            // Known I2P names are written as their .b32.i2p address: it works without an address book.
            if (i2p) I2P_B32[host]?.let { host = it }
            val ygg = isYggdrasil(host)
            val family = when {
                i2p && scheme == "udp" -> TrackerFamily.I2P_UDP
                i2p && (scheme == "http" || scheme == "https") -> TrackerFamily.I2P_HTTP
                i2p -> return null
                ygg -> TrackerFamily.YGGDRASIL
                scheme == "udp" -> TrackerFamily.UDP
                scheme == "http" -> TrackerFamily.HTTP
                scheme == "https" -> TrackerFamily.HTTPS
                scheme == "wss" -> TrackerFamily.WSS
                else -> TrackerFamily.WS
            }
            // UDP trackers ignore the path (BEP 15); "/announce" is the spelling every list uses.
            if (scheme == "udp" && !i2p) path = "/announce"
            if (path.isEmpty()) path = if (family.isWebTorrent) "" else "/announce"
            val hostPort = "$host:$port"
            val url = "$scheme://$hostPort$path"
            // UDP trackers ignore the path; a WebTorrent tracker is one WebSocket server whatever the path.
            val key = when {
                scheme == "udp" -> "udp://$hostPort"
                family.isWebTorrent -> "$scheme://$hostPort"
                else -> url
            }
            if (url.length > MAX_LENGTH) return null
            return TrackerUrl(url, key, scheme, host, port, path, family)
        }

        /** Lower case, internationalised names in punycode, no trailing dot; IPv6 kept in brackets. */
        private fun canonicalHost(h: String): String? {
            val t = h.trim().trimEnd('.').lowercase()
            if (t.isEmpty()) return null
            if (t.startsWith("[")) {
                val inner = t.removePrefix("[").removeSuffix("]")
                val a = runCatching { java.net.InetAddress.getByName(inner) }.getOrNull() as? java.net.Inet6Address ?: return null
                return "[" + compressIpv6(a.address) + "]"
            }
            if (IPV4.matches(t)) return if (t.split('.').all { it.toInt() <= 255 }) t else null
            val ascii = runCatching { IDN.toASCII(t, IDN.ALLOW_UNASSIGNED) }.getOrNull()?.lowercase() ?: return null
            if (!ascii.contains('.') || ascii.length > 253) return null
            if (!ascii.all { it.isLetterOrDigit() || it == '-' || it == '.' || it == '_' }) return null
            return ascii
        }

        /** RFC 5952 spelling of an IPv6 address (lower case, longest zero run compressed). */
        fun compressIpv6(b: ByteArray): String {
            val words = IntArray(8) { ((b[it * 2].toInt() and 0xFF) shl 8) or (b[it * 2 + 1].toInt() and 0xFF) }
            var bestStart = -1; var bestLen = 0; var i = 0
            while (i < 8) {
                if (words[i] == 0) {
                    var j = i
                    while (j < 8 && words[j] == 0) j++
                    if (j - i > bestLen && j - i >= 2) { bestStart = i; bestLen = j - i }
                    i = j
                } else i++
            }
            val sb = StringBuilder()
            i = 0
            while (i < 8) {
                if (i == bestStart) {
                    sb.append("::"); i += bestLen; continue
                }
                if (sb.isNotEmpty() && !sb.endsWith(":")) sb.append(':')
                sb.append(Integer.toHexString(words[i]))
                i++
            }
            return sb.toString()
        }

        /** Yggdrasil addresses are 200::/7 (0x02xx and 0x03xx in the first word). */
        fun isYggdrasil(host: String): Boolean {
            if (!host.startsWith("[")) return host.endsWith(".ygg")
            val inner = host.removePrefix("[").removeSuffix("]")
            val first = inner.substringBefore(':').toIntOrNull(16) ?: return false
            return inner.contains(':') && first in 0x0200..0x03FF && inner.substringBefore(':').length >= 3
        }
    }
}
