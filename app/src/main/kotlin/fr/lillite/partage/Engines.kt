package fr.lillite.partage

import android.content.Context
import android.os.Environment
import android.app.ActivityManager
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.core.TransferEngine
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.UnifiedSearch
import fr.lillite.partage.ed2k.Ed2kEngine
import fr.lillite.partage.ed2k.Ed2kServer
import fr.lillite.partage.search.ApiBaySource
import fr.lillite.partage.search.InternetArchiveSource
import fr.lillite.partage.search.KnabenSource
import fr.lillite.partage.search.RssSearchSource
import fr.lillite.partage.search.TorrentsCsvSource
import fr.lillite.partage.search.YtsSource
import fr.lillite.partage.search.TorznabSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** Owns every network engine. One instance for the whole process. */
class Engines(private val context: Context, val prefs: Prefs) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Downloads land in the app's folder on shared storage (visible over USB and in file managers). */
    val downloadRoot: File =
        (context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.filesDir, "telechargements")).apply { mkdirs() }

    val ed2kServers: List<Ed2kServer> by lazy { loadServers() }

    val btDownloadDir = File(downloadRoot, "BitTorrent")

    val torrent = TorrentEngine(
        dataDir = File(context.filesDir, "bittorrent"),
        downloadDir = btDownloadDir,
        settings = torrentSettings(Link.WIFI),
    )

    val ed2k = Ed2kEngine(
        dataDir = File(context.filesDir, "ed2k"),
        downloadDir = File(downloadRoot, "eMule"),
        servers = { ed2kServers },
        bundledNodes = { runCatching { context.assets.open("nodes.dat").use { it.readBytes() } }.getOrNull() },
    )

    val engines: List<TransferEngine> = listOf(torrent, ed2k)

    val transfers: StateFlow<List<TransferInfo>> =
        combine(torrent.transfers, ed2k.transfers) { a, b -> a + b }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    @Volatile var started = false
        private set

    fun start() {
        if (started) return
        started = true
        val s = prefs.settings.value
        if (s.bittorrent) torrent.start()
        if (s.ed2k) ed2k.start()
    }

    fun stop() {
        if (!started) return
        started = false
        torrent.stop()
        ed2k.stop()
    }

    @Volatile private var link = Link.WIFI

    fun applyLink(l: Link) {
        link = l
        torrent.apply(torrentSettings(l))
    }

    /** Applies settings changed by the user. */
    fun applySettings() = torrent.apply(torrentSettings(link))

    /** The user's BitTorrent settings; on first launch, the profile that suits this phone. */
    fun btSettings(): BtSettings = prefs.settings.value.bt ?: BtSettings.preset(BtProfile.recommended(totalRam())).also { bt ->
        prefs.update { it.copy(bt = bt) }
    }

    private fun totalRam(): Long = runCatching {
        ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem
    }.getOrDefault(0L)

    fun searchSources(): List<SearchSource> {
        val s = prefs.settings.value
        val list = mutableListOf<SearchSource>()
        if (s.ed2k) list += ed2k.serverSearch
        if (s.ed2k && s.kad) list += ed2k.kadSearch
        if (s.internetArchive) list += InternetArchiveSource()
        if (s.bittorrent) list += publicSources().filter { it.name !in s.disabledSources }
        if (s.bittorrent && torrent.dhtIndex.size > 0) list += fr.lillite.partage.bittorrent.DhtIndexSource(torrent.dhtIndex)
        s.indexers.filter { it.enabled }.forEach {
            list += if (it.kind == "rss") RssSearchSource(it.name, it.url) else TorznabSource(it.name, it.url, it.apiKey)
        }
        return list
    }

    fun search() = UnifiedSearch(searchSources())

    /** Public catalogues with a JSON or RSS interface, all queried at once. */
    fun publicSources(): List<SearchSource> = listOf(
        KnabenSource(), ApiBaySource(), TorrentsCsvSource(), YtsSource(), RssSearchSource.nyaa(),
    )

    /** Sends a link to the engine that understands it. */
    suspend fun download(raw: String): String {
        val link = Links.parse(raw) ?: error("Lien non reconnu")
        val engine = engines.firstOrNull { it.accepts(link) } ?: error("Aucun réseau actif pour ce lien")
        if (!started) start()
        return engine.add(link)
    }

    fun engineFor(info: TransferInfo): TransferEngine = engines.first { it.network == info.network }

    suspend fun addTorrentFile(bytes: ByteArray): String {
        if (!started) start()
        return torrent.addTorrentBytes(bytes)
    }

    /**
     * On mobile data, or when the user says the link is poor, the connection and queue
     * values come from a lighter profile; every other choice of the user is kept.
     */
    private fun torrentSettings(l: Link): BtSettings {
        val bt = btSettings()
        return when {
            prefs.settings.value.poorLink -> bt.withProfile(BtProfile.POOR_LINK)
            l == Link.MOBILE && bt.profile in setOf(BtProfile.MAX_SPEED, BtProfile.BALANCED) -> bt.withProfile(BtProfile.MOBILE_DATA)
            else -> bt
        }
    }

    private fun loadServers(): List<Ed2kServer> = runCatching {
        val text = context.assets.open("serveurs-ed2k.json").use { it.readBytes().toString(Charsets.UTF_8) }
        Json.parseToJsonElement(text).jsonObject["serveurs"]!!.jsonArray.map {
            val o = it.jsonObject
            Ed2kServer(
                name = o["nom"]!!.jsonPrimitive.content,
                host = o["hote"]!!.jsonPrimitive.content,
                port = o["port"]!!.jsonPrimitive.int,
                checked = o["verifie"]!!.jsonPrimitive.boolean,
            )
        }
    }.getOrDefault(emptyList())
}
