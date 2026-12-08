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

    /** Starts the networks; heavy (native session, resume data), so never call it on the main thread. */
    @Synchronized fun start() {
        if (started) return
        started = true
        val s = prefs.settings.value
        if (s.bittorrent) torrent.start()
        if (s.ed2k) ed2k.start()
        applyWebUi()
    }

    private suspend fun ensureStarted() { if (!started) kotlinx.coroutines.withContext(Dispatchers.IO) { start() } }

    @Synchronized fun stop() {
        if (!started) return
        started = false
        runCatching { webUi?.close() }; webUi = null
        torrent.stop()
        ed2k.stop()
    }

    @Volatile private var link = Link.WIFI

    fun applyLink(l: Link) {
        link = l
        torrent.apply(torrentSettings(l))
    }

    /** Applies settings changed by the user. */
    fun applySettings() {
        torrent.apply(torrentSettings(link))
        applyWebUi()
    }

    @Volatile private var webUi: fr.lillite.partage.bittorrent.WebUiServer? = null
    @Volatile var webUiError: String? = null
        private set

    /** Starts, restarts or stops the web interface to match the settings. */
    @Synchronized fun applyWebUi() {
        val s = prefs.settings.value
        val want = s.webUi && started && s.webUiPassword.length >= 8
        val cur = webUi
        if (cur != null && (!want || cur.port != s.webUiPort)) { cur.close(); webUi = null }
        if (want && webUi == null) {
            webUiError = null
            webUi = runCatching { fr.lillite.partage.bittorrent.WebUiServer(torrent, s.webUiPort, s.webUiPassword) }
                .onFailure { webUiError = it.message }.getOrNull()
        }
    }

    /** Addresses where the web interface answers, for the settings screen. */
    fun webUiAddresses(): List<String> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<java.net.Inet4Address>()
            .map { "http://${it.hostAddress}:${prefs.settings.value.webUiPort}" }
    }.getOrDefault(emptyList())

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
            list += when (it.kind) {
                "rss" -> RssSearchSource(it.name, it.url)
                "page" -> fr.lillite.partage.search.MagnetPageSource(it.name, it.url, pages = if (it.url.contains("{p}")) 2 else 1)
                else -> TorznabSource(it.name, it.url, it.apiKey)
            }
        }
        return list
    }

    fun search() = UnifiedSearch(searchSources())

    /** RSS feeds and automatic download rules. */
    val rss = fr.lillite.partage.search.RssAutomation(File(context.filesDir, "rss.json"))

    /** Fetches the feeds that are due and adds what the rules select. Returns the titles added. */
    suspend fun checkRss(force: Boolean = false): List<String> {
        if (!prefs.settings.value.bittorrent) return emptyList()
        val added = mutableListOf<String>()
        for (m in rss.refresh(force = force)) {
            val link = m.link ?: continue
            val opts = fr.lillite.partage.bittorrent.AddOptions(
                savePath = m.rule.savePath.ifBlank { null }, category = m.rule.category,
                startPaused = m.rule.startPaused, tags = setOf("rss"),
            )
            runCatching {
                ensureStarted()
                if (link.startsWith("magnet:")) torrent.addMagnet(link, opts)
                else torrent.addTorrentBytesEx(kotlinx.coroutines.withContext(Dispatchers.IO) { torrent.fetchTorrent(link) }, opts)
                added += m.item.title
            }
        }
        return added
    }

    /**
     * Every public source, all queried at once: JSON APIs first, then official RSS search
     * feeds, then DHT search engines and trackers read from their result pages.
     */
    fun publicSources(): List<SearchSource> = publicList

    private val publicList: List<SearchSource> by lazy {
        listOf(KnabenSource(), ApiBaySource(), TorrentsCsvSource(), YtsSource()) +
            fr.lillite.partage.search.RssSources.all() + fr.lillite.partage.search.MagnetPageSource.all()
    }

    /** Sends a link to the engine that understands it. */
    suspend fun download(raw: String): String {
        val link = Links.parse(raw) ?: error("Lien non reconnu")
        val engine = engines.firstOrNull { it.accepts(link) } ?: error("Aucun réseau actif pour ce lien")
        ensureStarted()
        return engine.add(link)
    }

    fun engineFor(info: TransferInfo): TransferEngine = engines.first { it.network == info.network }

    suspend fun addTorrentFile(bytes: ByteArray): String {
        ensureStarted()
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
