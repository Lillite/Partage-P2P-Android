package fr.lillite.partage.health

import fr.lillite.partage.R
import fr.lillite.partage.automation.BackupNotices
import fr.lillite.partage.bittorrent.BtReach
import fr.lillite.partage.ed2k.HealthAction
import fr.lillite.partage.ed2k.HealthLevel
import fr.lillite.partage.ed2k.HealthPoint
import fr.lillite.partage.ed2k.HealthSummary
import fr.lillite.partage.health.HealthCenter.Input
import fr.lillite.partage.health.HealthCenter.Light
import fr.lillite.partage.health.HealthCenter.Line
import fr.lillite.partage.i18n.appPlural
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.networks.ItemState
import fr.lillite.partage.networks.NetworkCatalog
import fr.lillite.partage.networks.StateKind

/**
 * Cahier OA, lot 6 (OA-50, OA-51, OA-53): the Centre de santé, one table of how the app stands.
 *
 * Each line says in plain words what is right or wrong (green, orange, red, always with words, never
 * a colour alone), why, and which page fixes it, at its single place. The values come from what the
 * app already knows (the network states of « Tous les réseaux », eMule's health check, BitTorrent's
 * reachability, the phone); nothing here asks a service outside the phone (OA-53). Plain Kotlin,
 * tested on the JVM.
 */
object HealthCenter {
    enum class Light(@androidx.annotation.StringRes private val labelRes: Int) {
        GREEN(R.string.rx_healthcenter_bon), ORANGE(R.string.rx_healthcenter_voir), RED(R.string.rx_healthcenter_corriger);

        /** Lot L3: read in the app's language when shown. */
        val label: String get() = appText(labelRes)
    }

    /** One line of the table: [route] opens the page concerned (`MainViewModel.openSettings`), null: none. */
    data class Line(val id: String, val light: Light, val title: String, val text: String, val why: String, val route: String?)

    /** What the table reads, taken by the screen while it is shown. */
    data class Input(
        val btOn: Boolean = false,
        /** BitTorrent's reachability (BtReach), null while not known yet. */
        val bt: BtReach.Level? = null,
        val btAdvice: String = "",
        val btPort: Int = 0,
        val emuleOn: Boolean = false,
        val emule: HealthSummary? = null,
        val emulePoints: List<HealthPoint> = emptyList(),
        /** eMule's ports as the page shows them (« TCP 4662 · UDP 4672 »). */
        val emulePorts: String = "",
        /** The states of « Tous les réseaux » by item id (NetworkStates.all). */
        val networks: Map<String, ItemState> = emptyMap(),
        /** The networks were started in this run (false after « Tout arrêter »). */
        val networksStarted: Boolean = false,
        /** Our public address is behind the operator's NAT (CX-37): nobody can reach us from outside. */
        val cgnat: Boolean = false,
        val vpn: Boolean = false,
        /** false when the full network reading failed: whether a VPN runs is then unknown. */
        val vpnKnown: Boolean = true,
        /** A setting asks for a VPN (kill switch, eMule through the VPN only). */
        val vpnRequired: Boolean = false,
        val freeBytes: Long = Long.MAX_VALUE,
        val minFreeBytes: Long = 0,
        /** Android may stop the app when the screen is off; null when not known. */
        val batteryOptimized: Boolean? = null,
        /** The notifications are allowed; null when not known. */
        val notificationsAllowed: Boolean? = null,
        /** Anomalies seen by « Santé de l'appli » since the start. */
        val anomalies: Int = 0,
        /** Crash reports not opened yet. */
        val unseenCrashes: Int = 0,
        /** Unread errors of background tasks, after which the app went on. */
        val unseenErrors: Int = 0,
        /** The scheduled backups are on. */
        val backupOn: Boolean = false,
        /** PN-3, PN-4: how the last ones went, null when not known. */
        val backup: fr.lillite.partage.core.backup.BackupState? = null,
        /** PN-6, PN-8: the state files found damaged in the last seven days. */
        val damaged: List<String> = emptyList(),
        /** PN-28: the bases found damaged, repaired at the next start. */
        val toRepair: List<String> = emptyList(),
        /** PN-25: bytes received by a passage from another phone that was cut. */
        val passage: Long = 0,
        /** PN-14: the download folders that cannot be written to. */
        val folders: List<fr.lillite.partage.files.FolderChoice.Problem> = emptyList(),
        /** PN-23: connected to a network that leads nowhere, or that waits for its login page. */
        val internet: fr.lillite.partage.core.net.NoInternet? = null,
        /** CM-3: personal documents shared without the user having chosen so. */
        val exposed: Int = 0,
        /** LH-11: Tribler is switched on in the settings (with BitTorrent). */
        val triblerOn: Boolean = false,
        /** LH-11: the Tribler node as « Connexion avancée » shows it; null while not read. */
        val tribler: fr.lillite.partage.tribler.TriblerView? = null,
    )

    /** The safe repairs of « Tout réparer » (OA-51): none changes a setting, each can be done again. */
    enum class Repair(@androidx.annotation.StringRes private val labelRes: Int) {
        START_NETWORKS(R.string.rx_healthcenter_demarrer_reseaux_arretes),
        EMULE_START(R.string.rx_healthcenter_demarrer_emule),
        EMULE_RETRY_PORTS(R.string.rx_healthcenter_redemander_ouverture_ports),
        EMULE_RECONNECT(R.string.rx_healthcenter_reconnecter_serveur_emule),
        EMULE_SERVER_LIST(R.string.rx_healthcenter_recharger_liste_serveurs),
        EMULE_RELOAD_KAD(R.string.rx_healthcenter_recharger_contacts_kad),
        EMULE_IP_FILTER(R.string.rx_healthcenter_recharger_liste_filtre),
        ;

        /** Lot L3: read in the app's language when shown. */
        val label: String get() = appText(labelRes)
    }

    /** eMule's one-tap fixes that are repairs (no setting changed, no service asked to test us). */
    private val SAFE = mapOf(
        HealthAction.START to Repair.EMULE_START,
        HealthAction.RETRY_PORTS to Repair.EMULE_RETRY_PORTS,
        HealthAction.RECONNECT to Repair.EMULE_RECONNECT,
        HealthAction.UPDATE_SERVER_LIST to Repair.EMULE_SERVER_LIST,
        HealthAction.RELOAD_KAD to Repair.EMULE_RELOAD_KAD,
        HealthAction.UPDATE_IP_FILTER to Repair.EMULE_IP_FILTER,
    )

    /** The repairs that need eMule already running ([Repair.START_NETWORKS] and [Repair.EMULE_START] return before it is). */
    private val NEEDS_RUNNING = setOf(Repair.EMULE_RETRY_PORTS, Repair.EMULE_RECONNECT, Repair.EMULE_RELOAD_KAD)

    /** OA-50: every line, in the order of the cahier. */
    fun lines(i: Input): List<Line> = with(HealthLines) {
        listOfNotNull(
            HealthFiles.internet(i), networks(i), bittorrent(i), tribler(i), emule(i), ports(i), vpn(i), space(i), HealthFiles.folders(i),
            HealthFiles.exposed(i), battery(i), permissions(i), app(i), HealthFiles.backup(i), HealthFiles.passage(i),
            HealthFiles.toRepair(i), HealthFiles.damaged(i), crashes(i),
        )
    }

    /** The worst light of the table (green when it is empty). */
    fun worst(lines: List<Line>): Light = lines.maxOfOrNull { it.light } ?: Light.GREEN

    /** OA-53: the summary of the Accueil's « Réseaux » card. */
    fun summary(lines: List<Line>): String {
        val red = lines.count { it.light == Light.RED }
        val orange = lines.count { it.light == Light.ORANGE }
        return when {
            red > 0 -> appText(R.string.rx_healthcenter_centre_sante_point, red) + if (orange > 0) appText(R.string.rx_healthcenter_voir2, orange) else ""
            orange > 0 -> appText(R.string.rx_healthcenter_centre_sante_point2, orange)
            else -> appText(R.string.rx_healthcenter_centre_sante_tout)
        }
    }

    /**
     * OA-51: what « Tout réparer » would do now, shown before it runs. Only the safe repairs the app
     * already has: start a network that is stopped, eMule's own fixes for what is wrong.
     */
    fun repairs(i: Input): List<Repair> = buildList {
        val btStopped = i.btOn && i.bt == BtReach.Level.STOPPED
        val emuleStopped = i.emuleOn && i.emulePoints.any { it.action == HealthAction.START }
        if (!i.networksStarted && (btStopped || emuleStopped)) add(Repair.START_NETWORKS)
        i.emulePoints.filter { it.level != HealthLevel.GOOD }.mapNotNull { SAFE[it.action] }.forEach { r ->
            // starting the networks starts eMule too
            if (r == Repair.EMULE_START && Repair.START_NETWORKS in this) return@forEach
            if (r !in this) add(r)
        }
        // eMule's connection fixes need eMule running: when it is being started, they wait for the next reading
        if (Repair.START_NETWORKS in this || Repair.EMULE_START in this) removeAll { it in NEEDS_RUNNING }
    }
}

/** The lines of [HealthCenter], one function each. */
private object HealthLines {
    fun networks(i: Input): Line {
        val titles = NetworkCatalog.items.associate { it.id to it.shownTitle }
        val errors = i.networks.filter { it.value.kind == StateKind.ERROR }
        val waiting = i.networks.filter { it.value.kind == StateKind.NO_EFFECT }
        fun list(m: Map<String, ItemState>) = m.entries.take(3).joinToString(" ; ") { (id, s) -> (titles[id] ?: id) + appText(R.string.rx_deux_points) + (s.reason ?: s.kind.label) }
        return when {
            errors.isNotEmpty() -> Line("networks", Light.RED, appText(R.string.rx_healthcenter_reseaux), appText(R.string.rx_healthcenter_element_erreur, errors.size), list(errors), "allnetworks")
            waiting.isNotEmpty() -> Line("networks", Light.ORANGE, appText(R.string.rx_healthcenter_reseaux), appText(R.string.rx_healthcenter_element_active_mais, waiting.size), list(waiting), "allnetworks")
            else -> Line("networks", Light.GREEN, appText(R.string.rx_healthcenter_reseaux), appText(R.string.rx_healthcenter_chaque_reseau_active), appText(R.string.rx_healthcenter_etat_chaque_reseau), "allnetworks")
        }
    }

    fun bittorrent(i: Input): Line {
        if (!i.btOn) return Line("bittorrent", Light.GREEN, "BitTorrent", appText(R.string.rx_healthcenter_desactive), appText(R.string.rx_healthcenter_activable_bittorrent_reglages), "bt-reglages")
        val level = i.bt ?: return Line("bittorrent", Light.ORANGE, "BitTorrent", appText(R.string.rx_healthcenter_etat_cours_lecture), "", "bt-reglages")
        val light = when (level) {
            BtReach.Level.OPEN -> Light.GREEN
            BtReach.Level.STOPPED -> if (i.networksStarted) Light.RED else Light.ORANGE
            else -> Light.ORANGE
        }
        val why = i.btAdvice.ifBlank { if (level == BtReach.Level.STOPPED) appText(R.string.rx_healthcenter_reseaux_sont_demarres) else "" }
        return Line("bittorrent", light, "BitTorrent", level.label, why, "bt-reglages")
    }

    /**
     * LH-11: Tribler, only when it is switched on with BitTorrent: green with peers, or held by a
     * choice of the user (proxy, anonymous mode: nothing to fix); orange while it starts (BitTorrent
     * starting included, which its own line tells), finds nobody yet, waits for the chosen interface
     * or for the VPN; red when the phone stops it (no IPv4 address, port taken).
     */
    fun tribler(i: Input): Line? {
        if (!i.triblerOn || !i.btOn) return null
        val title = appText(R.string.rx_healthcenter_tribler)
        val route = "bt-connexion-avancee"
        val v = i.tribler ?: return Line("tribler", Light.ORANGE, title, appText(R.string.rx_healthcenter_etat_cours_lecture), "", route)
        val s = v.status
        val b = v.block
        return when {
            s != null && s.peers > 0 -> Line("tribler", Light.GREEN, title, appPlural(R.plurals.rx_healthcenter_tribler_pairs, s.peers, s.peers), appText(R.string.rx_healthcenter_tribler_aide), route)

            s != null -> Line("tribler", Light.ORANGE, title, appText(R.string.rx_healthcenter_tribler_aucun_pair), appText(R.string.rx_healthcenter_tribler_aucun_pair_pourquoi), route)

            b == null || b.kind == fr.lillite.partage.tribler.TriblerStopKind.BT_STOPPED ->
                Line("tribler", Light.ORANGE, title, appText(R.string.rx_healthcenter_tribler_demarrage), "", route)

            else -> {
                val light = when (b.kind) {
                    fr.lillite.partage.tribler.TriblerStopKind.NO_IPV4, fr.lillite.partage.tribler.TriblerStopKind.PORT_BUSY -> Light.RED
                    fr.lillite.partage.tribler.TriblerStopKind.SETTINGS -> Light.GREEN
                    else -> Light.ORANGE
                }
                Line("tribler", light, title, appText(R.string.rx_healthcenter_tribler_arrete), fr.lillite.partage.ui.triblerStopWords(b), route)
            }
        }
    }

    fun emule(i: Input): Line {
        if (!i.emuleOn) return Line("emule", Light.GREEN, "eMule", appText(R.string.rx_healthcenter_desactive), appText(R.string.rx_healthcenter_activable_emule_reglages), "emule")
        val s = i.emule ?: return Line("emule", Light.ORANGE, "eMule", appText(R.string.rx_healthcenter_etat_cours_lecture), "", "emule")
        val light = when (s.level) {
            HealthLevel.GOOD -> Light.GREEN
            HealthLevel.INFO -> Light.ORANGE
            HealthLevel.FIX -> Light.RED
        }
        val why = i.emulePoints.filter { it.level != HealthLevel.GOOD }.take(3).joinToString(" ; ") { it.title + appText(R.string.rx_deux_points) + it.simple }
        return Line("emule", light, "eMule", s.text, why, "emule")
    }

    fun ports(i: Input): Line? {
        if (!i.btOn && !i.emuleOn) return null
        val text = listOfNotNull(
            if (i.btOn) appText(R.string.rx_healthcenter_bittorrent) + (if (i.btPort > 0) appText(R.string.rx_healthcenter_port, i.btPort) else appText(R.string.rx_healthcenter_port_encore_ouvert)) else null,
            if (i.emuleOn && i.emulePorts.isNotBlank()) appText(R.string.rx_healthcenter_emule, i.emulePorts) else null,
        ).joinToString(" · ")
        return when {
            i.cgnat -> Line(
                "ports", Light.ORANGE, appText(R.string.rx_healthcenter_ports_nat), text,
                appText(R.string.rx_healthcenter_ton_operateur_partage),
                "ports-tous-les-reseaux",
            )

            i.btOn && i.bt == BtReach.Level.CLOSED -> Line(
                "ports", Light.ORANGE, appText(R.string.rx_healthcenter_ports_nat), text, appText(R.string.rx_healthcenter_port_bittorrent_semble), "ports-tous-les-reseaux",
            )

            else -> Line("ports", Light.GREEN, appText(R.string.rx_healthcenter_ports_nat), text, appText(R.string.rx_healthcenter_test_ports_appui), "ports-tous-les-reseaux")
        }
    }

    fun vpn(i: Input): Line = when {
        i.vpn -> Line("vpn", Light.GREEN, "VPN", appText(R.string.rx_healthcenter_vpn_actif), "", "protection")

        !i.vpnKnown && i.vpnRequired -> Line(
            "vpn", Light.ORANGE, "VPN", appText(R.string.rx_healthcenter_etat_vpn_inconnu),
            appText(R.string.rx_healthcenter_reglage_demande_vpn), "protection",
        )

        i.vpnRequired -> Line("vpn", Light.RED, "VPN", appText(R.string.rx_healthcenter_vpn_exige_mais), appText(R.string.rx_healthcenter_reglage_demande_vpn2), "protection")

        else -> Line("vpn", Light.GREEN, "VPN", appText(R.string.rx_healthcenter_vpn), appText(R.string.rx_healthcenter_aucun_reglage_exige), "protection")
    }

    fun space(i: Input): Line? {
        if (i.freeBytes == Long.MAX_VALUE || i.freeBytes < 0) return null
        val low = maxOf(i.minFreeBytes * 2, 1L shl 30)
        val text = appText(R.string.rx_healthcenter_libres, i.freeBytes / (1L shl 20))
        return when {
            i.minFreeBytes > 0 && i.freeBytes < i.minFreeBytes -> Line("space", Light.RED, appText(R.string.rx_healthcenter_espace_libre), text, appText(R.string.rx_healthcenter_sous_seuil_choisi), "space")
            i.freeBytes < low -> Line("space", Light.ORANGE, appText(R.string.rx_healthcenter_espace_libre), text, appText(R.string.rx_healthcenter_peu_place_place), "space")
            else -> Line("space", Light.GREEN, appText(R.string.rx_healthcenter_espace_libre), text, "", "space")
        }
    }

    fun battery(i: Input): Line? = when (i.batteryOptimized) {
        null -> null

        true -> Line(
            "battery", Light.ORANGE, appText(R.string.rx_healthcenter_batterie), appText(R.string.rx_healthcenter_optimisation_batterie_active),
            appText(R.string.rx_healthcenter_android_peut_arreter), "keepalive",
        )

        false -> Line("battery", Light.GREEN, appText(R.string.rx_healthcenter_batterie), appText(R.string.rx_healthcenter_appli_peut_tourner), "", "keepalive")
    }

    fun permissions(i: Input): Line? = when (i.notificationsAllowed) {
        null -> null

        false -> Line(
            "permissions", Light.ORANGE, appText(R.string.rx_healthcenter_autorisations), appText(R.string.rx_healthcenter_notifications_refusees),
            appText(R.string.rx_healthcenter_sans_elles_avis), null,
        )

        true -> Line("permissions", Light.GREEN, appText(R.string.rx_healthcenter_autorisations), appText(R.string.rx_healthcenter_notifications_autorisees), "", null)
    }

    fun app(i: Input): Line =
        if (i.anomalies > 0) Line("app", Light.ORANGE, appText(R.string.rx_healthcenter_sante_appli), appText(R.string.rx_healthcenter_anomalie_notee_depuis, i.anomalies), appText(R.string.rx_healthcenter_detail_sante_appli), "health")
        else Line("app", Light.GREEN, appText(R.string.rx_healthcenter_sante_appli), appText(R.string.rx_healthcenter_aucune_anomalie_depuis), "", "health")

    fun crashes(i: Input): Line {
        val (light, text) = when {
            i.unseenCrashes > 0 -> Light.RED to appText(R.string.rx_healthcenter_rapport_plantage_non, i.unseenCrashes)
            i.unseenErrors > 0 -> Light.ORANGE to appText(R.string.rx_healthcenter_erreurs_sans_arret, i.unseenErrors)
            else -> Light.GREEN to appText(R.string.rx_healthcenter_aucun_plantage_non)
        }
        val help = if (light == Light.GREEN) "" else appText(R.string.rx_healthcenter_envoyer_aide_corriger)
        return Line("crashes", light, appText(R.string.rx_healthcenter_plantages), text, help, "crashes")
    }
}

/** The lines about the user's files and the app's own ones: shown only when there is something to say. */
private object HealthFiles {
    /** A download folder out of reach: the downloads go to the app's own folder meanwhile. */
    fun folders(i: Input): Line? = i.folders.takeIf { it.isNotEmpty() }?.let { l ->
        Line("folders", Light.ORANGE, appText(R.string.panne_dossier), l.joinToString(" ; ") { appText(R.string.panne_dossier_texte, it.network, it.wanted) }, appText(R.string.panne_dossier_aide), "app")
    }

    /** PN-23: only while there is something to say. */
    fun internet(i: Input): Line? = i.internet?.let {
        val login = it == fr.lillite.partage.core.net.NoInternet.LOGIN
        Line("internet", Light.RED, appText(R.string.prot_internet), appText(R.string.prot_sans_internet), appText(if (login) R.string.prot_page_connexion_texte else R.string.prot_sans_internet_texte), null)
    }

    /** CM-3: only while personal documents are shared without a choice. */
    fun exposed(i: Input): Line? = i.exposed.takeIf { it > 0 }?.let {
        Line("exposed", Light.ORANGE, appText(R.string.prot_sante_titre), appText(R.string.prot_exposes, it), appText(R.string.prot_sante_aide), "emule")
    }

    /** Only when the user makes backups, or when a restore left something out. */
    fun backup(i: Input): Line? {
        val state = i.backup ?: return null
        val error = state.error.takeIf { i.backupOn }
        val (light, text, why) = when {
            error != null -> Triple(Light.RED, appText(R.string.panne_sauvegarde_auto), error)
            state.waiting -> Triple(Light.ORANGE, appText(R.string.panne_restauration_partielle), appText(R.string.panne_restauration_attend))
            state.missing.isNotEmpty() -> Triple(Light.ORANGE, appText(R.string.panne_restauration_partielle), BackupNotices.missingText(state.missing))
            i.backupOn -> Triple(Light.GREEN, appText(R.string.panne_sauvegarde_bonne), "")
            else -> return null
        }
        return Line("backup", light, appText(R.string.panne_sauvegarde_canal), text, why, "fullbackup")
    }

    /** PN-25: only while a cut passage waits to go on. */
    fun passage(i: Input): Line? = i.passage.takeIf { it > 0 }?.let {
        Line("passage", Light.ORANGE, appText(R.string.reprise_titre), appText(R.string.reprise_sante), "", "passage")
    }

    /** PN-28: only until the next start. */
    fun toRepair(i: Input): Line? = i.toRepair.takeIf { it.isNotEmpty() }?.let {
        Line("repair", Light.ORANGE, appText(R.string.panne_abimes), appText(R.string.bases_abimees, it.joinToString()), "", "fullbackup")
    }

    /** Only when a file was found damaged lately. */
    fun damaged(i: Input): Line? = i.damaged.takeIf { it.isNotEmpty() }?.let {
        Line("damaged", Light.ORANGE, appText(R.string.panne_abimes), appText(R.string.panne_abimes_texte, it.joinToString(", ")), appText(R.string.panne_abimes_aide), "fullbackup")
    }
}
