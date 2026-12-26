package fr.lillite.partage.networks

import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText

/**
 * Where the built-in I2P router stands, in words, when it is not ready: the same sentence on the
 * search screen, Réglages › BitTorrent › Sécurité and Tous les réseaux. A first start takes minutes
 * (router list, then tunnels): each step is said with its numbers, so that « slow » never reads
 * as « broken ».
 */
object I2pProgress {
    /** What the router does now; null when it is ready (and online) or not wanted. */
    fun text(r: I2pRouterState?): String? {
        val st = r?.status
        return when {
            r == null -> null
            r.error != null -> r.error
            !r.bound || st == null -> appText(R.string.rx_networkstates_routeur_demarre)
            st.offline -> appText(R.string.i2p_etat_hors_ligne)
            st.clockSkew -> appText(R.string.i2p_etat_horloge)
            st.ready -> null
            st.inboundTunnels == 0 && st.outboundTunnels == 0 -> appText(R.string.rx_networkstates_routeur_rejoint_reseau, st.knownRouters)
            else -> appText(R.string.i2p_etat_tunnels, st.inboundTunnels, st.outboundTunnels, st.knownRouters)
        }
    }
}

/** When the built-in I2P router runs. */
object I2pRules {
    /**
     * While BitTorrent runs with the built-in router on, never while the VPN kill switch holds the
     * networks ([killSwitch], its reason): the router carries other users' tunnels and would reach
     * them without the VPN.
     */
    fun routerWanted(started: Boolean, bittorrent: Boolean, builtIn: Boolean, killSwitch: String?): Boolean =
        started && bittorrent && builtIn && killSwitch == null
}
