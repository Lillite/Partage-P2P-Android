package fr.lillite.partage.nav

/**
 * Cahier OA, lot 7 (OA-75): where « Y aller » leads for each section of « Quoi de neuf »
 * (assets/nouveautes.txt and the files of assets/nouveautes/fr/), by its title: a page of the bar (« tab:… »), a page of the register
 * (« route:… », opened at its single place) or « Rechercher partout » ([FIND]). The file keeps its
 * format (the release notes are made from it); a section with no line here has no button.
 */
object NewsLinks {
    const val FIND = "find"

    val GO: Map<String, String> = mapOf(
        "Recherche : tri, souhaits et séries" to "tab:search",
        "Messagerie instantanée et anti-spam" to "tab:emule",
        "Accueil, assistant et aide" to "tab:home",
        "Notifications, widgets et mises à jour" to "route:update",
        "Fichiers terminés" to "route:files",
        "Mise à jour en un geste et historique des nouveautés" to "route:update",
        "Fichiers .torrent et seedbox" to "route:seedbox",
        "Barre du bas à ton goût et onglet Flux" to "tab:feed",
        "Sauvegarde, nouveau téléphone et automatismes" to "route:fullbackup",
        "Le Flux : tout ce qui arrive, au même endroit" to "tab:feed",
        "Règles automatiques du Flux" to "route:rss",
        "Créer un torrent en un geste" to "route:create",
        "L'onglet BitTorrent, complet comme celui d'eMule" to "tab:torrents",
        "Protection et vie privée" to "route:protection",
        "Apparence et affichage" to "route:display",
        "Ajout et détail d'un torrent" to "tab:torrents",
        "Organisation des téléchargements BitTorrent" to "route:organize",
        "Automatisation, débits et sécurité BitTorrent" to "route:bt-automation",
        "Origines, projets et licences" to "route:origins",
        "Extensions de recherche qBittorrent" to "route:qbt-plugins",
        "Recherche sur I2P" to "tab:search",
        "Barre du bas plus claire" to "route:app",
        "Réglages de chaque réseau dans son onglet" to "route:bt-reglages",
        "Rechercher partout" to FIND,
        "Réglages essentiels ou tous" to "route:display",
        "Centre de santé" to "route:sante",
        "Épingles, récents et plan de l'appli" to "route:plan",
        "Réseau Tribler" to "route:bt-connexion-avancee",
        "Tunnels anonymes de Tribler" to "route:bt-connexion-avancee",
        "Lecteur intégré" to "route:player-settings",
        "Notifications à distance" to "route:remote-notify",
        "Chat compatible BiglyBT" to "route:bt-chat",
        "Annonces IRC" to "route:bt-irc",
        "Recherche dans l'appli plus fiable" to FIND,
    )

    /** Where « Y aller » leads for the section [title], or null when it has no button. */
    fun target(title: String): String? = GO[title]

    /** True when [target] opens something the app has (a tab of the bar, a route of the register, the search). */
    fun valid(target: String): Boolean = when {
        target == FIND -> true
        target.startsWith("tab:") -> PageRegistry.tab(target.removePrefix("tab:")) != null
        target.startsWith("route:") -> PageRegistry.resolve(target.removePrefix("route:")) != null
        else -> false
    }
}

/**
 * Cahier OA, lot 7 (OA-76): the guided tour of the reorganisation, shown once to a phone that had
 * the app before it, and again from Réglages (« Revoir la visite guidée », next to the help). Each
 * step says where a thing is now and « Y aller » opens it. The texts are in strings_oa_visite.xml.
 */
object AppTour {
    const val ID = "oa"

    /** The four steps, by the place they show (their texts: oa_visite_<n>_titre and oa_visite_<n>_texte). */
    val STEPS: List<String> = listOf("tab:home", "route:bt-reglages", "route:sante", "route:plan")
}
