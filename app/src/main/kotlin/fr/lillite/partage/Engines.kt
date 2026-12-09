package fr.lillite.partage

import android.content.Context
import android.os.Environment
import android.app.ActivityManager
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.core.TransferEngine
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.UnifiedSearch
import fr.lillite.partage.ed2k.Ed2kEngine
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.io.File

/** Owns every network engine. One instance for the whole process. */
class Engines(private val context: Context, val prefs: Prefs) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Downloads land in the app's folder on shared storage (visible over USB and in file managers). */
    val downloadRoot: File =
        (context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.filesDir, "telechargements")).apply { mkdirs() }

    /** The eMule server list, kept in server.met; the app's own list fills it on first start. */
    val ed2kServers = fr.lillite.partage.ed2k.ServerList(File(context.filesDir, "ed2k/server.met"), ::bundledServers)
        .also { l -> scope.launch(Dispatchers.IO) { l.ensureLoaded() } }

    val btDownloadDir = File(downloadRoot, "BitTorrent")

    val torrent = TorrentEngine(
        dataDir = File(context.filesDir, "bittorrent"),
        downloadDir = btDownloadDir,
        settings = torrentSettings(Link.WIFI),
    )

    val ed2k = Ed2kEngine(
        dataDir = File(context.filesDir, "ed2k"),
        downloadDir = File(downloadRoot, "eMule"),
        serverList = ed2kServers,
        serverPolicy = ::serverPolicy,
        bundledNodes = { runCatching { context.assets.open("nodes.dat").use { it.readBytes() } }.getOrNull() },
        gateway = ::gateway,
        localNetworkAllowed = { LocalNetwork.granted(context) },
        extraShares = { prefs.settings.value.emule.let { e -> safShares.list(e.shareFolders, e.shareSubfolders, shareExclude()) } },
        shareExclude = ::shareExclude,
        hashAllowed = { !prefs.settings.value.emule.hashOnlyCharging || charging() },
        uploadConfig = ::uploadConfig,
        maxOffered = { prefs.settings.value.emule.maxOffered },
        security = ::securityConfig,
        bindAddress = ::vpnAddress,
        kadConfig = ::kadConfig,
        sourceConfig = ::sourceConfig,
        downloadConfig = ::downloadConfig,
        rateConfig = ::rateConfig,
        linksConfig = {
            prefs.settings.value.emule.let { e ->
                fr.lillite.partage.ed2k.LinksConfig(
                    ipv6 = e.linkIpv6, natTraversal = e.linkNatTraversal, natPort = e.linkNatPort,
                    stunServers = e.stunServers.ifEmpty { fr.lillite.partage.ed2k.NatTraversal.DEFAULT_STUN },
                )
            }
        },
        latencyProbe = ::pingLatency,
        deviceTxBytes = { android.net.TrafficStats.getTotalTxBytes().takeIf { it >= 0 } },
        onFinished = { file, cat ->
            scope.launch(Dispatchers.IO) { FinishedFiles.onFinished(context, file, prefs.settings.value.emule.finishedFolder, cat?.folder) }
        },
    )

    private fun sourceConfig(): fr.lillite.partage.ed2k.SourceConfig = prefs.settings.value.emule.let { e ->
        fr.lillite.partage.ed2k.SourceConfig(
            maxPerFile = e.maxSourcesPerFile, maxTotal = e.maxSourcesTotal, autoHardLimit = e.autoHardLimit,
            sourceExchange = e.sourceExchange, lanSources = e.lanSources,
            dropNoNeededMinutes = e.dropNoNeededMinutes, dropFullQueue = e.dropFullQueue, dropRankAbove = e.dropRankAbove,
            saveSources = e.saveSources, savedPerFile = e.savedSourcesPerFile,
        )
    }

    private fun rateConfig(): fr.lillite.partage.ed2k.RateConfig = prefs.settings.value.emule.let { e ->
        val mobile = link == Link.MOBILE
        fr.lillite.partage.ed2k.RateConfig(
            downLimit = (if (mobile) e.downloadLimitMobile else e.downloadLimitWifi).coerceAtLeast(0) * 1024L,
            crossLimits = e.crossLimits,
            schedule = e.schedule.mapNotNull { fr.lillite.partage.ed2k.Schedule.decode(it) },
            speedSense = fr.lillite.partage.ed2k.SpeedSenseMode.entries.getOrElse(e.speedSense) { fr.lillite.partage.ed2k.SpeedSenseMode.OFF },
            pingTolerance = e.pingTolerance.coerceIn(10, 2_000),
        )
    }

    /** Round trip to the USS host: ICMP echo when Android allows it, else a TCP connection. */
    private fun pingLatency(): Long? {
        val host = prefs.settings.value.emule.pingHost.ifBlank { "1.1.1.1" }
        return runCatching {
            val a = java.net.InetAddress.getByName(host)
            val t0 = System.nanoTime()
            if (a.isReachable(2_000)) (System.nanoTime() - t0) / 1_000_000 else null
        }.getOrNull()
    }

    private fun downloadConfig(): fr.lillite.partage.ed2k.DownloadConfig = prefs.settings.value.emule.let { e ->
        fr.lillite.partage.ed2k.DownloadConfig(
            maxActive = e.maxActiveDownloads, addPaused = e.addPaused, startNextInCategory = e.startNextInCategory,
            autoPriority = e.autoPriority, firstLastFirst = e.firstLastFirst,
            a4af = fr.lillite.partage.ed2k.A4afMode.entries.getOrElse(e.a4afMode) { fr.lillite.partage.ed2k.A4afMode.AUTO },
        )
    }

    private fun kadConfig(): fr.lillite.partage.ed2k.KadConfig = prefs.settings.value.emule.let { e ->
        fr.lillite.partage.ed2k.KadConfig(
            publish = e.kadPublish, serveBuddy = e.kadServeBuddy, maxResults = e.kadMaxResults,
            parallelSearches = e.kadParallel, perSubnet = e.kadPerSubnet, nodesUrls = e.kadNodesUrls,
        )
    }

    private fun securityConfig(): fr.lillite.partage.ed2k.SecurityConfig = prefs.settings.value.emule.let { e ->
        fr.lillite.partage.ed2k.SecurityConfig(
            ipFilter = e.ipFilter, ipFilterLevel = e.ipFilterLevel, filterServers = e.filterServers,
            secureIdent = e.secureIdent, obfuscation = e.obfuscation, aich = e.aich, corruptBanHours = e.corruptBanHours,
            antiLeech = fr.lillite.partage.ed2k.AntiLeechConfig(
                enabled = e.antiLeech, banHours = e.antiLeechHours.coerceIn(1, 168), extraNames = e.antiLeechNames,
                creditThieves = e.antiLeechCreditThieves, aggressive = e.antiLeechAggressive,
            ),
            community = fr.lillite.partage.ed2k.CommunityConfig(
                showShared = e.showShared.coerceIn(0, 2), messages = e.messages, spamFilter = e.spamFilter,
                spamWords = e.spamWords, friendsOnly = e.messagesFriendsOnly,
            ),
        )
    }

    /**
     * Address of the VPN when eMule must go through it; null when it need not, or when no VPN
     * is up (eMule then stays off: see [ed2kAllowed]).
     */
    fun vpnAddress(): java.net.InetAddress? {
        val e = prefs.settings.value.emule
        if (!e.vpnOnly) return null
        return runCatching {
            if (e.vpnInterface.isNotBlank()) {
                java.net.NetworkInterface.getByName(e.vpnInterface.trim())?.takeIf { it.isUp }
                    ?.inetAddresses?.toList()?.firstOrNull { it is java.net.Inet4Address }
            } else {
                val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
                @Suppress("DEPRECATION")
                cm.allNetworks.asSequence()
                    .filter { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true }
                    .mapNotNull { cm.getLinkProperties(it) }
                    .flatMap { it.linkAddresses.asSequence() }
                    .map { it.address }
                    .firstOrNull { it is java.net.Inet4Address }
            }
        }.getOrNull()
    }

    private var vpnWatched = false

    /** True while any VPN carries the traffic. */
    fun vpnUp(): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
    }.getOrDefault(false)

    // ---- VPN assistant: port forwarding (step 9) ----
    val vpnForward = fr.lillite.partage.ed2k.VpnForward()
    private val defaultEd2kPorts = ed2k.currentOptions.let { it.tcpPort to it.kadPort }
    private var vpnForwardJob: kotlinx.coroutines.Job? = null

    private fun vpnForwardConfig(): fr.lillite.partage.ed2k.VpnForwardConfig = prefs.settings.value.emule.let { e ->
        fr.lillite.partage.ed2k.VpnForwardConfig(
            mode = fr.lillite.partage.ed2k.VpnForwardMode.entries.getOrElse(e.vpnForward) { fr.lillite.partage.ed2k.VpnForwardMode.NONE },
            gateway = e.vpnGateway, fixedTcp = e.vpnFixedTcp, fixedUdp = e.vpnFixedUdp,
        )
    }

    /**
     * Every 45 s (Proton's lease is 60 s): asks the VPN for its forwarded port and moves eMule
     * there; without a VPN (or the assistant off) eMule goes back to its usual ports.
     */
    fun startVpnForward() {
        if (vpnForwardJob?.isActive == true) return
        vpnForwardJob = scope.launch(Dispatchers.IO) {
            while (true) {
                runCatching {
                    val c = vpnForwardConfig()
                    val ports = if (c.mode != fr.lillite.partage.ed2k.VpnForwardMode.NONE && vpnUp()) vpnForward.step(c, gateway()) else null
                    val (tcp, udp) = ports ?: defaultEd2kPorts
                    if (ports != null || c.mode == fr.lillite.partage.ed2k.VpnForwardMode.NONE || !vpnUp()) ed2k.restartOnPorts(tcp, udp)
                }.onFailure { Journal.w("Réseaux", "Redirection de port du VPN : ${it.message}") }
                kotlinx.coroutines.delay(fr.lillite.partage.ed2k.VpnForward.RENEW_MS)
            }
        }
    }

    /** Follows the VPN: eMule tied to it starts, stops or moves to its new address with it. */
    private fun watchVpn() {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val req = android.net.NetworkRequest.Builder()
            .addTransportType(android.net.NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(req, object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) = vpnChanged("VPN disponible")
                override fun onLinkPropertiesChanged(network: android.net.Network, lp: android.net.LinkProperties) = vpnChanged("VPN modifié")
                override fun onLost(network: android.net.Network) = vpnChanged("VPN perdu")
            })
        }.onFailure { Journal.w("Réseaux", "Suivi du VPN impossible : ${it.message}") }
    }

    private fun vpnChanged(why: String) {
        if (!prefs.settings.value.emule.vpnOnly) return
        Journal.i("Réseaux", "$why : eMule suit le VPN")
        applyEd2kLink()
    }

    /**
     * Router of the active network, from Android's routing table (apps cannot read
     * /proc/net/route). Through a VPN this is the VPN's gateway, which is where
     * providers with port forwarding (NAT-PMP) answer.
     */
    private fun gateway(): java.net.InetAddress? = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
        lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet4Address && !it.gateway!!.isAnyLocalAddress }?.gateway
    }.getOrNull()

    val engines: List<TransferEngine> = listOf(torrent, ed2k)

    val transfers: StateFlow<List<TransferInfo>> =
        combine(torrent.transfers, ed2k.transfers) { a, b -> a + b }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    @Volatile var started = false
        private set

    /** Called with a network's name and the error when it cannot start (written as a crash report). */
    @Volatile var onStartFailure: (String, Throwable) -> Unit = { _, _ -> }

    /** Why a network did not start, by network; shown on the Networks screen instead of "stopped". */
    private val startErrors = kotlinx.coroutines.flow.MutableStateFlow<Map<fr.lillite.partage.core.NetworkId, String>>(emptyMap())

    /** The thread running [start] right now, so a start that never ends can be reported with its stack. */
    @Volatile var startingThread: Thread? = null
        private set
    @Volatile var startingSince = 0L
        private set

    /**
     * Starts the networks; heavy (native session, resume data), so never call it on the main
     * thread. Each network starts on its own: one that fails is reported and retried later,
     * and never keeps the other from starting.
     */
    @Synchronized fun start() {
        if (started) return
        startingThread = Thread.currentThread(); startingSince = System.currentTimeMillis()
        try {
            val s = prefs.settings.value
            Journal.i("Réseaux", "Démarrage · BitTorrent ${s.bittorrent} · eD2k ${s.ed2k} · Kad ${s.kad} · lien $link")
            if (s.bittorrent) startOne(fr.lillite.partage.core.NetworkId.BITTORRENT, "BitTorrent") { torrent.start() }
            applyServerRules()
            if (ed2kAllowed()) {
                startOne(fr.lillite.partage.core.NetworkId.ED2K, "eMule") { ed2k.start() }
                updateServerList()
                updateIpFilterIfDue()
                updateGeoIpIfDue()
            } else if (s.ed2k) {
                if (s.emule.vpnOnly && vpnAddress() == null) startErrors.value = startErrors.value + (fr.lillite.partage.core.NetworkId.ED2K to "En attente du VPN (eMule est lié au VPN)")
                Journal.i("Réseaux", if (s.emule.vpnOnly && vpnAddress() == null) "eMule non démarré : il est lié au VPN et aucun VPN n'est actif"
                    else "eMule non démarré : données mobiles (Réglages › eMule pour l'autoriser)")
            }
            if (!vpnWatched) {
                vpnWatched = true
                watchVpn()
                startVpnForward()
                // The weekly IP filter update, checked every 6 hours while the app runs.
                scope.launch { while (true) { kotlinx.coroutines.delay(6 * 3_600_000L); if (ed2k.status.value.running) { updateIpFilterIfDue(); updateGeoIpIfDue() } } }
            }
            started = true
            Journal.i("Réseaux", "Démarrage terminé en ${System.currentTimeMillis() - startingSince} ms")
            runCatching { applyWebUi() }.onFailure { Journal.e("Réseaux", "Interface web", it) }
        } finally {
            startingThread = null
        }
    }

    private fun startOne(id: fr.lillite.partage.core.NetworkId, name: String, block: () -> Unit) {
        try {
            block()
            startErrors.value = startErrors.value - id
        } catch (e: Throwable) {
            if (e is VirtualMachineError && e !is OutOfMemoryError) throw e
            startErrors.value = startErrors.value + (id to (e.message ?: e.javaClass.simpleName))
            Journal.e("Réseaux", "$name n'a pas pu démarrer", e)
            runCatching { onStartFailure(name, e) }
        }
    }

    /** Retries the networks that failed to start (called every minute by the service). */
    @Synchronized fun retryFailed() {
        if (!started) return
        val failed = startErrors.value.keys
        if (fr.lillite.partage.core.NetworkId.BITTORRENT in failed) startOne(fr.lillite.partage.core.NetworkId.BITTORRENT, "BitTorrent") { torrent.start() }
        if (fr.lillite.partage.core.NetworkId.ED2K in failed && ed2kAllowed()) startOne(fr.lillite.partage.core.NetworkId.ED2K, "eMule") { ed2k.start() }
    }

    private fun withStartError(id: fr.lillite.partage.core.NetworkId, name: String, enabled: () -> Boolean, st: fr.lillite.partage.core.EngineStatus, errs: Map<fr.lillite.partage.core.NetworkId, String>) = when {
        errs[id]?.startsWith("En attente du VPN") == true && !st.running -> fr.lillite.partage.core.EngineStatus(false, "$name : ${errs[id]}",
            listOf("Réglages › eMule › VPN pour le délier"))
        errs[id] != null && !st.running -> fr.lillite.partage.core.EngineStatus(false, "$name n'a pas pu démarrer (nouvel essai chaque minute)",
            listOf(errs[id]!!, "Rapport détaillé : Réglages › Rapports de plantage"))
        !st.running && !enabled() -> fr.lillite.partage.core.EngineStatus(false, "$name est désactivé dans la section Réseaux ci-dessous")
        !st.running && started -> st
        !st.running -> fr.lillite.partage.core.EngineStatus(false, "$name : démarrage en cours…")
        else -> st
    }

    /** Engine states for the screens, with the reason when a network could not start. */
    val torrentStatus: StateFlow<fr.lillite.partage.core.EngineStatus> =
        combine(torrent.status, startErrors) { st, e -> withStartError(fr.lillite.partage.core.NetworkId.BITTORRENT, "BitTorrent", { prefs.settings.value.bittorrent }, st, e) }
            .stateIn(scope, SharingStarted.Eagerly, torrent.status.value)
    val ed2kStatus: StateFlow<fr.lillite.partage.core.EngineStatus> =
        combine(ed2k.status, startErrors) { st, e -> withStartError(fr.lillite.partage.core.NetworkId.ED2K, "eMule", { prefs.settings.value.ed2k }, st, e) }
            .stateIn(scope, SharingStarted.Eagerly, ed2k.status.value)

    private suspend fun ensureStarted() { if (!started) kotlinx.coroutines.withContext(Dispatchers.IO) { start() } }

    @Synchronized fun stop() {
        if (!started) return
        Journal.i("Réseaux", "Arrêt de tous les réseaux")
        started = false
        runCatching { webUi?.close() }; webUi = null
        runCatching { torrent.stop() }
        runCatching { ed2k.stop() }
    }

    @Volatile private var link = Link.WIFI

    fun applyLink(l: Link) {
        if (l != link) Journal.i("Réseaux", "Connexion : $link → $l")
        link = l
        torrent.apply(torrentSettings(l))
        applyEd2kLink()
    }

    /** Starts or stops eMule when the phone moves between Wi-Fi and mobile data. */
    private fun applyEd2kLink() {
        if (!started) return
        val run = ed2kAllowed()
        val running = ed2k.status.value.running
        // Tied to the VPN and its address changed: start again on the new one.
        val moved = running && run && ed2k.boundTo != vpnAddress()?.hostAddress
        if (moved) {
            scope.launch(Dispatchers.IO) {
                synchronized(this@Engines) {
                    if (!started) return@synchronized
                    Journal.i("Réseaux", "eMule redémarré sur la nouvelle adresse du VPN")
                    runCatching { ed2k.stop() }
                    startOne(fr.lillite.partage.core.NetworkId.ED2K, "eMule") { ed2k.start() }
                    Unit
                }
            }
            return
        }
        if (run == running) return
        scope.launch(Dispatchers.IO) {
            synchronized(this@Engines) {
                if (!started) return@synchronized
                if (run) {
                    Journal.i("Réseaux", "eMule redémarré (connexion autorisée)")
                    startOne(fr.lillite.partage.core.NetworkId.ED2K, "eMule") { ed2k.start() }
                } else {
                    val noVpn = prefs.settings.value.emule.vpnOnly && vpnAddress() == null
                    Journal.i("Réseaux", if (noVpn) "eMule arrêté : pas de VPN" else "eMule arrêté : données mobiles")
                    if (noVpn) startErrors.value = startErrors.value + (fr.lillite.partage.core.NetworkId.ED2K to "En attente du VPN (eMule est lié au VPN)")
                    runCatching { ed2k.stop() }
                }
                Unit
            }
        }
    }

    /** Applies settings changed by the user. */
    fun applySettings() {
        torrent.apply(torrentSettings(link))
        applyServerRules()
        applyEd2kLink()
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
                .onFailure { webUiError = it.message; Journal.e("Interface web", "Démarrage impossible sur le port ${s.webUiPort}", it) }.getOrNull()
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

    /**
     * Sources for one search. [emule] and [bittorrent] are the network selector; [mode] picks the
     * eMule search ("all", "server", "global", "kad"). A hash or ed2k link asks Kad for that file
     * only; a related search (related::md4) goes to the servers only.
     */
    fun searchSources(
        query: fr.lillite.partage.core.SearchQuery? = null,
        emule: Boolean = prefs.settings.value.searchEmule,
        bittorrent: Boolean = prefs.settings.value.searchBittorrent,
        mode: String = prefs.settings.value.emuleSearchMode,
    ): List<SearchSource> {
        val s = prefs.settings.value
        val text = query?.text.orEmpty()
        if (query != null && Ed2kEngine.hashTarget(text) != null) return if (s.ed2k && s.kad) listOf(ed2k.hashSearch) else emptyList()
        if (query != null && Ed2kEngine.isRelated(text)) {
            return if (!s.ed2k) emptyList() else listOfNotNull(ed2k.serverSearch, ed2k.globalSearch.takeIf { s.emule.globalSearch || mode == "global" })
        }
        val list = mutableListOf<SearchSource>()
        if (emule && s.ed2k) {
            if (mode == "all" || mode == "server") list += ed2k.serverSearch
            if ((mode == "all" && s.emule.globalSearch) || mode == "global") list += ed2k.globalSearch
            if ((mode == "all" || mode == "kad") && s.kad) list += ed2k.kadSearch
        }
        if (bittorrent) {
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
        }
        return list
    }

    /** Shared, downloading, downloaded or fake (eMule), and torrents we already have. */
    val searchInspector = fr.lillite.partage.core.HitInspector { links ->
        val e = runCatching { ed2k.searchInspector.inspect(links) }.getOrDefault(fr.lillite.partage.core.HitCheck())
        val ids = links.mapNotNull { (it.id as? fr.lillite.partage.core.ContentId.BtInfoHash)?.hex }.toSet()
        if (ids.isEmpty()) return@HitInspector e
        val have = torrent.torrents.value.filter { it.id.lowercase() in ids }
        val marks = have.map {
            when (it.state) {
                fr.lillite.partage.core.TransferState.SEEDING, fr.lillite.partage.core.TransferState.FINISHED -> fr.lillite.partage.core.HitMark.DOWNLOADED
                else -> fr.lillite.partage.core.HitMark.DOWNLOADING
            }
        }.toSet()
        e + fr.lillite.partage.core.HitCheck(marks)
    }

    fun search(
        query: fr.lillite.partage.core.SearchQuery? = null,
        emule: Boolean = prefs.settings.value.searchEmule,
        bittorrent: Boolean = prefs.settings.value.searchBittorrent,
        mode: String = prefs.settings.value.emuleSearchMode,
    ): UnifiedSearch {
        val s = prefs.settings.value
        return UnifiedSearch(searchSources(query, emule, bittorrent, mode), inspector = searchInspector, blockedWords = s.blockedWords, hideFakes = s.hideFakes)
    }

    /** A message from another eMule client (ED-67): one notification per conversation. */
    private fun notifyMessage(c: fr.lillite.partage.ed2k.Conversation, text: String) = runCatching {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("messages", "Messages eMule", android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val open = android.content.Intent(context, MainActivity::class.java).setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = android.app.PendingIntent.getActivity(context, 4100, open, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(5000 + (c.key.hashCode() and 0x3FF), androidx.core.app.NotificationCompat.Builder(context, "messages")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Message de ${c.name}")
            .setContentText(text)
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi).setAutoCancel(true).build())
    }

    init {
        ed2k.community.onMessage = { c, t -> notifyMessage(c, t) }
        scope.launch { ed2k.events.collect { notifyEvent(it) } }
    }

    /** eMule events worth a notification (ED-72), each behind its own switch. */
    private fun notifyEvent(e: fr.lillite.partage.ed2k.Ed2kEvent) {
        val s = prefs.settings.value.emule
        val (title, text) = when (e) {
            is fr.lillite.partage.ed2k.Ed2kEvent.Finished -> if (!s.notifyFinished) return else "Téléchargement terminé" to e.name
            fr.lillite.partage.ed2k.Ed2kEvent.HighIdLost -> if (!s.notifyHighIdLost) return else "eMule : ID basse" to "Tu n'es plus joignable : moins de sources. Vérifie le port ou le VPN."
            is fr.lillite.partage.ed2k.Ed2kEvent.ServerLost -> if (!s.notifyServerLost) return else "eMule : serveur perdu" to "Déconnecté de ${e.name}, reconnexion en cours"
            is fr.lillite.partage.ed2k.Ed2kEvent.DiskLow -> if (!s.notifyDiskLow) return else "Espace presque plein" to "Il reste ${fr.lillite.partage.core.Format.size(e.freeBytes)} : les téléchargements eMule risquent de s'arrêter"
        }
        runCatching {
            val nm = context.getSystemService(android.app.NotificationManager::class.java)
            nm.createNotificationChannel(android.app.NotificationChannel("emule", "Événements eMule", android.app.NotificationManager.IMPORTANCE_DEFAULT))
            val open = android.content.Intent(context, MainActivity::class.java).setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pi = android.app.PendingIntent.getActivity(context, 4200, open, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val id = when (e) { is fr.lillite.partage.ed2k.Ed2kEvent.Finished -> 6000 + (e.name.hashCode() and 0x3FF); else -> 5900 + e.javaClass.simpleName.length }
            nm.notify(id, androidx.core.app.NotificationCompat.Builder(context, "emule")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title).setContentText(text)
                .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi).setAutoCancel(true).build())
        }
    }

    /** Saved searches (ED-24), checked in the background; an alert lists the new results. */
    val savedSearches = SavedSearches(context, File(context.filesDir, "recherches.json"))

    /** Runs the saved searches that are due; returns how many new results were found. */
    suspend fun checkSavedSearches(force: Boolean = false): Int =
        savedSearches.check(force, prefs.settings.value.savedSearchHours) { q, emule, bt -> search(q, emule, bt, "all") }

    /** RSS feeds and automatic download rules. */
    val rss = fr.lillite.partage.search.RssAutomation(File(context.filesDir, "rss.json"))

    /** Fetches the feeds that are due and adds what the rules select. Returns the titles added. */
    suspend fun checkRss(force: Boolean = false): List<String> {
        if (!prefs.settings.value.bittorrent) return emptyList()
        val added = mutableListOf<String>()
        // Parsing and saving the feeds is real work: off the caller's thread (the UI calls this too).
        val matches = kotlinx.coroutines.withContext(Dispatchers.IO) { rss.refresh(force = force) }
        for (m in matches) {
            val link = m.link ?: continue
            val opts = fr.lillite.partage.bittorrent.AddOptions(
                savePath = m.rule.savePath.ifBlank { null }, category = m.rule.category,
                startPaused = m.rule.startPaused, tags = setOf("rss"),
            )
            runCatching {
                ensureStarted()
                if (link.startsWith("magnet:")) torrent.addMagnet(link, opts)
                else torrent.addTorrentBytesEx(kotlinx.coroutines.withContext(Dispatchers.IO) { torrent.fetchTorrent(link) }, opts)
            }.onSuccess {
                kotlinx.coroutines.withContext(Dispatchers.IO) { rss.markDone(m) }
                added += m.item.title
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                fr.lillite.partage.core.Journal.w("RSS", "« ${m.item.title.take(80)} » pas ajouté, nouvel essai au prochain passage : ${it.message}")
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
        Journal.i("Réseaux", "Téléchargement demandé : ${link.javaClass.simpleName}")
        // Server links feed the eMule server list (eMule does the same), whether eMule runs or not.
        when (link) {
            is fr.lillite.partage.core.ParsedLink.Ed2kServer -> return kotlinx.coroutines.withContext(Dispatchers.IO) {
                val e = fr.lillite.partage.ed2k.ServerEntry(link.host, link.host, link.port)
                val added = ed2kServers.merge(listOf(e), fr.lillite.partage.ed2k.ServerOrigin.LINK) > 0
                ed2kServers.save()
                if (added || ed2kServers.get(e.id) != null) "serveur ${e.id}" else error("Serveur refusé (adresse locale, bloquée ou invalide)")
            }
            is fr.lillite.partage.core.ParsedLink.Ed2kServerList -> return kotlinx.coroutines.withContext(Dispatchers.IO) {
                val n = ed2kServers.updateFrom(link.url)
                ed2kServers.save()
                "liste de serveurs ($n nouveau(x))"
            }
            is fr.lillite.partage.core.ParsedLink.Ed2kFriend -> {
                ed2k.community.addFriend(link.name, link.host, link.port)
                return "ami ${link.name}"
            }
            is fr.lillite.partage.core.ParsedLink.Ed2kSearch -> error("Lien de recherche : à ouvrir dans l'onglet Recherche")
            is fr.lillite.partage.core.ParsedLink.Ed2kNodesList -> return kotlinx.coroutines.withContext(Dispatchers.IO) {
                // Kept for the next start too, so it works while eMule is stopped.
                val n = ed2k.kadImportNodesFrom(link.url)
                "contacts Kad ($n)"
            }
            else -> Unit
        }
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
        val chosen = when {
            prefs.settings.value.poorLink -> bt.withProfile(BtProfile.POOR_LINK)
            l == Link.MOBILE && bt.profile in setOf(BtProfile.MAX_SPEED, BtProfile.BALANCED) -> bt.withProfile(BtProfile.MOBILE_DATA)
            else -> bt
        }
        // The DHT indexer fetches metadata of unknown torrents all day: on Wi-Fi only, unless
        // the user allows mobile data too; never on a poor link nor without any network.
        val indexerAllowed = !prefs.settings.value.poorLink && (l == Link.WIFI || (l == Link.MOBILE && bt.dhtIndexerOnMobile))
        return if (indexerAllowed) chosen else chosen.copy(dhtIndexer = false)
    }

    private fun bundledServers(): List<fr.lillite.partage.ed2k.ServerEntry> = runCatching {
        fr.lillite.partage.ed2k.ServerMet.read(context.assets.open("server.met").use { it.readBytes() }, fr.lillite.partage.ed2k.ServerOrigin.BUNDLED)
    }.getOrDefault(emptyList())

    /** Server use for the current network, from the eMule settings. */
    val safShares = SafShares(context)

    private fun shareExclude(): List<String> =
        fr.lillite.partage.ed2k.ShareScan.DEFAULT_EXCLUDE + prefs.settings.value.emule.shareExclude

    /** Upload settings for the current link: limits and upload itself differ on mobile data. */
    private fun uploadConfig(): fr.lillite.partage.ed2k.UploadConfig {
        val e = prefs.settings.value.emule
        val mobile = link == Link.MOBILE
        return fr.lillite.partage.ed2k.UploadConfig(
            enabled = e.uploadEnabled && (!mobile || e.uploadOnMobile),
            maxRate = (if (mobile) e.uploadLimitMobile else e.uploadLimitWifi).coerceAtLeast(0) * 1024L,
            slots = e.uploadSlots.coerceAtLeast(0),
            maxQueue = e.maxQueue.coerceAtLeast(0),
            compression = e.uploadCompression,
            credits = e.credits,
            shareIncomplete = e.shareIncomplete,
            powerShare = e.powerShare,
            powerShareSlots = e.powerShareSlots.coerceAtLeast(0),
            sotn = e.sotn,
            hideOvershares = e.hideOvershares.coerceAtLeast(0),
            pushSmallFiles = e.pushSmallFiles,
            pushRareFiles = e.pushRareFiles,
        )
    }

    @Volatile private var chargingAt = 0L
    @Volatile private var chargingValue = false

    /** Plugged in (cached 30 s: the hash worker asks often). */
    private fun charging(): Boolean {
        val now = System.currentTimeMillis()
        if (now - chargingAt > 30_000) {
            val i = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            chargingValue = (i?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            chargingAt = now
        }
        return chargingValue
    }

    private fun serverPolicy(): fr.lillite.partage.ed2k.ServerPolicy {
        val e = prefs.settings.value.emule
        val mobile = link == Link.MOBILE
        return fr.lillite.partage.ed2k.ServerPolicy(
            connect = e.servers,
            autoConnect = e.autoConnect,
            favoritesOnly = e.favoritesOnly,
            secondary = if (mobile || prefs.settings.value.poorLink) e.secondaryMobile else e.secondaryWifi,
            globalSearch = e.globalSearch,
            udpSources = e.udpSources,
            preferred = if (mobile) e.mobileFavorites else e.wifiFavorites,
        )
    }

    /** List rules and the user's block list, applied to the server list. */
    private fun applyServerRules() {
        val e = prefs.settings.value.emule
        ed2kServers.rules = fr.lillite.partage.ed2k.ServerListRules(maxFails = e.maxServerFails, addFromServers = e.addAnnouncedServers)
        val patterns = e.blockedServers.map { it.trim() }.filter { it.isNotEmpty() }.map { p ->
            Regex("^" + p.split('*').joinToString(".*") { Regex.escape(it) } + "$", RegexOption.IGNORE_CASE)
        }
        ed2kServers.blocked = { s -> patterns.any { it.matches(s.name) || it.matches(s.host) || it.matches(s.id) } }
    }

    /** eMule stays off on mobile data unless the user allows it. */
    private fun ed2kAllowed(): Boolean {
        val s = prefs.settings.value
        return s.ed2k && (link != Link.MOBILE || s.emule.onMobile) && (!s.emule.vpnOnly || vpnAddress() != null)
    }

    /** Downloads the IP filter again when the weekly update is due, off the caller's thread. */
    fun updateIpFilterIfDue(force: Boolean = false) {
        val e = prefs.settings.value.emule
        if (!force && (!e.ipFilter || !e.ipFilterAutoUpdate)) return
        val due = force || System.currentTimeMillis() - e.ipFilterLastUpdate > 7 * 24 * 3_600_000L || ed2k.ipFilter.size == 0
        if (!due) return
        scope.launch(Dispatchers.IO) {
            runCatching { ed2k.updateIpFilter(e.ipFilterUrl) }
                .onSuccess { n ->
                    Journal.i("eMule", "Filtre IP mis à jour : $n plages")
                    prefs.update { it.copy(emule = it.emule.copy(ipFilterLastUpdate = System.currentTimeMillis())) }
                }
                .onFailure { Journal.w("eMule", "Mise à jour du filtre IP impossible : ${it.message}") }
        }
    }

    /**
     * The country base (a few MB) is refreshed once a month, on Wi-Fi only; it is
     * downloaded the first time the user turns flags on (or taps "Mettre à jour").
     */
    fun updateGeoIpIfDue(force: Boolean = false, done: (Result<Int>) -> Unit = {}) {
        val e = prefs.settings.value.emule
        if (!force && (!e.flags || link != Link.WIFI)) return
        val age = System.currentTimeMillis() - ed2k.geoIp.updated
        if (!force && ed2k.geoIp.size > 0 && age < 35 * 24 * 3_600_000L) return
        scope.launch(Dispatchers.IO) {
            if (ed2k.geoIp.size == 0) runCatching { ed2k.geoIp.load() }
            if (!force && ed2k.geoIp.size > 0 && System.currentTimeMillis() - ed2k.geoIp.updated < 35 * 24 * 3_600_000L) return@launch
            val r = runCatching { ed2k.geoIp.update() }
            r.onSuccess { Journal.i("eMule", "Base des pays à jour : $it plages") }
                .onFailure { Journal.w("eMule", "Base des pays : ${it.message}") }
            done(r)
        }
    }

    /** Updates the server list from the directories (at most every 6 h), off the caller's thread. */
    fun updateServerList(force: Boolean = false, done: (String) -> Unit = {}) {
        val e = prefs.settings.value.emule
        if (!force && (!e.updateListOnStart || System.currentTimeMillis() - e.lastListUpdate < 6 * 3600_000L)) return
        scope.launch(Dispatchers.IO) {
            var added = 0
            val failures = mutableListOf<String>()
            for (url in e.listUrls) {
                runCatching { added += ed2kServers.updateFrom(url) }
                    .onFailure { failures += url.substringAfter("://").substringBefore('/'); Journal.w("eMule", "Liste de serveurs non lue depuis $url : ${it.message}") }
            }
            ed2kServers.save()
            if (failures.size < e.listUrls.size) prefs.update { it.copy(emule = it.emule.copy(lastListUpdate = System.currentTimeMillis())) }
            done(
                if (failures.size == e.listUrls.size) "Liste non mise à jour : aucun annuaire n'a répondu"
                else "$added nouveau(x) serveur(s)" + if (failures.isEmpty()) "" else " · sans réponse : ${failures.joinToString()}",
            )
        }
    }
}
