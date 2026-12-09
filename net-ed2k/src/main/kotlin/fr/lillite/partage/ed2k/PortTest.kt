package fr.lillite.partage.ed2k

/** Result of the eMule port test, with what to do when a port is closed. */
data class PortTestResult(
    /** Public address the test saw (the VPN's exit when eMule goes through it). */
    val publicIp: String?,
    /** TCP port reachable from the Internet: true, false, or null when the test could not run. */
    val tcpOpen: Boolean?,
    /** What the test service answered (refused, timeout…), for the expert view. */
    val tcpDetail: String,
    /** High ID from the server (its own TCP test), null when not logged on. */
    val highId: Boolean?,
    /** Kad says our UDP port is reachable, null when Kad is off or has not checked yet. */
    val kadOpen: Boolean?,
    /** Router port opening (UPnP / NAT-PMP / PCP) outcome. */
    val mapping: String?,
    /** Carrier-grade NAT detected: no port can be opened from the phone. */
    val cgnat: Boolean,
    /** Advice, most useful first, in plain words. */
    val advice: List<String>,
)

/**
 * eMule's "test the ports" button: an outside service tries to open a TCP connection to our
 * port (ifconfig.co/port/N, the echoip service), and the answers we already have (server ID,
 * Kad, router) complete the picture. No public service tests UDP: Kad's own check stands in.
 */
object PortTest {
    const val DEFAULT_URL = "https://ifconfig.co/port/"

    /** Asks the service (blocking: call it off the main thread). */
    fun tcp(port: Int, url: String = DEFAULT_URL): Triple<String?, Boolean?, String> = runCatching {
        val body = String(ServerList.download(url + port, 16_384), Charsets.UTF_8)
        // {"ip":"…","port":4662,"reachable":false,"status":"refused"}
        val ip = Regex("\"ip\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)
        val reachable = Regex("\"reachable\"\\s*:\\s*(true|false)").find(body)?.groupValues?.get(1)?.toBoolean()
            ?: error("réponse inattendue")
        val status = Regex("\"status\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)
        Triple(ip?.ifBlank { null }, reachable, status ?: if (reachable) "ouvert" else "fermé")
    }.getOrElse { Triple(null, null, "test impossible : ${it.message}") }

    /** 100.64.0.0/10: the operator's shared address space, the sign of carrier-grade NAT. */
    fun isCgnat(ip: String?): Boolean {
        val p = ip?.split('.')?.mapNotNull { it.toIntOrNull() } ?: return false
        return p.size == 4 && p[0] == 100 && p[1] in 64..127
    }

    fun diagnose(
        tcp: Triple<String?, Boolean?, String>,
        state: Ed2kState,
        vpn: Boolean,
    ): PortTestResult {
        val (ip, open, detail) = tcp
        val cgnat = isCgnat(state.externalAddress) || (state.externalAddress != null && ip != null && state.externalAddress != ip && !vpn)
        val advice = ArrayList<String>()
        val highId = state.server?.highId
        val kadOpen = state.kad?.let { !it.firewalled }
        if (open == true && highId != false) {
            advice += "Le port TCP ${state.ports.tcp} est ouvert : les autres clients peuvent vous joindre (ID haute)."
        } else {
            if (vpn) {
                advice += "Avec un VPN, seule la redirection de port du fournisseur ouvre un port : activez-la (Proton VPN : NAT-PMP ; AirVPN : port fixe), puis mettez ce port dans Réglages › eMule › Ports."
            } else if (cgnat) {
                advice += "Votre opérateur partage votre adresse (CGNAT) : aucun port ne peut s'ouvrir depuis le téléphone. Un VPN avec redirection de port ou une IPv4 dédiée demandée à l'opérateur règle le problème."
            } else {
                advice += "Ouvrez le port TCP ${state.ports.tcp} et UDP ${state.ports.udp} sur la box (UPnP / NAT-PMP dans son interface, ou une redirection manuelle vers l'adresse du téléphone)."
                if (state.portMapping?.contains("refus") == true) advice += "L'ouverture automatique a échoué : activez UPnP ou NAT-PMP sur la box, ou autorisez l'accès au réseau local à l'appli."
            }
            advice += "Sans port ouvert, vous restez en ID basse : les téléchargements marchent, mais plus lentement et pas avec les autres clients en ID basse."
        }
        if (kadOpen == false) advice += "Kad indique un pare-feu sur l'UDP ${state.ports.kad ?: state.ports.udp} : ouvrez aussi ce port pour la recherche Kad."
        if (open == null) advice += "Le service de test n'a pas répondu : réessayez plus tard ; l'ID haute ou basse donnée par le serveur reste une indication fiable."
        return PortTestResult(ip, open, detail, highId, kadOpen, state.portMapping, cgnat, advice)
    }
}
