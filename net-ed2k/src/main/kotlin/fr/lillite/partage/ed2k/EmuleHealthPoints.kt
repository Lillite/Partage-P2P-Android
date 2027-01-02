package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts

/** EM-11: the points about the engine, the servers, Kad and the ports. */
internal object ConnectionPoints {
    /** Allowed here, and running. */
    fun engine(i: HealthInput, s: Ed2kState?): HealthPoint = when {
        !i.enabled -> HealthPoint("allowed", HealthLevel.INFO, Texts.get("ed2k.emuleHealth.emuleCoupe"), Texts.get("ed2k.emuleHealthPoints.serveursKadSont"), action = HealthAction.RECOMMENDED)

        i.pausedReason != null -> HealthPoint(
            "allowed", HealthLevel.FIX, Texts.get("ed2k.emuleHealthPoints.emulePause"), Texts.get("ed2k.emuleHealthPoints.emuleTourneIci", i.pausedReason),
            action = pausedAction(i),
        )

        s == null || !s.running -> HealthPoint("running", HealthLevel.FIX, Texts.get("ed2k.emuleHealthPoints.emuleTourne"), Texts.get("ed2k.emuleHealthPoints.moteurEmuleDemarre"), action = HealthAction.START)

        else -> HealthPoint("running", HealthLevel.GOOD, "eMule tourne", Texts.get("ed2k.emuleHealthPoints.moteurEmuleDemarre2") + if (i.viaVpn) Texts.get("ed2k.emuleHealthPoints.vpn") else ".")
    }

    private fun pausedAction(i: HealthInput): HealthAction? = when {
        i.pausedForMobile -> HealthAction.ALLOW_MOBILE
        i.viaVpn -> HealthAction.VPN_HELP
        else -> null
    }

    fun servers(i: HealthInput, s: Ed2kState, early: Boolean): List<HealthPoint> {
        val p = mutableListOf<HealthPoint>()
        p += if (s.knownServers > 0) {
            HealthPoint("list", HealthLevel.GOOD, Texts.get("ed2k.emuleHealthPoints.listeServeursChargee"), Texts.get("ed2k.emuleHealthPoints.serveursConnus", s.knownServers))
        } else {
            HealthPoint("list", HealthLevel.FIX, Texts.get("ed2k.emuleHealthPoints.aucunServeurConnu"), Texts.get("ed2k.emuleHealthPoints.listeServeursVide"), action = HealthAction.UPDATE_SERVER_LIST)
        }
        val link = s.server
        p += when {
            link != null -> HealthPoint(
                "server", HealthLevel.GOOD, Texts.get("ed2k.emuleHealthPoints.connecteServeur"),
                Texts.get("ed2k.emuleHealthPoints.utilisateurs", link.server.name, link.users) + if (s.secondary.isEmpty()) "." else Texts.get("ed2k.emuleHealthPoints.serveurPlus", s.secondary.size),
                s.serverLine(),
            )

            s.connecting != null || early -> HealthPoint("server", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.connexionServeurCours"), Texts.get("ed2k.emuleHealthPoints.celaPrendGeneral"), s.serverLine())

            else -> HealthPoint(
                "server", HealthLevel.FIX, Texts.get("ed2k.emuleHealthPoints.aucunServeurConnecte"), Texts.get("ed2k.emuleHealthPoints.emuleArriveJoindre"),
                action = noServerAction(i, s),
            )
        }
        if (link != null) {
            p += if (link.highId) {
                HealthPoint("id", HealthLevel.GOOD, Texts.get("ed2k.ed2kState.idHaute").replaceFirstChar { it.uppercase() }, EmuleHealth.HIGH_ID)
            } else {
                HealthPoint("id", HealthLevel.INFO, Texts.get("ed2k.ed2kState.idBasse").replaceFirstChar { it.uppercase() }, EmuleHealth.LOW_ID + if (i.onMobileData) " ${EmuleHealth.CGNAT}" else "", action = portFix(i, s))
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
            k == null -> HealthPoint("kad", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.kadDemarre"), EmuleHealth.KAD)

            k.contacts == 0 && early -> HealthPoint("kad", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.remplit"), Texts.get("ed2k.emuleHealthPoints.cherche", EmuleHealth.KAD), s.kadLine())

            k.contacts == 0 -> HealthPoint("kad", HealthLevel.FIX, Texts.get("ed2k.emuleHealthPoints.kadAucunContact"), Texts.get("ed2k.emuleHealthPoints.kadJointPersonne", EmuleHealth.KAD), s.kadLine(), HealthAction.RELOAD_KAD)

            k.firewalled -> HealthPoint(
                "kad", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.kadMarcheDerriere"),
                Texts.get("ed2k.emuleHealthPoints.contactsAutresPassent", k.contacts, EmuleHealth.KAD), s.kadLine(), portFix(i, s),
            )

            else -> HealthPoint("kad", HealthLevel.GOOD, Texts.get("ed2k.emuleHealthPoints.marche"), Texts.get("ed2k.emuleHealthPoints.contactsAutresPeuvent", k.contacts), s.kadLine())
        }
    }

    fun portTest(i: HealthInput): HealthPoint {
        val t = i.lastPortTest
            ?: return HealthPoint("portTest", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.portEncoreTeste"), Texts.get("ed2k.emuleHealthPoints.testDitAutres"), action = HealthAction.TEST_PORTS)
        return when (t.tcpOpen) {
            true -> HealthPoint("portTest", HealthLevel.GOOD, Texts.get("ed2k.emuleHealthPoints.testPortOuvert"), Texts.get("ed2k.emuleHealthPoints.tonPortJoignable"), t.tcpDetail, HealthAction.TEST_PORTS)

            false -> HealthPoint(
                "portTest", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.testPortFerme") + (t.block?.let { " (${it.cause})" } ?: ""),
                Texts.get("ed2k.emuleHealthPoints.tonPortJoignable2") + closedWhy(i, t), t.tcpDetail, HealthAction.TEST_PORTS,
            )

            null -> HealthPoint("portTest", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.testPortImpossible"), Texts.get("ed2k.emuleHealthPoints.serviceTestRepondu"), t.tcpDetail, HealthAction.TEST_PORTS)
        }
    }

    // CX-37: the cause found from the router's own answer, else the old sentences
    private fun closedWhy(i: HealthInput, t: PortTestResult): String = when {
        i.onMobileData && !i.viaVpn -> EmuleHealth.CGNAT
        t.block != null -> t.block.explain
        t.cgnat -> EmuleHealth.CGNAT
        else -> Texts.get("ed2k.emuleHealthPoints.activeUpnpBox")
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
        // TM-11: tested from the Internet before being announced, on mobile data too
        (s.outside as? fr.lillite.partage.core.net.OutsideState.Open)?.let { o ->
            return HealthPoint(
                "ports", HealthLevel.GOOD, Texts.get("ed2k.emuleHealthPoints.portSansBox"),
                Texts.get("ed2k.emuleHealthPoints.portSansBoxDetail"), ConnectionPoints.ports(s) + Texts.get("ed2k.emuleHealthPoints.portExterieurTcp", o.port),
            )
        }
        if (i.onMobileData && !i.viaVpn) return HealthPoint("ports", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.portsDonneesMobiles"), EmuleHealth.CGNAT, ConnectionPoints.ports(s), HealthAction.VPN_HELP)
        val detail = ConnectionPoints.ports(s) + (s.portMapping?.let { " · $it" } ?: "")
        closedFromOutside(i, s)?.let { return it }
        return when (s.portStatus) {
            // the methods are in the text: the engine's note would repeat them
            PortStatus.OPEN -> openPorts(i, s)

            PortStatus.PARTIAL -> HealthPoint(
                "ports", HealthLevel.INFO, "Ports ouverts en partie", Texts.get("ed2k.emuleHealthPoints.boxOuvertPartie"),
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
        val why = t.block?.explain ?: Texts.get("ed2k.emuleHealthPoints.quelqueChoseEntre")
        return HealthPoint(
            "ports", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.portsOuvertsBox") + (t.block?.let { " (${it.cause})" } ?: ""),
            Texts.get("ed2k.emuleHealthPoints.boxAccepteOuvrir") + methods(s) + Texts.get("ed2k.emuleHealthPoints.maisTestDepuis") + why,
            addresses(s, t), HealthAction.TEST_PORTS,
        )
    }

    private fun boxSaysOpen(s: Ed2kState) = s.portStatus == PortStatus.OPEN || s.portStatus == PortStatus.PARTIAL ||
        (s.portStatus == PortStatus.UNKNOWN && s.portMapping?.startsWith("Ports ouverts") == true)

    /** Ports, the box's outside address and port, and the address the test saw, for the expert view. */
    private fun addresses(s: Ed2kState, t: PortTestResult) = ConnectionPoints.ports(s) +
        (s.externalAddress?.let { Texts.get("ed2k.emuleHealthPoints.adresseDonneeBox", it) } ?: "") +
        (t.publicIp?.let { Texts.get("ed2k.emuleHealthPoints.adresseVueDepuis", it) } ?: "") +
        (s.externalTcpPort?.takeIf { it != s.ports.tcp }?.let { Texts.get("ed2k.emuleHealthPoints.portExterieurTcp", it) } ?: "")

    /**
     * CX-37: open on the box's word. A NAT-PMP or PCP « yes » that UPnP could not confirm is not
     * « Bon » until the test from the Internet says open: some boxes say yes and open nothing.
     */
    private fun openPorts(i: HealthInput, s: Ed2kState): HealthPoint = if (s.portsConfirmed || i.lastPortTest?.takeIf { it.appliesTo(s) }?.tcpOpen == true) {
        HealthPoint("ports", HealthLevel.GOOD, Texts.get("ed2k.emuleHealthPoints.portsOuvertsBox2"), Texts.get("ed2k.emuleHealthPoints.boxLaisseEntrer") + methods(s) + ".", ConnectionPoints.ports(s))
    } else {
        HealthPoint(
            "ports", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.portsDemandesBox"),
            Texts.get("ed2k.emuleHealthPoints.boxReponduOui") + methods(s) + Texts.get("ed2k.emuleHealthPoints.maisMontreRegle"),
            ConnectionPoints.ports(s), HealthAction.TEST_PORTS,
        )
    }

    // on mobile data the engine does not ask: there is no box (Engines.ed2kOptions)
    private fun offPorts(i: HealthInput, detail: String) = if (i.onMobileData) {
        HealthPoint(
            "ports", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.boxDonneesMobiles"),
            Texts.get("ed2k.emuleHealthPoints.donneesMobilesBox"),
            detail,
        )
    } else {
        HealthPoint(
            "ports", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.ouverturePortsCoupee"),
            Texts.get("ed2k.emuleHealthPoints.appliDemandeBox"),
            detail, HealthAction.RECOMMENDED,
        )
    }

    private fun pendingPorts(s: Ed2kState) =
        HealthPoint("ports", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.ouverturePortsCours"), Texts.get("ed2k.emuleHealthPoints.appliDemandeBox2"), ConnectionPoints.ports(s))

    private fun closedPorts(i: HealthInput, s: Ed2kState, detail: String) = HealthPoint(
        "ports", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.portsOuvertsBox3"),
        Texts.get("ed2k.emuleHealthPoints.boxAccepteOuverture"),
        detail, ConnectionPoints.portFix(i, s),
    )

    private fun fromNote(i: HealthInput, s: Ed2kState, detail: String): HealthPoint {
        val mapping = s.portMapping ?: return pendingPorts(s)
        return when {
            mapping.startsWith("Ports ouverts sur la box") -> HealthPoint("ports", HealthLevel.GOOD, Texts.get("ed2k.emuleHealthPoints.portsOuvertsBox2"), Texts.get("ed2k.emuleHealthPoints.boxLaisseEntrer2"), detail)

            mapping.startsWith("Ports ouverts en partie") -> HealthPoint(
                "ports", HealthLevel.INFO, "Ports ouverts en partie", Texts.get("ed2k.emuleHealthPoints.boxOuvertPartie"),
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
        !i.ipFilterOn -> HealthPoint("ipFilter", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.filtreCoupe"), Texts.get("ed2k.emuleHealthPoints.adressesListesAnti"), action = HealthAction.RECOMMENDED)
        i.ipFilterRanges > 0 -> HealthPoint("ipFilter", HealthLevel.GOOD, Texts.get("ed2k.emuleHealthPoints.filtreCharge"), Texts.get("ed2k.emuleHealthPoints.plagesAdressesBloquees", i.ipFilterRanges))
        else -> HealthPoint("ipFilter", HealthLevel.FIX, Texts.get("ed2k.emuleHealthPoints.filtreVide"), Texts.get("ed2k.emuleHealthPoints.filtreActiveMais"), action = HealthAction.UPDATE_IP_FILTER)
    }

    fun upload(i: HealthInput): HealthPoint = if (i.uploadOn) {
        HealthPoint("upload", HealthLevel.GOOD, Texts.get("ed2k.emuleHealthPoints.envoiActive"), Texts.get("ed2k.emuleHealthPoints.envoyerDonneCredits"))
    } else {
        HealthPoint("upload", HealthLevel.INFO, Texts.get("ed2k.emuleHealthPoints.envoiCoupe"), Texts.get("ed2k.emuleHealthPoints.sansEnvoiCredits"), action = HealthAction.ENABLE_UPLOAD)
    }

    fun clock(i: HealthInput): HealthPoint? {
        val d = i.clockSkewSeconds ?: return null
        val gap = kotlin.math.abs(d)
        return if (gap > EmuleHealth.CLOCK_SKEW_S) {
            HealthPoint(
                "clock", HealthLevel.FIX, Texts.get("ed2k.emuleHealthPoints.heureTelephoneDecalee"),
                Texts.get("ed2k.emuleHealthPoints.heureTelephoneMin", gap / 60),
            )
        } else {
            HealthPoint("clock", HealthLevel.GOOD, Texts.get("ed2k.emuleHealthPoints.heureTelephoneJuste"), Texts.get("ed2k.emuleHealthPoints.moinsMinEcart"))
        }
    }

    fun storage(i: HealthInput): List<HealthPoint> = listOf(
        when {
            !i.folderWritable -> HealthPoint(
                "folder", HealthLevel.FIX, Texts.get("ed2k.emuleHealthPoints.dossierTelechargementsInaccessible"),
                Texts.get("ed2k.emuleHealthPoints.appliPeutPlus"), action = HealthAction.PICK_FOLDER,
            )

            i.freeBytes < i.minFreeBytes -> HealthPoint(
                "folder", HealthLevel.FIX, "Espace presque plein",
                Texts.get("ed2k.emuleHealthPoints.resteTelechargementsSont", i.freeBytes / 1_048_576), action = HealthAction.PICK_FOLDER,
            )

            else -> HealthPoint(
                "folder", HealthLevel.GOOD, Texts.get("ed2k.emuleHealthPoints.dossierTelechargementsPret"),
                if (i.freeBytes == Long.MAX_VALUE) "Accessible." else "Accessible, ${i.freeBytes / 1_073_741_824} Go libres.",
            )
        },
    )
}
