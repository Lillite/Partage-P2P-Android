package fr.lillite.partage.health

import fr.lillite.partage.bittorrent.BtReach
import fr.lillite.partage.ed2k.HealthAction
import fr.lillite.partage.ed2k.HealthLevel
import fr.lillite.partage.ed2k.HealthPoint
import fr.lillite.partage.ed2k.HealthSummary
import fr.lillite.partage.health.HealthCenter.Input
import fr.lillite.partage.health.HealthCenter.Light
import fr.lillite.partage.health.HealthCenter.Line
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
    enum class Light(val label: String) { GREEN("Bon"), ORANGE("À voir"), RED("À corriger") }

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
    )

    /** The safe repairs of « Tout réparer » (OA-51): none changes a setting, each can be done again. */
    enum class Repair(val label: String) {
        START_NETWORKS("Démarrer les réseaux arrêtés"),
        EMULE_START("Démarrer eMule"),
        EMULE_RETRY_PORTS("Redemander l'ouverture des ports d'eMule à la box (UPnP, NAT-PMP, PCP)"),
        EMULE_RECONNECT("Se reconnecter à un serveur eMule"),
        EMULE_SERVER_LIST("Recharger la liste des serveurs eMule"),
        EMULE_RELOAD_KAD("Recharger les contacts Kad (nodes.dat)"),
        EMULE_IP_FILTER("Recharger la liste du filtre IP"),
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
        listOfNotNull(networks(i), bittorrent(i), emule(i), ports(i), vpn(i), space(i), battery(i), permissions(i), app(i), crashes(i))
    }

    /** The worst light of the table (green when it is empty). */
    fun worst(lines: List<Line>): Light = lines.maxOfOrNull { it.light } ?: Light.GREEN

    /** OA-53: the summary of the Accueil's « Réseaux » card. */
    fun summary(lines: List<Line>): String {
        val red = lines.count { it.light == Light.RED }
        val orange = lines.count { it.light == Light.ORANGE }
        return when {
            red > 0 -> "Centre de santé : $red point(s) à corriger" + if (orange > 0) ", $orange à voir" else ""
            orange > 0 -> "Centre de santé : $orange point(s) à voir"
            else -> "Centre de santé : tout va bien"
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
        val titles = NetworkCatalog.items.associate { it.id to it.title }
        val errors = i.networks.filter { it.value.kind == StateKind.ERROR }
        val waiting = i.networks.filter { it.value.kind == StateKind.NO_EFFECT }
        fun list(m: Map<String, ItemState>) = m.entries.take(3).joinToString(" ; ") { (id, s) -> (titles[id] ?: id) + " : " + (s.reason ?: s.kind.label) }
        return when {
            errors.isNotEmpty() -> Line("networks", Light.RED, "Réseaux", "${errors.size} élément(s) en erreur", list(errors), "allnetworks")
            waiting.isNotEmpty() -> Line("networks", Light.ORANGE, "Réseaux", "${waiting.size} élément(s) activé(s) mais sans effet", list(waiting), "allnetworks")
            else -> Line("networks", Light.GREEN, "Réseaux", "Chaque réseau activé marche ou attend son tour", "État de chaque réseau dans « Tous les réseaux »", "allnetworks")
        }
    }

    fun bittorrent(i: Input): Line {
        if (!i.btOn) return Line("bittorrent", Light.GREEN, "BitTorrent", "Désactivé", "Activable dans BitTorrent › Réglages", "bt-reglages")
        val level = i.bt ?: return Line("bittorrent", Light.ORANGE, "BitTorrent", "État en cours de lecture", "", "bt-reglages")
        val light = when (level) {
            BtReach.Level.OPEN -> Light.GREEN
            BtReach.Level.STOPPED -> if (i.networksStarted) Light.RED else Light.ORANGE
            else -> Light.ORANGE
        }
        val why = i.btAdvice.ifBlank { if (level == BtReach.Level.STOPPED) "Les réseaux ne sont pas démarrés" else "" }
        return Line("bittorrent", light, "BitTorrent", level.label, why, "bt-reglages")
    }

    fun emule(i: Input): Line {
        if (!i.emuleOn) return Line("emule", Light.GREEN, "eMule", "Désactivé", "Activable dans eMule › Réglages", "emule")
        val s = i.emule ?: return Line("emule", Light.ORANGE, "eMule", "État en cours de lecture", "", "emule")
        val light = when (s.level) {
            HealthLevel.GOOD -> Light.GREEN
            HealthLevel.INFO -> Light.ORANGE
            HealthLevel.FIX -> Light.RED
        }
        val why = i.emulePoints.filter { it.level != HealthLevel.GOOD }.take(3).joinToString(" ; ") { it.title + " : " + it.simple }
        return Line("emule", light, "eMule", s.text, why, "emule")
    }

    fun ports(i: Input): Line? {
        if (!i.btOn && !i.emuleOn) return null
        val text = listOfNotNull(
            if (i.btOn) "BitTorrent : " + (if (i.btPort > 0) "port ${i.btPort}" else "port pas encore ouvert") else null,
            if (i.emuleOn && i.emulePorts.isNotBlank()) "eMule : ${i.emulePorts}" else null,
        ).joinToString(" · ")
        return when {
            i.cgnat -> Line(
                "ports", Light.ORANGE, "Ports et NAT", text,
                "Ton opérateur partage ton adresse publique (CGNAT) : personne ne peut te joindre de l'extérieur, la box n'y peut rien. Un VPN avec redirection de port le contourne",
                "ports-tous-les-reseaux",
            )

            i.btOn && i.bt == BtReach.Level.CLOSED -> Line(
                "ports", Light.ORANGE, "Ports et NAT", text, "Le port de BitTorrent semble fermé : moins de pairs te contactent", "ports-tous-les-reseaux",
            )

            else -> Line("ports", Light.GREEN, "Ports et NAT", text, "Test des ports sur appui, dans « Tous les réseaux »", "ports-tous-les-reseaux")
        }
    }

    fun vpn(i: Input): Line = when {
        i.vpn -> Line("vpn", Light.GREEN, "VPN", "VPN actif", "", "protection")

        !i.vpnKnown && i.vpnRequired -> Line(
            "vpn", Light.ORANGE, "VPN", "État du VPN inconnu pour l'instant",
            "Un réglage demande un VPN et l'appli n'a pas pu lire l'état du réseau : nouvel essai dans quelques secondes", "protection",
        )

        i.vpnRequired -> Line("vpn", Light.RED, "VPN", "VPN exigé mais absent", "Un réglage demande un VPN : les réseaux concernés restent coupés tant qu'il n'est pas en marche", "protection")

        else -> Line("vpn", Light.GREEN, "VPN", "Pas de VPN", "Aucun réglage n'exige de VPN (coupure si le VPN tombe : Réglages › Protection)", "protection")
    }

    fun space(i: Input): Line? {
        if (i.freeBytes == Long.MAX_VALUE || i.freeBytes < 0) return null
        val low = maxOf(i.minFreeBytes * 2, 1L shl 30)
        val text = "${i.freeBytes / (1L shl 20)} Mo libres"
        return when {
            i.minFreeBytes > 0 && i.freeBytes < i.minFreeBytes -> Line("space", Light.RED, "Espace libre", text, "Sous le seuil choisi : les téléchargements eMule sont en pause", "space")
            i.freeBytes < low -> Line("space", Light.ORANGE, "Espace libre", text, "Peu de place : « Place occupée » montre ce qui en prend", "space")
            else -> Line("space", Light.GREEN, "Espace libre", text, "", "space")
        }
    }

    fun battery(i: Input): Line? = when (i.batteryOptimized) {
        null -> null

        true -> Line(
            "battery", Light.ORANGE, "Batterie", "Optimisation de la batterie active",
            "Android peut arrêter l'appli écran éteint : « Garder l'appli active » dit quoi changer, pas à pas", "keepalive",
        )

        false -> Line("battery", Light.GREEN, "Batterie", "L'appli peut tourner écran éteint", "", "keepalive")
    }

    fun permissions(i: Input): Line? = when (i.notificationsAllowed) {
        null -> null

        false -> Line(
            "permissions", Light.ORANGE, "Autorisations", "Notifications refusées",
            "Sans elles, pas d'avis de fin de téléchargement ni de message, et Android arrête plus vite l'appli en arrière-plan", null,
        )

        true -> Line("permissions", Light.GREEN, "Autorisations", "Notifications autorisées", "", null)
    }

    fun app(i: Input): Line =
        if (i.anomalies > 0) Line("app", Light.ORANGE, "Santé de l'appli", "${i.anomalies} anomalie(s) notée(s) depuis le démarrage", "Le détail est dans « Santé de l'appli »", "health")
        else Line("app", Light.GREEN, "Santé de l'appli", "Aucune anomalie depuis le démarrage", "", "health")

    fun crashes(i: Input): Line =
        if (i.unseenCrashes > 0) Line("crashes", Light.RED, "Plantages", "${i.unseenCrashes} rapport(s) de plantage non lu(s)", "Les envoyer aide à corriger la cause", "crashes")
        else Line("crashes", Light.GREEN, "Plantages", "Aucun plantage non lu", "", "crashes")
}
