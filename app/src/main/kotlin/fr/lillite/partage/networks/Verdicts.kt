package fr.lillite.partage.networks

import fr.lillite.partage.UserSettings
import fr.lillite.partage.i2p.I2pStatus

/** What a verdict is made from: the settings, the context and what the probe read. */
private class In(val check: Check, val s: UserSettings, val c: NetContext, val m: Measure) {
    fun ok(measured: String) = CheckResult(check, Verdict.OK, measured)
    fun warn(measured: String, advice: String? = null, remedy: Remedy? = null) = CheckResult(check, Verdict.WARN, measured, advice, remedy)
    fun fail(measured: String, advice: String? = null, remedy: Remedy? = null) = CheckResult(check, Verdict.FAIL, measured, advice, remedy)

    /** OK when [good], else a warning with [advice]. */
    fun okIf(good: Boolean, measured: String, advice: String? = null) = if (good) ok(measured) else warn(measured, advice)
}

/**
 * The pure part of the checks (RX-15): what was measured becomes a verdict, a sentence with the
 * numbers and what to do. One small rule per check, tested on the JVM.
 */
object Verdicts {
    private val rules: Map<Check, (In) -> CheckResult> = mapOf(
        Check.BITTORRENT to ::btPort, Check.BT_PORT to ::btPort, Check.DHT to ::dht, Check.DHT_INDEX to ::dhtIndex,
        Check.PUBLIC_TRACKERS to ::trackers, Check.PROXY to ::proxy,
        Check.I2P_SAM to ::sam, Check.I2P_ROUTER to ::router, Check.I2P_DHT to ::i2pDht,
        Check.ED2K to EmuleRules::servers, Check.KAD to EmuleRules::kad, Check.ED2K_SECONDARY to EmuleRules::secondary, Check.ED2K_PORTS to EmuleRules::ports,
        Check.LOCAL_NETWORK to OtherRules::localNetwork, Check.VPN to OtherRules::vpn, Check.IRC to OtherRules::irc, Check.LINK to OtherRules::link,
        Check.IPV6_FIREWALL to OtherRules::ipv6Firewall, Check.IPV6 to OtherRules::ipv6, Check.SEARCH_SOURCES to OtherRules::sources, Check.WEB_UI to OtherRules::webUi,
    )

    fun of(check: Check, s: UserSettings, c: NetContext, m: Measure): CheckResult =
        rules[check]?.invoke(In(check, s, c, m)) ?: CheckResult(check, Verdict.SKIPPED, "rien à mesurer")

    private fun btPort(i: In): CheckResult {
        val port = i.m.btPort ?: 0
        // libtorrent may not have said yet whether peers reached it: never « ouvert » before it does
        return when {
            port == 0 -> i.fail("aucun port d'écoute", "Redémarre les réseaux", Remedy.APPLY_NOW)
            i.m.btFirewalled == true -> i.warn("port $port à l'écoute, mais fermé de l'extérieur", "Tout marche, avec moins de pairs : laisse UPnP et NAT-PMP activés ou ouvre ce port sur la box")
            i.m.btFirewalled == null -> i.ok("port $port à l'écoute, ouverture vue de l'extérieur pas encore connue" + dhtWords(i))
            else -> i.ok("port $port à l'écoute et ouvert" + dhtWords(i))
        }
    }

    private fun dhtWords(i: In) = i.m.dhtNodes?.let { " · $it nœuds DHT" } ?: ""

    private fun dht(i: In): CheckResult {
        val dead = i.m.deadRouters.orEmpty()
        val nodes = i.m.dhtNodes ?: 0
        val text = "$nodes nœuds DHT" + if (dead.isEmpty()) "" else " · nœuds d'amorçage introuvables : ${dead.joinToString()}"
        return i.okIf(nodes > 0, text, "La DHT se remplit en une minute environ après le démarrage")
    }

    private fun dhtIndex(i: In) = i.ok("${i.m.indexed ?: 0} torrents dans l'index local")

    private fun trackers(i: In): CheckResult {
        val t = i.m.trackers ?: return i.warn("catalogue des trackers pas encore lu")
        val failed = if (t.listsFailed.isEmpty()) "" else " · ${t.listsFailed.size} liste(s) illisible(s)"
        return i.okIf(t.usable > 0, "${t.usable} trackers utilisables sur ${t.known} connus · ${t.refused} refusés · ${t.listsRead} listes lues$failed", "La liste se met à jour une fois par jour : réessaie plus tard")
    }

    private fun proxy(i: In) = when (i.m.proxyReachable) {
        true -> i.ok("le proxy répond")
        false -> i.fail("le proxy ne répond pas", "Vérifie son adresse et son port dans Sécurité et confidentialité")
        null -> CheckResult(i.check, Verdict.SKIPPED, "aucun proxy réglé")
    }

    private fun sam(i: In) =
        if (i.c.samAnswers == true) i.ok("le pont SAM répond") else i.fail("le pont SAM ne répond pas", "Allume le routeur intégré ou démarre ton appli I2P", Remedy.OPEN_I2P)

    private fun router(i: In): CheckResult {
        val r = i.c.i2p
        val st = r?.status
        return when {
            r?.error != null -> i.fail("le routeur n'a pas démarré : ${r.error}", remedy = Remedy.OPEN_I2P)
            st == null -> i.warn("le routeur démarre", "Attends un peu puis vérifie encore")
            !st.ready -> i.warn(i2pLine(st), "Le routeur rejoint le réseau : quelques minutes au premier démarrage")
            else -> i.okIf(st.networkOk, i2pLine(st), "Le routeur est derrière un pare-feu : il marche, avec des tunnels un peu moins bons")
        }
    }

    private fun i2pDht(i: In): CheckResult {
        val d = i.m.i2pDht ?: return i.warn("état de la DHT I2P inconnu")
        return i.okIf(d.nodes > 0, "${d.nodes} nœuds DHT I2P · ${d.peersFound} pairs trouvés · ${d.torrentsAnnounced} torrents annoncés · ${d.state}", "La DHT I2P se remplit quand le routeur a ses tunnels")
    }

    private fun i2pLine(st: I2pStatus) =
        "${st.inboundTunnels} tunnels entrants, ${st.outboundTunnels} sortants, ${st.transitTunnels} en transit · ${st.knownRouters} routeurs connus · " +
            "réussite des tunnels ${st.tunnelSuccessPercent} % · SAM " + if (st.samReady) "prêt" else "pas encore prêt"

    private object EmuleRules {
        fun servers(i: In): CheckResult {
            val e = i.m.ed2k ?: return i.warn("état d'eMule inconnu")
            val server = e.server
            return when {
                !e.running -> i.fail("eMule n'est pas en marche", remedy = Remedy.START_NETWORKS)
                !i.s.emule.servers -> i.ok("eMule en marche, Kad seulement (serveurs coupés)")
                server == null -> i.warn(e.serverLine() + " · ${e.knownServers} serveurs connus", "La connexion à un serveur prend quelques secondes")
                server.highId -> i.ok(e.serverLine())
                else -> i.warn(e.serverLine(), "ID basse : le port TCP n'est pas joignable de l'extérieur ; moins de sources", Remedy.OPEN_EMULE)
            }
        }

        fun kad(i: In): CheckResult {
            val e = i.m.ed2k ?: return i.warn("état d'eMule inconnu")
            val k = e.kad
            return when {
                k == null -> i.fail("Kad n'est pas en marche")
                k.contacts == 0 -> i.warn(e.kadLine(), "Kad se remplit en quelques minutes", Remedy.RECHECK_KAD)
                k.firewalled -> i.warn(e.kadLine(), "Kad marche derrière un pare-feu, avec un ami (buddy)", Remedy.RECHECK_KAD)
                else -> i.ok(e.kadLine())
            }
        }

        fun secondary(i: In): CheckResult {
            val e = i.m.ed2k ?: return i.warn("état d'eMule inconnu")
            if (e.server == null) return CheckResult(i.check, Verdict.SKIPPED, "aucun serveur principal connecté : les secondaires viennent après lui")
            return i.okIf(e.secondary.isNotEmpty(), "${e.secondary.size} serveur(s) secondaire(s) connecté(s)")
        }

        fun ports(i: In): CheckResult {
            val e = i.m.ed2k ?: return i.warn("état d'eMule inconnu")
            val p = i.m.ports ?: return i.warn("box : " + (e.portMapping ?: "pas encore essayé") + " · test extérieur impossible")
            val text = portWords(e, p)
            if (p.tcpOpen == true && p.kadOpen != false) return i.ok(text)
            // the port test's own advice first (the eMule tab gives the same), else the general one
            return i.warn(text, p.advice.firstOrNull() ?: "Les ports fermés donnent une ID basse : tout marche, avec moins de sources", Remedy.OPEN_EMULE)
        }

        private fun portWords(e: fr.lillite.partage.ed2k.Ed2kState, p: fr.lillite.partage.ed2k.PortTestResult): String {
            val tcp = "TCP ${e.ports.tcp} " + when (p.tcpOpen) { true -> "ouvert"; false -> "fermé"; null -> "non testé (${p.tcpDetail})" }
            val kad = when (p.kadOpen) { true -> "UDP ouvert (Kad)"; false -> "UDP fermé (Kad)"; null -> "UDP non confirmé" }
            val box = "box : " + (p.mapping ?: e.portMapping ?: "pas encore essayé")
            return "$tcp · $kad · $box" + if (p.cgnat) " · adresse partagée par l'opérateur (CGNAT)" else ""
        }
    }

    private object OtherRules {
        fun localNetwork(i: In) = if (i.c.localNetwork) {
            i.ok("accès au réseau local accordé")
        } else {
            i.fail("accès au réseau local refusé", "Sans lui : pas d'ouverture de port sur la box ni de pairs du même Wi-Fi", Remedy.ALLOW_LOCAL_NETWORK)
        }

        fun vpn(i: In) = if (i.c.vpn) i.ok("un VPN est en marche") else i.warn("aucun VPN en marche", remedy = Remedy.OPEN_PROTECTION)

        fun irc(i: In) = when {
            i.c.ircConnected -> i.ok("connecté au serveur IRC")
            i.c.ircError != null -> i.fail(i.c.ircError)
            else -> i.warn("pas connecté", "Connecte-toi depuis la fenêtre IRC de l'onglet eMule")
        }

        fun link(i: In) = when {
            i.c.offline -> i.warn("aucune connexion")
            i.c.mobile -> i.ok("en données mobiles")
            else -> i.ok("en Wi-Fi ou réseau illimité")
        }

        fun ipv6Firewall(i: In) = i.ok("pare-feu IPv6 : " + (i.m.ipv6Firewall ?: "pas encore essayé"))

        fun ipv6(i: In) = i.okIf(i.m.publicIpv6 == true, if (i.m.publicIpv6 == true) "le téléphone a une adresse IPv6 publique" else "pas d'adresse IPv6 publique sur ce réseau",
            "Tout marche en IPv4 ; IPv6 donne des pairs en plus quand le réseau l'offre",)

        fun sources(i: In): CheckResult {
            val (on, all) = i.m.sources ?: return i.warn("sources inconnues")
            return i.okIf(on > 0, "$on source(s) de recherche active(s) sur $all")
        }

        fun webUi(i: In) = when {
            i.c.webUiError != null -> i.fail(i.c.webUiError, remedy = Remedy.OPEN_WEB_UI)
            i.m.webUi.isNullOrEmpty() -> i.warn("pas encore à l'écoute")
            else -> i.ok("à l'écoute sur ${i.m.webUi.size} adresse(s) du réseau local")
        }
    }
}
