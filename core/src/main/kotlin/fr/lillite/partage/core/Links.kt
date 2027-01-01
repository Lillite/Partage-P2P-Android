package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import java.net.URLDecoder

/** A link the user pasted or a search result carries, parsed and validated. */
sealed interface ParsedLink {
    data class Magnet(
        val infoHash: ContentId.BtInfoHash?,
        val v2Hash: String?,
        val name: String?,
        val size: Long?,
        val trackers: List<String>,
        val webSeeds: List<String>,
        val raw: String,
        /** RS-15: xt=urn:ed2k: of a multi-hash magnet, the same file proven on eMule. */
        val ed2k: ContentId.Ed2kHash? = null,
        /** RS-15: xt=urn:aich: of the magnet (the eMule AICH root, base32). */
        val aich: String? = null,
    ) : ParsedLink

    data class Ed2kFile(
        val hash: ContentId.Ed2kHash,
        val name: String,
        val size: Long,
        val sources: List<Pair<String, Int>>,
        val aichRoot: String?,
        /** p= : MD4 of every 9.28 MB part, so the download does not wait for a source's hash set. */
        val partHashes: List<String> = emptyList(),
        /** s6= (eMule Qt): IPv6 sources, the address without brackets and the port. */
        val sourcesV6: List<Pair<String, Int>> = emptyList(),
    ) : ParsedLink

    /** [ipv6]: the v6= field of a dual-stack server link (eMule Qt), reached on the same port. */
    data class Ed2kServer(val host: String, val port: Int, val ipv6: String? = null) : ParsedLink
    data class Ed2kServerList(val url: String) : ParsedLink
    /** ed2k://|nodeslist|URL|/ : a Kad nodes.dat to join Kad with. */
    data class Ed2kNodesList(val url: String) : ParsedLink
    data class TorrentUrl(val url: String) : ParsedLink
    /** ed2k://|friend|name|ip|port|/ : a friend to add (eMule). */
    data class Ed2kFriend(val name: String, val host: String, val port: Int) : ParsedLink
    /** ed2k://|search|words|/ : a search to run. */
    data class Ed2kSearch(val query: String) : ParsedLink
}

object Links {
    private val base32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun parse(input: String): ParsedLink? {
        val s = input.trim()
        return when {
            s.startsWith("magnet:?", ignoreCase = true) -> parseMagnet(s) ?: parseEd2kMagnet(s)
            s.startsWith("ed2k://", ignoreCase = true) -> parseEd2k(s)
            (s.startsWith("https://", true) || s.startsWith("http://", true)) -> ParsedLink.TorrentUrl(s)
            else -> null
        }
    }

    fun parseMagnet(s: String): ParsedLink.Magnet? {
        val params = s.substringAfter('?').split('&').mapNotNull {
            val k = it.substringBefore('=', "")
            if (k.isEmpty()) null else k.lowercase() to decode(it.substringAfter('='))
        }
        var v1: ContentId.BtInfoHash? = null
        var v2: String? = null
        for ((k, v) in params) {
            if (!k.startsWith("xt")) continue
            when {
                v.startsWith("urn:btih:", true) -> v1 = btih(v.substring(9)) ?: return null
                v.startsWith("urn:btmh:1220", true) -> {
                    val h = v.substring(13).lowercase()
                    if (Regex("[0-9a-f]{64}").matches(h)) v2 = h else return null
                }
            }
        }
        if (v1 == null && v2 == null) return null
        val xts = params.filter { it.first.startsWith("xt") }.map { it.second }
        return ParsedLink.Magnet(
            infoHash = v1,
            v2Hash = v2,
            name = params.firstOrNull { it.first == "dn" }?.second,
            size = params.firstOrNull { it.first == "xl" }?.second?.toLongOrNull()?.takeIf { it >= 0 },
            trackers = params.filter { it.first.startsWith("tr") }.map { it.second }.filter(::isTrackerUrl).distinct(),
            webSeeds = params.filter { it.first == "ws" }.map { it.second }.filter { it.startsWith("http") }.distinct(),
            raw = s,
            ed2k = ed2kOf(xts),
            aich = aichOf(xts),
        )
    }

    /** The eD2k hash among a magnet's xt values (urn:ed2k: or urn:ed2khash:), lower-case hex. */
    private fun ed2kOf(xts: List<String>): ContentId.Ed2kHash? = xts.firstNotNullOfOrNull { v ->
        when {
            v.startsWith("urn:ed2k:", true) -> v.substring(9)
            v.startsWith("urn:ed2khash:", true) -> v.substring(13)
            else -> null
        }?.lowercase()?.takeIf { ContentId.HEX32.matches(it) }
    }?.let { ContentId.Ed2kHash(it) }

    /** The AICH root among a magnet's xt values (urn:aich:), upper-case base32. */
    private fun aichOf(xts: List<String>): String? =
        xts.firstOrNull { it.startsWith("urn:aich:", true) }?.substring(9)?.uppercase()?.takeIf { Regex("[A-Z2-7]{32}").matches(it) }

    /**
     * A magnet that only names an eD2k file: xt=urn:ed2k:MD4 (or urn:ed2khash:), xl= size and
     * dn= name are all needed, as in eMule; xt=urn:aich: gives the AICH root. A magnet that
     * also carries a BitTorrent hash is read by [parseMagnet] first.
     */
    fun parseEd2kMagnet(s: String): ParsedLink.Ed2kFile? {
        val params = s.substringAfter('?').split('&').mapNotNull {
            val k = it.substringBefore('=', "")
            if (k.isEmpty()) null else k.lowercase() to decode(it.substringAfter('='))
        }
        val xts = params.filter { it.first.startsWith("xt") }.map { it.second }
        val hex = ed2kOf(xts)?.hex ?: return null
        val size = params.firstOrNull { it.first == "xl" }?.second?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val name = params.firstOrNull { it.first == "dn" }?.second?.takeIf { it.isNotBlank() } ?: return null
        val aich = aichOf(xts)
        return ParsedLink.Ed2kFile(ContentId.Ed2kHash(hex), safeName(name), size, emptyList(), aich)
    }

    /** Accepts 40 hex or 32 base32 characters; returns the canonical hex form. */
    fun btih(value: String): ContentId.BtInfoHash? {
        val v = value.trim()
        if (v.length == 40 && v.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return ContentId.BtInfoHash(v.lowercase())
        if (v.length == 32) {
            val up = v.uppercase()
            if (up.length != 32 || !up.all { it in base32 }) return null
            var buffer = 0L
            var bits = 0
            val out = StringBuilder()
            for (c in up) {
                buffer = (buffer shl 5) or base32.indexOf(c).toLong()
                bits += 5
                while (bits >= 8) {
                    bits -= 8
                    out.append("%02x".format(((buffer shr bits) and 0xff).toInt()))
                }
            }
            return ContentId.BtInfoHash(out.toString())
        }
        return null
    }

    fun parseEd2k(s: String): ParsedLink? {
        val parts = s.removePrefix("ed2k://").removePrefix("ED2K://").trim('/').split('|').let {
            if (it.firstOrNull() == "") it.drop(1) else it
        }
        return when (parts.firstOrNull()?.lowercase()) {
            "file" -> {
                if (parts.size < 4) return null
                val name = decode(parts[1]).takeIf { it.isNotBlank() } ?: return null
                val size = parts[2].toLongOrNull()?.takeIf { it > 0 } ?: return null
                val hex = parts[3].lowercase()
                if (!ContentId.HEX32.matches(hex)) return null
                val rest = parts.drop(4)
                val sources = rest.filter { it.startsWith("sources,", true) }
                    .flatMap { it.substringAfter(',').split(',') }
                    .mapNotNull { sourceOf(it) }
                val sourcesV6 = rest.filter { it.startsWith("s6=", true) }
                    .flatMap { it.substring(3).split(',') }
                    .mapNotNull { ipv6SourceOf(it) }
                    .distinct()
                    .take(MAX_LINK_SOURCES)
                val aich = rest.firstOrNull { it.startsWith("h=", true) }?.substring(2)
                    ?.uppercase()?.takeIf { Regex("[A-Z2-7]{32}").matches(it) }
                val partHashes = rest.firstOrNull { it.startsWith("p=", true) }?.substring(2)
                    ?.split(':')?.map { it.lowercase() }?.takeIf { l -> l.isNotEmpty() && l.all { ContentId.HEX32.matches(it) } }
                    .orEmpty()
                ParsedLink.Ed2kFile(ContentId.Ed2kHash(hex), safeName(name), size, sources, aich, partHashes, sourcesV6)
            }
            "server" -> {
                if (parts.size < 3) return null
                val port = parts[2].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                val host = serverHost(parts[1]) ?: return null
                // v6= after the closing « / » (the first one; a bad one drops only the hint)
                val v6 = if (':' in host) null else parts.drop(3).firstOrNull { it.startsWith("v6=", true) }
                    ?.substring(3)?.let { v6Hint(it, port) }
                ParsedLink.Ed2kServer(host, port, v6)
            }
            "serverlist" -> parts.getOrNull(1)?.let { decode(it) }?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?.let { ParsedLink.Ed2kServerList(it) }
            "nodeslist" -> parts.getOrNull(1)?.let { decode(it) }?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?.let { ParsedLink.Ed2kNodesList(it) }
            "friend" -> {
                if (parts.size < 4) return null
                val port = parts[3].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                val host = parts[2].takeIf { it.isNotBlank() } ?: return null
                ParsedLink.Ed2kFriend(decode(parts[1]).take(100), host, port)
            }
            "search" -> parts.getOrNull(1)?.let { decode(it).trim() }?.takeIf { it.isNotEmpty() }?.let { ParsedLink.Ed2kSearch(it.take(200)) }
            else -> null
        }
    }

    fun ed2kLink(name: String, size: Long, hash: String): String =
        "ed2k://|file|${name.replace("|", "_")}|$size|${hash.lowercase()}|/"

    /**
     * eMule's full link: part hashes (p=), AICH root (h=) and sources ("ip:port", our own when
     * we share the file), each only when given.
     */
    fun ed2kLink(
        name: String, size: Long, hash: String, aich: String?, parts: List<String>, sources: List<String>,
        /** IPv6 sources, "[address]:port": s6= after the « / » and before « sources, » (stock eMule never reads it). */
        sourcesV6: List<String> = emptyList(),
    ): String = buildString {
        append("ed2k://|file|").append(java.net.URLEncoder.encode(name.replace("|", "_"), "UTF-8").replace("+", "%20"))
        append('|').append(size).append('|').append(hash.lowercase()).append('|')
        if (parts.size > 1) append("p=").append(parts.joinToString(":") { it.uppercase() }).append('|')
        if (!aich.isNullOrBlank()) append("h=").append(aich.uppercase()).append('|')
        append('/')
        if (sourcesV6.isNotEmpty()) append("|s6=").append(sourcesV6.joinToString(","))
        if (sources.isNotEmpty()) append("|sources,").append(sources.joinToString(","))
        if (sources.isNotEmpty() || sourcesV6.isNotEmpty()) append("|/")
    }

    fun friendLink(name: String, host: String, port: Int): String =
        "ed2k://|friend|" + java.net.URLEncoder.encode(name.replace("|", "_"), "UTF-8").replace("+", "%20") + "|$host|$port|/"

    fun searchLink(query: String): String =
        "ed2k://|search|" + java.net.URLEncoder.encode(query.replace("|", " "), "UTF-8").replace("+", "%20") + "|/"

    /** How a copied link is written (ED-64): plain, an HTML anchor, or a forum BBCode tag. */
    enum class LinkStyle(private val labelKey: String) { PLAIN("link.style.plain"), HTML("link.style.html"), BBCODE("link.style.bbcode"),
        ;

        /** In the user's language (CF-62). */
        val label: String get() = Texts.get(labelKey)
    }

    /** [link] in [style], with [name] and [size] as the text of HTML and BBCode. */
    fun styled(link: String, name: String, size: Long, style: LinkStyle): String {
        val text = "$name (${Format.size(size)})"
        return when (style) {
            LinkStyle.PLAIN -> link
            LinkStyle.HTML -> "<a href=\"" + link.replace("\"", "%22") + "\">" + text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") + "</a>"
            LinkStyle.BBCODE -> "[url=" + link.replace("]", "%5D") + "]" + text.replace("[", "(").replace("]", ")") + "[/url]"
        }
    }

    /** A file name that cannot escape its download folder. */
    fun safeName(name: String): String {
        val base = name.replace('\\', '/').substringAfterLast('/').replace(Regex("[\\u0000-\\u001f]"), "")
        return when (base) {
            "", ".", ".." -> "fichier"
            else -> base.take(240)
        }
    }

    private fun isTrackerUrl(u: String) =
        u.startsWith("udp://") || u.startsWith("http://") || u.startsWith("https://") || u.startsWith("wss://")

    /**
     * One source of a "sources," list: "host:port", or eMule's longer "ip:port:crypt:userhash"
     * (obfuscation flags and user hash, kept by eMule for encrypted links): host and port only.
     */
    private fun sourceOf(s: String): Pair<String, Int>? {
        val p = s.trim().split(':')
        if (p.size < 2) return null
        val port = p[1].toIntOrNull() ?: return null
        return if (p[0].isNotEmpty() && port in 1..65535) p[0] to port else null
    }

    /** IPv6 sources taken from one link (eMule Qt caps a link at 64). */
    const val MAX_LINK_SOURCES = 64

    private val V6_LITERAL = Regex("^[0-9A-Fa-f:.]+$")

    /** An IPv6 literal, never a host name (no DNS here); null otherwise. */
    fun ipv6Literal(s: String): String? {
        val t = s.trim()
        if (t.count { it == ':' } < 2 || !V6_LITERAL.matches(t)) return null
        return runCatching { java.net.InetAddress.getByName(t) as? java.net.Inet6Address }.getOrNull()
            ?.hostAddress?.substringBefore('%')
    }

    /**
     * One entry of s6=: "[v6]:port", "[v6]" (port 4662) or a bare literal, taken whole (never
     * split at its last colon: 2001:db8::1:4662 is an address). Anything else is skipped.
     */
    private fun ipv6SourceOf(s: String): Pair<String, Int>? {
        val t = s.trim()
        if (t.startsWith("[")) {
            val end = t.indexOf(']').takeIf { it > 1 } ?: return null
            val a = ipv6Literal(t.substring(1, end)) ?: return null
            val tail = t.substring(end + 1)
            val port = when {
                tail.isEmpty() -> 4662
                tail.startsWith(":") -> tail.substring(1).toIntOrNull() ?: return null
                else -> return null
            }
            return if (port in 1..65535) a to port else null
        }
        return ipv6Literal(t)?.let { it to 4662 }
    }

    /** A server address: bracketed or bare IPv6 (stored bare), else a name or IPv4 without colon. */
    private fun serverHost(s: String): String? {
        val t = s.trim()
        if (t.isEmpty()) return null
        if (t.startsWith("[") && t.endsWith("]")) return ipv6Literal(t.substring(1, t.length - 1))
        if (':' in t) return ipv6Literal(t) // « host:1234 » pasted in the address field: refused
        return t
    }

    /** v6= of a server link: "[v6]", "[v6]:port" (only the link's port) or a bare literal. */
    private fun v6Hint(s: String, port: Int): String? {
        val t = s.trim()
        if (t.startsWith("[")) {
            val end = t.indexOf(']').takeIf { it > 1 } ?: return null
            val tail = t.substring(end + 1)
            if (tail.isNotEmpty() && tail != ":$port") return null
            return ipv6Literal(t.substring(1, end))
        }
        return ipv6Literal(t)
    }

    // decode(String, String) and not decode(String, Charset): the Charset overload exists on
    // Android only from 13 (API 33); before, every ed2k link crashed (found by the emulator tests).
    private fun decode(s: String): String = try {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (_: IllegalArgumentException) {
        s
    }
}
