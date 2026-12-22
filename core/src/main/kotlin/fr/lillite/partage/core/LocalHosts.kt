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
        if (':' in h) return runCatching { isLocalAddress(InetAddress.getByName(h)) }.getOrDefault(false)
        // A single word ("nas", "diskstation") only resolves on the local network.
        if ('.' !in h) return true
        return LOCAL_SUFFIXES.any { h.endsWith(it) }
    }

    /** The address actually reached: loopback, private (RFC 1918, CGNAT excluded), link-local or IPv6 ULA. */
    fun isLocalAddress(a: InetAddress): Boolean = when {
        a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress -> true
        a is Inet6Address -> (a.address[0].toInt() and 0xFE) == 0xFC
        a is Inet4Address -> false
        else -> false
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
        if (!ok) throw java.io.IOException(Texts.get("net.plainHttp", host))
    }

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
