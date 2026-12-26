package fr.lillite.partage.networks

import fr.lillite.partage.R
import fr.lillite.partage.UserSettings
import fr.lillite.partage.i18n.appText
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
        rules[check]?.invoke(In(check, s, c, m)) ?: CheckResult(check, Verdict.SKIPPED, appText(R.string.rx_verdicts_rien_mesurer))

    private fun btPort(i: In): CheckResult {
        val port = i.m.btPort ?: 0
        // libtorrent may not have said yet whether peers reached it: never « ouvert » before it does
        return when {
            port == 0 -> i.fail(appText(R.string.rx_verdicts_aucun_port_ecoute), appText(R.string.rx_verdicts_redemarre_reseaux), Remedy.APPLY_NOW)
            i.m.btFirewalled == true -> i.warn(appText(R.string.rx_verdicts_port_ecoute_mais, port), appText(R.string.rx_verdicts_tout_marche_moins))
            i.m.btFirewalled == null -> i.ok(appText(R.string.rx_verdicts_port_ecoute_ouverture, port) + dhtWords(i))
            else -> i.ok(appText(R.string.rx_verdicts_port_ecoute_ouvert, port) + dhtWords(i))
        }
    }

    private fun dhtWords(i: In) = i.m.dhtNodes?.let { appText(R.string.rx_verdicts_nuds_dht, it) } ?: ""

    private fun dht(i: In): CheckResult {
        val dead = i.m.deadRouters.orEmpty()
        val nodes = i.m.dhtNodes ?: 0
        val skipped = i.m.skippedRouters.orEmpty()
        val text = appText(R.string.rx_verdicts_nuds_dht2, nodes) + (if (dead.isEmpty()) "" else appText(R.string.rx_verdicts_nuds_amorcage_introuvables, dead.joinToString())) +
            if (skipped.isEmpty()) "" else appText(R.string.rx_verdicts_amorcage_sautes, skipped.joinToString())
        return i.okIf(nodes > 0, text, appText(R.string.rx_verdicts_dht_remplit_minute))
    }

    private fun dhtIndex(i: In) = i.ok(appText(R.string.rx_verdicts_torrents_index_local, i.m.indexed ?: 0))

    private fun trackers(i: In): CheckResult {
        val t = i.m.trackers ?: return i.warn(appText(R.string.rx_verdicts_catalogue_trackers_encore))
        val failed = if (t.listsFailed.isEmpty()) "" else appText(R.string.rx_verdicts_liste_illisible, t.listsFailed.size)
        return i.okIf(t.usable > 0, appText(R.string.rx_verdicts_trackers_utilisables_connus, t.usable, t.known, t.refused, t.listsRead, failed), appText(R.string.rx_verdicts_liste_met_jour))
    }

    private fun proxy(i: In) = when (i.m.proxyReachable) {
        true -> i.ok(appText(R.string.rx_verdicts_proxy_repond))
        false -> i.fail(appText(R.string.rx_verdicts_proxy_repond2), appText(R.string.rx_verdicts_verifie_son_adresse))
        null -> CheckResult(i.check, Verdict.SKIPPED, appText(R.string.rx_verdicts_aucun_proxy_regle))
    }

    private fun sam(i: In) =
        if (i.c.samAnswers == true) i.ok(appText(R.string.rx_verdicts_pont_sam_repond)) else i.fail(appText(R.string.rx_verdicts_pont_sam_repond2), appText(R.string.rx_verdicts_allume_routeur_integre), Remedy.OPEN_I2P)

    private fun router(i: In): CheckResult {
        val r = i.c.i2p
        val st = r?.status
        // stopped on purpose by the VPN kill switch: a wait with its reason, not a failure
        return when {
            r?.held != null -> i.warn(r.held)
            r?.error != null -> i.fail(appText(R.string.rx_verdicts_routeur_demarre, r.error), remedy = Remedy.OPEN_I2P)
            st == null -> i.warn(appText(R.string.rx_networkstates_routeur_demarre), appText(R.string.rx_verdicts_attends_peu_puis))
            st.offline || st.clockSkew -> i.warn(I2pProgress.text(r) ?: i2pLine(st))
            !st.ready -> i.warn(i2pLine(st), appText(R.string.rx_verdicts_routeur_rejoint_reseau))
            else -> i.okIf(st.networkOk, i2pLine(st), appText(R.string.rx_verdicts_routeur_derriere_pare))
        }
    }

    private fun i2pDht(i: In): CheckResult {
        val d = i.m.i2pDht ?: return i.warn(appText(R.string.rx_verdicts_etat_dht_inconnu))
        return i.okIf(d.nodes > 0, appText(R.string.rx_verdicts_nuds_dht_pairs, d.nodes, d.peersFound, d.torrentsAnnounced, d.state), appText(R.string.rx_verdicts_dht_remplit_quand))
    }

    private fun i2pLine(st: I2pStatus) =
        appText(R.string.rx_verdicts_tunnels_entrants_sortants, st.inboundTunnels, st.outboundTunnels, st.transitTunnels, st.knownRouters, st.tunnelSuccessPercent) +
            if (st.samReady) appText(R.string.rx_verdicts_pret) else appText(R.string.rx_verdicts_encore_pret)

    private object EmuleRules {
        fun servers(i: In): CheckResult {
            val e = i.m.ed2k ?: return i.warn(appText(R.string.rx_verdicts_etat_emule_inconnu))
            val server = e.server
            return when {
                !e.running -> i.fail(appText(R.string.rx_verdicts_emule_marche), remedy = Remedy.START_NETWORKS)
                !i.s.emule.servers -> i.ok(appText(R.string.rx_verdicts_emule_marche_kad))
                server == null -> i.warn(e.serverLine() + appText(R.string.rx_verdicts_serveurs_connus, e.knownServers), appText(R.string.rx_verdicts_connexion_serveur_prend))
                server.highId -> i.ok(e.serverLine())
                else -> i.warn(e.serverLine(), appText(R.string.rx_verdicts_basse_port_tcp), Remedy.OPEN_EMULE)
            }
        }

        fun kad(i: In): CheckResult {
            val e = i.m.ed2k ?: return i.warn(appText(R.string.rx_verdicts_etat_emule_inconnu))
            val k = e.kad
            return when {
                k == null -> i.fail(appText(R.string.rx_verdicts_kad_marche))
                k.contacts == 0 -> i.warn(e.kadLine(), appText(R.string.rx_verdicts_kad_remplit_minutes), Remedy.RECHECK_KAD)
                k.firewalled -> i.warn(e.kadLine(), appText(R.string.rx_verdicts_kad_marche_derriere), Remedy.RECHECK_KAD)
                else -> i.ok(e.kadLine())
            }
        }

        fun secondary(i: In): CheckResult {
            val e = i.m.ed2k ?: return i.warn(appText(R.string.rx_verdicts_etat_emule_inconnu))
            if (e.server == null) return CheckResult(i.check, Verdict.SKIPPED, appText(R.string.rx_verdicts_aucun_serveur_principal))
            return i.okIf(e.secondary.isNotEmpty(), appText(R.string.rx_verdicts_serveur_secondaire_connecte, e.secondary.size))
        }

        fun ports(i: In): CheckResult {
            val e = i.m.ed2k ?: return i.warn(appText(R.string.rx_verdicts_etat_emule_inconnu))
            val p = i.m.ports ?: return i.warn(appText(R.string.rx_verdicts_box) + (e.portMapping ?: appText(R.string.rx_verdicts_encore_essaye)) + appText(R.string.rx_verdicts_test_exterieur_impossible))
            val text = portWords(e, p)
            if (p.tcpOpen == true && p.kadOpen != false) return i.ok(text)
            // the port test's own advice first (the eMule tab gives the same), else the general one
            return i.warn(text, p.advice.firstOrNull() ?: appText(R.string.rx_verdicts_ports_fermes_donnent), Remedy.OPEN_EMULE)
        }

        private fun portWords(e: fr.lillite.partage.ed2k.Ed2kState, p: fr.lillite.partage.ed2k.PortTestResult): String {
            val tcp = "TCP ${e.ports.tcp} " + when (p.tcpOpen) { true -> appText(R.string.rx_verdicts_ouvert); false -> appText(R.string.rx_verdicts_ferme); null -> appText(R.string.rx_verdicts_non_teste, p.tcpDetail) }
            val kad = when (p.kadOpen) { true -> appText(R.string.rx_verdicts_udp_ouvert_kad); false -> appText(R.string.rx_verdicts_udp_ferme_kad); null -> appText(R.string.rx_verdicts_udp_non_confirme) }
            val box = appText(R.string.rx_verdicts_box) + (p.mapping ?: e.portMapping ?: appText(R.string.rx_verdicts_encore_essaye))
            return "$tcp · $kad · $box" + if (p.cgnat) appText(R.string.rx_verdicts_adresse_partagee_operateur) else ""
        }
    }

    private object OtherRules {
        fun localNetwork(i: In) = if (i.c.localNetwork) {
            i.ok(appText(R.string.rx_verdicts_acces_reseau_local))
        } else {
            i.fail(appText(R.string.rx_verdicts_acces_reseau_local2), appText(R.string.rx_verdicts_sans_lui_ouverture), Remedy.ALLOW_LOCAL_NETWORK)
        }

        fun vpn(i: In) = if (i.c.vpn) i.ok(appText(R.string.rx_verdicts_vpn_marche)) else i.warn(appText(R.string.rx_networkstates_aucun_vpn_marche), remedy = Remedy.OPEN_PROTECTION)

        fun irc(i: In) = when {
            i.c.ircConnected -> i.ok(appText(R.string.rx_verdicts_connecte_serveur_irc))
            i.c.ircError != null -> i.fail(i.c.ircError)
            else -> i.warn(appText(R.string.rx_networkstates_connecte), appText(R.string.rx_verdicts_connecte_toi_depuis))
        }

        fun link(i: In) = when {
            i.c.offline -> i.warn(appText(R.string.rx_verdicts_aucune_connexion))
            i.c.mobile -> i.ok(appText(R.string.rx_verdicts_donnees_mobiles))
            else -> i.ok(appText(R.string.rx_verdicts_reseau_illimite))
        }

        fun ipv6Firewall(i: In) = i.ok(appText(R.string.rx_verdicts_pare_feu_ipv) + (i.m.ipv6Firewall ?: appText(R.string.rx_verdicts_encore_essaye)))

        fun ipv6(i: In) = i.okIf(i.m.publicIpv6 == true, if (i.m.publicIpv6 == true) appText(R.string.rx_verdicts_telephone_adresse_ipv) else appText(R.string.rx_verdicts_adresse_ipv_publique),
            appText(R.string.rx_verdicts_tout_marche_ipv),)

        fun sources(i: In): CheckResult {
            val (on, all) = i.m.sources ?: return i.warn(appText(R.string.rx_verdicts_sources_inconnues))
            return i.okIf(on > 0, appText(R.string.rx_verdicts_source_recherche_active, on, all))
        }

        fun webUi(i: In) = when {
            i.c.webUiError != null -> i.fail(i.c.webUiError, remedy = Remedy.OPEN_WEB_UI)
            i.m.webUi.isNullOrEmpty() -> i.warn(appText(R.string.rx_verdicts_encore_ecoute))
            else -> i.ok(appText(R.string.rx_verdicts_ecoute_adresse_reseau, i.m.webUi.size))
        }
    }
}
