package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.net.MapProtocol
import fr.lillite.partage.core.net.PortMapper
import java.net.InetAddress

/**
 * How a VPN forwards a port to the phone (the VPN assistant, step 9). Through a VPN with
 * port forwarding eMule gets a high ID even on 4G/5G behind the operator's CGNAT.
 */
enum class VpnForwardMode(val label: String, val help: String) {
    NONE("Aucune", "eMule garde ses ports ; derrière un VPN sans redirection, ID basse"),
    NAT_PMP(
        "Automatique (NAT-PMP : Proton VPN…)",
        "Active la redirection de port dans le VPN (Proton : profil P2P, « Port forwarding » activé). " +
            "L'appli demande un port au VPN toutes les 45 s et y place eMule",
    ),
    FIXED(
        "Port fixe (AirVPN, Windscribe…)",
        "Crée un port redirigé sur le site du VPN, vers le même numéro de port local, puis indique-le ici",
    ),
}

data class VpnForwardConfig(
    val mode: VpnForwardMode = VpnForwardMode.NONE,
    /** NAT-PMP gateway inside the VPN (Proton: 10.2.0.1); empty = the VPN's own gateway. */
    val gateway: String = "10.2.0.1",
    val fixedTcp: Int = 0,
    /** 0 = the same number as TCP. */
    val fixedUdp: Int = 0,
)

/**
 * CX-60: the network that listens on the port the VPN forwards. A VPN such as Proton gives one
 * port per connection: it goes to one network, eMule by default (as before CX-60); the others keep
 * their own ports (and stay unreachable from outside through the VPN).
 */
enum class VpnPortFor { EMULE, BITTORRENT, I2P }

/** CX-60: the forwarded port of each network now, null for « its own port ». */
data class VpnPorts(val emule: Pair<Int, Int>? = null, val bittorrent: Int? = null, val i2p: Int? = null) {
    companion object {
        /**
         * [ports] (TCP, UDP) given by the VPN, null when none: they all go to [target]. BitTorrent and
         * I2P listen on one number for TCP and UDP: two different ports stay with eMule.
         */
        fun of(target: VpnPortFor, ports: Pair<Int, Int>?): VpnPorts = when {
            ports == null -> VpnPorts()
            target == VpnPortFor.EMULE || ports.first != ports.second -> VpnPorts(emule = ports)
            target == VpnPortFor.BITTORRENT -> VpnPorts(bittorrent = ports.first)
            else -> VpnPorts(i2p = ports.first)
        }
    }
}

data class VpnForwardStatus(
    val tcp: Int = 0,
    val udp: Int = 0,
    val publicAddress: String? = null,
    val message: String = "",
    val ok: Boolean = false,
    val at: Long = 0,
)

/** One step of the VPN assistant; blocking (NAT-PMP answers within 2 s), call it off the main thread. */
class VpnForward(private val mapperFor: (InetAddress) -> PortMapper = { gw -> PortMapper(gateway = { gw }) }) {
    @Volatile var status = VpnForwardStatus()
        private set

    /** Ports eMule should listen on now, or null to keep its usual ones. */
    fun step(c: VpnForwardConfig, vpnGateway: InetAddress?, now: Long = System.currentTimeMillis()): Pair<Int, Int>? {
        val r = when (c.mode) {
            VpnForwardMode.NONE -> null
            VpnForwardMode.FIXED -> {
                if (c.fixedTcp !in 1..65535) {
                    status = VpnForwardStatus(message = "Indique le port redirigé par ton VPN", at = now); null
                } else {
                    val udp = if (c.fixedUdp in 1..65535) c.fixedUdp else c.fixedTcp
                    status = VpnForwardStatus(c.fixedTcp, udp, null, "Port fixe ${c.fixedTcp}", true, now)
                    c.fixedTcp to udp
                }
            }
            VpnForwardMode.NAT_PMP -> {
                val gw = c.gateway.trim().takeIf { it.isNotEmpty() }?.let { runCatching { InetAddress.getByName(it) }.getOrNull() } ?: vpnGateway
                if (gw == null) {
                    status = VpnForwardStatus(message = "Passerelle du VPN introuvable", at = now); null
                } else {
                    val m = mapperFor(gw)
                    val tcp = runCatching { m.natPmpOn(gw, MapProtocol.TCP, 1, 0, LEASE) }
                    val udp = runCatching { m.natPmpOn(gw, MapProtocol.UDP, 1, 0, LEASE) }
                    val t = tcp.getOrNull()
                    if (t == null) {
                        val why = tcp.exceptionOrNull()?.message ?: "pas de réponse"
                        status = VpnForwardStatus(message = "Le VPN ne donne pas de port ($why) : redirection activée dans le VPN ?", at = now)
                        Journal.w(TAG, "VPN : NAT-PMP sur ${gw.hostAddress} sans réponse ($why)")
                        null
                    } else {
                        val u = udp.getOrNull()?.externalPort ?: t.externalPort
                        status = VpnForwardStatus(t.externalPort, u, t.externalAddress?.hostAddress, "Port ${t.externalPort} donné par le VPN", true, now)
                        t.externalPort to u
                    }
                }
            }
        }
        return r
    }

    companion object {
        private const val TAG = "eMule serveur"
        /** Proton's documented lease; renewed every [RENEW_MS]. */
        const val LEASE = 60L
        const val RENEW_MS = 45_000L
    }
}
