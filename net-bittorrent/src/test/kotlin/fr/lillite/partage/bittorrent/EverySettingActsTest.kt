package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack

/**
 * Proof that each setting of the screens really changes the engine: changed alone, it must
 * change libtorrent's settings, and a running session must keep the value it was given.
 * The few settings the app applies itself (not through the settings pack) are listed with where.
 */
class EverySettingActsTest {
    /** Settings applied by the app, not by the settings pack, and where. */
    private val appliedByTheApp = mapOf(
        "i2pCatalogue" to "TorrentEngine.i2pCatalogueStep : catalogue I2P (I2pCatalogueTest)",
        "autoUploadLimit" to "TorrentEngine.autoUploadStep : limite d'envoi selon le délai",
        "limitLanPeers" to "TorrentEngine.applyPeerClasses : filtre des classes de pairs",
        "firstLastPiecesFirst" to "TorrentEngine.applyFirstLast : priorité des morceaux",
        "randomPortOnStart" to "TorrentEngine.start : port tiré au hasard",
        "connectBurstPerSecond" to "TorrentEngine.boxStep : rythme du départ (DemarrageRapideTest)",
        "protectBox" to "TorrentEngine.boxStep : BoxGuard (BoxGuardTest)",
        "showNatErrors" to "notifications de l'appli",
        "connectionsPerTorrent" to "TorrentEngine.addParamsRaw / applyPerTorrent",
        "uploadSlotsPerTorrent" to "TorrentEngine.addParamsRaw / applyPerTorrent",
        "dhtIndexer" to "TorrentEngine : explorateur DHT",
        "vuzeDht" to "Engines.applyVuzeDht : DHT Vuze/BiglyBT (VuzeService), hors libtorrent",
        "vuzeDhtIpv6" to "Engines.applyVuzeDht : nœud IPv6 de la DHT Vuze (vuzeDhtBinds)",
        "vuzeChat" to "Engines.applyChat : chat BiglyBT (azmsgsync) sur la DHT Vuze, hors libtorrent",
        "tribler" to "TriblerHost.apply : nœud IPv8 et recherche Content Discovery (net-tribler), hors libtorrent",
        "triblerAnswer" to "TriblerHost : ContentDiscovery.answerOthers",
        "triblerStoreSize" to "TriblerHost : TriblerStore(capacity), nœud refait au changement",
        "webtorrentStunFallbacks" to "TorrentEngine.stunDue : StunFallback choisit le serveur STUN (BD-7), puis effectivePack le pose",
        "triblerMaxPeers" to "TriblerHost : TriblerNode(maxPeers), nœud refait au changement",
        "triblerPort" to "TriblerHost.port : port UDP du nœud IPv8",
        "triblerTunnels" to "TriblerHost : TriblerNode(tunnels), moteur ipv8-rust-tunnels",
        "triblerHops" to "Engines.addOptions : AddOptions.anonymousHops par défaut",
        "triblerAnonymousByDefault" to "écran d'ajout : case « Anonyme » cochée d'avance",
        "triblerRelay" to "TriblerHost.relayFlags : RelayPolicy, drapeaux du moteur",
        "triblerExit" to "TriblerHost.relayFlags : RelayPolicy, drapeaux de sortie",
        "triblerRelayWifiCharging" to "TriblerHost.relayFlags : RelayPolicy (Wi-Fi, charge)",
        "triblerRelayCeilingKiB" to "TriblerHost.relayFlags : RelayPolicy (plafond)",
        "triblerSearchThroughTunnels" to "TriblerHost : recherche par un circuit (TunnelSearch)",
        "dhtIndexerOnMobile" to "Engines.torrentSettings",
        "swarmMerge" to "TorrentEngine : fusion d'essaims (LF-15), pièces passées d'un torrent à l'autre",
        "swarmMergeAllCopies" to "TorrentEngine : fusion d'essaims, copies non téléchargées remplies aussi",
        "swarmMergeSameName" to "TorrentEngine : fusion d'essaims, même nom exigé",
        "swarmMergeTolerance" to "TorrentEngine : fusion d'essaims, écart de taille admis",
        "torrentDirectory" to "TorrentEngine / Engines : liste des torrents publiée dans la DHT (LF-14)",
        "crossSeed" to "TorrentEngine : recherche de cross-seed des torrents finis (LF-16)",
        "crossSeedAuto" to "TorrentEngine : ajout du cross-seed sans demander",
        "mutableCheckMinutes" to "TorrentEngine : relecture des liens BEP 46 suivis (LF-10)",
        "mutableKeepAlive" to "TorrentEngine : liens BEP 46 suivis remis dans la DHT (LF-27)",
        "dhtPassiveHarvest" to "TorrentEngine.onPassiveHash : alertes dht_get_peers / dht_announce",
        "dhtCrawlBoost" to "TorrentEngine.crawlBoosted : rythme du robot et récupérations parallèles",
        "dhtScrape" to "TorrentEngine.scrapeSoon / dhtScrape : scrape BEP 33 de l'index",
        "dhtFullPowerForeground" to "TorrentEngine.indexFullPower : pleine puissance appli ouverte",
        "dhtFullPowerMobile" to "TorrentEngine.indexFullPower et Engines.torrentSettings : pleine puissance en données mobiles",
        "dhtFastMetadata" to "TorrentEngine.fastMetadataAllowed : récupérateur BEP 9 maison",
        "indexEverything" to "TorrentEngine.noteSeen / ownEntryOf : toute empreinte publique vue",
        "trackerFullScrape" to "TorrentEngine.fullScrapeRound : scrape complet des trackers publics",
        "dhtNames" to "TorrentEngine.fetchFast : nom « n » des nœuds DHT",
        "dhtReadOnlyOnMobile" to "Engines.torrentSettings",
        "pex" to "TorrentEngine.addParamsRaw : drapeau disable_pex par torrent",
        "addFallbackTrackers" to "TorrentEngine.addPublicTrackers",
        "fallbackTrackersUrl" to "TorrentEngine.trackerLoop : Trackers.load",
        "publicTrackersHttp" to "TorrentEngine.familyChoice",
        "publicTrackersI2p" to "TorrentEngine.familyChoice",
        "publicTrackersIpv6" to "TorrentEngine.familyChoice",
        "publicTrackersYggdrasil" to "TorrentEngine.familyChoice",
        "publicTrackersRest" to "TorrentEngine.onTrackerReply : TrackerRest",
        "harvestTrackers" to "TorrentEngine.harvest / trackerLoop",
        "publicTrackersOnCreate" to "TorrentEngine.createTorrent",
        "boostBelowPeers" to "TorrentEngine.boostIfStarving",
        "boostIntervalMinutes" to "TorrentEngine.boostIfStarving",
        "schedule" to "TorrentEngine.effectivePack : horaires du débit réduit",
        "altSpeed" to "TorrentEngine.effectivePack",
        "altDownloadLimit" to "TorrentEngine.effectivePack",
        "altUploadLimit" to "TorrentEngine.effectivePack",
        "diskIo" to "TorrentEngine.start : constructeur du disque",
        "preallocate" to "TorrentEngine.addParamsRaw : storage_mode",
        "resumeSaveIntervalMinutes" to "TorrentEngine.tick",
        "recheckOnCompletion" to "TorrentEngine : alerte torrent_finished",
        "checkFreeSpace" to "TorrentEngine.checkFreeSpace",
        "minFreeSpaceMiB" to "TorrentEngine.checkFreeSpace",
        "i2pBandwidthKBps" to "service du routeur I2P intégré (I2pService)",
        "i2pSharePercent" to "service du routeur I2P intégré (I2pService)",
        "i2pTransit" to "service du routeur I2P intégré (I2pService)",
        "i2pDht" to "TorrentEngine.syncI2pDht : sous-sessions SAM et DHT I2P (I2pDhtService)",
        "banOverDownloaders" to "TorrentEngine.checkOverDownloaders",
        "addWebTorrentTrackers" to "TorrentEngine.familyChoice (WebTorrent)",
        "ipFilterEnabled" to "TorrentEngine.applyIpFilter",
        "ipFilterUrl" to "TorrentEngine.applyIpFilter",
    )

    private fun dump(p: SettingsPack) = RawSettings.all.associate { it.name to RawSettings.valueOf(p, it) }

    private fun changed(item: SettingItem, base: BtSettings): BtSettings = when (item) {
        is SettingItem.Bool -> item.set(base, !item.get(base))
        is SettingItem.Number -> item.set(base, if (item.get(base) == item.max) item.min else ((item.get(base).toLong() + item.max) / 2).toInt())
        is SettingItem.Choice -> item.set(base, (item.get(base) + 1) % item.options.size)
        is SettingItem.Text -> item.set(base, "10.1.2.3:4567")
    }

    /** Settings that only act together with another one: changed with it. */
    private fun withPrerequisite(key: String, s: BtSettings): BtSettings = when {
        key.startsWith("proxy") && key != "proxyType" -> s.copy(proxyType = ProxyType.SOCKS5, proxyHost = "10.0.0.1", proxyPort = 1080)
        key == "i2pBuiltIn" -> s
        key.startsWith("i2p") -> s.copy(proxyType = ProxyType.I2P, proxyHost = "127.0.0.1", proxyPort = 7656)
        key == "outgoingPortCount" -> s.copy(outgoingPortMin = 40000)
        key in setOf("activeDownloads", "activeSeeds", "activeLimit") -> s.copy(queueing = true)
        key in setOf("webtorrentOffers") -> s.copy(webtorrent = true)
        else -> s
    }

    @Test fun eachSettingChangesTheSettingsPack() {
        val silent = mutableListOf<String>()
        for (item in BtSettingsCatalog.items) {
            if (item.key in appliedByTheApp) continue
            val base = withPrerequisite(item.key, BtSettings())
            val before = dump(base.toSettingsPack())
            val after = dump(changed(item, base).toSettingsPack())
            if (before == after) silent += item.key
        }
        assertEquals("Réglages sans effet sur libtorrent : $silent", emptyList<String>(), silent)
    }

    @Test fun aRunningSessionKeepsEveryValue() {
        val s = SessionManager(false)
        val sp = SessionParams()
        sp.settings = BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false).toSettingsPack()
        s.start(sp)
        try {
            val rejected = mutableListOf<String>()
            for (item in BtSettingsCatalog.items) {
                if (item.key in appliedByTheApp || item.key in setOf("listenPort", "networkInterface", "ipVersion", "proxyType", "dht", "upnp", "natpmp", "lsd")) continue
                val base = withPrerequisite(item.key, BtSettings(dht = false, lsd = false, upnp = false, natpmp = false))
                val want = changed(item, base).toSettingsPack()
                s.applySettings(base.toSettingsPack())
                s.applySettings(want)
                val got = dump(s.settings())
                val before = dump(base.toSettingsPack())
                // Only what this setting changed: those values must be the session's now.
                val diff = dump(want).filter { (k, v) -> v != before[k] && got[k] != v && k !in volatileKeys }
                if (diff.isNotEmpty()) rejected += "${item.key} → ${diff.keys}"
            }
            assertTrue("Valeurs refusées par la session : $rejected", rejected.isEmpty())
        } finally {
            s.stop()
        }
    }

    /** Values libtorrent rewrites on purpose (listen sockets, peer fingerprint). */
    private val volatileKeys = setOf("listen_interfaces", "peer_fingerprint", "user_agent", "handshake_client_version", "alert_mask")
}
