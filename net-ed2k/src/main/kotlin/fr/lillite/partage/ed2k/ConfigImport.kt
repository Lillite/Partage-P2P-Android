package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts

/** Settings read from eMule's preferences.ini or aMule's amule.conf (ED-65); null = not in the file. */
data class ImportedSettings(
    val nick: String? = null,
    val tcpPort: Int? = null,
    val udpPort: Int? = null,
    /** KiB/s; 0 = no limit. */
    val maxUpload: Int? = null,
    val maxDownload: Int? = null,
    /** Line capacity, KiB/s (eMule's DownloadCapacity / UploadCapacityNew, aMule's *Capacity). */
    val lineDown: Int? = null,
    val lineUp: Int? = null,
    val maxConnections: Int? = null,
    val halfOpen: Int? = null,
    val newConnectionsPer5s: Int? = null,
    val maxSourcesPerFile: Int? = null,
    /** 0 off, 1 supported, 2 requested, 3 required. */
    val obfuscation: Int? = null,
)

/** What an import did, line by line, and the settings the app may apply. */
data class ConfigImportReport(
    val lines: List<String>,
    val settings: ImportedSettings?,
    val identityChanged: Boolean,
    /** Server list addresses of addresses.dat, for the app's list of directories. */
    val listUrls: List<String> = emptyList(),
)

/** A friend of emfriends.met. */
data class ImportedFriend(val name: String, val host: String, val port: Int, val userHash: String?)

/** Readers for the configuration files of eMule and aMule. */
object ConfigImport {
    /** Files we know, by lowercase name. */
    val KNOWN = setOf(
        "server.met", "nodes.dat", "clients.met", "cryptkey.dat", "preferences.dat", "known.met",
        "ipfilter.dat", "ipfilter_static.dat", "preferences.ini", "amule.conf", "guarding.p2p",
        "staticservers.dat", "addresses.dat", "emfriends.met",
    )

    /**
     * staticservers.dat (eMule and aMule): "host:port,priority,name" per line, "#" comments.
     * Priority: 0 normal, 1 high, 2 low. The servers become the user's static servers.
     */
    fun staticServers(text: String): List<ServerEntry> = text.lineSequence().mapNotNull { raw ->
        val l = raw.trim()
        if (l.isEmpty() || l.startsWith("#") || l.startsWith("/")) return@mapNotNull null
        val parts = l.split(',', limit = 3)
        val hp = parts[0].trim()
        val host = hp.substringBeforeLast(':').trim()
        val port = hp.substringAfterLast(':', "").trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return@mapNotNull null
        if (host.isEmpty() || host.length > 253) return@mapNotNull null
        val prio = ServerPriority.ofMet(parts.getOrNull(1)?.trim()?.toLongOrNull())
        val name = parts.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() } ?: host
        ServerEntry(name.take(120), host, port, priority = prio, static = true, origin = ServerOrigin.USER)
    }.distinctBy { it.id }.toList()

    /** addresses.dat: one server list address per line (http and https only). */
    fun addresses(text: String): List<String> = text.lineSequence().map { it.trim() }
        .filter { it.startsWith("https://", true) || it.startsWith("http://", true) }
        .filter { it.length <= 500 && ' ' !in it }.distinct().toList()

    /**
     * emfriends.met (eMule): version byte (0x0E), count, then per friend the user hash (16),
     * last IP (4), last port (2), last seen (4), last chatted (4) and tags (0x01 = name).
     */
    fun friends(bytes: ByteArray): List<ImportedFriend> {
        val b = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        if (bytes.size < 5) throw TagFormatException(Texts.get("ed2k.configImport.fichierEmfriendsMet"))
        val version = b.get().toInt() and 0xFF
        if (version != 0x0E) throw TagFormatException(Texts.get("ed2k.configImport.fichierEmfriendsMet2"))
        val n = b.int.toLong() and 0xFFFFFFFFL
        val out = ArrayList<ImportedFriend>()
        try {
            for (i in 0 until minOf(n, 10_000L)) {
                val hash = ByteArray(16).also { b.get(it) }
                val ip = ByteArray(4).also { b.get(it) }
                val port = b.short.toInt() and 0xFFFF
                b.int; b.int // last seen, last chatted
                val tags = (0 until (b.int.toLong() and 0xFFFFFFFFL).coerceAtMost(100)).map { Ed2kTags.read(b) }
                val name = tags.firstOrNull { it.id == 0x01 }?.string?.trim().orEmpty()
                val host = java.net.InetAddress.getByAddress(ip).hostAddress
                val hex = hash.takeUnless { h -> h.all { it == 0.toByte() } }?.joinToString("") { "%02x".format(it) }
                if (port in 1..65535 && !ip.all { it == 0.toByte() }) out += ImportedFriend(name.ifEmpty { host }.take(50), host, port, hex)
            }
        } catch (_: java.nio.BufferUnderflowException) {
        } catch (_: TagFormatException) {
        }
        return out
    }

    /** "[section]" then "key=value" lines; keys and sections lowercase. */
    fun parseIni(text: String): Map<String, Map<String, String>> {
        val out = LinkedHashMap<String, MutableMap<String, String>>()
        var section = ""
        text.lineSequence().map { it.trim() }.forEach { l ->
            when {
                l.isEmpty() || l.startsWith(";") || l.startsWith("#") -> Unit
                l.startsWith("[") && l.endsWith("]") -> section = l.substring(1, l.length - 1).trim().lowercase()
                '=' in l -> out.getOrPut(section) { LinkedHashMap() }[l.substringBefore('=').trim().lowercase()] = l.substringAfter('=').trim()
            }
        }
        return out
    }

    /** The settings that mean the same in Partage P2P. */
    fun settings(ini: Map<String, Map<String, String>>): ImportedSettings {
        val e = ini["emule"].orEmpty()
        val o = ini["obfuscation"].orEmpty()
        fun int(k: String, m: Map<String, String> = e) = m[k]?.toIntOrNull()
        fun flag(k: String) = (int(k, o) ?: int(k))?.let { it != 0 }
        // eMule writes 65535 for "unlimited"; aMule 0
        fun rate(k: String) = int(k)?.let { if (it <= 0 || it >= 65_535) 0 else it }
        val required = flag("isclientcryptlayerrequired") ?: flag("cryptlayerrequired")
        val requested = flag("iscryptlayerrequested") ?: flag("isclientcryptlayerrequested") ?: flag("cryptlayerrequested")
        val supported = flag("isclientcryptlayersupported") ?: flag("cryptlayersupported")
        val obf = when {
            required == null && requested == null && supported == null -> null
            required == true -> 3
            requested == true -> 2
            supported == true -> 1
            else -> 0
        }
        return ImportedSettings(
            nick = e["nick"]?.takeIf { it.isNotBlank() }?.take(50),
            tcpPort = int("port")?.takeIf { it in 1..65_535 },
            udpPort = int("udpport")?.takeIf { it in 1..65_535 },
            maxUpload = rate("maxupload"),
            maxDownload = rate("maxdownload"),
            lineDown = int("downloadcapacity")?.takeIf { it in 1..65_534 },
            lineUp = (int("uploadcapacitynew") ?: int("uploadcapacity"))?.takeIf { it in 1..65_534 },
            maxConnections = int("maxconnections")?.takeIf { it > 0 },
            halfOpen = int("maxhalfconnections")?.takeIf { it > 0 },
            newConnectionsPer5s = int("maxconnectionsperfiveseconds")?.takeIf { it > 0 },
            maxSourcesPerFile = int("maxsourcesperfile")?.takeIf { it > 0 },
            obfuscation = obf,
        )
    }

    /** eMule's and aMule's preferences.dat: a version byte, then the user hash. */
    fun userHash(preferencesDat: ByteArray): String? {
        if (preferencesDat.size < 17) return null
        val h = preferencesDat.copyOfRange(1, 17)
        if (h.all { it == 0.toByte() }) return null
        return h.joinToString("") { "%02x".format(it) }
    }
}
