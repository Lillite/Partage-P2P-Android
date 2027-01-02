package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts

private typealias S = SettingItem.Section

/**
 * Describes every BitTorrent setting for the settings screens: section, label, help
 * text, type and how to read and change it. The screens are generated from this list.
 *
 * CF-62: the French label, help, choices and unit stay written here (the reference, read by
 * .github/scripts/reglages.py for docs/REGLAGES.md); other languages come from the module's table,
 * under « bt.setting.<key>.label », « .help », « .option.<n> » and « bt.unit.<unit> ».
 */
sealed class SettingItem(val key: String, val section: Section, label: String, help: String) {
    private val frenchLabel = label
    private val frenchHelp = help

    /** The label in the user's language. */
    val label: String get() = Texts.translation("bt.setting.$key.label") ?: frenchLabel

    /** The help in the user's language (empty when the setting has none). */
    val help: String get() = if (frenchHelp.isEmpty()) "" else Texts.translation("bt.setting.$key.help") ?: frenchHelp

    /** LE-31: the label and the help in [language], whatever the app speaks (the web page follows the browser). */
    fun textsIn(language: String): Pair<String, String> = if (language == Texts.BASE) {
        frenchLabel to frenchHelp
    } else {
        val t = Texts.table(language)
        (t["bt.setting.$key.label"] ?: frenchLabel) to (if (frenchHelp.isEmpty()) "" else t["bt.setting.$key.help"] ?: frenchHelp)
    }

    class Bool(key: String, section: Section, label: String, help: String, val get: (BtSettings) -> Boolean, val set: (BtSettings, Boolean) -> BtSettings) :
        SettingItem(key, section, label, help)

    /** Whole number; [unit] is shown next to it; [scale] converts the shown value to the stored one (e.g. KiB/s → B/s). */
    class Number(
        key: String, section: Section, label: String, help: String, unit: String, val min: Int, val max: Int,
        val get: (BtSettings) -> Int, val set: (BtSettings, Int) -> BtSettings, val scale: Int = 1,
    ) : SettingItem(key, section, label, help) {
        private val frenchUnit = unit

        /** [shown] (what the user types) in stored units, null when out of bounds. */
        fun stored(shown: Long): Int? = shown.takeIf { it in min / scale..max / scale }?.let { (it * scale).toInt() }

        /** The unit in the user's language (KiB/s for Kio/s…). */
        val unit: String get() = if (frenchUnit.isEmpty()) "" else Texts.translation("bt.unit.$frenchUnit") ?: frenchUnit

        /** LE-31: the unit in [language]. */
        fun unitIn(language: String): String =
            if (frenchUnit.isEmpty() || language == Texts.BASE) frenchUnit else Texts.table(language)["bt.unit.$frenchUnit"] ?: frenchUnit
    }

    class Choice(key: String, section: Section, label: String, help: String, options: List<String>, val get: (BtSettings) -> Int, val set: (BtSettings, Int) -> BtSettings) :
        SettingItem(key, section, label, help) {
        private val frenchOptions = options

        /** The choices in the user's language. */
        val options: List<String> get() = frenchOptions.mapIndexed { i, o -> Texts.translation("bt.setting.$key.option.$i") ?: o }

        /** LE-31: the choices in [language]. */
        fun optionsIn(language: String): List<String> =
            if (language == Texts.BASE) frenchOptions else frenchOptions.mapIndexed { i, o -> Texts.table(language)["bt.setting.$key.option.$i"] ?: o }
    }

    class Text(key: String, section: Section, label: String, help: String, val secret: Boolean = false, val get: (BtSettings) -> String, val set: (BtSettings, String) -> BtSettings) :
        SettingItem(key, section, label, help)

    /** Current value as text, for search results and summaries. */
    fun display(s: BtSettings): String = when (this) {
        is Bool -> Texts.get(if (get(s)) "bt.setting.on" else "bt.setting.off")
        is Number -> (get(s) / scale).let { v -> if (v == 0 && min == 0 && unit.endsWith("/s")) Texts.get("bt.setting.unlimited") else "$v $unit".trim() }
        is Choice -> options.getOrElse(get(s)) { "?" }
        is Text -> if (secret) (if (get(s).isEmpty()) "—" else "••••••") else get(s).ifEmpty { "—" }
    }

    fun isDefault(s: BtSettings, base: BtSettings): Boolean = display(s) == display(base)

    /** Value of [base] for this setting copied into [s]: the "Rétablir" button. */
    fun reset(s: BtSettings, base: BtSettings): BtSettings = when (this) {
        is Bool -> set(s, get(base))
        is Number -> set(s, get(base))
        is Choice -> set(s, get(base))
        is Text -> set(s, get(base))
    }

    /** [title] and [summary]: French here (the reference), other languages under « bt.section.<name>.title / .summary ». */
    enum class Section(private val frenchTitle: String, private val frenchSummary: String) {
        CONNECTION("Connexion", "Port, UPnP, NAT-PMP, TCP et µTP, limites de connexions"),
        DISCOVERY("Découverte de pairs", "DHT, PEX, LSD, trackers, relance des torrents pauvres"),
        RATES("Débits", "Limites globales, algorithmes d'envoi"),
        QUEUE("Téléchargement et file d'attente", "Torrents actifs, choix des pièces, fin de partie"),
        DISK("Disque et mémoire", "Threads, cache, tampons"),
        SEEDING("Partage", "Ratio et durée de partage"),
        SECURITY("Sécurité et confidentialité", "Chiffrement, mode anonyme, proxy, filtre IP"),
        ADVANCED("Avancé", "File d'alertes, éditeur brut libtorrent"),
        ;

        val title: String get() = Texts.translation("bt.section.${name.lowercase()}.title") ?: frenchTitle
        val summary: String get() = Texts.translation("bt.section.${name.lowercase()}.summary") ?: frenchSummary

        /** LE-31: the title and the summary in [language]. */
        fun textsIn(language: String): Pair<String, String> = if (language == Texts.BASE) {
            frenchTitle to frenchSummary
        } else {
            val t = Texts.table(language)
            (t["bt.section.${name.lowercase()}.title"] ?: frenchTitle) to (t["bt.section.${name.lowercase()}.summary"] ?: frenchSummary)
        }
    }
}

object BtSettingsCatalog {


    val items: List<SettingItem> = buildList {
        fun bool(key: String, s: S, label: String, help: String, get: (BtSettings) -> Boolean, set: (BtSettings, Boolean) -> BtSettings) =
            add(SettingItem.Bool(key, s, label, help, get, set))
        fun num(key: String, s: S, label: String, help: String, unit: String, min: Int, max: Int, get: (BtSettings) -> Int, set: (BtSettings, Int) -> BtSettings, scale: Int = 1) =
            add(SettingItem.Number(key, s, label, help, unit, min, max, get, set, scale))
        fun <E : Enum<E>> choice(key: String, s: S, label: String, help: String, values: Array<E>, labels: List<String>, get: (BtSettings) -> E, set: (BtSettings, E) -> BtSettings) =
            add(SettingItem.Choice(key, s, label, help, labels, { get(it).ordinal }, { b, i -> set(b, values[i.coerceIn(0, values.size - 1)]) }))
        fun text(key: String, s: S, label: String, help: String, get: (BtSettings) -> String, set: (BtSettings, String) -> BtSettings, secret: Boolean = false) =
            add(SettingItem.Text(key, s, label, help, secret, get, set))

        // Connection
        num("listenPort", S.CONNECTION, "Port d'écoute", "Port sur lequel les autres pairs te contactent. 0 = un port au hasard entre 49152 et 65535.", "", 0, 65535, { it.listenPort }, { b, v -> b.copy(listenPort = v) })
        bool("randomPortOnStart", S.CONNECTION, "Port aléatoire à chaque démarrage", "Change de port à chaque lancement, plus difficile à repérer ou à bloquer.", { it.randomPortOnStart }, { b, v -> b.copy(randomPortOnStart = v) })
        bool("upnp", S.CONNECTION, "UPnP", "Demande à la box d'ouvrir le port automatiquement. Plus de pairs joignables.", { it.upnp }, { b, v -> b.copy(upnp = v) })
        bool("natpmp", S.CONNECTION, "NAT-PMP", "Même rôle qu'UPnP, avec un autre protocole (box Apple, certains routeurs).", { it.natpmp }, { b, v -> b.copy(natpmp = v) })
        bool("showNatErrors", S.CONNECTION, "Afficher les erreurs NAT", "Prévient quand la box refuse d'ouvrir le port.", { it.showNatErrors }, { b, v -> b.copy(showNatErrors = v) })
        bool("tcpIncoming", S.CONNECTION, "TCP entrant", "Accepter les connexions TCP des autres pairs.", { it.tcpIncoming }, { b, v -> b.copy(tcpIncoming = v) })
        bool("tcpOutgoing", S.CONNECTION, "TCP sortant", "Contacter les pairs en TCP.", { it.tcpOutgoing }, { b, v -> b.copy(tcpOutgoing = v) })
        bool("utpIncoming", S.CONNECTION, "µTP entrant", "Accepter µTP : protocole sur UDP qui laisse passer le reste du trafic (navigation, appels).", { it.utpIncoming }, { b, v -> b.copy(utpIncoming = v) })
        bool("utpOutgoing", S.CONNECTION, "µTP sortant", "Contacter les pairs en µTP.", { it.utpOutgoing }, { b, v -> b.copy(utpOutgoing = v) })
        choice("mixedMode", S.CONNECTION, "Partage TCP / µTP", "Comment répartir le débit quand des pairs TCP et µTP sont connectés.", MixedMode.entries.toTypedArray(), listOf("Priorité à TCP", "Proportionnel au nombre de pairs"), { it.mixedMode }, { b, v -> b.copy(mixedMode = v) })
        choice("ipVersion", S.CONNECTION, "IPv4 / IPv6", "Protocoles Internet utilisés.", IpVersion.entries.toTypedArray(), listOf("Les deux", "IPv4 seulement", "IPv6 seulement"), { it.ipVersion }, { b, v -> b.copy(ipVersion = v) })
        text("networkInterface", S.CONNECTION, "Interface réseau", "Nom ou adresse d'interface à utiliser, par exemple tun0 pour un VPN. Vide = toutes.", { it.networkInterface }, { b, v -> b.copy(networkInterface = v.trim()) })
        bool("seedingOutgoing", S.CONNECTION, "Connexion sortante pour le partage", "Les torrents en partage contactent eux-mêmes des pairs (peut entraîner des coûts sur données mobiles).", { it.seedingOutgoingConnections }, { b, v -> b.copy(seedingOutgoingConnections = v) })
        num("connectionsLimit", S.CONNECTION, "Connexions max. (toutes)", "Nombre total de pairs connectés en même temps.", "", 10, 10000, { it.connectionsLimit }, { b, v -> b.copy(connectionsLimit = v) })
        num("connectionsPerTorrent", S.CONNECTION, "Connexions max. par torrent", "", "", 2, 5000, { it.connectionsPerTorrent }, { b, v -> b.copy(connectionsPerTorrent = v) })
        num("uploadSlots", S.CONNECTION, "Envois simultanés max. (tous)", "Nombre de pairs à qui on envoie en même temps.", "", 1, 1000, { it.uploadSlots }, { b, v -> b.copy(uploadSlots = v) })
        num("uploadSlotsPerTorrent", S.CONNECTION, "Envois simultanés max. par torrent", "", "", 1, 500, { it.uploadSlotsPerTorrent }, { b, v -> b.copy(uploadSlotsPerTorrent = v) })
        num("connectionsPerSecond", S.CONNECTION, "Nouvelles connexions par seconde", "Vitesse à laquelle on contacte de nouveaux pairs.", "/s", 1, 1000, { it.connectionsPerSecond }, { b, v -> b.copy(connectionsPerSecond = v) })
        num("connectBurstPerSecond", S.CONNECTION, "Nouvelles connexions par seconde au démarrage",
            "Vitesse utilisée quand un téléchargement démarre ou manque de pairs, puis retour à la vitesse ordinaire. Tant que cette valeur n'est pas changée, elle suit une vitesse ordinaire baissée. " +
                "Mesuré avec 400 sources et 1 000 pairs muets, en 30 s : 780 Mio reçus à 100/s, 988 Mio à 500/s.",
            "/s", 1, 2000, { it.connectBurstPerSecond }, { b, v -> b.copy(connectBurstPerSecond = v) },
        )
        num("unansweredPerTorrent", S.CONNECTION, "Pairs appelés en plus des connexions, par torrent",
            "Pairs appelés qui n'ont pas encore répondu et ne prennent pas la place des vrais pairs. 0 = ils comptent dans le maximum par torrent. Tant que cette valeur n'est pas changée, elle baisse avec les autres limites de connexions.",
            "", 0, BtSettings.UNANSWERED_MAX, { it.unansweredPerTorrent }, { b, v -> b.copy(unansweredPerTorrent = v) },
        )
        bool("protectBox", S.CONNECTION, "Protéger la box",
            "Appelle moins de pairs dès que la box ne suit plus, pour que tous les appareils de la maison gardent Internet. " +
                "La limite de chaque box est retenue. Demande la DHT pour s'en rendre compte.",
            { it.protectBox }, { b, v -> b.copy(protectBox = v) },
        )
        num("peerConnectTimeout", S.CONNECTION, "Délai de connexion",
            "Temps laissé à un pair pour répondre avant de l'abandonner. Plus court est plus rapide : un pair muet occupe une place pendant tout ce temps. " +
                "6 s conseillées ; au-delà de 20 s, le téléchargement ralentit nettement.",
            "s", 1, 120, { it.peerConnectTimeout }, { b, v -> b.copy(peerConnectTimeout = v) },
        )
        num("torrentConnectBoost", S.CONNECTION, "Pairs contactés au démarrage",
            "Nombre de pairs contactés d'un coup quand un torrent démarre, pour trouver vite ceux qui répondent. " +
                "Mesuré avec 200 pairs hors ligne et 1 vrai : premières données en 1 s à 200, contre 3,4 s en moyenne à 30. " +
                "Le mieux : autant que le maximum de connexions par torrent, sans dépasser 255, la limite du moteur.",
            "", 0, BtSettings.CONNECT_BOOST_MAX, { it.torrentConnectBoost.coerceAtMost(BtSettings.CONNECT_BOOST_MAX) }, { b, v -> b.copy(torrentConnectBoost = v) },
        )
        num("peerTimeout", S.CONNECTION, "Délai d'inactivité d'un pair", "", "s", 10, 3600, { it.peerTimeout }, { b, v -> b.copy(peerTimeout = v) })
        num("requestTimeout", S.CONNECTION, "Délai d'une requête de pièce", "", "s", 5, 600, { it.requestTimeout }, { b, v -> b.copy(requestTimeout = v) })
        bool("multipleConnectionsPerIp", S.CONNECTION, "Plusieurs connexions par IP", "Autorise plusieurs pairs derrière une même adresse (même box).", { it.multipleConnectionsPerIp }, { b, v -> b.copy(multipleConnectionsPerIp = v) })
        bool("blockPrivilegedPorts", S.CONNECTION, "Ignorer les ports < 1024", "Évite de contacter des pairs sur des ports système.", { it.blockPrivilegedPorts }, { b, v -> b.copy(blockPrivilegedPorts = v) })
        num("outgoingPortMin", S.CONNECTION, "Ports sortants : premier port", "Pour un pare-feu qui n'autorise que certains ports en sortie. 0 = ports choisis par le système.", "", 0, 65535, { it.outgoingPortMin }, { b, v -> b.copy(outgoingPortMin = v) })
        num("outgoingPortCount", S.CONNECTION, "Ports sortants : nombre de ports", "Taille de la plage à partir du premier port. Trop petite, elle limite le nombre de pairs contactés.", "", 0, 65535, { it.outgoingPortCount }, { b, v -> b.copy(outgoingPortCount = v) })
        num("peerDscp", S.CONNECTION, "Marquage DSCP du trafic", "Priorité indiquée aux routeurs qui en tiennent compte (QoS). 1 = arrière-plan ; 0 = aucun marquage.", "", 0, 63, { it.peerDscp }, { b, v -> b.copy(peerDscp = v) })
        num("socketSendBufferKiB", S.CONNECTION, "Tampon d'envoi des sockets", "0 = valeur du système.", "Kio", 0, 65536, { it.socketSendBufferKiB }, { b, v -> b.copy(socketSendBufferKiB = v) })
        num("socketRecvBufferKiB", S.CONNECTION, "Tampon de réception des sockets", "0 = valeur du système.", "Kio", 0, 65536, { it.socketRecvBufferKiB }, { b, v -> b.copy(socketRecvBufferKiB = v) })
        num("listenQueueSize", S.CONNECTION, "File des connexions entrantes", "Connexions en attente d'acceptation.", "", 1, 10000, { it.listenQueueSize }, { b, v -> b.copy(listenQueueSize = v) })
        text("natpmpGateway", S.CONNECTION, "NAT-PMP : adresse de la box", "Vide = passerelle par défaut. Pris en compte en coupant puis rallumant NAT-PMP.", { it.natpmpGateway }, { b, v -> b.copy(natpmpGateway = v.trim()) })
        // CX-42
        num("maxFailcount", S.CONNECTION, "Échecs avant d'oublier un pair",
            "Nombre de connexions ratées avant qu'un pair soit retiré de la liste. Plus haut : on garde plus longtemps les pairs difficiles à joindre.",
            "", 1, 100, { it.maxFailcount }, { b, v -> b.copy(maxFailcount = v) },
        )
        num("minReconnectSeconds", S.CONNECTION, "Attente avant de réessayer un pair",
            "Temps avant de recontacter un pair qui n'a pas répondu.",
            "s", 1, 3600, { it.minReconnectSeconds }, { b, v -> b.copy(minReconnectSeconds = v) },
        )
        num("handshakeTimeout", S.CONNECTION, "Délai de la poignée de main",
            "Temps laissé à un pair connecté pour se présenter (protocole BitTorrent).",
            "s", 1, 600, { it.handshakeTimeout }, { b, v -> b.copy(handshakeTimeout = v) },
        )
        num("inactivityTimeout", S.CONNECTION, "Délai sans intérêt mutuel",
            "Temps sans rien à échanger avant de libérer la place d'un pair.",
            "s", 10, 86400, { it.inactivityTimeout }, { b, v -> b.copy(inactivityTimeout = v) },
        )
        bool("closeRedundantConnections", S.CONNECTION, "Fermer les connexions inutiles",
            "Deux sources complètes n'ont rien à s'échanger : la place est rendue à un pair utile.",
            { it.closeRedundantConnections }, { b, v -> b.copy(closeRedundantConnections = v) },
        )
        bool("smoothConnects", S.CONNECTION, "Connexions étalées",
            "Les nouvelles connexions sont réparties dans le temps plutôt qu'en rafale, ce qui ménage la box.",
            { it.smoothConnects }, { b, v -> b.copy(smoothConnects = v) },
        )
        num("utpConnectTimeoutMs", S.CONNECTION, "µTP : délai de réponse du premier paquet",
            "Temps laissé à un pair µTP pour répondre à la première demande, avant d'essayer en TCP. Plus court est plus rapide. À la valeur d'origine, l'appli le raccourcit d'elle-même sur une connexion rapide (600 ms au moins).",
            "ms", 100, 60000, { it.utpConnectTimeoutMs }, { b, v -> b.copy(utpConnectTimeoutMs = v) },
        )
        num("utpSynResends", S.CONNECTION, "µTP : renvois du premier paquet",
            "Nombre de nouveaux envois de la première demande µTP avant d'abandonner.",
            "", 1, 50, { it.utpSynResends }, { b, v -> b.copy(utpSynResends = v) },
        )
        num("pausedPeerlistSize", S.CONNECTION, "Pairs gardés pour un torrent en pause",
            "Taille de la liste de pairs d'un torrent en pause, prête à la reprise. 0 = un quart de la liste d'un torrent actif.",
            "", 0, 100000, { it.pausedPeerlistSize }, { b, v -> b.copy(pausedPeerlistSize = v) },
        )
        num("maxRetryPortBind", S.CONNECTION, "Ports essayés si le port est pris",
            "Si une autre appli écoute déjà sur le port choisi, autant de ports suivants sont essayés.",
            "", 0, 1000, { it.maxRetryPortBind }, { b, v -> b.copy(maxRetryPortBind = v) },
        )
        bool("listenSystemPortFallback", S.CONNECTION, "Port du système en dernier recours",
            "Si tous ces ports sont pris, le système en donne un libre plutôt que de ne pas écouter du tout.",
            { it.listenSystemPortFallback }, { b, v -> b.copy(listenSystemPortFallback = v) },
        )
        num("natpmpLeaseSeconds", S.CONNECTION, "NAT-PMP et PCP : durée du bail", "Durée de l'ouverture du port, renouvelée automatiquement.", "s", 60, 604800, { it.natpmpLeaseSeconds }, { b, v -> b.copy(natpmpLeaseSeconds = v) })
        num("upnpLeaseSeconds", S.CONNECTION, "UPnP : durée du bail", "0 = permanent, pour les box qui refusent une durée. Sinon, pas moins de 300 s.", "s", 0, 604800, { it.upnpLeaseSeconds }, { b, v -> b.copy(upnpLeaseSeconds = v) })
        bool("upnpIgnoreNonRouters", S.CONNECTION, "UPnP : ignorer les appareils hors du sous-réseau", "Évite d'ouvrir un port sur la box de quelqu'un d'autre (réseau partagé).", { it.upnpIgnoreNonRouters }, { b, v -> b.copy(upnpIgnoreNonRouters = v) })

        // Discovery
        bool("dhtIndexer", S.DISCOVERY, "Index DHT local", "Explore la DHT en continu et retient le nom et le contenu des torrents rencontrés, pour les retrouver dans la recherche sans aucun site. Utilise du réseau et un peu de batterie.", { it.dhtIndexer }, { b, v -> b.copy(dhtIndexer = v) })
        bool("dhtIndexerOnMobile", S.DISCOVERY, "Index DHT aussi en données mobiles", "Activé par défaut : l'index DHT continue en 4G/5G, donc plus de torrents trouvés. Il consomme du forfait (souvent plusieurs centaines de Mo par jour) et de la batterie ; désactivé, il ne se remplit que sur Wi-Fi.", { it.dhtIndexerOnMobile }, { b, v -> b.copy(dhtIndexerOnMobile = v) })
        bool("dhtPassiveHarvest", S.DISCOVERY, "Index DHT : retenir les torrents demandés par les autres",
            "Les torrents que d'autres utilisateurs cherchent ou annoncent en passant par ton téléphone entrent aussi dans l'index. Aucune requête en plus.",
            { it.dhtPassiveHarvest }, { b, v -> b.copy(dhtPassiveHarvest = v) },
        )
        bool("dhtCrawlBoost", S.DISCOVERY, "Index DHT plus rapide sur secteur",
            "En Wi-Fi et branché au chargeur, l'index va le plus vite possible : jusqu'à 50 nœuds par seconde au lieu de 4, et jusqu'à 64 torrents lus à la fois au lieu de 2. Il ralentit si le téléphone chauffe.",
            { it.dhtCrawlBoost }, { b, v -> b.copy(dhtCrawlBoost = v) },
        )
        bool("dhtScrape", S.DISCOVERY, "Index DHT : nombre de sources",
            "Demande à la DHT combien de sources ont les torrents de l'index (BEP 33) et les affiche dans les résultats. Au plus une demande toutes les 2 s pour les résultats affichés, toutes les 10 s pour les nouveaux torrents.",
            { it.dhtScrape }, { b, v -> b.copy(dhtScrape = v) },
        )
        bool("dhtFullPowerForeground", S.DISCOVERY, "Index DHT à pleine puissance quand l'appli est ouverte",
            "Tant que l'appli est à l'écran, l'index va le plus vite possible (jusqu'à 50 nœuds par seconde, 64 torrents lus à la fois), même sans chargeur. Il ralentit si le téléphone chauffe. En arrière-plan, rythme normal.",
            { it.dhtFullPowerForeground }, { b, v -> b.copy(dhtFullPowerForeground = v) },
        )
        bool("dhtFullPowerMobile", S.DISCOVERY, "Pleine puissance aussi en données mobiles",
            "La pleine puissance appli ouverte vaut aussi en 4G/5G. Elle peut consommer beaucoup de forfait : désactive-la si ton forfait est petit.",
            { it.dhtFullPowerMobile }, { b, v -> b.copy(dhtFullPowerMobile = v) },
        )
        bool("dhtFastMetadata", S.DISCOVERY, "Index DHT : lecture rapide des torrents",
            "L'index lit lui-même la liste des fichiers auprès des pairs trouvés dans la DHT, sans passer par un torrent temporaire. Jamais avec un proxy, une interface imposée ou le chiffrement obligatoire.",
            { it.dhtFastMetadata }, { b, v -> b.copy(dhtFastMetadata = v) },
        )
        bool("indexEverything", S.DISCOVERY, "Index DHT : tout ce que l'appli voit passer",
            "Les torrents publics vus ailleurs dans l'appli entrent aussi dans l'index : résultats des sites publics, flux publics, " +
                "tes propres torrents publics (cherchables ici, jamais donnés aux autres), index partagés par les autres utilisateurs. Jamais un torrent privé ni un site privé.",
            { it.indexEverything }, { b, v -> b.copy(indexEverything = v) },
        )
        bool("trackerFullScrape", S.DISCOVERY, "Index DHT : liste complète des trackers publics",
            "Une fois par jour au plus, et seulement en Wi-Fi, demande aux trackers publics qui l'acceptent la liste de tous leurs torrents (scrape complet). Un tracker qui refuse n'est plus jamais redemandé.",
            { it.trackerFullScrape }, { b, v -> b.copy(trackerFullScrape = v) },
        )
        bool("dhtNames", S.DISCOVERY, "Index DHT : garder le nom quand la liste des fichiers manque",
            "Un torrent dont la liste des fichiers ne peut pas être lue reste trouvable par le nom que donne la DHT ou le site (marqué « nom seulement » quand sa taille non plus n'est pas connue), " +
                "puis complété dès que sa liste arrive. Il n'est jamais donné aux autres utilisateurs.",
            { it.dhtNames }, { b, v -> b.copy(dhtNames = v) },
        )
        num("dhtUploadRateLimitKiB", S.DISCOVERY, "Débit maximal de la DHT",
            "Plafond d'envoi de la DHT (recherches de pairs, index). libtorrent met 8 Kio/s par défaut ; en données mobiles ou sur une connexion faible, 8 Kio/s au plus.", "Kio/s", 1, 1024,
            { it.dhtUploadRateLimitKiB }, { b, v -> b.copy(dhtUploadRateLimitKiB = v) },
        )
        bool("dht", S.DISCOVERY, "DHT", "Trouve des pairs sans tracker. Augmente un peu l'usage de la batterie.", { it.dht }, { b, v -> b.copy(dht = v) })
        text("dhtBootstrapNodes", S.DISCOVERY, "Nœuds d'amorçage DHT",
            "hôte:port séparés par des virgules. Un nœud muet (catalogue de la veille, ou introuvable au démarrage précédent) reste dans la liste " +
                "mais est sauté au démarrage, marqué dans l'onglet DHT ; les nœuds vivants du catalogue s'ajoutent à une liste de nœuds publics.",
            get = { it.dhtBootstrapNodes.joinToString(",") }, set = { b, v -> b.copy(dhtBootstrapNodes = v.split(',').map { it.trim() }.filter { it.isNotEmpty() }) },
        )
        bool("dhtExtendedRoutingTable", S.DISCOVERY, "Table DHT étendue", "Garde plus de nœuds : recherches plus rapides.", { it.dhtExtendedRoutingTable }, { b, v -> b.copy(dhtExtendedRoutingTable = v) })
        bool("dhtAggressiveLookups", S.DISCOVERY, "Recherches DHT agressives", "Interroge plus de nœuds à la fois.", { it.dhtAggressiveLookups }, { b, v -> b.copy(dhtAggressiveLookups = v) })
        num("dhtMaxPeersReply", S.DISCOVERY, "Pairs par réponse DHT", "", "", 10, 500, { it.dhtMaxPeersReply }, { b, v -> b.copy(dhtMaxPeersReply = v) })
        num("dhtSearchBranching", S.DISCOVERY, "Parallélisme des recherches DHT", "", "", 1, 64, { it.dhtSearchBranching }, { b, v -> b.copy(dhtSearchBranching = v) })
        bool("dhtReadOnly", S.DISCOVERY, "DHT en lecture seule (BEP 43)", "Cherche et s'annonce comme d'habitude, mais ne répond plus aux autres nœuds : moins de trafic et de batterie, les mêmes pairs trouvés.", { it.dhtReadOnly }, { b, v -> b.copy(dhtReadOnly = v) })
        bool("dhtReadOnlyOnMobile", S.DISCOVERY, "DHT en lecture seule en données mobiles", "Seulement en 4G/5G. Derrière l'adresse partagée de l'opérateur (CGNAT), les autres nœuds ne peuvent pas nous joindre : en lecture seule (BEP 43), on ne leur fait pas perdre de temps. Nos propres recherches de pairs ne changent pas, aucun pair n'est perdu.", { it.dhtReadOnlyOnMobile }, { b, v -> b.copy(dhtReadOnlyOnMobile = v) })
        bool(
            "vuzeDht", S.DISCOVERY, "DHT Vuze/BiglyBT",
            "Cherche et annonce aussi les torrents publics sur la DHT de BiglyBT et Vuze, à côté de la DHT habituelle : " +
                "des pairs que seuls leurs utilisateurs annoncent là. Jamais pour un torrent privé ou I2P. " +
                "Se coupe seule avec un proxy ou le mode anonyme, suit l'interface choisie (VPN). " +
                "L'éteindre coupe aussi les salons de chat BiglyBT, qui passent par elle.",
            { it.vuzeDht }, { b, v -> b.copy(vuzeDht = v) },
        )
        bool(
            "swarmMerge", S.DISK, "Fusion d'essaims",
            "Deux torrents de la liste qui ont un même fichier se passent les pièces déjà vérifiées, comme BiglyBT ; libtorrent revérifie chaque pièce, un faux voisin ne coûte qu'une lecture.",
            { it.swarmMerge }, { b, v -> b.copy(swarmMerge = v) },
        )
        bool(
            "swarmMergeAllCopies", S.DISK, "Fusion d'essaims : compléter toutes les copies",
            "Remplit aussi le fichier dans un torrent qui ne le télécharge pas (priorité « ne pas télécharger »).",
            { it.swarmMergeAllCopies }, { b, v -> b.copy(swarmMergeAllCopies = v) },
        )
        bool(
            "swarmMergeSameName", S.DISK, "Fusion d'essaims : même nom exigé",
            "En plus de la même taille ; un fichier BitTorrent v2 est toujours reconnu par sa racine.",
            { it.swarmMergeSameName }, { b, v -> b.copy(swarmMergeSameName = v) },
        )
        num(
            "swarmMergeTolerance", S.DISK, "Fusion d'essaims : écart de taille toléré",
            "Octets d'écart permis entre deux tailles (0 : exactement la même taille).",
            "octets", 0, 1 shl 20, { it.swarmMergeTolerance }, { b, v -> b.copy(swarmMergeTolerance = v) },
        )
        bool(
            "torrentDirectory", S.DISCOVERY, "Publier ma liste de torrents",
            "Vos torrents publics (jamais les privés) sont publiés dans la DHT sous votre clé d'annuaire : les membres qui suivent votre lien voient la liste et vos avis.",
            { it.torrentDirectory }, { b, v -> b.copy(torrentDirectory = v) },
        )
        bool(
            "crossSeed", S.DISK, "Cross-seed",
            "Pour chaque torrent fini, les sources de recherche (Torznab, recherche intégrée) sont interrogées (un torrent toutes les 5 minutes au plus, " +
                "de nouveau au bout d'une semaine) : un torrent aux mêmes fichiers est partagé à partir des fichiers déjà là, sans rien télécharger. " +
                "Un torrent privé n'est cherché que dans les indexeurs Torznab, et seuls des torrents privés sont gardés.",
            { it.crossSeed }, { b, v -> b.copy(crossSeed = v) },
        )
        bool(
            "crossSeedAuto", S.DISK, "Cross-seed : ajouter sans demander",
            "Un torrent trouvé est ajouté sans demander et gardé seulement si toutes ses pièces sont vérifiées ; coupé, il reste proposé dans la page Cross-seed.",
            { it.crossSeedAuto }, { b, v -> b.copy(crossSeedAuto = v) },
        )
        num(
            "mutableCheckMinutes", S.DISCOVERY, "Torrents mutables : relire toutes les",
            "Chaque lien « btpk » suivi (BEP 46) est relu dans la DHT à ce rythme ; une nouvelle version est appliquée selon le choix fait pour ce lien.",
            "min", 5, 1440, { it.mutableCheckMinutes }, { b, v -> b.copy(mutableCheckMinutes = v) },
        )
        bool(
            "mutableKeepAlive", S.DISCOVERY, "Torrents mutables : entretenir les liens suivis",
            "Toutes les heures, chaque lien « btpk » suivi est remis dans la DHT tel que son auteur l'a signé : il reste lisible même si l'auteur est absent.",
            { it.mutableKeepAlive }, { b, v -> b.copy(mutableKeepAlive = v) },
        )
        bool(
            "vuzeChat", S.DISCOVERY, "Chat BiglyBT",
            "Salons de discussion de BiglyBT sur la DHT Vuze : un salon par torrent public et les salons généraux, " +
                "rejoints seulement quand vous les ouvrez. Jamais pour un torrent privé ou I2P. Suit la DHT Vuze.",
            { it.vuzeChat }, { b, v -> b.copy(vuzeChat = v) },
        )
        bool("vuzeDhtIpv6", S.DISCOVERY, "DHT Vuze en IPv6", "Rejoint aussi le réseau IPv6 de la DHT Vuze (si le téléphone a une adresse IPv6).", { it.vuzeDhtIpv6 }, { b, v -> b.copy(vuzeDhtIpv6 = v) })
        bool(
            "tribler", S.DISCOVERY, "Réseau Tribler (recherche)",
            "Cherche aussi sur le réseau de Tribler, sans aucun site : chaque recherche part vers 20 utilisateurs de Tribler, " +
                "qui voient ses mots. Se coupe seul avec un proxy ou le mode anonyme, suit l'interface choisie (VPN).",
            { it.tribler }, { b, v -> b.copy(tribler = v) },
        )
        bool(
            "triblerAnswer", S.DISCOVERY, "Répondre aux recherches Tribler",
            "Répond aux recherches des autres avec les seuls torrents appris sur Tribler : jamais vos téléchargements, jamais un torrent privé.",
            { it.triblerAnswer }, { b, v -> b.copy(triblerAnswer = v) },
        )
        num("triblerStoreSize", S.DISCOVERY, "Torrents Tribler gardés", "Gardés sur le téléphone, même après un redémarrage, et retrouvés à la recherche suivante.", "", 1_000, 50_000, { it.triblerStoreSize }, { b, v -> b.copy(triblerStoreSize = v) })
        num("triblerMaxPeers", S.DISCOVERY, "Pairs Tribler", "Utilisateurs de Tribler gardés en contact (100 conseillé : plus de torrents connus et de réponses, mesuré) ; chaque recherche part vers 20 d'entre eux.", "", 5, 100, { it.triblerMaxPeers }, { b, v -> b.copy(triblerMaxPeers = v) })
        num("triblerPort", S.DISCOVERY, "Port UDP de Tribler", "0 : tiré une fois au hasard, puis gardé.", "", 0, 65_535, { it.triblerPort }, { b, v -> b.copy(triblerPort = v) })
        bool("triblerTunnels", S.DISCOVERY, "Tunnels anonymes de Tribler",
            "Pour les torrents marqués anonymes : ils passent par des relais du réseau Tribler, qui cachent votre adresse. " +
                "Aucun circuit n'est construit tant qu'aucun torrent n'en a besoin.",
            { it.triblerTunnels }, { b, v -> b.copy(triblerTunnels = v) },
        )
        num("triblerHops", S.DISCOVERY, "Relais d'un torrent anonyme", "1 comme Tribler ; chaque relais en plus cache mieux mais divise la vitesse.", "", 1, 3, { it.triblerHops }, { b, v -> b.copy(triblerHops = v) })
        bool("triblerAnonymousByDefault", S.DISCOVERY, "Nouveaux torrents anonymes",
            "Chaque nouveau torrent passe par les tunnels, sauf avis contraire à l'ajout. Jamais un torrent privé.",
            { it.triblerAnonymousByDefault }, { b, v -> b.copy(triblerAnonymousByDefault = v) },
        )
        bool("triblerRelay", S.DISCOVERY, "Relayer pour les autres",
            "Transporte les circuits chiffrés d'autres utilisateurs de Tribler (vous ne voyez ni leur contenu ni leur destination). Consomme du débit et de la batterie.",
            { it.triblerRelay }, { b, v -> b.copy(triblerRelay = v) },
        )
        bool("triblerExit", S.DISCOVERY, "Nœud de sortie pour les autres",
            "Le trafic d'autres utilisateurs sort sur Internet depuis VOTRE adresse : c'est vous que l'on voit. À n'activer qu'en connaissance de cause.",
            { it.triblerExit }, { b, v -> b.copy(triblerExit = v) },
        )
        bool("triblerRelayWifiCharging", S.DISCOVERY, "Relais seulement en Wi-Fi et en charge", "Relais et sortie s'arrêtent en données mobiles ou sur batterie.", { it.triblerRelayWifiCharging }, { b, v -> b.copy(triblerRelayWifiCharging = v) })
        num("triblerRelayCeilingKiB", S.DISCOVERY, "Plafond du relais",
            "Débit moyen sur une minute porté pour les autres ; au-delà, aucun nouveau circuit pendant 5 min. 0 : sans plafond.",
            "Kio/s", 0, 100_000, { it.triblerRelayCeilingKiB }, { b, v -> b.copy(triblerRelayCeilingKiB = v) },
        )
        bool("triblerSearchThroughTunnels", S.DISCOVERY, "Recherches Tribler par un circuit",
            "Quand les tunnels ont un circuit, une recherche Tribler part par lui, avec une clé tirée pour elle : les pairs voient ses mots, pas votre adresse.",
            { it.triblerSearchThroughTunnels }, { b, v -> b.copy(triblerSearchThroughTunnels = v) },
        )
        bool("webtorrent", S.DISCOVERY, "WebTorrent (pairs des navigateurs)",
            "Échange aussi avec les essaims WebTorrent des navigateurs (WebRTC), par les trackers wss://. " +
                "Coupé en mode anonyme et derrière un proxy des pairs ou des trackers : une connexion WebRTC montrerait l'adresse du téléphone.",
            { it.webtorrent }, { b, v -> b.copy(webtorrent = v) },
        )
        bool("addWebTorrentTrackers", S.DISCOVERY, "Trackers WebTorrent publics",
            "Ajoute aux torrents publics les trackers WebTorrent en service (liste vérifiée chaque jour) pour rencontrer " +
                "les pairs des navigateurs. Jamais aux torrents privés, aux torrents I2P ni en mode anonyme.",
            { it.addWebTorrentTrackers }, { b, v -> b.copy(addWebTorrentTrackers = v) },
        )
        num(
            "webtorrentOffers", S.DISCOVERY, "WebTorrent : offres par annonce",
            "Connexions WebRTC proposées au plus à chaque annonce à un tracker WebTorrent. " +
                "48 au plus par annonce et 1 024 en attente tous torrents confondus : l'appli en propose moins quand les places manquent.",
            "", 1, 100, { it.webtorrentOffers }, { b, v -> b.copy(webtorrentOffers = v) },
        )
        num("webtorrentTimeoutSeconds", S.DISCOVERY, "WebTorrent : délai de connexion", "", "s", 5, 3600, { it.webtorrentTimeoutSeconds }, { b, v -> b.copy(webtorrentTimeoutSeconds = v) })
        text("webtorrentStunServer", S.DISCOVERY, "WebTorrent : serveur STUN", "hôte:port. Sert à traverser les box (NAT) pour les connexions WebRTC.", { it.webtorrentStunServer }, { b, v -> b.copy(webtorrentStunServer = v.trim()) })
        text("webtorrentStunFallbacks", S.DISCOVERY, "WebTorrent : serveurs STUN de repli",
            "hôte:port séparés par des virgules. Tant que le serveur STUN ci-dessus ne répond pas (contrôle toutes les 30 min et à chaque changement de réseau), " +
                "l'appli prend le premier de ces serveurs qui répond, puis revient au vôtre dès qu'il répond. Vide : jamais de repli.",
            get = { it.webtorrentStunFallbacks.joinToString(",") }, set = { b, v -> b.copy(webtorrentStunFallbacks = v.split(',').map { it.trim() }.filter { it.isNotEmpty() }) },
        )
        bool("pex", S.DISCOVERY, "PEX", "Les pairs s'échangent leurs listes de pairs.", { it.pex }, { b, v -> b.copy(pex = v) })
        bool("lsd", S.DISCOVERY, "LSD (découverte locale)", "Trouve les pairs du même réseau local, sans passer par Internet.", { it.lsd }, { b, v -> b.copy(lsd = v) })
        num(
            "lsdIntervalSeconds", S.DISCOVERY, "Intervalle des annonces locales",
            "Secondes entre deux annonces d'un torrent sur le réseau local (LSD). Une par minute au plus.",
            "s", 60, 3_600, { it.lsdIntervalSeconds }, { b, v -> b.copy(lsdIntervalSeconds = v) },
        )
        num(
            "autoScrapeIntervalSeconds", S.DISCOVERY, "Scrape des torrents en file",
            "Secondes entre deux demandes du nombre de sources d'un torrent en file d'attente : la file s'en sert pour choisir le suivant.",
            "s", 60, 86_400, { it.autoScrapeIntervalSeconds }, { b, v -> b.copy(autoScrapeIntervalSeconds = v) },
        )
        num(
            "autoScrapeMinIntervalSeconds", S.DISCOVERY, "Scrape : délai minimal par tracker",
            "Un même tracker n'est jamais redemandé plus tôt, quel que soit le nombre de torrents en file.",
            "s", 60, 86_400, { it.autoScrapeMinIntervalSeconds }, { b, v -> b.copy(autoScrapeMinIntervalSeconds = v) },
        )
        bool(
            "dhtPreferVerifiedNodeIds", S.DISCOVERY, "DHT : nœuds vérifiés d'abord (BEP 42)",
            "Garde en priorité les nœuds dont l'identifiant correspond à l'adresse : plus difficile à empoisonner.",
            { it.dhtPreferVerifiedNodeIds }, { b, v -> b.copy(dhtPreferVerifiedNodeIds = v) },
        )
        bool(
            "dhtEnforceNodeId", S.DISCOVERY, "DHT : nœuds vérifiés seulement (BEP 42)",
            "Écarte tout nœud dont l'identifiant ne correspond pas à l'adresse. Plus sûr, mais quelques nœuds honnêtes sont perdus.",
            { it.dhtEnforceNodeId }, { b, v -> b.copy(dhtEnforceNodeId = v) },
        )
        bool(
            "dhtIgnoreDarkInternet", S.DISCOVERY, "DHT : ignorer les adresses inutilisées",
            "Écarte les nœuds annoncés sur des adresses que personne ne devrait utiliser.",
            { it.dhtIgnoreDarkInternet }, { b, v -> b.copy(dhtIgnoreDarkInternet = v) },
        )
        num("dhtMaxTorrents", S.DISCOVERY, "DHT : torrents gardés pour les autres nœuds",
            "Torrents dont la DHT garde les annonces pour les autres nœuds (libtorrent : 2 000). Ne change pas ce qu'entend l'index DHT " +
                "(une annonce lui parvient avant d'être gardée) : donne de meilleures réponses aux autres nœuds, qui nous gardent alors dans leurs tables. " +
                "La limite atteinte, les annonces de nouveaux torrents sont ignorées ; chaque pair s'efface 45 minutes après sa dernière annonce. " +
                "Au-delà de 100 000 pairs gardés (environ 4 Mo, jusqu'au double avec la réserve des listes, moins sur un téléphone à peu de mémoire), l'appli freine d'elle-même la croissance en abaissant cette limite " +
                "et la suivante, puis les rétablit. En données mobiles ou sur une connexion faible, 2 000 au plus : les nouvelles annonces sont refusées, " +
                "celles déjà gardées s'effacent en 45 minutes au plus.",
            "", BtSettings.DHT_MAX_TORRENTS_RANGE.first, BtSettings.DHT_MAX_TORRENTS_RANGE.last, { it.dhtMaxTorrents }, { b, v -> b.copy(dhtMaxTorrents = v) },
        )
        num("dhtMaxPeers", S.DISCOVERY, "DHT : pairs gardés par torrent",
            "Pairs gardés pour chaque torrent annoncé chez nous, IPv4 et IPv6 chacun (libtorrent : 500). Environ 40 octets par pair. " +
                "Une réponse DHT en donne au plus « Pairs par réponse DHT ». En données mobiles ou sur une connexion faible, 500 au plus.",
            "pairs", BtSettings.DHT_MAX_PEERS_RANGE.first, BtSettings.DHT_MAX_PEERS_RANGE.last, { it.dhtMaxPeers }, { b, v -> b.copy(dhtMaxPeers = v) },
        )
        num("dhtMaxDhtItems", S.DISCOVERY, "DHT : éléments gardés (BEP 44)",
            "Éléments que la DHT garde pour les autres nœuds (libtorrent : 700), limite appliquée à la table des éléments fixes et à celle des " +
                "modifiables chacune. Environ 1,2 à 1,3 Ko par élément : quelque 5 Mo à 2 000 quand les deux sont pleines. " +
                "En données mobiles ou sur une connexion faible, 700 au plus : seuls les nouveaux éléments sont refusés.",
            "", BtSettings.DHT_MAX_ITEMS_RANGE.first, BtSettings.DHT_MAX_ITEMS_RANGE.last, { it.dhtMaxDhtItems }, { b, v -> b.copy(dhtMaxDhtItems = v) },
        )
        bool("announceToAllTrackers", S.DISCOVERY, "Annoncer à tous les trackers", "Contacte tous les trackers en même temps au lieu d'un seul.", { it.announceToAllTrackers }, { b, v -> b.copy(announceToAllTrackers = v) })
        bool("announceToAllTiers", S.DISCOVERY, "Annoncer à tous les niveaux", "", { it.announceToAllTiers }, { b, v -> b.copy(announceToAllTiers = v) })
        bool("preferUdpTrackers", S.DISCOVERY, "Trackers UDP en priorité", "Plus légers que HTTP.", { it.preferUdpTrackers }, { b, v -> b.copy(preferUdpTrackers = v) })
        num("numWant", S.DISCOVERY, "Pairs demandés à chaque tracker", "", "", 10, 1000, { it.numWant }, { b, v -> b.copy(numWant = v) })
        num("maxWebSeedConnections", S.DISCOVERY, "Web seeds par torrent", "Serveurs HTTP utilisés en même temps pour un torrent.", "", 0, 100, { it.maxWebSeedConnections }, { b, v -> b.copy(maxWebSeedConnections = v) })
        num("maxConcurrentHttpAnnounces", S.DISCOVERY, "Annonces HTTP simultanées", "", "", 1, 1000, { it.maxConcurrentHttpAnnounces }, { b, v -> b.copy(maxConcurrentHttpAnnounces = v) })
        num("stopTrackerTimeout", S.DISCOVERY, "Délai d'annonce d'arrêt", "Temps laissé aux trackers pour prendre note de l'arrêt d'un torrent.", "s", 0, 60, { it.stopTrackerTimeout }, { b, v -> b.copy(stopTrackerTimeout = v) })
        bool("addFallbackTrackers", S.DISCOVERY, "Trackers publics", "Ajoute à chaque torrent public, dès son ajout, tous les trackers publics en service (toutes les listes publiques, vérifiées chaque jour par notre robot, puis par le téléphone). Jamais aux torrents privés.", { it.addFallbackTrackers }, { b, v -> b.copy(addFallbackTrackers = v) })
        text("fallbackTrackersUrl", S.DISCOVERY, "Liste de trackers personnelle (URL)", "Une liste de plus, en HTTPS, lue une fois par jour et ajoutée aux torrents publics comme les autres.", { it.fallbackTrackersUrl }, { b, v -> b.copy(fallbackTrackersUrl = v.trim()) })
        bool("publicTrackersHttp", S.DISCOVERY, "Trackers publics HTTP et HTTPS", "En plus des trackers UDP. Un serveur qui répond aussi en UDP n'est contacté qu'en UDP (mêmes pairs, quatre fois moins de données).", { it.publicTrackersHttp }, { b, v -> b.copy(publicTrackersHttp = v) })
        bool("publicTrackersI2p", S.DISCOVERY, "Trackers publics I2P", "Quand I2P est en marche. Sans « torrents mixtes », seulement sur les torrents I2P.", { it.publicTrackersI2p }, { b, v -> b.copy(publicTrackersI2p = v) })
        bool("publicTrackersIpv6", S.DISCOVERY, "Trackers publics IPv6", "Les trackers joignables seulement en IPv6, quand le téléphone a une adresse IPv6.", { it.publicTrackersIpv6 }, { b, v -> b.copy(publicTrackersIpv6 = v) })
        bool("publicTrackersYggdrasil", S.DISCOVERY, "Trackers publics Yggdrasil", "Quand une appli Yggdrasil donne au téléphone une adresse 200::/7.", { it.publicTrackersYggdrasil }, { b, v -> b.copy(publicTrackersYggdrasil = v) })
        bool("publicTrackersRest", S.DISCOVERY, "Mise au repos des trackers inutiles", "Un tracker public qui ne connaît personne pour un torrent après 3 annonces se repose 24 h pour ce torrent seulement, et revient tout de suite si le torrent manque de pairs. Jamais un tracker qui connaît le torrent, jamais pour un torrent que tu partages seul. Aucun pair perdu.", { it.publicTrackersRest }, { b, v -> b.copy(publicTrackersRest = v) })
        bool("harvestTrackers", S.DISCOVERY, "Récolte de trackers", "Les trackers trouvés dans les torrents et les magnets publics sont testés par le téléphone, puis ajoutés aux autres torrents s'ils fonctionnent honnêtement.", { it.harvestTrackers }, { b, v -> b.copy(harvestTrackers = v) })
        bool("publicTrackersOnCreate", S.DISCOVERY, "Trackers publics dans les torrents créés", "Un torrent public créé ici contient tous les trackers publics en service, un par niveau.", { it.publicTrackersOnCreate }, { b, v -> b.copy(publicTrackersOnCreate = v) })
        num("boostBelowPeers", S.DISCOVERY, "Relancer sous ce nombre de pairs", "Un torrent qui a moins de pairs est réannoncé partout.", "pairs", 0, 1000, { it.boostBelowPeers }, { b, v -> b.copy(boostBelowPeers = v) })
        num("boostIntervalMinutes", S.DISCOVERY, "Intervalle entre deux relances", "", "min", 1, 120, { it.boostIntervalMinutes }, { b, v -> b.copy(boostIntervalMinutes = v) })
        bool("reannounceOnIpChange", S.DISCOVERY, "Réannoncer quand l'adresse IP change", "Utile en passant du Wi-Fi aux données mobiles.", { it.reannounceOnIpChange }, { b, v -> b.copy(reannounceOnIpChange = v) })
        bool("validateHttpsTrackers", S.DISCOVERY, "Valider le certificat des trackers HTTPS", "Le certificat des trackers et web seeds HTTPS est vérifié avec le magasin du système.", { it.validateHttpsTrackers }, { b, v -> b.copy(validateHttpsTrackers = v) })
        bool("ssrfMitigation", S.DISCOVERY, "Protection SSRF", "Empêche un tracker de faire contacter des adresses du réseau local.", { it.ssrfMitigation }, { b, v -> b.copy(ssrfMitigation = v) })

        // Rates
        num("downloadLimit", S.RATES, "Réception max.", "0 = illimité.", "Kio/s", 0, BtSettings.RATE_MAX, { it.downloadLimit }, { b, v -> b.copy(downloadLimit = v) }, scale = 1024)
        num("uploadLimit", S.RATES, "Envoi max.", "0 = illimité.", "Kio/s", 0, BtSettings.RATE_MAX, { it.uploadLimit }, { b, v -> b.copy(uploadLimit = v) }, scale = 1024)
        bool("altSpeed", S.RATES, "Vitesse réduite (tortue)", "Applique les limites réduites ci-dessous tout de suite.", { it.altSpeed }, { b, v -> b.copy(altSpeed = v) })
        num("altDownloadLimit", S.RATES, "Vitesse réduite : réception", "0 = illimité.", "Kio/s", 0, BtSettings.RATE_MAX, { it.altDownloadLimit }, { b, v -> b.copy(altDownloadLimit = v) }, scale = 1024)
        num("altUploadLimit", S.RATES, "Vitesse réduite : envoi", "0 = illimité.", "Kio/s", 0, BtSettings.RATE_MAX, { it.altUploadLimit }, { b, v -> b.copy(altUploadLimit = v) }, scale = 1024)
        bool("schedule", S.RATES, "Planificateur", "Active la vitesse réduite sur une plage horaire (écran Outils pour les jours et heures).", { it.schedule.enabled }, { b, v -> b.copy(schedule = b.schedule.copy(enabled = v)) })
        bool("autoUploadLimit", S.RATES, "Limite d'envoi automatique", "Quand le partage sature votre ligne montante (ADSL, 4G), tout ralentit, même vos téléchargements. Le délai vers des nœuds DHT le montre : l'envoi est alors réduit juste assez pour que la ligne respire, puis remonté peu à peu. Ne descend jamais sous 16 Kio/s. S'ajoute à votre propre limite.", { it.autoUploadLimit }, { b, v -> b.copy(autoUploadLimit = v) })
        bool("rateLimitIpOverhead", S.RATES, "Compter le surcoût du protocole", "Les limites incluent les en-têtes TCP/IP.", { it.rateLimitIpOverhead }, { b, v -> b.copy(rateLimitIpOverhead = v) })
        bool("limitLanPeers", S.RATES, "Limiter aussi le réseau local", "Par défaut, les échanges avec les appareils de votre propre réseau (même box, même Wi-Fi) ne sont pas bridés. Activez pour que les limites de vitesse s'appliquent à eux aussi.", { it.limitLanPeers }, { b, v -> b.copy(limitLanPeers = v) })
        choice("choker", S.RATES, "Algorithme d'envoi (téléchargement)", "Par débit : récompense les pairs qui nous envoient vite.", Choker.entries.toTypedArray(), listOf("Nombre fixe d'envois", "Par débit"), { it.choker }, { b, v -> b.copy(choker = v) })
        choice("seedChoker", S.RATES, "Algorithme d'envoi (partage)", "", SeedChoker.entries.toTypedArray(), listOf("Tourniquet", "Envoi le plus rapide", "Anti-sangsue"), { it.seedChoker }, { b, v -> b.copy(seedChoker = v) })

        // Queue
        bool("queueing", S.QUEUE, "File d'attente", "Limite le nombre de torrents actifs en même temps.", { it.queueing }, { b, v -> b.copy(queueing = v) })
        num("activeDownloads", S.QUEUE, "Téléchargements actifs max.", "", "", 1, ActiveLimits.CEILING, { it.activeDownloads }, { b, v -> b.copy(activeDownloads = v) })
        num("activeSeeds", S.QUEUE, "Partages actifs max.", "", "", 1, ActiveLimits.CEILING, { it.activeSeeds }, { b, v -> b.copy(activeSeeds = v) })
        num("activeLimit", S.QUEUE, "Torrents actifs max.", "", "", 1, ActiveLimits.CEILING, { it.activeLimit }, { b, v -> b.copy(activeLimit = v) })
        bool("ignoreSlowTorrents", S.QUEUE, "Ne pas compter les torrents lents", "Un torrent lent ne bloque pas la file.", { it.ignoreSlowTorrents }, { b, v -> b.copy(ignoreSlowTorrents = v) })
        num("slowDownRate", S.QUEUE, "Seuil de lenteur en réception", "", "Kio/s", 0, 100_000 * 1024, { it.slowDownRate }, { b, v -> b.copy(slowDownRate = v) }, scale = 1024)
        num("slowUpRate", S.QUEUE, "Seuil de lenteur en envoi", "", "Kio/s", 0, 100_000 * 1024, { it.slowUpRate }, { b, v -> b.copy(slowUpRate = v) }, scale = 1024)
        bool("prioritizePartialPieces", S.QUEUE, "Finir les pièces entamées d'abord", "Rend les fichiers rares utilisables plus vite.", { it.prioritizePartialPieces }, { b, v -> b.copy(prioritizePartialPieces = v) })
        bool("pieceExtentAffinity", S.QUEUE, "Pièces voisines groupées", "Moins d'accès disque dispersés.", { it.pieceExtentAffinity }, { b, v -> b.copy(pieceExtentAffinity = v) })
        bool("strictEndGame", S.QUEUE, "Fin de partie stricte", "Demande les dernières pièces à plusieurs pairs pour finir plus vite.", { it.strictEndGame }, { b, v -> b.copy(strictEndGame = v) })
        num("wholePiecesThreshold", S.QUEUE, "Seuil de pièces entières", "Un pair qui envoie une pièce plus vite que ce délai la reçoit en entier.", "s", 1, 600, { it.wholePiecesThreshold }, { b, v -> b.copy(wholePiecesThreshold = v) })
        num("maxOutRequestQueue", S.QUEUE, "File de requêtes par pair", "Plus grand = meilleur débit sur les liaisons rapides.", "", 10, 10000, { it.maxOutRequestQueue }, { b, v -> b.copy(maxOutRequestQueue = v) })
        bool("autoSequential", S.QUEUE, "Séquentiel automatique", "Passe en séquentiel quand l'essaim est très bien fourni.", { it.autoSequential }, { b, v -> b.copy(autoSequential = v) })
        bool("firstLastPiecesFirst", S.QUEUE, "Premiers et derniers morceaux d'abord", "Télécharge d'abord le début et la fin de chaque fichier voulu (environ 1 %) : aperçu d'une vidéo et lecture du sommaire d'une archive bien plus tôt. Le reste suit l'ordre « le plus rare d'abord ».", { it.firstLastPiecesFirst }, { b, v -> b.copy(firstLastPiecesFirst = v) })
        num("maxPeerlistSize", S.QUEUE, "Pairs mémorisés par torrent", "", "", 100, 100_000, { it.maxPeerlistSize }, { b, v -> b.copy(maxPeerlistSize = v) })
        num("peerTurnover", S.QUEUE, "Rotation des pairs", "Part des pairs remplacés à chaque intervalle quand le torrent n'atteint pas son débit, pour en essayer de plus rapides.", "%", 0, 100, { it.peerTurnover }, { b, v -> b.copy(peerTurnover = v) })
        num("peerTurnoverCutoff", S.QUEUE, "Rotation : seuil", "Pas de rotation au-dessus de ce pourcentage du débit maximal.", "%", 0, 100, { it.peerTurnoverCutoff }, { b, v -> b.copy(peerTurnoverCutoff = v) })
        num("peerTurnoverIntervalSeconds", S.QUEUE, "Rotation : intervalle", "", "s", 10, 86400, { it.peerTurnoverIntervalSeconds }, { b, v -> b.copy(peerTurnoverIntervalSeconds = v) })
        bool("suggestPieces", S.QUEUE, "Suggérer des pièces aux pairs", "Propose aux pairs les pièces déjà en mémoire : moins de lectures disque en partage.", { it.suggestPieces }, { b, v -> b.copy(suggestPieces = v) })
        num("predictivePieceAnnounceMs", S.QUEUE, "Annonce anticipée des pièces", "Annonce une pièce un peu avant la fin de son écriture. 0 = désactivé.", "ms", 0, 10000, { it.predictivePieceAnnounceMs }, { b, v -> b.copy(predictivePieceAnnounceMs = v) })

        // Disk
        choice("diskIo", S.DISK, "Accès au disque", "pread multi-fils : lectures, écritures et vérifications en parallèle (le plus rapide). Mono-fil : solution de secours si un stockage pose problème. Pris en compte au prochain démarrage du moteur.", DiskIo.entries.toTypedArray(), listOf("pread multi-fils", "Mono-fil (secours)"), { it.diskIo }, { b, v -> b.copy(diskIo = v) })
        num("aioThreads", S.DISK, "Threads disque", "Utilisés par l'accès pread multi-fils.", "", 1, 64, { it.aioThreads }, { b, v -> b.copy(aioThreads = v) })
        num("hashingThreads", S.DISK, "Threads de vérification", "0 = automatique : un par cœur du processeur (8 au plus). La vérification d'un torrent va presque d'autant plus vite. Mesuré sur 4 cœurs : 555 Mo/s avec 1, 1 834 Mo/s avec 4.", "", 0, 32, { it.hashingThreads }, { b, v -> b.copy(hashingThreads = v) })
        num("maxQueuedDiskMiB", S.DISK, "File d'écriture max.", "", "Mio", 1, BtSettings.QUEUED_DISK_MAX_MIB, { it.maxQueuedDiskMiB.coerceAtMost(BtSettings.QUEUED_DISK_MAX_MIB) }, { b, v -> b.copy(maxQueuedDiskMiB = v) })
        num("checkingMemBlocks", S.DISK, "Mémoire de vérification", "En blocs de 16 Kio.", "blocs", 16, 65536, { it.checkingMemBlocks }, { b, v -> b.copy(checkingMemBlocks = v) })
        num("sendBufferKiB", S.DISK, "Tampon d'envoi", "", "Kio", 16, 65536, { it.sendBufferKiB }, { b, v -> b.copy(sendBufferKiB = v) })
        num("sendBufferLowKiB", S.DISK, "Seuil bas du tampon d'envoi", "", "Kio", 1, 16384, { it.sendBufferLowKiB }, { b, v -> b.copy(sendBufferLowKiB = v) })
        num("sendBufferFactor", S.DISK, "Facteur du tampon d'envoi", "", "%", 1, 1000, { it.sendBufferFactor }, { b, v -> b.copy(sendBufferFactor = v) })
        num("filePoolSize", S.DISK, "Fichiers ouverts max.", "", "", 10, 5000, { it.filePoolSize }, { b, v -> b.copy(filePoolSize = v) })
        bool("preallocate", S.DISK, "Préallouer les fichiers", "Réserve tout de suite la taille complète des nouveaux fichiers : moins de fragmentation, et un disque plein se voit dès l'ajout.", { it.preallocate }, { b, v -> b.copy(preallocate = v) })
        num("closeFileIntervalSeconds", S.DISK, "Fermeture périodique des fichiers", "Ferme le fichier ouvert depuis le plus longtemps toutes les N secondes. 0 = jamais.", "s", 0, 3600, { it.closeFileIntervalSeconds }, { b, v -> b.copy(closeFileIntervalSeconds = v) })
        num("resumeSaveIntervalMinutes", S.DISK, "Sauvegarde de la reprise", "Fréquence d'enregistrement de l'avancement des torrents modifiés.", "min", 1, 120, { it.resumeSaveIntervalMinutes }, { b, v -> b.copy(resumeSaveIntervalMinutes = v) })
        bool("recheckOnCompletion", S.DISK, "Revérifier à la fin du téléchargement", "Relit tout le torrent une fois terminé pour confirmer qu'il est intact.", { it.recheckOnCompletion }, { b, v -> b.copy(recheckOnCompletion = v) })
        bool("checkFreeSpace", S.DISK, "Surveiller l'espace libre", "Prévient avant d'ajouter un torrent qui ne tient pas, et met les téléchargements en pause sous le seuil (le partage continue).", { it.checkFreeSpace }, { b, v -> b.copy(checkFreeSpace = v) })
        num("minFreeSpaceMiB", S.DISK, "Espace libre minimal", "", "Mio", 0, 1_048_576, { it.minFreeSpaceMiB }, { b, v -> b.copy(minFreeSpaceMiB = v) })

        // Seeding
        num("shareRatioPercent", S.SEEDING, "Ratio cible", "Arrête de partager les torrents de la file à ce ratio. 0 = jamais.", "%", 0, 100_000, { (it.shareRatioLimit * 100).toInt() }, { b, v -> b.copy(shareRatioLimit = v / 100f) })
        num("seedTimeLimitMinutes", S.SEEDING, "Durée de partage max.", "0 = sans limite.", "min", 0, 5_256_000, { it.seedTimeLimitMinutes }, { b, v -> b.copy(seedTimeLimitMinutes = v) })

        // Security
        choice("encryption", S.SECURITY, "Chiffrement", "Obligatoire : moins de pairs, mais trafic plus difficile à brider ou inspecter.", Encryption.entries.toTypedArray(), listOf("Désactivé", "Préféré", "Obligatoire"), { it.encryption }, { b, v -> b.copy(encryption = v) })
        bool("anonymousMode", S.SECURITY, "Mode anonyme",
            "Masque le nom et la version du client et coupe WebTorrent (WebRTC). À laisser coupé avec les trackers privés : " +
                "ils refusent souvent un client sans nom.",
            { it.anonymousMode }, { b, v -> b.copy(anonymousMode = v) },
        )
        choice("proxyType", S.SECURITY, "Proxy", "Fait passer le trafic par un serveur intermédiaire. I2P : réseau anonyme via un routeur I2P (SAM).", ProxyType.entries.toTypedArray(), listOf("Aucun", "SOCKS4", "SOCKS5", "HTTP", "I2P (SAM)"), { it.proxyType }, { b, v -> b.copy(proxyType = v) })
        text("proxyHost", S.SECURITY, "Proxy : adresse", "", { it.proxyHost }, { b, v -> b.copy(proxyHost = v.trim()) })
        num("proxyPort", S.SECURITY, "Proxy : port", "", "", 0, 65535, { it.proxyPort }, { b, v -> b.copy(proxyPort = v) })
        text("proxyUser", S.SECURITY, "Proxy : identifiant", "", { it.proxyUser }, { b, v -> b.copy(proxyUser = v) })
        text("proxyPassword", S.SECURITY, "Proxy : mot de passe", "", { it.proxyPassword }, { b, v -> b.copy(proxyPassword = v) }, secret = true)
        bool("proxyPeers", S.SECURITY, "Proxy pour les pairs", "", { it.proxyPeers }, { b, v -> b.copy(proxyPeers = v) })
        bool("proxyTrackers", S.SECURITY, "Proxy pour les trackers", "", { it.proxyTrackers }, { b, v -> b.copy(proxyTrackers = v) })
        bool("proxyHostnames", S.SECURITY, "Résoudre les noms via le proxy", "Évite les fuites DNS.", { it.proxyHostnames }, { b, v -> b.copy(proxyHostnames = v) })
        bool("ipFilterEnabled", S.SECURITY, "Filtre IP", "Bloque les adresses de la liste chargée (écran Outils).", { it.ipFilterEnabled }, { b, v -> b.copy(ipFilterEnabled = v) })
        text("ipFilterUrl", S.SECURITY, "Filtre IP : adresse de la liste", "HTTPS. Formats eMule .dat, PeerGuardian .p2p ou CIDR, éventuellement compressés en gzip.", { it.ipFilterUrl }, { b, v -> b.copy(ipFilterUrl = v.trim()) })
        bool("applyIpFilterToTrackers", S.SECURITY, "Filtre IP aussi pour les trackers", "", { it.applyIpFilterToTrackers }, { b, v -> b.copy(applyIpFilterToTrackers = v) })
        bool("banOverDownloaders", S.SECURITY, "Bannir les pairs qui téléchargent sans fin", "Un pair qui a reçu plus d'une fois et demie le torrent entier tout en annonçant moins de la moitié ment ou jette les données : banni 3 h. Un pair qui t'a envoyé quoi que ce soit n'est jamais touché.", { it.banOverDownloaders }, { b, v -> b.copy(banOverDownloaders = v) })
        bool("i2pBuiltIn", S.SECURITY, "Routeur I2P intégré", "Fait tourner un routeur I2P (i2pd) dans l'appli : torrents I2P sans autre appli. Le premier démarrage prend quelques minutes, le temps de rejoindre le réseau.", { it.i2pBuiltIn }, { b, v -> b.copy(i2pBuiltIn = v) })
        bool("i2pMixed", S.SECURITY, "I2P : torrents mixtes", "Un torrent présent sur I2P et sur Internet prend ses sources des deux côtés : plus de sources, mais ton adresse est visible côté Internet.", { it.i2pMixed }, { b, v -> b.copy(i2pMixed = v) })
        bool("i2pDht", S.SECURITY, "I2P : DHT", "La DHT d'i2psnark (le client BitTorrent d'I2P) : des pairs I2P même sans tracker I2P. Demande un routeur SAM 3.3 sur ce téléphone (le routeur intégré l'est).", { it.i2pDht }, { b, v -> b.copy(i2pDht = v) })
        bool(
            "i2pCatalogue", S.SECURITY, "I2P : catalogue des torrents",
            "Lit la liste complète des torrents des trackers ouverts d'I2P et les torrents entendus sur la DHT I2P, " +
                "puis leurs fichiers par I2P : ils se cherchent dans « Catalogue I2P ». " +
                "En Wi-Fi seulement, sauf si l'index DHT peut tourner en données mobiles.",
            { it.i2pCatalogue }, { b, v -> b.copy(i2pCatalogue = v) },
        )
        num("i2pBandwidthKBps", S.SECURITY, "I2P : débit du routeur", "", "Ko/s", 12, 100_000, { it.i2pBandwidthKBps }, { b, v -> b.copy(i2pBandwidthKBps = v) })
        num("i2pSharePercent", S.SECURITY, "I2P : part pour les autres", "Part du débit qui relaie les tunnels des autres utilisateurs d'I2P.", "%", 0, 100, { it.i2pSharePercent }, { b, v -> b.copy(i2pSharePercent = v) })
        bool("i2pTransit", S.SECURITY, "I2P : relayer pour les autres", "Le réseau I2P vit de ces relais. Coupé : moins de données et de batterie, mais tunnels un peu moins bons.", { it.i2pTransit }, { b, v -> b.copy(i2pTransit = v) })
        num("i2pInboundQuantity", S.SECURITY, "I2P : tunnels entrants", "Plus de tunnels = plus de débit, un peu plus de charge.", "", 1, 16, { it.i2pInboundQuantity }, { b, v -> b.copy(i2pInboundQuantity = v) })
        num("i2pOutboundQuantity", S.SECURITY, "I2P : tunnels sortants", "", "", 1, 16, { it.i2pOutboundQuantity }, { b, v -> b.copy(i2pOutboundQuantity = v) })
        num("i2pInboundLength", S.SECURITY, "I2P : sauts des tunnels entrants", "Plus de sauts = plus d'anonymat, moins de débit (3 conseillé, 0 = sans anonymat). Pris en compte à la reconnexion au routeur.",
            "", 0, 7, { it.i2pInboundLength }, { b, v -> b.copy(i2pInboundLength = v) },
        )
        num("i2pOutboundLength", S.SECURITY, "I2P : sauts des tunnels sortants", "0 = aucun relais, donc sans anonymat (3 conseillé).", "", 0, 7, { it.i2pOutboundLength }, { b, v -> b.copy(i2pOutboundLength = v) })

        // Advanced
        num("alertQueueSize", S.ADVANCED, "File d'alertes du moteur", "", "", 100, 1_000_000, { it.alertQueueSize }, { b, v -> b.copy(alertQueueSize = v) })
    }

    fun search(query: String): List<SettingItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return items.filter { it.label.lowercase().contains(q) || it.help.lowercase().contains(q) || it.section.title.lowercase().contains(q) }
    }
}
