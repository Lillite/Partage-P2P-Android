package fr.lillite.partage.nav

/**
 * The register of every page of the app (cahier OA, OA-5): one stable id, one title, the place
 * where the page lives today, the single place the cahier gives it, the old routes that must keep
 * leading to it (OA-90) and the words the universal search finds it by.
 *
 * Pure Kotlin, no Android type: it is reused as is by the future desktop version and by the JVM
 * tests that check the OA rules (one page, one place; no old route left without a page).
 */
object PageRegistry {

    /** The top-level place a page belongs to: a page of the bar, a network tab, or the app settings. */
    enum class Host(val label: String) {
        HOME("Accueil"), SEARCH("Recherche"), FEED("Flux"), BITTORRENT("BitTorrent"), EMULE("eMule"),
        SETTINGS("Réglages"), HEALTH("Centre de santé"),
    }

    /** Where a page sits: its [host] and the path inside it (sub-tab, family, section), [path] empty for the host itself. */
    data class Place(val host: Host, val path: String = "") {
        override fun toString() = if (path.isEmpty()) host.label else host.label + " › " + path
    }

    /** How a page is opened today. */
    enum class Kind {
        /** A page of the bottom bar or of « Plus » ([AppPage.id] is a `Tabs` id). */
        TAB,

        /** A page opened by `MainViewModel.openSettings(id)`. */
        SETTINGS_ROUTE,

        /** A place the cahier reserves for a page still to come (OA-63): no route yet. */
        PLANNED,
    }

    /**
     * One page. [now] is where it is reached today, [target] the single place of the cahier OA
     * (equal to [now] when the page does not move). [aliases] are old routes that open it too.
     */
    data class AppPage(
        val id: String,
        val title: String,
        val kind: Kind,
        val now: Place,
        val target: Place = now,
        val aliases: Set<String> = emptySet(),
        val keywords: List<String> = emptyList(),
    )

    private val S = Host.SETTINGS
    private val BT = Host.BITTORRENT
    private val EM = Host.EMULE
    private fun route(
        id: String, title: String, now: Place, target: Place = now, aliases: Set<String> = emptySet(), keywords: List<String> = emptyList(),
    ) = AppPage(id, title, Kind.SETTINGS_ROUTE, now, target, aliases, keywords)
    private fun tab(id: String, title: String, place: Place, target: Place = place) = AppPage(id, title, Kind.TAB, place, target)

    /** The eight sections of the BitTorrent catalogue (`SettingItem.Section`), by name, title and family (OA-60). */
    private val btSections = listOf(
        Triple("CONNECTION", "Connexion", "Connexion"),
        Triple("DISCOVERY", "Découverte de pairs", "Connexion"),
        Triple("RATES", "Débits", "Débits"),
        Triple("QUEUE", "Téléchargement et file d'attente", "Débits"),
        Triple("DISK", "Disque et mémoire", "Débits"),
        Triple("SEEDING", "Partage", "Débits"),
        Triple("SECURITY", "Sécurité et confidentialité", "Sécurité"),
        Triple("ADVANCED", "Avancé", "Avancé"),
    )

    /** The sub-tabs of a network tab that hold pages (OA-19, OA-20, OA-61, OA-62). */
    val NETWORK_SUBS = setOf("Réglages", "Outils")

    /** The pages that are a sub-tab itself (its root), not a page shown inside it (OA-19, OA-20, OA-62, OA-23). */
    val SUB_TAB_ROOTS = setOf("bt-reglages", "emule", "emule-outils", "stats")

    /** OA-23, lot 3b: BitTorrent › Statistiques holds the totals (route « stats »); only BitTorrent hosts it. */
    const val BT_STATS = "Statistiques"

    /**
     * The places of the Recherche and Flux tabs a settings route opens since lot 3 (OA-23); the
     * qBittorrent extensions (Sites › Extensions qBittorrent) since lot 3c, from the window of the sites.
     */
    val TAB_PAGES = setOf("Sites › Comptes", "Sites › Extensions qBittorrent", "Liste de souhaits", "Réglages de la recherche › Sources", "Gestion des flux et règles")

    /** Every page, in the order of the inventory of the cahier. */
    val pages: List<AppPage> = buildList {
        // pages of the bar and of « Plus » (Tabs.ALL)
        add(tab("home", "Accueil", Place(Host.HOME)))
        add(tab("search", "Recherche", Place(Host.SEARCH)))
        add(tab("feed", "Flux", Place(Host.FEED)))
        add(tab("torrents", "BitTorrent", Place(BT)))
        add(tab("emule", "eMule", Place(EM)))
        add(tab("settings", "Réglages", Place(S)))
        add(tab("files", "Mes fichiers", Place(Host.HOME, "Mes fichiers")))
        add(tab("transfers", "Tous les transferts", Place(Host.HOME, "Tous les transferts")))

        // the app settings themselves
        // OA-23: « Réseaux et sources » (networks) is spread over its single places; its old route opens this page
        add(
            route(
                "allnetworks", "Tous les réseaux", Place(S), aliases = setOf("networks"),
                keywords = listOf("réseaux", "i2p", "i2pd", "kad", "dht", "activer", "vérifier", "réseaux et sources", "wi-fi uniquement", "connexion instable", "ipv6", "commun à tous les réseaux"),
            ),
        )
        add(route("app", "Application, batterie et stockage", Place(S), keywords = listOf("batterie", "chargeur", "démarrage", "dossier", "thème", "notifications", "dossier de téléchargement", "démarrage automatique")))
        add(route("display", "Apparence et affichage", Place(S),
            keywords = listOf("police", "taille", "échelle", "compact", "accent", "thème", "langue", "anglais", "français", "english", "mode sombre", "couleur", "zoom", "navigateur", "pages web", "exception"),
        ))
        add(route("protection", "Protection", Place(S), keywords = listOf("verrou", "empreinte", "vpn", "traces", "fuite", "chiffré", "code", "code pin", "mot de passe", "verrouillage", "empreinte digitale", "confidentialité")))
        add(route("changes", "Ce que j'ai changé", Place(S), keywords = listOf("modifié", "historique", "défaut", "réglages modifiés", "réinitialiser", "valeurs par défaut")))
        add(route("fullbackup", "Sauvegarde complète", Place(S), keywords = listOf("chiffré", "mot de passe", "automatique")))
        add(route("passage", "Nouveau téléphone et synchronisation", Place(S), keywords = listOf("qr", "transfert", "synchroniser")))
        add(route("netprofiles", "Profils et règles réseau", Place(S), keywords = listOf("wi-fi", "profil", "données mobiles", "vpn")))
        add(route("rules", "Règles automatiques", Place(S), keywords = listOf("si", "alors", "chargeur", "heure")))
        add(
            route(
                "wifi-et-mobile", "Wi-Fi et données mobiles ensemble", Place(S),
                keywords = listOf("wi-fi", "4g", "5g", "données mobiles", "double réseau", "additionner", "vitesse", "forfait", "deux connexions"),
            ),
        )
        add(route("traffic", "Trafic des deux réseaux", Place(S), keywords = listOf("données", "consommation", "mois", "data", "quota", "forfait")))
        add(route("commands", "Commande externe", Place(S), keywords = listOf("tasker", "automate", "intent")))
        add(route("webui", "Interface web", Place(S), keywords = listOf("navigateur", "sonarr", "radarr", "nzb360", "qbittorrent", "api", "https", "clé")))
        add(route("remote-notify", "Notifications à distance", Place(S), keywords = listOf("telegram", "bot", "e-mail", "mail", "smtp", "alerte", "avis")))
        add(route("remote", "Piloter un autre Partage P2P", Place(S), keywords = listOf("tablette", "interface web", "distance")))
        // LG-10: the built-in player's settings, shared by BitTorrent, eMule and « Mes fichiers » (one place, OA-7)
        add(route("player-settings", "Lecteur", Place(S), keywords = listOf("vidéo", "film", "sous-titres", "audio", "vlc", "lecture", "reprise", "gestes", "image dans l'image", "décodage")))
        add(route("files", "Fichiers terminés", Place(S), Place(S, "Fichiers"), keywords = listOf("renommer", "rangement", "extraction", "virustotal", "téléchargements terminés", "renommage")))
        add(route("fingerprint", "Empreintes d'un fichier", Place(S), Place(S, "Fichiers"), keywords = listOf("ed2k", "sha-1", "sha-256", "hash")))
        add(route("space", "Place occupée", Place(S), Place(S, "Fichiers"), keywords = listOf("stockage", "restes", "espace", "espace disque", "mémoire du téléphone", "nettoyer")))
        add(route("trash", "Corbeille", Place(S), Place(S, "Fichiers"), keywords = listOf("restaurer", "supprimés", "poubelle", "supprimer", "fichiers supprimés")))
        // OA-50: the Centre de santé, at the top of Réglages; OA-52: its « Diagnostic » part holds the four pages below
        add(
            route(
                "sante", "Centre de santé", Place(S),
                keywords = listOf(
                    "santé", "état", "réparer", "tout réparer", "ports", "vpn", "batterie", "autorisations", "problème", "ça marche pas",
                    "diagnostic", "ça ne marche pas",
                ),
            ),
        )
        add(
            route(
                "keepalive", "Garder l'appli active", Place(Host.HEALTH, "Diagnostic"),
                keywords = listOf("écran éteint", "optimisation", "batterie", "arrière-plan", "l'appli s'arrête", "tuée en arrière-plan", "optimisation de la batterie"),
            ),
        )
        add(
            route(
                "mesures", "Mesurer la vitesse", Place(Host.HEALTH, "Diagnostic"),
                keywords = listOf("vitesse", "débit", "test de vitesse", "lent", "stockage lent", "carte mémoire", "essai", "speedtest"),
            ),
        )
        // JD-2: one page, opened by its own key and by the keys of the four pages it gathers
        add(
            route(
                "diagnostic", "Journal, plantages et rapports", Place(Host.HEALTH, "Diagnostic"),
                aliases = setOf("journal", "crashes", "health", "bug"),
                keywords = listOf(
                    "journal", "plantage", "bug", "santé", "rapport", "logs", "journaux", "crash", "erreur", "logcat", "rapport de plantage",
                    "signaler un problème", "anomalie", "débogage", "debug",
                ),
            ),
        )
        add(
            route(
                "update", "Mises à jour", Place(S),
                keywords = listOf("version", "installer", "nouvelle version", "apk", "mettre à jour"),
            ),
        )
        add(route("news", "Nouveautés", Place(S), keywords = listOf("quoi de neuf", "versions", "changements", "nouvelle version")))
        add(route("backup", "Sauvegarde des réglages", Place(S), keywords = listOf("exporter", "importer", "json", "sauvegarder", "restaurer")))
        add(route("help", "Aide et glossaire", Place(S), keywords = listOf("glossaire", "id basse", "ratio", "mot", "aide", "comment faire", "explication", "définition", "tutoriel")))
        // OA-80: the plan of the app, computed from this register (AppPlan), next to the help
        add(route("plan", "Plan de l'appli", Place(S), keywords = listOf("plan", "arborescence", "toutes les pages", "carte de l'appli", "où est", "sommaire", "menu", "toutes les pages de l'appli")))
        add(route("origins", "Origines, projets et licences", Place(S), keywords = listOf("licence", "projets", "sources")))
        add(route("library", "Mes fichiers", Place(S), Place(Host.HOME, "Mes fichiers"), keywords = listOf("fichiers téléchargés", "vidéos", "musique", "documents", "images")))
        add(route("transfers", "Tous les transferts", Place(S), Place(Host.HOME, "Tous les transferts"), keywords = listOf("téléchargements", "en cours", "envois", "file d'attente")))

        // pages that belong to a network or another tab (cahier OA, table de correspondance)
        // titled « Réglages eMule », not « eMule » as its header: « eMule » is already the title of the eMule tab
        add(
            route(
                "emule", "Réglages eMule", Place(S), Place(EM, "Réglages"),
                keywords = listOf("serveurs", "kad", "ports", "crédits", "id basse", "données mobiles", "serveurs secondaires", "liste de serveurs", "ed2k", "edonkey", "id haute", "low id"),
            ),
        )
        // OA-62: eMule › Outils, its health page and its assistant (dialogs of the sub-tab)
        add(route("emule-outils", "Outils eMule", Place(EM, "Outils"), keywords = listOf("état d'emule", "santé", "assistant emule", "revoir l'assistant", "correction")))
        add(route("privatetrackers", "Trackers privés", Place(S), Place(Host.SEARCH, "Sites › Comptes"), keywords = listOf("compte", "passkey", "clé api", "identifiants", "connexion au tracker")))
        // OA-23: the search sources of « Réseaux et sources », in the search settings (Tous les réseaux opens them)
        add(
            route(
                "search-sources", "Sources de la recherche", Place(Host.SEARCH, "Réglages de la recherche › Sources"),
                keywords = listOf("sources de recherche", "internet archive", "peertube", "sources publiques", "indexeur", "torznab", "jackett", "prowlarr", "bitmagnet", "flux rss de recherche"),
            ),
        )
        // RS-37: what each source of the search did (answers, mute, blocked, what it alone brings)
        add(route("where", "Où je cherche", Place(Host.SEARCH, "Réglages de la recherche › Où je cherche"), keywords = listOf("sources mortes", "muet", "bloqué", "répond", "ce qu'apporte chaque site", "état des sites")))
        // LD-39: the qBittorrent search plugins, sites of the search like the others
        add(route("qbt-plugins", "Extensions de recherche qBittorrent", Place(S), Place(Host.SEARCH, "Sites › Extensions qBittorrent"), keywords = listOf("qbittorrent", "python", "plugin", "extension", "nova")))
        add(route("wishes", "Liste de souhaits et séries", Place(S), Place(Host.SEARCH, "Liste de souhaits"), keywords = listOf("souhait", "série", "épisode", "envie", "plus tard")))
        add(route("rss", "Flux RSS et téléchargement automatique", Place(S), Place(Host.FEED, "Gestion des flux et règles"), keywords = listOf("rss", "règles", "regex", "épisodes", "flux", "abonnement", "téléchargement automatique")))
        add(route("create", "Créer un torrent", Place(S), Place(BT, "Outils"), keywords = listOf("créer", "fabriquer", "magnet", "v1", "v2", "hybride", "privé", "web seeds", "partage immédiat")))
        add(route("trackers", "Trackers publics", Place(S), Place(BT, "Outils"), keywords = listOf("trackers", "annonces", "listes publiques", "vérifiées chaque jour")))
        add(route("seedbox", "Seedbox", Place(S), Place(BT, "Outils"), keywords = listOf("qbittorrent", "transmission", "deluge", "rtorrent", "flood", "aria2", "synology")))
        // LF-10, LF-11: BEP 46 links followed and published
        add(route("bt-avis", "Notes et avis", Place(S), Place(BT, "Outils"), keywords = listOf("avis", "note", "étoiles", "commentaire", "bep 44")))
        add(route("bt-annuaire-torrents", "Annuaire des torrents", Place(S), Place(BT, "Outils"), keywords = listOf("annuaire", "liste de torrents", "ami", "suivre", "membre")))
        add(route("bt-crossseed", "Cross-seed", Place(S), Place(BT, "Outils"), keywords = listOf("cross-seed", "crossseed", "mêmes fichiers", "tracker privé", "ratio", "partager sans télécharger")))
        add(route("bt-mutable", "Torrents mutables", Place(S), Place(BT, "Outils"), keywords = listOf("bep 46", "btpk", "mutable", "publier", "nouvelle version", "suivre un lien")))
        // LF-20: BiglyBT's chat rooms (the room of each torrent is in its details)
        add(route("bt-irc", "Annonces IRC", Place(BT, "Outils"), keywords = listOf("irc", "annonce", "autodl", "announce", "tracker", "ajout automatique")))
        add(route("bt-chat", "Salons de discussion BiglyBT", Place(BT, "Outils"), keywords = listOf("chat", "discussion", "biglybt", "vuze", "salon", "azmsgsync")))
        // LE-37: drive a qBittorrent or Transmission elsewhere, or another phone running the app
        add(route("remotes", "Clients distants", Place(S), Place(BT, "Outils"), keywords = listOf("qbittorrent", "transmission", "télécommande", "piloter", "nas", "ordinateur", "autre téléphone")))
        add(route("stats", "Statistiques", Place(S), Place(BT, "Statistiques"), keywords = listOf("totaux", "ratio", "depuis toujours", "statistiques")))
        // RS-72: the torrents index as a whole (contents, protection, freshness, browse, export)
        add(route("index", "Index des torrents", Place(S), Place(BT, "Outils"), keywords = listOf("index", "dht", "hors ligne", "exporter", "importer", "morts", "suspects")))
        // LF-1..7: lists of other clients brought in or sent out, a .torrent edited
        add(
            route(
                "bt-import", "Importer et exporter la liste", Place(S), Place(BT, "Outils"),
                keywords = listOf(
                    "qbittorrent", "transmission", "µtorrent", "utorrent", "bt_backup", "resume.dat", "migrer", "exporter", "zip",
                    // RS-113
                    "deluge", "libtorrent", "fastresume", "catalogue",
                ),
            ),
        )
        add(route("bt-edit", "Modifier un .torrent", Place(S), Place(BT, "Outils"), keywords = listOf("éditeur", "trackers", "commentaire", "web seeds", "privé", "source")))
        add(
            route(
                "ipfilter", "Filtre IP et pairs bannis", Place(S), Place(BT, "Réglages › Sécurité"),
                keywords = listOf("peerguardian", "cidr", "blocage", "bannis", "listes emule", "téléchargement automatique", "bloquer", "blocklist", "liste de blocage"),
            ),
        )
        add(route("bt-security", "Sécurité BitTorrent", Place(S), Place(BT, "Réglages › Sécurité"), keywords = listOf("sangsues", "clients bannis", "pays", "listes de blocage", "coupure vpn", "nat-pmp", "état d'i2p")))
        add(route("schedule", "Vitesse réduite et planificateur", Place(S), Place(BT, "Réglages › Automatisation"), keywords = listOf("tortue", "horaires", "planificateur", "jours et heures")))
        add(
            route(
                "bt-automation", "Automatisation BitTorrent", Place(S), Place(BT, "Réglages › Automatisation"),
                keywords = listOf("grille", "semaine", "suppression automatique", "partage intelligent", "torrents bloqués", "trackers par site", "remplacement de trackers"),
            ),
        )
        add(route("organize", "Organisation des téléchargements", Place(S), Place(BT, "Réglages › Automatisation"), keywords = listOf("incomplets", "dossiers surveillés", "catégorie", "motifs d'exclusion", "préréglages", "actions de fin")))
        add(route("bt-rates", "Débits avancés BitTorrent", Place(S), Place(BT, "Réglages › Débits"), keywords = listOf("priorités", "groupes", "µtp", "latence", "test de débit", "données mobiles", "quota", "appels", "chargeur")))
        add(route("raw", "Éditeur brut libtorrent", Place(S), Place(BT, "Réglages › Avancé"), keywords = listOf("libtorrent", "expert", "brut", "moteur")))
        // OA-19: the BitTorrent settings as a whole, the root of BitTorrent › Réglages (Tous les réseaux opens it)
        add(route("bt-reglages", "Réglages BitTorrent", Place(S), Place(BT, "Réglages"), keywords = listOf("bittorrent", "profil", "réglages")))
        btSections.forEach { (id, title, family) ->
            add(route(id, title, Place(S), Place(BT, "Réglages › $family"), keywords = listOf("bittorrent") + BT_SECTION_WORDS[id].orEmpty()))
        }

        // OA-63: the screens of lot 6f of the cahier CX (CX-43, CX-55), reached today from the settings
        // of each network; their single place is the one the cahier reserved
        val portWords = listOf("ports", "upnp", "nat-pmp", "pcp", "box", "redirection", "pare-feu", "tester mes ports")
        add(route("bt-connexion-avancee", "Connexion avancée BitTorrent", Place(S, "Connexion"), Place(BT, "Réglages › Connexion › Connexion avancée"), keywords = portWords + "bittorrent"))
        add(route("emule-connexion-avancee", "Connexion avancée eMule", Place(S, "eMule"), Place(EM, "Réglages › Connexion › Connexion avancée"), keywords = portWords + "emule"))
        add(route("ports-tous-les-reseaux", "État des ports de chaque réseau", Place(S, "Tous les réseaux › État des ports"), keywords = portWords))
    }.map { p -> if (inNetworkTab(p.target)) p.copy(now = p.target) else p }

    /** The ids of the eight BitTorrent sections, in the order of the catalogue. */
    val btSectionIds: List<String> = btSections.map { it.first }

    /** The words of each section of the BitTorrent catalogue, those of its summary first, for the page search fields. */
    private val BT_SECTION_WORDS: Map<String, List<String>>
        get() = mapOf(
            "CONNECTION" to listOf("port", "upnp", "nat-pmp", "tcp", "µtp", "utp", "connexions", "écoute"),
            "DISCOVERY" to listOf("dht", "pex", "lsd", "trackers", "pairs", "torrents pauvres"),
            "RATES" to listOf("limite", "vitesse", "envoi", "réception"),
            "QUEUE" to listOf("torrents actifs", "file d'attente", "pièces", "fin de partie", "téléchargements simultanés"),
            "DISK" to listOf("threads", "cache", "tampons", "écriture"),
            "SEEDING" to listOf("ratio", "durée de partage", "seed"),
            "SECURITY" to listOf("chiffrement", "mode anonyme", "proxy", "socks", "filtre ip"),
            "ADVANCED" to listOf("alertes", "éditeur brut", "libtorrent", "expert"),
        )

    /**
     * OA-6: the families of the Réglages sub-tab of every network, in this order (OA-60). Profil is
     * the network's profile line, at the top of the sub-tab; the others hold its pages.
     */
    val FAMILIES = listOf("Profil", "Connexion", "Débits", "Sécurité", "Automatisation", "Avancé")

    /**
     * OA-22: the hosts that are networks. Each one has its tab, its Outils and its Réglages
     * sub-tab (a page whose place is « Réglages » itself); a future network (IRC, Usenet, DDL,
     * Soulseek…) is added here with them, and the tests refuse it without its Réglages.
     */
    val NETWORK_HOSTS = setOf(Host.BITTORRENT, Host.EMULE)

    /** OA-22: the networks of [NETWORK_HOSTS] that have no Réglages sub-tab in the register (empty when the rule holds). */
    fun networksWithoutSettings(): List<Host> = NETWORK_HOSTS.filter { h -> pages.none { it.target == Place(h, "Réglages") } || tabOf(h) == null }

    /** A network tab and the sub-tab a page opens in ([root]: the sub-tab itself, not a page in it). */
    data class NetworkPlace(val tab: String, val sub: String, val root: Boolean)

    private fun tabOf(h: Host) = when (h) {
        Host.BITTORRENT -> "torrents"
        Host.EMULE -> "emule"
        Host.SEARCH -> "search"
        Host.FEED -> "feed"
        else -> null
    }

    private fun inNetworkTab(p: Place) = when (p.host) {
        Host.BITTORRENT -> p.path.substringBefore(" › ").let { it in NETWORK_SUBS || it == BT_STATS }
        Host.EMULE -> p.path.substringBefore(" › ") in NETWORK_SUBS
        Host.SEARCH, Host.FEED -> p.path in TAB_PAGES
        else -> false
    }

    /**
     * OA-23, OA-24, OA-90: where a settings route opens since lot 3: the network tab and its
     * sub-tab, the Recherche or Flux tab and the place there, or null when the page stays in
     * Réglages (or moves in a later lot).
     */
    fun networkPlace(route: String): NetworkPlace? {
        val p = resolve(route) ?: return null
        if (!inNetworkTab(p.target)) return null
        // Recherche and Flux have no sub-tab of pages: the whole place names what to open there
        if (p.target.host == Host.SEARCH || p.target.host == Host.FEED) return NetworkPlace(tabOf(p.target.host)!!, p.target.path, root = false)
        val sub = p.target.path.substringBefore(" › ")
        // a tool placed in Outils (create, trackers, seedbox) opens itself, not the list of the sub-tab
        return NetworkPlace(tabOf(p.target.host)!!, sub, root = p.id in SUB_TAB_ROOTS)
    }

    /**
     * OA-60: the pages of the Réglages sub-tab of a network, by family, in the order of [FAMILIES]
     * (the sections of the catalogue first in each family, then the other pages). Families with no
     * page are left out.
     */
    fun families(host: Host): List<Pair<String, List<AppPage>>> {
        val mine = pages.filter { it.target.host == host && it.target.path.startsWith("Réglages › ") }
        return FAMILIES.mapNotNull { f ->
            mine.filter { it.target.path.removePrefix("Réglages › ").substringBefore(" › ") == f }
                .sortedBy { if (it.id in btSectionIds) btSectionIds.indexOf(it.id) else btSectionIds.size }
                .takeIf { it.isNotEmpty() }?.let { f to it }
        }
    }

    private val byRoute: Map<String, AppPage> = buildMap {
        pages.filter { it.kind == Kind.SETTINGS_ROUTE }.forEach { p -> put(p.id, p); p.aliases.forEach { put(it, p) } }
    }

    /** The page a settings route (its own id or an old alias) leads to, or null for a route nobody knows (OA-90). */
    fun resolve(route: String): AppPage? = byRoute[route]

    /** Every route `openSettings` must accept: ids and aliases of the settings pages. */
    val routes: Set<String> get() = byRoute.keys

    /** The page of the bar or of « Plus » with this `Tabs` id. */
    fun tab(id: String): AppPage? = pages.firstOrNull { it.kind == Kind.TAB && it.id == id }

    /** The settings pages the universal search can open, by title (OA-30), aliases excluded. */
    fun searchable(): List<AppPage> = pages.filter { it.kind == Kind.SETTINGS_ROUTE }

    /** True when [query] (already normalized by the caller) names [page] by its title or one of its words. */
    fun matches(page: AppPage, query: String, normalize: (String) -> String): Boolean {
        if (query.length < 2) return false
        return normalize(page.title).contains(query) || page.keywords.any { normalize(it).contains(query) }
    }
}
