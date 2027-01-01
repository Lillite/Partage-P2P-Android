package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class ServerPriority(val met: Long, private val labelKey: String) {
    HIGH(1, "ed2k.serverPriority.high"), NORMAL(0, "ed2k.serverPriority.normal"), LOW(2, "ed2k.serverPriority.low");

    /** The priority in the language of the app (CF-62, lot L3). */
    val label: String get() = Texts.get(labelKey)

    companion object { fun ofMet(v: Long?) = entries.firstOrNull { it.met == v } ?: NORMAL }
}

/** Where a server entry came from: shown in the list, and used to decide what may be dropped. */
enum class ServerOrigin(private val labelKey: String) {
    BUNDLED("ed2k.serverMet.listeAppli"), DIRECTORY("ed2k.serverOrigin.directory.label"), SERVER("ed2k.serverMet.annonceServeur"),
    CLIENT("ed2k.serverMet.annonceClient"), USER("ed2k.serverMet.ajouteToi"), LINK("ed2k.serverOrigin.link.label"),
    /** A list other than the main ones (see [ServerTrust.isMainList]); appended last, the ordinal is saved. */
    SECONDARY("ed2k.serverMet.listeSecondaire"),

    /** The app's catalogue of known less safe servers ([RiskyServers], SV-8); appended last, the ordinal is saved. */
    RISKY("ed2k.serverMet.catalogueServeursMoins"),
    ;

    val label: String get() = Texts.get(labelKey)
}

/** A server with everything eMule keeps about it (server.met fields). */
data class ServerEntry(
    val name: String,
    val host: String,
    val port: Int,
    val description: String = "",
    val users: Long = 0,
    val files: Long = 0,
    val lowIdUsers: Long = 0,
    val maxUsers: Long = 0,
    val softFiles: Long = 0,
    val hardFiles: Long = 0,
    val version: String = "",
    val udpFlags: Long = 0,
    val tcpObfuscationPort: Int = 0,
    val udpObfuscationPort: Int = 0,
    val udpKey: Long = 0,
    /** Last measured round trip, ms; 0 = unknown. */
    val pingMs: Long = 0,
    /** Unix time (s) of the last answer; 0 = never. */
    val lastSeen: Long = 0,
    /** Failed attempts in a row. */
    val fails: Int = 0,
    val priority: ServerPriority = ServerPriority.NORMAL,
    /** Static (favourite) servers are never removed automatically. */
    val static: Boolean = false,
    val origin: ServerOrigin = ServerOrigin.DIRECTORY,
    /** Valid UDP status answers received, at least a minute apart (quarantine, [ServerTrust]). */
    val answers: Int = 0,
    /** The user chose to use it although the quarantine checks did not pass. */
    val forced: Boolean = false,
    /** SV-30: the user's choice for the TCP login to this server. */
    val link: ServerLinkChoice = ServerLinkChoice.AUTO,
    /**
     * The server's IPv6 beside an IPv4 [host] (eMule Qt's dual-stack entry, `ST_IPV6`), reached on
     * the same [port]; empty when unknown. An IPv6-only server has its IPv6 in [host] instead.
     */
    val ipv6: String = "",
) {
    val id: String get() = if (':' in host) "[$host]:$port" else "$host:$port"

    /** Its only address is an IPv6 (dialled last: an IPv6 session always gives a low ID). */
    val ipv6Only: Boolean get() = ':' in host
    fun toServer() = Ed2kServer(name, host, port, checked = lastSeen > 0 && fails == 0)

    val supportsObfuscation: Boolean get() = tcpObfuscationPort != 0 || udpFlags and UDP_FLAG_UDPOBFUSCATION != 0L

    companion object {
        const val UDP_FLAG_EXT_GETSOURCES = 0x01L
        const val UDP_FLAG_EXT_GETFILES = 0x02L
        const val UDP_FLAG_EXT_GETSOURCES2 = 0x20L
        const val UDP_FLAG_LARGEFILES = 0x100L
        const val UDP_FLAG_UDPOBFUSCATION = 0x200L
        const val UDP_FLAG_TCPOBFUSCATION = 0x400L
    }
}

/** server.met reading and writing (eMule and aMule format). */
object ServerMet {
    private const val HEADER = 0xE0.toByte()
    private const val HEADER_OLD = 0x0E.toByte()
    private const val HEADER_LARGE = 0x0F.toByte()

    const val ST_SERVERNAME = 0x01
    const val ST_DESCRIPTION = 0x0B
    const val ST_PING = 0x0C
    const val ST_FAIL = 0x0D
    const val ST_PREFERENCE = 0x0E
    const val ST_DYNIP = 0x85
    const val ST_MAXUSERS = 0x87
    const val ST_SOFTFILES = 0x88
    const val ST_HARDFILES = 0x89
    const val ST_LASTPING = 0x90
    const val ST_VERSION = 0x91
    const val ST_UDPFLAGS = 0x92
    const val ST_AUXPORTSLIST = 0x93
    const val ST_LOWIDUSERS = 0x94
    const val ST_UDPKEY = 0x95
    const val ST_TCPPORTOBFUSCATION = 0x97
    const val ST_UDPPORTOBFUSCATION = 0x98
    /** eMule Qt's IPv6 of the server (16 bytes; header IP 0 for an IPv6-only server). */
    const val ST_IPV6 = 0x99
    /** Partage P2P's own flag (a named tag other clients ignore): the user marked it static. */
    private const val NAME_STATIC = "pp2p_static"
    /** Partage P2P's own record of where the entry came from ([ServerOrigin] ordinal + 1). */
    private const val NAME_ORIGIN = "pp2p_origin"
    /** Partage P2P's own count of UDP answers (quarantine). */
    private const val NAME_ANSWERS = "pp2p_answers"
    /** Partage P2P's own flag: the user forced a server out of quarantine. */
    private const val NAME_FORCED = "pp2p_forced"
    /** Partage P2P's own record of the user's choice of login ([ServerLinkChoice] ordinal, SV-33). */
    private const val NAME_LINK = "pp2p_link"

    /** Reads a server.met; entries that cannot be read end the list (what came before is kept). */
    fun read(bytes: ByteArray, origin: ServerOrigin): List<ServerEntry> {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bytes.size < 5) throw TagFormatException(Texts.get("ed2k.serverMet.fichierServerMet"))
        val header = b.get()
        if (header != HEADER && header != HEADER_OLD && header != HEADER_LARGE) throw TagFormatException(Texts.get("ed2k.serverMet.fichierServerMet2"))
        val count = b.int.toLong() and 0xFFFFFFFFL
        val out = ArrayList<ServerEntry>()
        try {
            for (i in 0 until minOf(count, 100_000L)) {
                val ip = ByteArray(4).also { b.get(it) }
                var port = b.short.toInt() and 0xFFFF
                val n = b.int.toLong() and 0xFFFFFFFFL
                if (n > 1_000) throw TagFormatException(Texts.get("ed2k.knownMet.tropTags"))
                val tags = (0 until n).map { Ed2kTags.read(b) }
                fun num(id: Int) = tags.firstOrNull { it.id == id }?.long
                fun str(id: Int) = tags.firstOrNull { it.id == id }?.string?.trim()
                fun named(name: String) = tags.firstOrNull { it.name.equals(name, ignoreCase = true) }?.long
                val dyn = str(ST_DYNIP)?.takeIf { it.isNotEmpty() }
                // the first ST_IPV6 only (a second one must not overwrite it), global unicast only
                val v6 = (tags.firstOrNull { it.id == ST_IPV6 }?.value as? TagValue.Hash16)?.v
                    ?.let { runCatching { InetAddress.getByAddress(it) as? Inet6Address }.getOrNull() }
                    ?.takeIf { Ipv6Rules.isGlobalUnicast(it) }?.hostAddress?.substringBefore('%')
                val host = if (ip.all { it.toInt() == 0 }) dyn ?: v6 ?: continue else InetAddress.getByAddress(ip).hostAddress
                str(ST_AUXPORTSLIST)?.split(',')?.firstOrNull()?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 }?.let { port = it }
                if (port == 0) continue
                val version = tags.firstOrNull { it.id == ST_VERSION }?.let { t ->
                    t.string ?: t.long?.let { "${it shr 16}.${it and 0xFFFF}" }
                }.orEmpty()
                out += ServerEntry(
                    name = (str(ST_SERVERNAME)?.takeIf { it.isNotEmpty() } ?: host).take(120),
                    host = host,
                    port = port,
                    description = str(ST_DESCRIPTION).orEmpty().take(300),
                    users = named("users") ?: 0,
                    files = named("files") ?: 0,
                    lowIdUsers = num(ST_LOWIDUSERS) ?: 0,
                    maxUsers = num(ST_MAXUSERS) ?: 0,
                    softFiles = num(ST_SOFTFILES) ?: 0,
                    hardFiles = num(ST_HARDFILES) ?: 0,
                    version = version,
                    udpFlags = num(ST_UDPFLAGS) ?: 0,
                    tcpObfuscationPort = (num(ST_TCPPORTOBFUSCATION) ?: 0).toInt(),
                    udpObfuscationPort = (num(ST_UDPPORTOBFUSCATION) ?: 0).toInt(),
                    udpKey = num(ST_UDPKEY) ?: 0,
                    pingMs = num(ST_PING) ?: 0,
                    lastSeen = num(ST_LASTPING) ?: 0,
                    fails = (num(ST_FAIL) ?: 0).toInt().coerceIn(0, 1000),
                    priority = ServerPriority.ofMet(num(ST_PREFERENCE)),
                    static = (named(NAME_STATIC) ?: 0) != 0L,
                    origin = named(NAME_ORIGIN)?.let { o -> ServerOrigin.entries.getOrNull(o.toInt() - 1) } ?: origin,
                    answers = (named(NAME_ANSWERS) ?: 0).toInt().coerceIn(0, 100),
                    forced = (named(NAME_FORCED) ?: 0) != 0L,
                    link = named(NAME_LINK)?.let { ServerLinkChoice.entries.getOrNull(it.toInt()) } ?: ServerLinkChoice.AUTO,
                    // a hostname keeps resolving through DNS: the hint is for an IPv4 entry only
                    ipv6 = if (v6 != null && host != v6 && dyn == null) v6 else "",
                )
            }
        } catch (_: BufferUnderflowException) {
            // A truncated download: keep what was read.
        } catch (_: TagFormatException) {
        }
        return out.distinctBy { it.id }
    }

    fun write(list: List<ServerEntry>): ByteArray {
        val entries = list.map { s ->
            val v4 = s.host.takeIf { h -> h.isNotEmpty() && h.all { c -> c.isDigit() || c == '.' } }
                ?.let { runCatching { InetAddress.getByName(it) as? Inet4Address }.getOrNull() }
            val tags = buildList {
                add(Ed2kTag.of(ST_SERVERNAME, s.name))
                if (s.description.isNotEmpty()) add(Ed2kTag.of(ST_DESCRIPTION, s.description))
                val hostV6 = if (s.ipv6Only) runCatching { InetAddress.getByName(s.host) as? Inet6Address }.getOrNull() else null
                val sideV6 = s.ipv6.takeIf { it.isNotEmpty() && v4 != null }
                    ?.let { runCatching { InetAddress.getByName(it) as? Inet6Address }.getOrNull() }
                if (v4 == null && hostV6 == null) add(Ed2kTag.of(ST_DYNIP, s.host))
                // header IP 0 + ST_IPV6: stock eMule drops the entry instead of misdialling it
                (hostV6 ?: sideV6)?.let { add(Ed2kTag(ST_IPV6, null, TagValue.Hash16(it.address))) }
                add(Ed2kTag.of(ST_FAIL, s.fails.toLong()))
                add(Ed2kTag.of(ST_PREFERENCE, s.priority.met))
                add(Ed2kTag.named("users", s.users))
                add(Ed2kTag.named("files", s.files))
                add(Ed2kTag.of(ST_PING, s.pingMs))
                add(Ed2kTag.of(ST_LASTPING, s.lastSeen))
                add(Ed2kTag.of(ST_MAXUSERS, s.maxUsers))
                add(Ed2kTag.of(ST_SOFTFILES, s.softFiles))
                add(Ed2kTag.of(ST_HARDFILES, s.hardFiles))
                add(Ed2kTag.of(ST_UDPFLAGS, s.udpFlags))
                add(Ed2kTag.of(ST_LOWIDUSERS, s.lowIdUsers))
                if (s.version.isNotEmpty()) add(Ed2kTag.of(ST_VERSION, s.version))
                if (s.udpKey != 0L) add(Ed2kTag.of(ST_UDPKEY, s.udpKey))
                if (s.tcpObfuscationPort != 0) add(Ed2kTag(ST_TCPPORTOBFUSCATION, null, TagValue.U16(s.tcpObfuscationPort)))
                if (s.udpObfuscationPort != 0) add(Ed2kTag(ST_UDPPORTOBFUSCATION, null, TagValue.U16(s.udpObfuscationPort)))
                if (s.static) add(Ed2kTag.named(NAME_STATIC, 1))
                add(Ed2kTag.named(NAME_ORIGIN, s.origin.ordinal + 1L))
                if (s.answers > 0) add(Ed2kTag.named(NAME_ANSWERS, s.answers.toLong()))
                if (s.forced) add(Ed2kTag.named(NAME_FORCED, 1))
                if (s.link != ServerLinkChoice.AUTO) add(Ed2kTag.named(NAME_LINK, s.link.ordinal.toLong()))
            }
            Triple(v4?.address ?: ByteArray(4), s.port, tags)
        }
        val size = 5 + entries.sumOf { (_, _, tags) -> 10 + tags.sumOf { Ed2kTags.size(it) } }
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(HEADER).putInt(entries.size)
        for ((ip, port, tags) in entries) {
            b.put(ip).putShort(port.toShort()).putInt(tags.size)
            tags.forEach { Ed2kTags.write(b, it) }
        }
        return b.array()
    }
}
