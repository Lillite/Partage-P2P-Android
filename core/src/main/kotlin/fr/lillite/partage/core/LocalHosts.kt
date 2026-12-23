package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * What counts as "the user's own network" for plain HTTP (a bitmagnet, Jackett or Prowlarr on a PC
 * or a NAS, which rarely has a certificate). Everything else must use HTTPS.
 */
object LocalHosts {
    private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain")
    /** eMule list sites that only serve plain HTTP (public lists, checked before use). */
    private val HTTP_LISTS = listOf("emule-security.org", "gruk.org", "nodes-dat.com")

    fun isHttpListSite(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return HTTP_LISTS.any { h == it || h.endsWith(".$it") }
    }

    private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    /** A host name or literal address that points to this device or the local network, decided without DNS. */
    fun isLocalHost(host: String): Boolean {
        val h = host.trim().trimStart('[').trimEnd(']').lowercase().trimEnd('.')
        if (h.isEmpty()) return false
        if (h == "localhost" || h.endsWith(".localhost")) return true
        if (IPV4.matches(h)) return h.split('.').all { it.toInt() <= 255 } && isLocalAddress(InetAddress.getByName(h))
        // LD-39: the short and numeric forms of inet_aton (« 127.1 », « 0x7f.1 », « 2130706433 »), which
        // OkHttp and others still connect to: judged on the address they stand for
        looseIpv4(h)?.let { return isLocalAddress(it) }
        if (':' in h) return runCatching { isLocalAddress(InetAddress.getByName(h)) }.getOrDefault(false)
        // A single word ("nas", "diskstation") only resolves on the local network.
        if ('.' !in h) return true
        return LOCAL_SUFFIXES.any { h.endsWith(it) }
    }

    /**
     * The address actually reached: loopback, private (RFC 1918, CGNAT excluded), link-local, IPv6 ULA,
     * or the « any » address (0.0.0.0 and :: reach this device).
     */
    fun isLocalAddress(a: InetAddress): Boolean = when {
        a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isAnyLocalAddress -> true
        a is Inet6Address -> (a.address[0].toInt() and 0xFE) == 0xFC
        a is Inet4Address -> a.address[0].toInt() == 0
        else -> false
    }

    /**
     * LD-39: [isLocalAddress], or a NAT64 address (64:ff9b::/96) carrying one: what code that must
     * keep off the local network refuses (plain HTTP rules keep [isLocalAddress]: such an address
     * goes through the operator's gateway).
     */
    fun reachesLocal(a: InetAddress): Boolean = isLocalAddress(a) || (a is Inet6Address && nat64Local(a.address))

    private val NAT64 = byteArrayOf(0, 0x64, 0xFF.toByte(), 0x9B.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)

    private fun nat64Local(b: ByteArray): Boolean =
        b.size == 16 && b.copyOfRange(0, 12).contentEquals(NAT64) && isLocalAddress(InetAddress.getByAddress(b.copyOfRange(12, 16)))

    private val LOOSE_PART = Regex("""^(0x[0-9a-f]+|[0-9]+)$""")

    /** An IPv4 address written the way inet_aton reads it: one to four parts, decimal, octal or hex. */
    private fun looseIpv4(h: String): InetAddress? {
        val parts = h.split('.')
        val values = parts.takeIf { it.size <= 4 && it.all(LOOSE_PART::matches) }?.map(::loosePart)
        if (values == null || values.any { it == null }) return null
        // the last part fills the bytes the others leave (« 127.1 » = 127.0.0.1)
        val head = values.dropLast(1).map { it!! }
        val restBytes = 4 - head.size
        val last = values.last()!!
        if (head.any { it > 255 } || last >= (1L shl (8 * restBytes))) return null
        val bytes = ByteArray(4)
        head.forEachIndexed { i, v -> bytes[i] = v.toByte() }
        for (i in 0 until restBytes) bytes[3 - i] = (last shr (8 * i)).toByte()
        return InetAddress.getByAddress(bytes)
    }

    private fun loosePart(p: String): Long? = when {
        p.startsWith("0x") -> p.substring(2).toLongOrNull(16)
        p.length > 1 && p.startsWith("0") -> p.toLongOrNull(8)
        else -> p.toLongOrNull()
    }

    /**
     * For code that opens connections itself (HttpURLConnection): plain HTTP only towards this
     * device or the local network, checked on the name and on every address it resolves to.
     * Call it before each hop, redirections included.
     */
    fun requireSecure(uri: java.net.URI) {
        if (!uri.scheme.equals("http", true)) return
        val host = uri.host ?: throw java.io.IOException(Texts.get("net.noHost"))
        if (isHttpListSite(host)) return
        val ok = isLocalHost(host) && runCatching { InetAddress.getAllByName(host.trim('[', ']')).all(::isLocalAddress) }.getOrDefault(false)
        if (!ok) throw PlainHttpRefused(Texts.get("net.plainHttp", host))
    }

    /** Unencrypted HTTP refused by [requireSecure]: callers test this type, never the (translated) message. */
    class PlainHttpRefused(message: String) : java.io.IOException(message)

    /**
     * An address the user may type: HTTPS anywhere, plain HTTP only on the local network and on
     * I2P (LD-41: I2P encrypts from end to end, its sites rarely have a certificate, and they are
     * reached through the I2P router only).
     */
    fun allowedUrl(url: String): Boolean {
        val m = Regex("""^(https?)://(\[[^\]]+]|[^/:?#]+)""", RegexOption.IGNORE_CASE).find(url.trim()) ?: return false
        return m.groupValues[1].equals("https", true) || isLocalHost(m.groupValues[2]) || isI2pHost(m.groupValues[2])
    }

    /** LD-41: a name only I2P can resolve (« .i2p », « .b32.i2p »); never asked of a DNS server. */
    fun isI2pHost(host: String?): Boolean {
        val h = host?.trim()?.trimEnd('.')?.lowercase() ?: return false
        return h.endsWith(".i2p") && h.length > ".i2p".length && h.removeSuffix(".i2p").none { it == '/' || it == ':' || it.isWhitespace() }
    }
}
