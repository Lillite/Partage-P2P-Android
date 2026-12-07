package fr.lillite.partage

import android.content.Context
import android.os.Environment
import fr.lillite.partage.bittorrent.LinkProfile
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.bittorrent.TorrentOptions
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.core.TransferEngine
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.UnifiedSearch
import fr.lillite.partage.ed2k.Ed2kEngine
import fr.lillite.partage.ed2k.Ed2kServer
import fr.lillite.partage.search.InternetArchiveSource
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

    val torrent = TorrentEngine(
        dataDir = File(context.filesDir, "bittorrent"),
        downloadDir = File(downloadRoot, "BitTorrent"),
        options = torrentOptions(prefs.settings.value, LinkProfile.WIFI),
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

    fun applyLink(profile: LinkProfile) {
        torrent.apply(torrentOptions(prefs.settings.value, profile))
    }

    fun searchSources(): List<SearchSource> {
        val s = prefs.settings.value
        val list = mutableListOf<SearchSource>()
        if (s.ed2k) list += ed2k.serverSearch
        if (s.ed2k && s.kad) list += ed2k.kadSearch
        if (s.internetArchive) list += InternetArchiveSource()
        s.indexers.filter { it.enabled }.forEach { list += TorznabSource(it.name, it.url, it.apiKey) }
        return list
    }

    fun search() = UnifiedSearch(searchSources())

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

    private fun torrentOptions(s: UserSettings, profile: LinkProfile) = TorrentOptions(
        profile = if (s.poorLink) LinkProfile.POOR else profile,
        encryption = s.encryption,
        anonymousMode = s.anonymousMode,
    )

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
