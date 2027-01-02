package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import java.io.File
import org.dkf.jed2k.PeerInfo
import org.dkf.jed2k.Settings
import org.dkf.jed2k.Transfer
import org.dkf.jed2k.Utils
import org.dkf.jed2k.protocol.Endpoint

/** Source settings (Réglages › eMule › Sources), applied live. */
data class SourceConfig(
    /** Sources kept per file, and for every file together (0: no limit). */
    val maxPerFile: Int = 0,
    val maxTotal: Int = 0,
    /** Lowers the per file limit so that every download gets its share of the global one. */
    val autoHardLimit: Boolean = true,
    /** Source exchange with other clients, and the most sources we give in one answer. */
    val sourceExchange: Boolean = true,
    val sxMaxAnswer: Int = 500,
    /** LAN addresses from exchanges (only useful on a home network with other clients). */
    val lanSources: Boolean = false,
    /** Dropping of useless sources: minutes without a needed part (0: never), full queue, rank. */
    val dropNoNeededMinutes: Int = 0,
    val dropFullQueue: Boolean = false,
    val dropRankAbove: Int = 0,
    /** Minutes a dropped source is not taken back. */
    val droppedMemoryMinutes: Int = 45,
    /** Source saver: sources kept between two runs, how many per file and for how long. */
    val saveSources: Boolean = true,
    val savedPerFile: Int = 500,
    val savedMaxAgeHours: Int = 168,
) {
    fun applyTo(s: Settings) {
        s.maxSourcesPerFile = if (maxPerFile <= 0) Int.MAX_VALUE else maxPerFile.coerceAtLeast(10)
        s.maxSourcesTotal = maxTotal.coerceAtLeast(0)
        s.autoHardLimit = autoHardLimit
        s.sourceExchange = sourceExchange
        s.sourceExchangeMaxAnswer = sxMaxAnswer.coerceIn(1, 500)
        s.lanSources = lanSources
        s.dropNoNeededMinutes = dropNoNeededMinutes.coerceAtLeast(0)
        s.dropFullQueue = dropFullQueue
        s.dropRankAbove = dropRankAbove.coerceAtLeast(0)
        s.droppedMemoryMinutes = droppedMemoryMinutes.coerceAtLeast(0)
    }
}

/** Where a source came from (several at once). */
enum class SourceOrigin(val flag: Int, private val labelKey: String) {
    SERVER(PeerInfo.SERVER.toInt(), "ed2k.ed2kSources.serveur"),
    KAD(PeerInfo.DHT.toInt(), "ed2k.sourceOrigin.kad.label"),
    SX(PeerInfo.SX.toInt(), "ed2k.ed2kSources.echangeSources"),
    LINK(PeerInfo.LINK.toInt(), "ed2k.sourceOrigin.link.label"),
    INCOMING(PeerInfo.INCOMING.toInt(), "ed2k.sourceOrigin.incoming.label"),
    SAVED(PeerInfo.SAVED.toInt(), "ed2k.ed2kSources.sauvegardee"),
    ;
    val label: String get() = Texts.get(labelKey)


    companion object {
        fun of(flags: Int): List<SourceOrigin> = entries.filter { flags and it.flag != 0 }
    }
}

/** One source of a download (Détails › Sources). */
data class SourceInfo(
    val address: String,
    val port: Int,
    /** The user's nickname (CT_NAME). */
    val client: String?,
    /** Software and version ("eMule v0.70b", "aMule 2.3.3"), once connected. */
    val software: String? = null,
    val userHash: String?,
    val origins: List<SourceOrigin>,
    val connected: Boolean,
    val downRate: Long,
    val downloaded: Long,
    /** Parts it has (null: unknown), out of [totalParts]. */
    val parts: Int?,
    val totalParts: Int,
    val queueRank: Int,
    val queueFull: Boolean,
    val noNeededParts: Boolean,
    val obfuscation: Boolean,
    val lowId: Boolean,
    /** Asked for another of our downloads now (A4AF). */
    val a4af: Boolean,
    /** Country code from the local GeoIP base (null: unknown or no base). */
    val country: String? = null,
    val failures: Int,
    val lastSeen: Long,
    /** It answered since eMule started (BD-13). */
    val reached: Boolean = false,
    /** ED-99: the parts it is asked for now, counted from 0. */
    val askedParts: List<Int> = emptyList(),
)

/**
 * Source saver (eMule mods' "Source Saver / Source Loader"): the sources that answered recently
 * are written next to the download's resume file and given back to it at the next start, so a
 * rare file does not wait for a server or Kad answer again. One text line per source: address,
 * port, user hash, crypt options, last seen, then (CX-24) best speed and queue place known.
 */
internal class SourceSaver(private val dir: File) {
    private fun file(id: String) = File(dir, "$id.src")

    fun save(id: String, list: List<Transfer.SourceRecord>) {
        runCatching {
            dir.mkdirs()
            if (list.isEmpty()) { file(id).delete(); return }
            val text = list.joinToString("\n", postfix = "\n") { r ->
                val ip = Utils.int2Address(r.endpoint.ip).hostAddress
                val hash = r.userHash?.joinToString("") { "%02x".format(it) } ?: "-"
                "$ip ${r.endpoint.port} $hash ${r.cryptOptions} ${r.lastSeen} ${r.knownSpeed.coerceAtLeast(0)} ${r.knownRank.coerceAtLeast(0)}"
            }
            file(id).writeTextAtomically(text, sync = false)
        }.onFailure { Journal.w("eMule", "Sauvegarde des sources impossible pour $id", it) }
    }

    fun load(id: String, maxAgeMs: Long, now: Long = System.currentTimeMillis()): List<Transfer.SourceRecord> {
        val f = file(id)
        if (!f.isFile) return emptyList()
        return f.readLines().mapNotNull { line ->
            val p = line.trim().split(' ')
            if (p.size < 5) return@mapNotNull null
            runCatching {
                val saved = p[4].toLong()
                // saved while the phone's clock was ahead: it would never expire. Not while the phone has no date yet.
                val seen = if (now >= CALENDAR && saved > now + 24 * 3_600_000L) now else saved
                if (now - seen > maxAgeMs) return@mapNotNull null
                Transfer.SourceRecord().apply {
                    endpoint = Endpoint(java.net.InetSocketAddress(java.net.InetAddress.getByName(p[0]), p[1].toInt()))
                    userHash = p[2].takeIf { it.length == 32 }?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()
                    cryptOptions = p[3].toInt()
                    lastSeen = seen
                    // CX-24: two fields added at the end (older files have five; older apps read five)
                    knownSpeed = p.getOrNull(5)?.toLongOrNull()?.coerceAtLeast(0) ?: 0
                    knownRank = p.getOrNull(6)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                }
            }.getOrNull()
        }
    }

    fun delete(id: String) { file(id).delete() }
}

/** Source exchange counters (Statistiques). */
data class SxStats(
    val requestsSent: Long,
    val answersReceived: Long,
    val sourcesReceived: Long,
    val requestsReceived: Long,
    val answersSent: Long,
    val sourcesSent: Long,
)
