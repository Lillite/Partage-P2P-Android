package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.readUpTo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream

/**
 * Every format a public eD2k server list comes in, recognised by its first bytes and not by
 * the address (sites rename files, redirect, or compress without saying so):
 * - server.met (eMule and aMule, headers 0x0E, 0x0F and 0xE0);
 * - the same compressed with gzip (gruk.org's server.met.gz, server-met.de);
 * - Telemacore's servers.json (figures measured every 6 h);
 * - plain text: one "ip:port" per line (servers.txt), or ed2k://|server|ip|port|/ links,
 *   as people paste them from a web page.
 */
object ServerSources {
    /** Largest list accepted once uncompressed (the biggest real lists are a few kB). */
    private const val MAX_UNPACKED = 4 shl 20

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Reads [bytes] whatever the format; throws when nothing in it is a server. */
    fun read(bytes: ByteArray, origin: ServerOrigin): List<ServerEntry> {
        val data = gunzip(bytes)
        val first = data.firstOrNull { it != ' '.code.toByte() && it != '\n'.code.toByte() && it != '\r'.code.toByte() && it != '\t'.code.toByte() && it != 0xEF.toByte() && it != 0xBB.toByte() && it != 0xBF.toByte() }
        val list = when {
            data.isEmpty() -> emptyList()
            data[0] == 0xE0.toByte() || data[0] == 0x0E.toByte() || data[0] == 0x0F.toByte() -> ServerMet.read(data, origin)
            first == '{'.code.toByte() || first == '['.code.toByte() -> readJson(data.toString(Charsets.UTF_8), origin)
            else -> readText(data.toString(Charsets.UTF_8), origin)
        }
        if (list.isEmpty()) throw TagFormatException(Texts.get("ed2k.serverSources.aucunServeurFichier"))
        return list
    }

    /** Uncompresses gzip; anything else is returned as it is. */
    fun gunzip(bytes: ByteArray): ByteArray {
        if (bytes.size < 2 || bytes[0] != 0x1F.toByte() || bytes[1] != 0x8B.toByte()) return bytes
        val out = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readUpTo(MAX_UNPACKED + 1) }
        if (out.size > MAX_UNPACKED) throw TagFormatException(Texts.get("ed2k.serverSources.listeTropGrosse"))
        return out
    }

    /**
     * Telemacore's servers.json: {"metadata":{…},"servers":[{"ip","port","name","description",
     * "version","users","files","max_users","lowid_users","soft_files","hard_files","active"}]}.
     * A bare array of the same objects is read too. Servers marked inactive are left out: the
     * list measured them dead at its last pass.
     */
    fun readJson(text: String, origin: ServerOrigin): List<ServerEntry> {
        val root = runCatching { json.parseToJsonElement(text) }.getOrElse { throw TagFormatException("JSON illisible") }
        val array = when (root) {
            is JsonArray -> root
            is JsonObject -> root["servers"] as? JsonArray ?: return emptyList()
            else -> return emptyList()
        }
        return array.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
            fun num(k: String) = (o[k] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
            if ((o["active"] as? JsonPrimitive)?.booleanOrNull == false) return@mapNotNull null
            val host = (str("ip") ?: str("host") ?: str("address"))?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val port = num("port")?.toInt()?.takeIf { it in 1..65535 } ?: return@mapNotNull null
            ServerEntry(
                name = (str("name")?.takeIf { it.isNotEmpty() } ?: host).take(120),
                host = host,
                port = port,
                description = str("description").orEmpty().take(300),
                users = num("users")?.coerceAtLeast(0) ?: 0,
                files = num("files")?.coerceAtLeast(0) ?: 0,
                lowIdUsers = num("lowid_users")?.coerceAtLeast(0) ?: 0,
                maxUsers = num("max_users")?.coerceAtLeast(0) ?: 0,
                softFiles = num("soft_files")?.coerceAtLeast(0) ?: 0,
                hardFiles = num("hard_files")?.coerceAtLeast(0) ?: 0,
                version = str("version").orEmpty().take(40),
                origin = origin,
            )
        }.distinctBy { it.id }
    }

    private val LINK = Regex("""ed2k://\|server\|([^|\s]+)\|(\d{1,5})\|/?(?:\|v6=[^|\s]+\|?/?)?""", RegexOption.IGNORE_CASE)
    private val HOST_PORT = Regex("""^\s*([A-Za-z0-9.-]+):(\d{1,5})\s*(?:[,;#\s].*)?$""")
    /** "[2001:db8::1]:4661", eMule Qt's way to write an IPv6 server with its port. */
    private val V6_PORT = Regex("""^\s*\[([0-9A-Fa-f:.]+)]:(\d{1,5})\s*(?:[,;#\s].*)?$""")

    /** ed2k://|server| links anywhere in the text, else one "host:port" per line. */
    fun readText(text: String, origin: ServerOrigin): List<ServerEntry> {
        val links = LINK.findAll(text).mapNotNull { m ->
            // bracketed IPv6 and the dual-stack v6= field are read by the link parser
            val l = Links.parseEd2k(m.value) as? ParsedLink.Ed2kServer ?: return@mapNotNull null
            entry(l.host, l.port.toString(), origin)?.copy(ipv6 = l.ipv6.orEmpty())
        }.toList()
        if (links.isNotEmpty()) return links.distinctBy { it.id }
        return text.lineSequence().take(100_000).mapNotNull { line ->
            if (line.isBlank() || line.trimStart().startsWith("#")) return@mapNotNull null
            HOST_PORT.matchEntire(line)?.let { entry(it.groupValues[1], it.groupValues[2], origin) }
                ?: V6_PORT.matchEntire(line)?.let { m -> Links.ipv6Literal(m.groupValues[1])?.let { entry(it, m.groupValues[2], origin) } }
        }.toList().distinctBy { it.id }
    }

    private fun entry(host: String, port: String, origin: ServerOrigin): ServerEntry? {
        val p = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (host.isEmpty() || host.length > 253) return null
        return ServerEntry(name = host, host = host, port = p, origin = origin)
    }
}
