package fr.lillite.partage.ed2k

/** EM-10: how a point of the eMule health check stands. */
enum class HealthLevel(val label: String) { GOOD("Bon"), INFO("À savoir"), FIX("À corriger") }

/** EM-14: one-tap fixes. The screen shows an action only when it can run it. */
enum class HealthAction(val label: String) {
    START("Démarrer eMule"),
    ALLOW_MOBILE("Autoriser en données mobiles"),
    RECONNECT("Reconnecter"),
    RETRY_PORTS("Réessayer l'ouverture du port"),
    TEST_PORTS("Tester mon port"),
    UPDATE_SERVER_LIST("Mettre à jour la liste des serveurs"),
    RELOAD_KAD("Recharger les contacts Kad"),
    UPDATE_IP_FILTER("Mettre à jour le filtre IP"),
    PICK_FOLDER("Choisir un dossier"),
    ENABLE_UPLOAD("Activer l'envoi"),
    VPN_HELP("Aide VPN"),
    RECOMMENDED("Réglages recommandés"),
}

/**
 * One point of the check: [simple] says it in plain words (EM-13), [technical] keeps the details
 * underneath, [action] fixes it in one tap when there is a fix.
 */
data class HealthPoint(
    val id: String,
    val level: HealthLevel,
    val title: String,
    val simple: String,
    val technical: String = "",
    val action: HealthAction? = null,
)

/** EM-12: the sentence at the top of the screen and of the eMule tab's banner. */
data class HealthSummary(val level: HealthLevel, val text: String)

/** What the check looks at: the engine's state plus what only the app knows. */
data class HealthInput(
    /** eD2k servers or Kad switched on in the settings. */
    val enabled: Boolean,
    val serversOn: Boolean,
    val kadOn: Boolean,
    /** Why the app keeps eMule paused here (mobile data, VPN down, quota…), null when it may run. */
    val pausedReason: String? = null,
    /** eMule is paused only because mobile data is not allowed: one tap allows it. */
    val pausedForMobile: Boolean = false,
    val onMobileData: Boolean = false,
    /** eMule is bound to the VPN (« Lier eMule au VPN »). */
    val viaVpn: Boolean = false,
    /** Null when the engine is not built yet. */
    val state: Ed2kState? = null,
    /** Milliseconds since eMule started (0 when stopped): the first minutes are « connecting ». */
    val sinceStartMs: Long = 0,
    val lastPortTest: PortTestResult? = null,
    val ipFilterOn: Boolean = true,
    val ipFilterRanges: Int = 0,
    val folderWritable: Boolean = true,
    val freeBytes: Long = Long.MAX_VALUE,
    val minFreeBytes: Long = 0,
    val uploadOn: Boolean = true,
    /** Phone clock minus the time of a server on the Internet, seconds; null when unknown. */
    val clockSkewSeconds: Long? = null,
    /** Ed2kEngine.retryPortMapping and reconnectServer are available (connection specification, lot 2). */
    val portActions: Boolean = false,
)

/**
 * EM-10 to EM-13: the eMule health check, in plain words. Plain Kotlin: the screen gives the
 * input every 2 s while it is visible and shows the points; nothing here acts on the engine.
 */
object EmuleHealth {
    /** Before this, no server and no Kad contact is « still connecting », not a problem. */
    const val CONNECTING_MS = 120_000L
    const val CLOCK_SKEW_S = 300L

    const val HIGH_ID = "Les autres clients peuvent te joindre directement : plus de sources, meilleur rang dans les files."
    const val LOW_ID = "Tu peux télécharger, mais certains clients ne peuvent pas te joindre : un peu moins de sources. Ce n'est pas grave."
    const val CGNAT = "En 4G/5G l'opérateur partage ton adresse avec d'autres abonnés (CGNAT) : aucun port ne peut s'ouvrir, c'est normal. Seul un VPN avec redirection de port donne une ID haute."
    const val KAD = "Kad est le réseau eMule sans serveur : il trouve des sources et des fichiers même sans serveur."

    fun check(i: HealthInput): List<HealthPoint> {
        val s = i.state
        val p = mutableListOf(engine(i, s))
        if (!i.enabled || i.pausedReason != null || s == null || !s.running) return p + storage(i)
        val early = i.sinceStartMs in 0 until CONNECTING_MS
        if (i.serversOn) p += servers(i, s, early)
        if (i.kadOn) p += kad(i, s, early)
        p += portsPoint(i, s)
        p += portTest(i)
        p += ipFilter(i)
        p += upload(i)
        clock(i)?.let { p += it }
        return p + storage(i)
    }

    /** Allowed here, and running. */
    private fun engine(i: HealthInput, s: Ed2kState?): HealthPoint = when {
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

    private fun servers(i: HealthInput, s: Ed2kState, early: Boolean): List<HealthPoint> {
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
                HealthPoint("id", HealthLevel.GOOD, "ID haute", HIGH_ID)
            } else {
                HealthPoint("id", HealthLevel.INFO, "ID basse", LOW_ID + if (i.onMobileData) " $CGNAT" else "", action = portFix(i))
            }
        }
        return p
    }

    private fun noServerAction(i: HealthInput, s: Ed2kState): HealthAction? = when {
        i.portActions -> HealthAction.RECONNECT
        s.knownServers == 0 -> HealthAction.UPDATE_SERVER_LIST
        else -> null
    }

    private fun kad(i: HealthInput, s: Ed2kState, early: Boolean): HealthPoint {
        val k = s.kad
        return when {
            k == null -> HealthPoint("kad", HealthLevel.INFO, "Kad démarre", KAD)

            k.contacts == 0 && early -> HealthPoint("kad", HealthLevel.INFO, "Kad se remplit", "Kad cherche ses premiers contacts. $KAD", s.kadLine())

            k.contacts == 0 -> HealthPoint("kad", HealthLevel.FIX, "Kad n'a aucun contact", "Kad ne joint personne pour l'instant. $KAD", s.kadLine(), HealthAction.RELOAD_KAD)

            k.firewalled -> HealthPoint(
                "kad", HealthLevel.INFO, "Kad marche, derrière un pare-feu",
                "${k.contacts} contacts. Les autres passent par un relais (buddy) pour te joindre. $KAD", s.kadLine(), portFix(i),
            )

            else -> HealthPoint("kad", HealthLevel.GOOD, "Kad marche", "${k.contacts} contacts, et les autres peuvent te joindre.", s.kadLine())
        }
    }

    private fun portsPoint(i: HealthInput, s: Ed2kState): HealthPoint {
        val mapping = s.portMapping
        return when {
            i.onMobileData && !i.viaVpn -> HealthPoint("ports", HealthLevel.INFO, "Ports en données mobiles", CGNAT, ports(s), HealthAction.VPN_HELP)

            mapping == null -> HealthPoint("ports", HealthLevel.INFO, "Ouverture des ports en cours", "L'appli demande à ta box de laisser entrer les autres clients.", ports(s))

            // the engine's note (Ed2kEngine.mappingNote); the connection specification adds a structured status later
            mapping.startsWith("Ports ouverts sur la box") -> HealthPoint(
                "ports", HealthLevel.GOOD, "Ports ouverts sur la box", "Ta box laisse entrer les autres clients.", ports(s) + " · " + mapping,
            )

            mapping.startsWith("Ports ouverts en partie") -> HealthPoint(
                "ports", HealthLevel.INFO, "Ports ouverts en partie", "Ta box a ouvert une partie des ports seulement : eMule marche, avec un peu moins de sources.",
                ports(s) + " · " + mapping, portFix(i),
            )

            else -> HealthPoint(
                "ports", HealthLevel.INFO, "Ports pas ouverts sur la box",
                "Ta box n'a pas accepté l'ouverture automatique (UPnP, NAT-PMP ou PCP désactivé, ou box trop ancienne). Tu peux l'activer dans la box ou y rediriger les ports à la main.",
                ports(s) + " · " + mapping, portFix(i),
            )
        }
    }

    private fun portTest(i: HealthInput): HealthPoint {
        val t = i.lastPortTest
            ?: return HealthPoint("portTest", HealthLevel.INFO, "Port pas encore testé", "Un test dit si les autres peuvent te joindre.", action = HealthAction.TEST_PORTS)
        return when (t.tcpOpen) {
            true -> HealthPoint("portTest", HealthLevel.GOOD, "Test du port : ouvert", "Ton port est joignable depuis Internet.", t.tcpDetail, HealthAction.TEST_PORTS)

            false -> HealthPoint(
                "portTest", HealthLevel.INFO, "Test du port : fermé",
                "Ton port n'est pas joignable depuis Internet. " + if (i.onMobileData || t.cgnat) CGNAT else "Active UPnP sur la box, ou redirige le port à la main.",
                t.tcpDetail, HealthAction.TEST_PORTS,
            )

            null -> HealthPoint("portTest", HealthLevel.INFO, "Test du port impossible", "Le service de test n'a pas répondu ; réessaie plus tard.", t.tcpDetail, HealthAction.TEST_PORTS)
        }
    }

    private fun ipFilter(i: HealthInput): HealthPoint = when {
        !i.ipFilterOn -> HealthPoint("ipFilter", HealthLevel.INFO, "Filtre IP coupé", "Les adresses des listes anti-espions ne sont pas bloquées.", action = HealthAction.RECOMMENDED)
        i.ipFilterRanges > 0 -> HealthPoint("ipFilter", HealthLevel.GOOD, "Filtre IP chargé", "${i.ipFilterRanges} plages d'adresses bloquées.")
        else -> HealthPoint("ipFilter", HealthLevel.FIX, "Filtre IP vide", "Le filtre IP est activé mais sa liste n'est pas chargée.", action = HealthAction.UPDATE_IP_FILTER)
    }

    private fun upload(i: HealthInput): HealthPoint = if (i.uploadOn) {
        HealthPoint("upload", HealthLevel.GOOD, "Envoi activé", "Envoyer te donne des crédits : tu passes devant dans les files des autres.")
    } else {
        HealthPoint("upload", HealthLevel.INFO, "Envoi coupé", "Sans envoi, tu n'as pas de crédits et ton rang chez les autres baisse.", action = HealthAction.ENABLE_UPLOAD)
    }

    private fun clock(i: HealthInput): HealthPoint? {
        val d = i.clockSkewSeconds ?: return null
        val gap = kotlin.math.abs(d)
        return if (gap > CLOCK_SKEW_S) {
            HealthPoint(
                "clock", HealthLevel.FIX, "Heure du téléphone décalée",
                "L'heure du téléphone a ${gap / 60} min d'écart avec Internet : active « Date et heure automatiques » dans les réglages d'Android.",
            )
        } else {
            HealthPoint("clock", HealthLevel.GOOD, "Heure du téléphone juste", "Moins de 5 min d'écart avec Internet.")
        }
    }

    private fun storage(i: HealthInput): List<HealthPoint> = listOf(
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

    private fun portFix(i: HealthInput): HealthAction? = when {
        i.onMobileData && !i.viaVpn -> HealthAction.VPN_HELP
        i.portActions -> HealthAction.RETRY_PORTS
        else -> HealthAction.TEST_PORTS
    }

    private fun ports(s: Ed2kState) = "TCP ${s.ports.tcp} · UDP ${s.ports.udp}" + (s.ports.kad?.let { " · Kad $it" } ?: "")

    /** EM-12: one sentence for the top of the screen and the banner. */
    fun summary(i: HealthInput, points: List<HealthPoint> = check(i)): HealthSummary {
        val s = i.state
        val fix = points.any { it.level == HealthLevel.FIX }
        return when {
            !i.enabled -> HealthSummary(HealthLevel.INFO, "eMule est coupé")
            i.pausedReason != null -> HealthSummary(HealthLevel.FIX, "eMule est en pause : ${i.pausedReason}")
            s == null || !s.running -> HealthSummary(HealthLevel.FIX, "eMule est arrêté")
            isolated(s) -> isolatedSummary(i)
            s.reachability == Reachability.OPEN -> if (fix) HealthSummary(HealthLevel.FIX, "eMule marche, avec un point à corriger") else HealthSummary(HealthLevel.GOOD, "eMule marche bien")
            else -> HealthSummary(if (fix) HealthLevel.FIX else HealthLevel.INFO, "eMule marche, avec moins de sources (ID basse)")
        }
    }

    /** Neither a server nor a Kad contact. */
    private fun isolated(s: Ed2kState) = s.server == null && (s.kad?.contacts ?: 0) == 0

    private fun isolatedSummary(i: HealthInput) =
        if (i.sinceStartMs in 0 until CONNECTING_MS) HealthSummary(HealthLevel.INFO, "eMule se connecte…") else HealthSummary(HealthLevel.FIX, "eMule ne trouve aucun serveur")

    private val IPV4 = Regex("""\b(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}\b""")
    private val IPV6 = Regex("""\b(?:[0-9a-fA-F]{1,4}:){2,7}[0-9a-fA-F]{0,4}\b""")

    /** EM-16: addresses masked (the first two numbers of an IPv4 kept, to tell a box from a VPN). */
    fun mask(text: String, nickname: String = ""): String {
        var t = IPV4.replace(text) { "${it.groupValues[1]}.${it.groupValues[2]}.x.x" }
        t = IPV6.replace(t) { "x:x:x:x" }
        if (nickname.isNotBlank()) t = t.replace(nickname, "(pseudo)")
        return t
    }

    /** EM-16: the plain-text diagnostic copied by « Copier le diagnostic », addresses and nickname masked. */
    fun report(i: HealthInput, extra: List<String> = emptyList(), nickname: String = ""): String {
        val points = check(i)
        val sb = StringBuilder()
        sb.append("État d'eMule : ").append(summary(i, points).text).append('\n')
        for (pt in points) {
            sb.append("[").append(pt.level.label).append("] ").append(pt.title).append(" : ").append(pt.simple)
            if (pt.technical.isNotEmpty()) sb.append(" (").append(pt.technical).append(')')
            sb.append('\n')
        }
        extra.forEach { sb.append(it).append('\n') }
        return mask(sb.toString().trimEnd(), nickname)
    }
}

/**
 * EM-18: gentle self-repair. Decides, from the state, when the app should try again by itself:
 * no server for 3 min while the list has some, or Kad without a contact for 2 min. Each repair at
 * most once every 10 min, so that servers never see us hammering (anti-ban).
 */
class EmuleSelfRepair(private val minGapMs: Long = 10 * 60_000L) {
    enum class Repair { RECONNECT, RELOAD_KAD }

    private var noServerSince = -1L
    private var noKadSince = -1L
    private val last = mutableMapOf<Repair, Long>()

    /** Repairs due at [now] for [state]; the caller runs them and writes them to the journal. */
    fun due(now: Long, state: Ed2kState, serversOn: Boolean, kadOn: Boolean): List<Repair> {
        if (!state.running) {
            noServerSince = -1
            noKadSince = -1
            return emptyList()
        }
        val out = mutableListOf<Repair>()
        noServerSince = since(serversOn && state.server == null && state.knownServers > 0, noServerSince, now)
        if (noServerSince >= 0 && now - noServerSince >= 3 * 60_000L && ready(Repair.RECONNECT, now)) out += Repair.RECONNECT
        noKadSince = since(kadOn && state.kad?.contacts == 0, noKadSince, now)
        if (noKadSince >= 0 && now - noKadSince >= 2 * 60_000L && ready(Repair.RELOAD_KAD, now)) out += Repair.RELOAD_KAD
        out.forEach { last[it] = now }
        return out
    }

    /** When the problem started: kept while it lasts, -1 once it is gone. */
    private fun since(problem: Boolean, start: Long, now: Long) = when {
        !problem -> -1L
        start < 0 -> now
        else -> start
    }

    private fun ready(r: Repair, now: Long) = last[r]?.let { now - it >= minGapMs } ?: true
}
