package fr.lillite.partage.networks

import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.Encryption
import fr.lillite.partage.bittorrent.IpVersion
import fr.lillite.partage.bittorrent.ProxyType
import fr.lillite.partage.core.i18n.Texts

/**
 * RX: every network of the app and each of its parts, on one page (Réglages › Tous les réseaux).
 * Pure Kotlin, no Android: the page only shows what this catalogue says. Each item reads and
 * writes a setting that already exists (same key, same format), so every other screen shows the
 * same value at once; nothing here is a new setting. A future network is one more [Family] and its
 * items (RX-21). OA-23: [CONNECTION] holds the lines of « Réseaux et sources » shared by every
 * network, set here and on no other page; every search source one by one, and the indexers added by
 * hand, are in Recherche › Réglages de la recherche ([SEARCH] opens them).
 */
enum class Family(val title: String, val summary: String, val page: String?) {
    // OA-24: BitTorrent › Réglages as a whole (the I2P line keeps its section, Sécurité)
    BITTORRENT("BitTorrent", "Le réseau des torrents : pairs, DHT, trackers, WebTorrent", "bt-reglages"),
    I2P("I2P", "Réseau anonyme pour BitTorrent, avec le routeur i2pd intégré", "SECURITY"),
    EMULE("eMule", "Serveurs eD2k et réseau Kad", "emule"),
    LINKS("Entre applis Partage P2P", "Liens directs entre utilisateurs de l'appli", "emule"),
    COMMUNITY("Communauté", "Messagerie, annuaire, IRC", "emule"),
    CONNECTION("Commun à tous les réseaux", "Connexion : Wi-Fi, box, VPN, réseau local", null),
    STARTUP("Démarrage", "Quand les réseaux se lancent", "app"),
    SEARCH("Recherche", "Sites, catalogues et indexeurs interrogés", "search-sources"),
    FLUX("Flux", "Lecture en direct des sources du Flux", null),
    SERVICES("Services", "Interface web et seedbox", "app"),
    ;

    /** Lot L3: [title] in the app's language (the French above stays the reference). */
    val shownTitle: String get() = NetworkCatalogTexts.of("family.$name.title") ?: title

    /** Lot L3: [summary] in the app's language. */
    val shownSummary: String get() = NetworkCatalogTexts.of("family.$name.summary") ?: summary
}

/** One value of a several-way choice, with its help sentence (RX-11). */
data class Choice(val value: String, val label: String, val help: String) {
    /** Lot L3: [label] in the app's language. */
    val shownLabel: String get() = NetworkCatalogTexts.of("choice.$value.label") ?: label

    /** Lot L3: [help] in the app's language. */
    val shownHelp: String get() = NetworkCatalogTexts.of("choice.$value.help") ?: help
}

/** How an item is changed on the page. */
sealed interface Control {
    /** A switch: on or off. */
    class Switch(val get: (UserSettings) -> Boolean, val set: (UserSettings, Boolean) -> UserSettings) : Control

    /** A choice among a few values (RX-11); [isOn] says which values count as « activé ». */
    class Pick(
        val choices: List<Choice>,
        val get: (UserSettings) -> String,
        val set: (UserSettings, String) -> UserSettings,
        val isOn: (String) -> Boolean,
    ) : Control

    /**
     * No switch on this page: a count or a state, changed on its own page. [shown]: the same in the
     * app's language (lot L3); [text] stays the French reference.
     */
    class Info(val text: (UserSettings) -> String, val isOn: (UserSettings) -> Boolean, val shown: (UserSettings) -> String = text) : Control
}

/** What else must hold for an item to act, besides its parents. */
enum class Need {
    /** Android's local network access (Android 17). */
    LOCAL_NETWORK,

    /** Acts on Wi-Fi only: the engines skip it on mobile data (no box to ask, no local network). */
    WIFI,
}

/** What « Vérifier » measures for an item (RX-14); null on an item with nothing to measure. */
enum class Check {
    BITTORRENT, DHT, DHT_INDEX, LOCAL_NETWORK, PUBLIC_TRACKERS, BT_PORT, PROXY,
    I2P_SAM, I2P_ROUTER, I2P_DHT, ED2K, KAD, ED2K_SECONDARY, ED2K_PORTS, VPN, IRC,
    LINK, IPV6_FIREWALL, IPV6, SEARCH_SOURCES, WEB_UI,
}

data class NetItem(
    val id: String,
    val family: Family,
    val title: String,
    val help: String,
    /** Names of the settings it writes, for the filter (RX-5) and the documentation. */
    val keys: List<String>,
    val control: Control,
    /** Every one of these items must be on. */
    val parents: List<String> = emptyList(),
    /** At least one of these items must be on (eMule parts work with eD2k or Kad). */
    val anyParent: List<String> = emptyList(),
    val needs: Set<Need> = emptySet(),
    val check: Check? = null,
    /** Switched off, taken into account at the next stop of the networks only (RX-10); on, at once (DG-42). */
    val restart: Boolean = false,
) {
    fun isOn(s: UserSettings): Boolean = when (val c = control) {
        is Control.Switch -> c.get(s)
        is Control.Pick -> c.isOn(c.get(s))
        is Control.Info -> c.isOn(s)
    }

    /** The value as a word, for the default and the report. */
    fun valueText(s: UserSettings): String = when (val c = control) {
        is Control.Switch -> if (c.get(s)) "activé" else "coupé"
        is Control.Pick -> c.get(s).let { v -> c.choices.firstOrNull { it.value == v }?.label ?: v }
        is Control.Info -> c.text(s)
    }

    /** Lot L3: [title] in the app's language (the French above stays the reference). */
    val shownTitle: String get() = NetworkCatalogTexts.of("$id.title") ?: title

    /** Lot L3: [help] in the app's language. */
    val shownHelp: String get() = NetworkCatalogTexts.of("$id.help") ?: help

    /** Lot L3: [valueText] in the app's language. */
    fun shownValueText(s: UserSettings): String = when (val c = control) {
        is Control.Switch -> NetworkCatalogTexts.of(if (c.get(s)) "value.on" else "value.off") ?: valueText(s)
        is Control.Pick -> c.get(s).let { v -> c.choices.firstOrNull { it.value == v }?.shownLabel ?: v }
        is Control.Info -> c.shown(s)
    }

    fun matches(words: String): Boolean {
        val q = fold(words)
        if (q.isEmpty()) return true
        // lot L3: the words of the app's language are found too
        val hay = fold(listOf(title, help, family.title, shownTitle, shownHelp, family.shownTitle).plus(keys).joinToString(" "))
        return q.split(' ').filter { it.isNotEmpty() }.all { it in hay }
    }
}

/** Lower case without accents, for the filter: « reseau » finds « Réseau ». */
internal fun fold(s: String): String =
    java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").trim()

/** The BitTorrent settings, or their defaults before the first launch picks a profile. */
internal fun UserSettings.btOr(): BtSettings = bt ?: BtSettings()

private fun bt(get: (BtSettings) -> Boolean, set: (BtSettings, Boolean) -> BtSettings) =
    Control.Switch({ get(it.btOr()) }, { s, v -> s.copy(bt = set(s.btOr(), v)) })

private fun emule(get: (fr.lillite.partage.EmuleSettings) -> Boolean, set: (fr.lillite.partage.EmuleSettings, Boolean) -> fr.lillite.partage.EmuleSettings) =
    Control.Switch({ get(it.emule) }, { s, v -> s.copy(emule = set(s.emule, v)) })

private fun app(get: (UserSettings) -> Boolean, set: (UserSettings, Boolean) -> UserSettings) = Control.Switch(get, set)

private val bittorrentItems = listOf(
    NetItem("bt", Family.BITTORRENT, "BitTorrent", "Tout le réseau BitTorrent : téléchargements, partage, recherche DHT.", listOf("bittorrent"),
        app({ it.bittorrent }, { s, v -> s.copy(bittorrent = v) }), check = Check.BITTORRENT, restart = true,),
    // one switch per setting: a pair on one switch would overwrite the other half (in or out)
    NetItem("bt.tcp.in", Family.BITTORRENT, "TCP entrant", "Les pairs peuvent t'appeler en TCP : plus de pairs quand le port est ouvert.", listOf("tcpIncoming"),
        bt({ it.tcpIncoming }, { b, v -> b.copy(tcpIncoming = v) }), listOf("bt"), check = Check.BT_PORT,),
    NetItem("bt.tcp.out", Family.BITTORRENT, "TCP sortant", "L'appli appelle les pairs en TCP.", listOf("tcpOutgoing"),
        bt({ it.tcpOutgoing }, { b, v -> b.copy(tcpOutgoing = v) }), listOf("bt"),),
    NetItem("bt.utp.in", Family.BITTORRENT, "µTP entrant", "Les pairs peuvent t'appeler en µTP, protocole sur UDP qui laisse passer le reste du trafic (navigation, appels).", listOf("utpIncoming"),
        bt({ it.utpIncoming }, { b, v -> b.copy(utpIncoming = v) }), listOf("bt"),),
    NetItem("bt.utp.out", Family.BITTORRENT, "µTP sortant", "L'appli appelle les pairs en µTP.", listOf("utpOutgoing"),
        bt({ it.utpOutgoing }, { b, v -> b.copy(utpOutgoing = v) }), listOf("bt"),),
    NetItem("bt.ip", Family.BITTORRENT, "IPv4 et IPv6", "Protocoles Internet utilisés par BitTorrent.", listOf("ipVersion"),
        Control.Pick(
            listOf(
                Choice(IpVersion.BOTH.name, "IPv4 et IPv6", "Le plus de pairs : conseillé."),
                Choice(IpVersion.IPV4.name, "IPv4 seulement", "Pour un réseau où IPv6 marche mal."),
                Choice(IpVersion.IPV6.name, "IPv6 seulement", "Seulement les pairs IPv6 : beaucoup moins de pairs."),
            ),
            { it.btOr().ipVersion.name }, { s, v -> s.copy(bt = s.btOr().copy(ipVersion = IpVersion.valueOf(v))) }, { true },
        ), listOf("bt"), check = Check.IPV6,),
    NetItem("bt.dht", Family.BITTORRENT, "DHT", "Trouve des pairs sans tracker.", listOf("dht"), bt({ it.dht }, { b, v -> b.copy(dht = v) }), listOf("bt"), check = Check.DHT),
    NetItem("bt.dht.ro", Family.BITTORRENT, "DHT en lecture seule en données mobiles", "En 4G/5G, cherche et s'annonce sans répondre aux autres : moins de trafic.", listOf("dhtReadOnlyOnMobile"),
        bt({ it.dhtReadOnlyOnMobile }, { b, v -> b.copy(dhtReadOnlyOnMobile = v) }), listOf("bt", "bt.dht"),),
    NetItem("bt.dht.roAll", Family.BITTORRENT, "DHT en lecture seule partout", "Même chose en Wi-Fi aussi : la DHT cherche sans répondre aux autres.", listOf("dhtReadOnly"),
        bt({ it.dhtReadOnly }, { b, v -> b.copy(dhtReadOnly = v) }), listOf("bt", "bt.dht"),),
    NetItem("bt.index", Family.BITTORRENT, "Index DHT local", "Retient les torrents croisés dans la DHT pour les retrouver dans la recherche.", listOf("dhtIndexer", "dhtIndexerOnMobile"),
        bt({ it.dhtIndexer }, { b, v -> b.copy(dhtIndexer = v) }), listOf("bt", "bt.dht"), check = Check.DHT_INDEX,),
    NetItem("bt.pex", Family.BITTORRENT, "PEX", "Les pairs s'échangent leurs listes de pairs.", listOf("pex"), bt({ it.pex }, { b, v -> b.copy(pex = v) }), listOf("bt")),
    NetItem("bt.lsd", Family.BITTORRENT, "LSD (découverte locale)", "Trouve les pairs du même réseau local.", listOf("lsd"), bt({ it.lsd }, { b, v -> b.copy(lsd = v) }), listOf("bt"),
        needs = setOf(Need.LOCAL_NETWORK), check = Check.LOCAL_NETWORK,),
    NetItem("bt.trackers", Family.BITTORRENT, "Trackers publics", "Ajoute aux torrents publics les trackers publics en service, jamais aux privés.", listOf("addFallbackTrackers", "publicTrackersHttp", "publicTrackersIpv6", "publicTrackersYggdrasil"),
        bt({ it.addFallbackTrackers }, { b, v -> b.copy(addFallbackTrackers = v) }), listOf("bt"), check = Check.PUBLIC_TRACKERS,),
    NetItem("bt.webtorrent", Family.BITTORRENT, "WebTorrent", "Échange aussi avec les pairs des navigateurs (WebRTC).", listOf("webtorrent", "addWebTorrentTrackers"),
        bt({ it.webtorrent }, { b, v -> b.copy(webtorrent = v) }), listOf("bt"),),
    NetItem("bt.webseeds", Family.BITTORRENT, "Web seeds et FTP", "Serveurs HTTP et FTP qui servent un torrent, en plus des pairs.", listOf("maxWebSeedConnections"),
        Control.Info(
            { "${it.btOr().maxWebSeedConnections} par torrent" }, { it.btOr().maxWebSeedConnections > 0 },
            { NetworkCatalogTexts.format("info.perTorrent", it.btOr().maxWebSeedConnections) ?: "${it.btOr().maxWebSeedConnections} par torrent" },
        ), listOf("bt"),),
    NetItem("bt.upnp", Family.BITTORRENT, "UPnP", "Demande à la box d'ouvrir le port.", listOf("upnp"), bt({ it.upnp }, { b, v -> b.copy(upnp = v) }), listOf("bt"),
        needs = setOf(Need.LOCAL_NETWORK), check = Check.BT_PORT,),
    NetItem("bt.natpmp", Family.BITTORRENT, "NAT-PMP", "Même rôle qu'UPnP, avec un autre protocole.", listOf("natpmp"), bt({ it.natpmp }, { b, v -> b.copy(natpmp = v) }), listOf("bt"),
        needs = setOf(Need.LOCAL_NETWORK), check = Check.BT_PORT,),
    NetItem("bt.encryption", Family.BITTORRENT, "Chiffrement", "Rend le trafic plus difficile à brider.", listOf("encryption"),
        Control.Pick(
            listOf(
                Choice(Encryption.PREFERRED.name, "Préféré", "Chiffré quand le pair le veut bien : le plus de pairs."),
                Choice(Encryption.REQUIRED.name, "Obligatoire", "Seulement les pairs chiffrés : moins de pairs."),
                Choice(Encryption.DISABLED.name, "Désactivé", "Jamais chiffré."),
            ),
            { it.btOr().encryption.name }, { s, v -> s.copy(bt = s.btOr().copy(encryption = Encryption.valueOf(v))) }, { it != Encryption.DISABLED.name },
        ), listOf("bt"),),
    NetItem("bt.anonymous", Family.BITTORRENT, "Mode anonyme", "Masque le nom et la version du client.", listOf("anonymousMode"),
        bt({ it.anonymousMode }, { b, v -> b.copy(anonymousMode = v) }), listOf("bt"),),
    NetItem("bt.proxy", Family.BITTORRENT, "Proxy", "Fait passer le trafic BitTorrent par un serveur intermédiaire (réglé sur sa page).", listOf("proxyType", "proxyHost", "proxyPort"),
        Control.Info(::proxyText, { it.btOr().proxyType != ProxyType.NONE }, { s -> if (s.btOr().proxyType == ProxyType.NONE) NetworkCatalogTexts.of("info.none") ?: proxyText(s) else proxyText(s) }), listOf("bt"), check = Check.PROXY,),
)

private val i2pItems = listOf(
    NetItem("i2p.router", Family.I2P, "Routeur I2P intégré (i2pd)", "Fait tourner i2pd dans l'appli : torrents I2P sans autre appli. Le premier démarrage prend quelques minutes.", listOf("i2pBuiltIn"),
        bt({ it.i2pBuiltIn }, { b, v -> b.copy(i2pBuiltIn = v) }), listOf("bt"), check = Check.I2P_ROUTER,),
    NetItem("i2p.sam", Family.I2P, "I2P pour BitTorrent", "BitTorrent passe par un pont SAM : le routeur intégré, ou une appli I2P choisie comme proxy « I2P ».", listOf("i2pBuiltIn", "proxyType"),
        // the same order as TorrentEngine.samBridge(): a proxy « I2P » wins over the built-in router
        Control.Info(::samText, { it.i2pOn() }, { s -> NetworkCatalogTexts.of("info.sam." + samKey(s)) ?: samText(s) }),
        listOf("bt"), check = Check.I2P_SAM,),
    NetItem("i2p.mixed", Family.I2P, "Torrents mixtes", "Un torrent présent sur I2P et sur Internet prend ses sources des deux côtés ; ton adresse est alors visible côté Internet.", listOf("i2pMixed"),
        bt({ it.i2pMixed }, { b, v -> b.copy(i2pMixed = v) }), listOf("bt", "i2p.sam"),),
    NetItem("i2p.dht", Family.I2P, "DHT I2P", "La DHT d'i2psnark : des pairs I2P même sans tracker I2P.", listOf("i2pDht"), bt({ it.i2pDht }, { b, v -> b.copy(i2pDht = v) }), listOf("bt", "i2p.sam"), check = Check.I2P_DHT),
    NetItem("i2p.trackers", Family.I2P, "Trackers publics I2P", "Les trackers publics du réseau I2P.", listOf("publicTrackersI2p"),
        bt({ it.publicTrackersI2p }, { b, v -> b.copy(publicTrackersI2p = v) }), listOf("bt", "i2p.sam", "bt.trackers"),),
    NetItem("i2p.transit", Family.I2P, "Relayer pour les autres (transit)", "Le réseau I2P vit de ces relais. Coupé : moins de données et de batterie.", listOf("i2pTransit", "i2pSharePercent"),
        bt({ it.i2pTransit }, { b, v -> b.copy(i2pTransit = v) }), listOf("bt", "i2p.router"),),
    NetItem("i2p.tunnels", Family.I2P, "Débit, tunnels et sauts", "Réglés dans Sécurité et confidentialité.", listOf("i2pBandwidthKBps", "i2pInboundQuantity", "i2pOutboundQuantity", "i2pInboundLength", "i2pOutboundLength"),
        Control.Info(::tunnelsText, { it.btOr().i2pBuiltIn }, { s ->
            s.btOr().let { NetworkCatalogTexts.format("info.tunnels", it.i2pBandwidthKBps, it.i2pInboundQuantity, it.i2pOutboundQuantity, it.i2pInboundLength) } ?: tunnelsText(s)
        }),
        listOf("bt", "i2p.router"),),
)

private fun proxyText(s: UserSettings) = s.btOr().proxyType.let { if (it == ProxyType.NONE) "aucun" else it.name }

// the same order as TorrentEngine.samBridge(): a proxy « I2P » wins over the built-in router
private fun samKey(s: UserSettings) = when {
    s.btOr().proxyType == ProxyType.I2P -> "proxy"
    s.btOr().i2pBuiltIn -> "builtIn"
    else -> "off"
}

private fun samText(s: UserSettings) = when (samKey(s)) {
    "proxy" -> "autre appli I2P (proxy)"
    "builtIn" -> "routeur intégré"
    else -> "coupé"
}

private fun tunnelsText(s: UserSettings) = s.btOr().let { "${it.i2pBandwidthKBps} Ko/s · ${it.i2pInboundQuantity}+${it.i2pOutboundQuantity} tunnels · ${it.i2pInboundLength} sauts" }

private fun sourcesText(s: UserSettings) = if (s.disabledSources.isEmpty()) "tous actifs" else "${s.disabledSources.size} coupé(s)"

/** I2P is reached through a SAM bridge: the built-in router, or another I2P app given as proxy. */
internal fun UserSettings.i2pOn(): Boolean = btOr().i2pBuiltIn || btOr().proxyType == ProxyType.I2P

private val obfuscationChoices = listOf(
    Choice("0", "Coupée", "Jamais d'obfuscation."),
    Choice("1", "Acceptée", "Obfusqué quand l'autre le demande."),
    Choice("2", "Demandée", "Obfusqué dès que l'autre sait le faire : réglage d'eMule, conseillé."),
    Choice("3", "Obligatoire", "Seulement les clients obfusqués : moins de sources."),
)

private val emuleItems = listOf(
    NetItem("emule", Family.EMULE, "eMule", "Tout eMule : serveurs eD2k, Kad, téléchargements et partage.", listOf("ed2k"),
        app({ it.ed2k }, { s, v -> s.copy(ed2k = v) }), check = Check.ED2K,),
    NetItem("ed2k", Family.EMULE, "Serveurs eD2k", "Les serveurs eD2k : recherche, sources, ID haute ou basse. Coupé : Kad seulement.", listOf("servers"),
        emule({ it.servers }, { e, v -> e.copy(servers = v) }), listOf("emule"), check = Check.ED2K,),
    NetItem("kad", Family.EMULE, "Kad", "Le réseau eMule sans serveur.", listOf("kad"), app({ it.kad }, { s, v -> s.copy(kad = v) }), listOf("emule"), check = Check.KAD),
    NetItem("emule.mobile", Family.EMULE, "eMule en données mobiles", "eMule continue en 4G/5G.", listOf("onMobile"), emule({ it.onMobile }, { e, v -> e.copy(onMobile = v) }), anyParent = listOf("ed2k", "kad")),
    NetItem("emule.secondary", Family.EMULE, "Serveurs secondaires", "Connexions à d'autres serveurs en plus du principal, pour plus de sources.", listOf("secondaryWifi", "secondaryMobile"),
        Control.Info(
            { secondaryServers(it.emule, "tous").let { (w, m) -> "$w en Wi-Fi · $m en données mobiles" } }, { it.emule.secondaryWifi > 0 || it.emule.secondaryMobile > 0 },
            {
                val (wifi, mobile) = secondaryServers(it.emule, "all")
                NetworkCatalogTexts.format("info.secondary", wifi, mobile) ?: secondaryServers(it.emule, "tous").let { (w, m) -> "$w en Wi-Fi · $m en données mobiles" }
            },
        ), listOf("ed2k"), check = Check.ED2K_SECONDARY,),
    NetItem("emule.udp", Family.EMULE, "Sources UDP", "Demande des sources aux autres serveurs par UDP.", listOf("udpSources"), emule({ it.udpSources }, { e, v -> e.copy(udpSources = v) }), listOf("ed2k")),
    NetItem("emule.ports", Family.EMULE, "Ouverture des ports", "Ouvre les ports eMule sur la box (UPnP, NAT-PMP, PCP) : ID haute et Kad ouvert.", listOf("portMapping"),
        emule({ it.portMapping }, { e, v -> e.copy(portMapping = v) }), anyParent = listOf("ed2k", "kad"), needs = setOf(Need.LOCAL_NETWORK, Need.WIFI), check = Check.ED2K_PORTS,),
    NetItem("emule.obfuscation", Family.EMULE, "Obfuscation", "Masque le protocole eMule aux fournisseurs qui le brident.", listOf("obfuscation"),
        Control.Pick(obfuscationChoices, { it.emule.obfuscation.toString() }, { s, v -> s.copy(emule = s.emule.copy(obfuscation = v.toInt())) }, { it != "0" }), anyParent = listOf("ed2k", "kad"),),
    NetItem("emule.upload", Family.EMULE, "Envoi (partage)", "Partage tes fichiers avec les autres : plus de crédits, meilleure place dans les files.", listOf("uploadEnabled", "uploadOnMobile"),
        emule({ it.uploadEnabled }, { e, v -> e.copy(uploadEnabled = v) }), anyParent = listOf("ed2k", "kad"),),
    NetItem("emule.kadPublish", Family.EMULE, "Publication dans Kad", "Publie tes fichiers dans Kad : mots-clés, sources, notes.", listOf("kadPublish"), emule({ it.kadPublish }, { e, v -> e.copy(kadPublish = v) }), listOf("kad")),
    NetItem("emule.buddy", Family.EMULE, "Ami des clients bloqués (buddy)", "Quand ton port est ouvert, relaie un client derrière un pare-feu.", listOf("kadServeBuddy"),
        emule({ it.kadServeBuddy }, { e, v -> e.copy(kadServeBuddy = v) }), listOf("kad"),),
    NetItem("emule.vpnOnly", Family.EMULE, "eMule par le VPN uniquement", "Toutes les connexions eMule sur l'adresse du VPN ; sans VPN connecté, eMule reste arrêté.", listOf("vpnOnly"),
        emule({ it.vpnOnly }, { e, v -> e.copy(vpnOnly = v) }), anyParent = listOf("ed2k", "kad"), check = Check.VPN,),
    NetItem("emule.lan", Family.EMULE, "Sources du réseau local (LanCast)", "Les autres téléphones Partage P2P du même Wi-Fi deviennent des sources ; le réseau local apprend que l'appli tourne.", listOf("lanCast", "lanSources"),
        emule({ it.lanCast }, { e, v -> e.copy(lanCast = v) }), anyParent = listOf("ed2k", "kad"), needs = setOf(Need.LOCAL_NETWORK, Need.WIFI), check = Check.LOCAL_NETWORK,),
)

private val communityItems = listOf(
    NetItem("links.ipv6", Family.LINKS, "IPv6 entre applis", "Joint les autres utilisateurs de l'appli en IPv6, sans le partage d'adresse de l'opérateur.", listOf("linkIpv6"),
        emule({ it.linkIpv6 }, { e, v -> e.copy(linkIpv6 = v) }), anyParent = listOf("ed2k", "kad"), check = Check.IPV6,),
    NetItem("links.natt", Family.LINKS, "Perçage NAT (NAT-T)", "Relie directement deux utilisateurs de l'appli qui ont tous deux une ID basse.", listOf("linkNatTraversal"),
        emule({ it.linkNatTraversal }, { e, v -> e.copy(linkNatTraversal = v) }), anyParent = listOf("ed2k", "kad"),),
    NetItem("community.messages", Family.COMMUNITY, "Messagerie", "Messages avec les autres utilisateurs d'eMule et de l'appli.", listOf("messages"),
        emule({ it.messages }, { e, v -> e.copy(messages = v) }), anyParent = listOf("ed2k", "kad"),),
    NetItem("community.directory", Family.COMMUNITY, "Annuaire Partage P2P", "Annuaire volontaire des utilisateurs de l'appli, par Kad.", listOf("directoryEnabled"),
        emule({ it.directoryEnabled }, { e, v -> e.copy(directoryEnabled = v) }), listOf("kad"),),
    NetItem("community.index", Family.COMMUNITY, "Index DHT partagé", "Les membres de l'annuaire peuvent chercher dans ton index DHT local.", listOf("directoryShareIndex"),
        emule({ it.directoryShareIndex }, { e, v -> e.copy(directoryShareIndex = v) }), listOf("kad", "community.directory", "bt.index"),),
    NetItem("community.ed2kindex", Family.COMMUNITY, "Index eMule partagé", "Les membres de l'annuaire qui le demandent reçoivent la partie publique de ton index eMule.", listOf("directoryShareEd2kIndex"),
        emule({ it.directoryShareEd2kIndex }, { e, v -> e.copy(directoryShareEd2kIndex = v) }), listOf("kad", "community.directory"),),
    NetItem("community.irc", Family.COMMUNITY, "IRC", "La fenêtre de discussion IRC d'eMule.", listOf("ircEnabled", "ircServer"),
        emule({ it.ircEnabled }, { e, v -> e.copy(ircEnabled = v) }), check = Check.IRC,),
)

private val connectionItems = listOf(
    NetItem("link.wifiOnly", Family.CONNECTION, "Wi-Fi uniquement", "Met tout en pause en données mobiles.", listOf("wifiOnly"), app({ it.wifiOnly }, { s, v -> s.copy(wifiOnly = v) }), check = Check.LINK),
    NetItem(
        "link.wifiAndMobile", Family.CONNECTION, "Wi-Fi et données mobiles ensemble",
        "BitTorrent télécharge par le Wi-Fi et par la 4G/5G à la fois. Utilise le forfait mobile, avec une limite par jour et par mois sur sa page. " +
            "Jamais avec un VPN, à l'étranger ni pour un torrent privé.",
        listOf("wifiAndMobile", "mobileBesideDayGo", "mobileBesideMonthGo"),
        app({ it.wifiAndMobile }, { s, v -> s.copy(wifiAndMobile = v) }), listOf("bt"),),
    NetItem("link.poor", Family.CONNECTION, "Connexion instable", "Un téléchargement à la fois, moins de connexions.", listOf("poorLink"), app({ it.poorLink }, { s, v -> s.copy(poorLink = v) })),
    NetItem("link.ipv6Firewall", Family.CONNECTION, "Pare-feu IPv6 de la box", "Demande à la box de laisser entrer les connexions IPv6 (UPnP IGD 2, PCP).", listOf("ipv6Firewall"),
        app({ it.ipv6Firewall }, { s, v -> s.copy(ipv6Firewall = v) }), anyParent = listOf("bt", "ed2k", "kad"), needs = setOf(Need.LOCAL_NETWORK, Need.WIFI), check = Check.IPV6_FIREWALL,),
    NetItem(
        "link.openWithoutBox", Family.CONNECTION, "Ouvrir le port sans la box",
        "En données mobiles ou derrière deux box, eMule et BitTorrent demandent leur port public à deux serveurs STUN, le font tester depuis Internet, " +
            "puis l'annoncent s'il est ouvert. Demande Android 13 ou plus récent. Certains opérateurs ne le permettent pas : rien ne change alors.",
        listOf("openWithoutBox"),
        app({ it.openWithoutBox }, { s, v -> s.copy(openWithoutBox = v) }), anyParent = listOf("bt", "ed2k"),),
    NetItem(
        "link.autoPortTest", Family.CONNECTION, "Tester mes ports à chaque nouveau réseau",
        "Deux minutes après l'arrivée sur un réseau, l'appli teste seule chaque port (au plus une fois par heure sur un même réseau), " +
            "pour afficher son état et le guide de la box sans appuyer sur le bouton.",
        listOf("autoPortTest"),
        app({ it.autoPortTest }, { s, v -> s.copy(autoPortTest = v) }), anyParent = listOf("bt", "ed2k", "kad"),),
    NetItem("link.killSwitch", Family.CONNECTION, "Tout couper si le VPN tombe", "BitTorrent, eMule et la recherche s'arrêtent ensemble quand le VPN se coupe.", listOf("vpnKillSwitch"),
        app({ it.vpnKillSwitch }, { s, v -> s.copy(vpnKillSwitch = v) }), check = Check.VPN,),
    NetItem("link.local", Family.CONNECTION, "Accès au réseau local", "Autorisation d'Android 17 : ouverture des ports sur la box, pairs du même Wi-Fi, interface web.", listOf("ACCESS_LOCAL_NETWORK"),
        Control.Info({ "autorisation d'Android" }, { true }, { NetworkCatalogTexts.of("info.androidPermission") ?: "autorisation d'Android" }), check = Check.LOCAL_NETWORK,),
    NetItem("start.open", Family.STARTUP, "Démarrer à l'ouverture de l'appli", "Les réseaux se lancent dès que l'appli s'affiche.", listOf("startOnOpen"), app({ it.startOnOpen }, { s, v -> s.copy(startOnOpen = v) })),
    NetItem("start.boot", Family.STARTUP, "Démarrer avec le téléphone", "Les transferts reprennent après un redémarrage.", listOf("startOnBoot"), app({ it.startOnBoot }, { s, v -> s.copy(startOnBoot = v) })),
)

private val fluxChoices = listOf(
    Choice("continu", "En continu", "Aussi en arrière-plan, à un rythme poli."),
    Choice("ecran", "Écran ouvert", "Seulement quand l'écran En direct est ouvert."),
    Choice("coupe", "Jamais", "Aucune lecture en direct."),
)

private val searchItems = listOf(
    NetItem("search.archive", Family.SEARCH, "Internet Archive", "Les collections libres d'Internet Archive.", listOf("internetArchive"), app({ it.internetArchive }, { s, v -> s.copy(internetArchive = v) }), check = Check.SEARCH_SOURCES),
    NetItem("search.peertube", Family.SEARCH, "PeerTube", "Les vidéos PeerTube, téléchargées par leur torrent.", listOf("peertube"), app({ it.peertube }, { s, v -> s.copy(peertube = v) })),
    NetItem("search.public", Family.SEARCH, "Sites publics", "Les catalogues publics intégrés (réglés un par un dans Recherche › Réglages de la recherche › Sources).", listOf("disabledSources"),
        Control.Info(::sourcesText, { true }, { s ->
            (if (s.disabledSources.isEmpty()) NetworkCatalogTexts.of("info.allOn") else NetworkCatalogTexts.format("info.someOff", s.disabledSources.size)) ?: sourcesText(s)
        }), check = Check.SEARCH_SOURCES,),
    NetItem("search.indexers", Family.SEARCH, "Indexeurs ajoutés", "Torznab, flux RSS, bitmagnet, PeerTube ou sites ajoutés à la main.", listOf("indexers"),
        Control.Info({ s -> "${s.indexers.count { it.enabled }} actif(s) sur ${s.indexers.size}" }, { s -> s.indexers.any { it.enabled } }, { s ->
            NetworkCatalogTexts.format("info.activeOf", s.indexers.count { it.enabled }, s.indexers.size) ?: "${s.indexers.count { it.enabled }} actif(s) sur ${s.indexers.size}"
        }),),
    NetItem("flux.live", Family.FLUX, "Lecture en direct", "Comment le Flux lit les sites de ses sources En direct.", listOf("fluxLiveMode", "fluxLiveMinutes"),
        Control.Pick(fluxChoices, { it.fluxLiveMode }, { s, v -> s.copy(fluxLiveMode = v) }, { it != "coupe" }),),
    NetItem("services.webui", Family.SERVICES, "Interface web", "Page de contrôle pour un ordinateur du même réseau (mot de passe sur sa page).", listOf("webUi", "webUiPort"),
        app({ it.webUi }, { s, v -> s.copy(webUi = v) }), needs = setOf(Need.LOCAL_NETWORK), check = Check.WEB_UI,),
)

object NetworkCatalog {
    val items: List<NetItem> = bittorrentItems + i2pItems + emuleItems + communityItems + connectionItems + searchItems

    fun item(id: String): NetItem? = items.firstOrNull { it.id == id }

    fun of(family: Family): List<NetItem> = items.filter { it.family == family }

    /**
     * The defaults the page shows (RX-4): the code's own, with the BitTorrent profile in use
     * (each profile starts from its own values), so « modifié » means the user changed it.
     */
    fun defaults(s: UserSettings): UserSettings = UserSettings(bt = BtSettings.preset(s.btOr().profile))

    fun changed(item: NetItem, s: UserSettings): Boolean = item.valueText(s) != item.valueText(defaults(s))

    /** RX-2: how many items are on, among all. */
    fun countOn(s: UserSettings): Pair<Int, Int> = items.count { it.isOn(s) } to items.size

    /** RX-5: the items whose name, help, family or setting keys hold every word typed. */
    fun filter(words: String): List<NetItem> = items.filter { it.matches(words) }

    /** Words of the Réglages search that lead to this page (RX-1). */
    fun pageMatches(query: String): Boolean {
        val q = fold(query)
        return q.length >= 2 && (PAGE_WORDS.any { it.startsWith(q) || q.startsWith(it) } || (q.length >= 3 && items.any { fold(it.title).contains(q) || fold(it.shownTitle).contains(q) }))
    }

    private val PAGE_WORDS = listOf("reseau", "reseaux", "i2p", "i2pd", "dht", "kad", "ed2k", "emule", "bittorrent", "irc", "webtorrent", "pex", "lsd", "utp", "upnp", "verifier", "tester")
}

/**
 * Lot L3: the English (and later languages) of this catalogue, in reseaux_<lang>.properties. The
 * French stays written above: it is the reference for the report's defaults and the search of the app.
 * Keys: <item id>.title / .help, family.<NAME>.title / .summary, choice.<value>.label / .help,
 * value.on / value.off, info.<name> (with {0}, {1}… for the numbers).
 */
internal object NetworkCatalogTexts {
    const val PATH = "/fr/lillite/partage/i18n/reseaux"

    private val tables = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()

    /** The table of [language] (empty for French and for a language without a file). */
    fun table(language: String): Map<String, String> =
        if (language == Texts.BASE) emptyMap() else tables.getOrPut(language) { Texts.moduleTable(PATH, language) }

    /** The text of [key] in the engines' language, which the app sets from the user's choice; null in French. */
    fun of(key: String): String? = table(Texts.language)[key]

    /** [of] with {0}, {1}… replaced by [args]. */
    fun format(key: String, vararg args: Any): String? =
        of(key)?.let { t -> args.foldIndexed(t) { i, acc, a -> acc.replace("{$i}", a.toString()) } }
}
