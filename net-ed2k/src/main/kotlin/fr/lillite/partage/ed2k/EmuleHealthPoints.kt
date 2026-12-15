package fr.lillite.partage.ed2k

/** EM-11: the points about the engine, the servers, Kad and the ports. */
internal object ConnectionPoints {
    /** Allowed here, and running. */
    fun engine(i: HealthInput, s: Ed2kState?): HealthPoint = when {
        !i.enabled -> HealthPoint("allowed", HealthLevel.INFO, "eMule est coupé", "Les serveurs eD2k et Kad sont tous les deux désactivés dans les réglages.", action = HealthAction.RECOMMENDED)

        i.pausedReason != null -> HealthPoint(
            "allowed", HealthLevel.FIX, "eMule est en pause", "eMule ne tourne pas ici : ${i.pausedReason}.",
            action = pausedAction(i),
        )

        s == null || !s.running -> HealthPoint("running", HealthLevel.FIX, "eMule ne tourne pas", "Le moteur eMule n'est pas démarré.", action = HealthAction.START)

        else -> HealthPoint("running", HealthLevel.GOOD, "eMule tourne", "Le moteur eMule est démarré" + if (i.viaVpn) ", par le VPN." else ".")
    }

    private fun pausedAction(i: HealthInput): HealthAction? = when {
        i.pausedForMobile -> HealthAction.ALLOW_MOBILE
        i.viaVpn -> HealthAction.VPN_HELP
        else -> null
    }

    fun servers(i: HealthInput, s: Ed2kState, early: Boolean): List<HealthPoint> {
        val p = mutableListOf<HealthPoint>()
        p += if (s.knownServers > 0) {
            HealthPoint("list", HealthLevel.GOOD, "Liste des serveurs chargée", "${s.knownServers} serveurs connus.")
        } else {
            HealthPoint("list", HealthLevel.FIX, "Aucun serveur connu", "La liste des serveurs est vide : mets-la à jour.", action = HealthAction.UPDATE_SERVER_LIST)
        }
        val link = s.server
        p += when {
            link != null -> HealthPoint(
                "server", HealthLevel.GOOD, "Connecté à un serveur",
                "${link.server.name}, ${link.users} utilisateurs" + if (s.secondary.isEmpty()) "." else ", et ${s.secondary.size} serveur(s) en plus.",
                s.serverLine(),
            )

            s.connecting != null || early -> HealthPoint("server", HealthLevel.INFO, "Connexion à un serveur en cours", "Cela prend en général moins d'une minute.", s.serverLine())

            else -> HealthPoint(
                "server", HealthLevel.FIX, "Aucun serveur connecté", "eMule n'arrive à joindre aucun serveur. Kad continue de chercher des sources.",
                action = noServerAction(i, s),
            )
        }
        if (link != null) {
            p += if (link.highId) {
                HealthPoint("id", HealthLevel.GOOD, "ID haute", EmuleHealth.HIGH_ID)
            } else {
                HealthPoint("id", HealthLevel.INFO, "ID basse", EmuleHealth.LOW_ID + if (i.onMobileData) " ${EmuleHealth.CGNAT}" else "", action = portFix(i, s))
            }
        }
        return p
    }

    private fun noServerAction(i: HealthInput, s: Ed2kState): HealthAction? = when {
        s.knownServers == 0 -> HealthAction.UPDATE_SERVER_LIST
        i.portActions -> HealthAction.RECONNECT
        else -> null
    }

    fun kad(i: HealthInput, s: Ed2kState, early: Boolean): HealthPoint {
        val k = s.kad
        return when {
            k == null -> HealthPoint("kad", HealthLevel.INFO, "Kad démarre", EmuleHealth.KAD)

            k.contacts == 0 && early -> HealthPoint("kad", HealthLevel.INFO, "Kad se remplit", "Kad cherche ses premiers contacts. ${EmuleHealth.KAD}", s.kadLine())

            k.contacts == 0 -> HealthPoint("kad", HealthLevel.FIX, "Kad n'a aucun contact", "Kad ne joint personne pour l'instant. ${EmuleHealth.KAD}", s.kadLine(), HealthAction.RELOAD_KAD)

            k.firewalled -> HealthPoint(
                "kad", HealthLevel.INFO, "Kad marche, derrière un pare-feu",
                "${k.contacts} contacts. Les autres passent par un relais (buddy) pour te joindre. ${EmuleHealth.KAD}", s.kadLine(), portFix(i, s),
            )

            else -> HealthPoint("kad", HealthLevel.GOOD, "Kad marche", "${k.contacts} contacts, et les autres peuvent te joindre.", s.kadLine())
        }
    }

    fun portTest(i: HealthInput): HealthPoint {
        val t = i.lastPortTest
            ?: return HealthPoint("portTest", HealthLevel.INFO, "Port pas encore testé", "Un test dit si les autres peuvent te joindre.", action = HealthAction.TEST_PORTS)
        return when (t.tcpOpen) {
            true -> HealthPoint("portTest", HealthLevel.GOOD, "Test du port : ouvert", "Ton port est joignable depuis Internet.", t.tcpDetail, HealthAction.TEST_PORTS)

            false -> HealthPoint(
                "portTest", HealthLevel.INFO, "Test du port : fermé" + (t.block?.let { " (${it.cause})" } ?: ""),
                "Ton port n'est pas joignable depuis Internet. " + closedWhy(i, t), t.tcpDetail, HealthAction.TEST_PORTS,
            )

            null -> HealthPoint("portTest", HealthLevel.INFO, "Test du port impossible", "Le service de test n'a pas répondu ; réessaie plus tard.", t.tcpDetail, HealthAction.TEST_PORTS)
        }
    }

    // CX-37: the cause found from the router's own answer, else the old sentences
    private fun closedWhy(i: HealthInput, t: PortTestResult): String = when {
        i.onMobileData && !i.viaVpn -> EmuleHealth.CGNAT
        t.block != null -> t.block.explain
        t.cgnat -> EmuleHealth.CGNAT
        else -> "Active UPnP sur la box, ou redirige le port à la main."
    }

    /** Ports off: no box to ask on mobile data; on Wi-Fi the setting is off, so a retry would fail. */
    fun portFix(i: HealthInput, s: Ed2kState): HealthAction? = when {
        i.onMobileData && !i.viaVpn -> HealthAction.VPN_HELP
        s.portStatus == PortStatus.OFF -> if (i.onMobileData) null else HealthAction.RECOMMENDED
        i.portActions -> HealthAction.RETRY_PORTS
        else -> HealthAction.TEST_PORTS
    }

    fun ports(s: Ed2kState) = "TCP ${s.ports.tcp} · UDP ${s.ports.udp}" + (s.ports.kad?.let { " · Kad $it" } ?: "")
}

/** EM-11, EM-14: the point about the ports on the box, from the engine's structured status. */
internal object PortPoints {
    fun portsPoint(i: HealthInput, s: Ed2kState): HealthPoint {
        if (i.onMobileData && !i.viaVpn) return HealthPoint("ports", HealthLevel.INFO, "Ports en données mobiles", EmuleHealth.CGNAT, ConnectionPoints.ports(s), HealthAction.VPN_HELP)
        val detail = ConnectionPoints.ports(s) + (s.portMapping?.let { " · $it" } ?: "")
        closedFromOutside(i, s)?.let { return it }
        return when (s.portStatus) {
            // the methods are in the text: the engine's note would repeat them
            PortStatus.OPEN -> openPorts(i, s)

            PortStatus.PARTIAL -> HealthPoint(
                "ports", HealthLevel.INFO, "Ports ouverts en partie", "Ta box a ouvert une partie des ports seulement : eMule marche, avec un peu moins de sources.",
                detail, ConnectionPoints.portFix(i, s),
            )

            PortStatus.CLOSED -> closedPorts(i, s, detail)

            PortStatus.OFF -> offPorts(i, detail)

            PortStatus.PENDING -> pendingPorts(s)

            // no structured status yet: the engine's note, as before
            PortStatus.UNKNOWN -> fromNote(i, s, detail)
        }
    }

    /**
     * CX-37: the box says the ports are open but the test from the Internet says closed: never
     * « Bon » then. The cause (CGNAT, second router, box firewall…) is said when it is known.
     */
    private fun closedFromOutside(i: HealthInput, s: Ed2kState): HealthPoint? {
        val t = i.lastPortTest?.takeIf { it.tcpOpen == false && it.appliesTo(s) } ?: return null
        if (!boxSaysOpen(s)) return null
        val why = t.block?.explain ?: "Quelque chose entre la box et Internet bloque les connexions entrantes (opérateur, second routeur ou pare-feu de la box)."
        return HealthPoint(
            "ports", HealthLevel.INFO, "Ports ouverts sur la box, mais fermés depuis Internet" + (t.block?.let { " (${it.cause})" } ?: ""),
            "La box a accepté d'ouvrir les ports" + methods(s) + ", mais le test depuis Internet dit fermé. " + why,
            addresses(s, t), HealthAction.TEST_PORTS,
        )
    }

    private fun boxSaysOpen(s: Ed2kState) = s.portStatus == PortStatus.OPEN || s.portStatus == PortStatus.PARTIAL ||
        (s.portStatus == PortStatus.UNKNOWN && s.portMapping?.startsWith("Ports ouverts") == true)

    /** Ports, the box's outside address and port, and the address the test saw, for the expert view. */
    private fun addresses(s: Ed2kState, t: PortTestResult) = ConnectionPoints.ports(s) +
        (s.externalAddress?.let { " · adresse donnée par la box : $it" } ?: "") +
        (t.publicIp?.let { " · adresse vue depuis Internet : $it" } ?: "") +
        (s.externalTcpPort?.takeIf { it != s.ports.tcp }?.let { " · port extérieur TCP $it" } ?: "")

    /**
     * CX-37: open on the box's word. A NAT-PMP or PCP « yes » that UPnP could not confirm is not
     * « Bon » until the test from the Internet says open: some boxes say yes and open nothing.
     */
    private fun openPorts(i: HealthInput, s: Ed2kState): HealthPoint = if (s.portsConfirmed || i.lastPortTest?.takeIf { it.appliesTo(s) }?.tcpOpen == true) {
        HealthPoint("ports", HealthLevel.GOOD, "Ports ouverts sur la box", "Ta box laisse entrer les autres clients" + methods(s) + ".", ConnectionPoints.ports(s))
    } else {
        HealthPoint(
            "ports", HealthLevel.INFO, "Ports demandés à la box, sans confirmation",
            "La box a répondu oui" + methods(s) + ", mais n'a pas montré la règle : certaines box disent oui sans rien ouvrir. « Tester mon port » dit si les autres te joignent vraiment.",
            ConnectionPoints.ports(s), HealthAction.TEST_PORTS,
        )
    }

    // on mobile data the engine does not ask: there is no box (Engines.ed2kOptions)
    private fun offPorts(i: HealthInput, detail: String) = if (i.onMobileData) {
        HealthPoint(
            "ports", HealthLevel.INFO, "Pas de box en données mobiles",
            "En données mobiles, il n'y a pas de box à qui demander l'ouverture des ports ; le VPN décide si les autres peuvent te joindre.",
            detail,
        )
    } else {
        HealthPoint(
            "ports", HealthLevel.INFO, "Ouverture des ports coupée",
            "L'appli ne demande pas à ta box d'ouvrir les ports (réglage « Ouvrir les ports sur la box » coupé) : un peu moins de sources.",
            detail, HealthAction.RECOMMENDED,
        )
    }

    private fun pendingPorts(s: Ed2kState) =
        HealthPoint("ports", HealthLevel.INFO, "Ouverture des ports en cours", "L'appli demande à ta box de laisser entrer les autres clients.", ConnectionPoints.ports(s))

    private fun closedPorts(i: HealthInput, s: Ed2kState, detail: String) = HealthPoint(
        "ports", HealthLevel.INFO, "Ports pas ouverts sur la box",
        "Ta box n'a pas accepté l'ouverture automatique (UPnP, NAT-PMP ou PCP désactivé, ou box trop ancienne). Tu peux l'activer dans la box ou y rediriger les ports à la main.",
        detail, ConnectionPoints.portFix(i, s),
    )

    private fun fromNote(i: HealthInput, s: Ed2kState, detail: String): HealthPoint {
        val mapping = s.portMapping ?: return pendingPorts(s)
        return when {
            mapping.startsWith("Ports ouverts sur la box") -> HealthPoint("ports", HealthLevel.GOOD, "Ports ouverts sur la box", "Ta box laisse entrer les autres clients.", detail)

            mapping.startsWith("Ports ouverts en partie") -> HealthPoint(
                "ports", HealthLevel.INFO, "Ports ouverts en partie", "Ta box a ouvert une partie des ports seulement : eMule marche, avec un peu moins de sources.",
                detail, ConnectionPoints.portFix(i, s),
            )

            else -> closedPorts(i, s, detail)
        }
    }

    private fun methods(s: Ed2kState) = if (s.portMethods.isEmpty()) "" else " (" + s.portMethods.joinToString(", ") { it.label } + ")"
}

/** EM-11: the points about the phone itself: IP filter, upload, clock and download folder. */
internal object DevicePoints {
    fun ipFilter(i: HealthInput): HealthPoint = when {
        !i.ipFilterOn -> HealthPoint("ipFilter", HealthLevel.INFO, "Filtre IP coupé", "Les adresses des listes anti-espions ne sont pas bloquées.", action = HealthAction.RECOMMENDED)
        i.ipFilterRanges > 0 -> HealthPoint("ipFilter", HealthLevel.GOOD, "Filtre IP chargé", "${i.ipFilterRanges} plages d'adresses bloquées.")
        else -> HealthPoint("ipFilter", HealthLevel.FIX, "Filtre IP vide", "Le filtre IP est activé mais sa liste n'est pas chargée.", action = HealthAction.UPDATE_IP_FILTER)
    }

    fun upload(i: HealthInput): HealthPoint = if (i.uploadOn) {
        HealthPoint("upload", HealthLevel.GOOD, "Envoi activé", "Envoyer te donne des crédits : tu passes devant dans les files des autres.")
    } else {
        HealthPoint("upload", HealthLevel.INFO, "Envoi coupé", "Sans envoi, tu n'as pas de crédits et ton rang chez les autres baisse.", action = HealthAction.ENABLE_UPLOAD)
    }

    fun clock(i: HealthInput): HealthPoint? {
        val d = i.clockSkewSeconds ?: return null
        val gap = kotlin.math.abs(d)
        return if (gap > EmuleHealth.CLOCK_SKEW_S) {
            HealthPoint(
                "clock", HealthLevel.FIX, "Heure du téléphone décalée",
                "L'heure du téléphone a ${gap / 60} min d'écart avec Internet : active « Date et heure automatiques » dans les réglages d'Android.",
            )
        } else {
            HealthPoint("clock", HealthLevel.GOOD, "Heure du téléphone juste", "Moins de 5 min d'écart avec Internet.")
        }
    }

    fun storage(i: HealthInput): List<HealthPoint> = listOf(
        when {
            !i.folderWritable -> HealthPoint(
                "folder", HealthLevel.FIX, "Dossier des téléchargements inaccessible",
                "L'appli ne peut plus écrire dans le dossier choisi : choisis-le à nouveau.", action = HealthAction.PICK_FOLDER,
            )

            i.freeBytes < i.minFreeBytes -> HealthPoint(
                "folder", HealthLevel.FIX, "Espace presque plein",
                "Il reste ${i.freeBytes / 1_048_576} Mo : les téléchargements sont en pause. Libère de la place ou choisis un autre dossier.", action = HealthAction.PICK_FOLDER,
            )

            else -> HealthPoint(
                "folder", HealthLevel.GOOD, "Dossier des téléchargements prêt",
                if (i.freeBytes == Long.MAX_VALUE) "Accessible." else "Accessible, ${i.freeBytes / 1_073_741_824} Go libres.",
            )
        },
    )
}
