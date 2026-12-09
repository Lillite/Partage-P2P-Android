package fr.lillite.partage.ed2k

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
data class ConfigImportReport(val lines: List<String>, val settings: ImportedSettings?, val identityChanged: Boolean)

/** Readers for the configuration files of eMule and aMule. */
object ConfigImport {
    /** Files we know, by lowercase name. */
    val KNOWN = setOf(
        "server.met", "nodes.dat", "clients.met", "cryptkey.dat", "preferences.dat", "known.met",
        "ipfilter.dat", "ipfilter_static.dat", "preferences.ini", "amule.conf", "guarding.p2p",
    )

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
