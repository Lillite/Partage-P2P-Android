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
    /** CX-37: why the port stays closed although the router may have opened it, null when open or unknown. */
    val block: PortBlock? = null,
    /**
     * CX-37: the box's outside address and the TCP port tested (the public one eMule announces,
     * CX-36): another one later = an old test.
     */
    val testedBox: String? = null,
    val testedPort: Int? = null,
) {
    /** CX-37: this test still speaks of the current box and port, and of IPv4 (a test seen over IPv6 says nothing of the box). */
    fun appliesTo(s: Ed2kState): Boolean = testedBox == s.externalAddress && (testedPort == null || testedPort == s.ports.tcp || testedPort == s.externalTcpPort) &&
        !(publicIp?.contains(':') == true && s.externalAddress?.contains(':') != true)
}

/**
 * CX-37: what keeps a port closed from the Internet, from the router's own answer (its outside
 * address and port) compared with what the test service saw.
 */
enum class PortBlock(val cause: String, val explain: String) {
    VPN(
        "VPN",
        "eMule passe par un VPN : la box a peut-être ouvert le port, mais les autres arrivent par le VPN. " +
            "Seule la redirection de port du VPN ouvre un port.",
    ),
    CGNAT(
        "adresse partagée par l'opérateur, CGNAT",
        "Ta box n'a pas d'adresse publique à elle : l'opérateur la partage avec d'autres abonnés (CGNAT). " +
            "Aucun réglage de la box n'y peut rien : demande à ton opérateur une « IPv4 publique » " +
            "(souvent gratuite, dans l'espace client), ou utilise un VPN avec redirection de port.",
    ),
    DOUBLE_NAT(
        "second routeur, double NAT",
        "Le routeur qui a ouvert le port est lui-même derrière un autre boîtier (box de l'opérateur, ou routeur branché derrière la box). " +
            "Passe le second en mode « bridge » ou « point d'accès », ou redirige aussi les ports sur la box de l'opérateur vers lui.",
    ),
    NOT_OUR_ADDRESS(
        "équipement avant la box",
        "L'adresse que donne la box n'est pas celle que voit Internet : un autre équipement (opérateur ou second routeur) est devant elle. " +
            "Demande une IPv4 publique à l'opérateur, ou passe le second routeur en mode « bridge ».",
    ),
    PORT_CHANGED(
        "autre port donné par la box",
        "La box a ouvert un autre port extérieur que celui d'eMule : les serveurs et les autres clients essaient le port d'eMule et ne passent pas. " +
            "Libère ce port sur la box (ancienne redirection) ou choisis un autre port dans Réglages › eMule › Ports.",
    ),
    BOX_FILTERS(
        "règle absente ou pare-feu de la box",
        "La box a répondu oui avec ta vraie adresse publique, mais rien n'entre : certaines box disent oui sans créer la règle, " +
            "ou leur pare-feu filtre les connexions entrantes. Crée les redirections à la main dans la box (NAT/PAT) vers l'adresse du téléphone, " +
            "ou baisse le niveau du pare-feu de la box.",
    ),
}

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

    /** 10/8, 172.16/12, 192.168/16: a router behind another one when the router gives one of them as its outside address. */
    fun isPrivateV4(ip: String?): Boolean {
        val p = ip?.split('.')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 4 } ?: return false
        return p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168)
    }

    private fun isV4(ip: String?) = ip != null && ip.split('.').size == 4 && ':' !in ip

    /**
     * CX-37: the cause when the test says closed, null when it is open or did not run. The two
     * addresses are compared only when both are IPv4: a test seen over IPv6 says nothing about the box.
     */
    fun block(seenIp: String?, open: Boolean?, state: Ed2kState, vpn: Boolean, testedPort: Int = state.ports.tcp): PortBlock? = when {
        open != false -> null

        vpn -> PortBlock.VPN

        // CX-36: eMule announces the public port and tests it; a test of another port is the old case
        else -> addressBlock(state.externalAddress, seenIp) ?: when {
            state.externalTcpPort != null && state.externalTcpPort != testedPort -> PortBlock.PORT_CHANGED
            state.portStatus == PortStatus.OPEN && isV4(state.externalAddress) && state.externalAddress == seenIp -> PortBlock.BOX_FILTERS
            else -> null
        }
    }

    /** What the box's outside address says, compared with the one the test saw. */
    private fun addressBlock(ext: String?, seenIp: String?): PortBlock? = when {
        isCgnat(ext) -> PortBlock.CGNAT
        isPrivateV4(ext) -> PortBlock.DOUBLE_NAT
        isV4(ext) && isV4(seenIp) && ext != seenIp -> if (isCgnat(seenIp)) PortBlock.CGNAT else PortBlock.NOT_OUR_ADDRESS
        else -> null
    }

    /** 100.64.0.0/10: the operator's shared address space, the sign of carrier-grade NAT. */
    fun isCgnat(ip: String?): Boolean {
        val p = ip?.split('.')?.mapNotNull { it.toIntOrNull() } ?: return false
        return p.size == 4 && p[0] == 100 && p[1] in 64..127
    }

    fun diagnose(
        tcp: Triple<String?, Boolean?, String>,
        state: Ed2kState,
        vpn: Boolean,
        /** CX-36: the port tested, the public one eMule announces (the local one by default). */
        testedPort: Int = state.ports.tcp,
    ): PortTestResult {
        val (ip, open, detail) = tcp
        // both IPv4: a test seen over IPv6 (the phone's own address) is not a shared address
        val block = block(ip, open, state, vpn, testedPort)
        // CX-37: a second router or another device is not the operator's CGNAT
        val cgnat = isCgnat(state.externalAddress) || block == PortBlock.CGNAT
        val advice = ArrayList<String>()
        val highId = state.server?.highId
        val kadOpen = state.kad?.let { !it.firewalled }
        if (open == true && highId != false) {
            advice += "Le port TCP $testedPort est ouvert : les autres clients peuvent vous joindre (ID haute)." +
                (if (testedPort != state.ports.tcp) " La box le redirige vers le port ${state.ports.tcp} du téléphone." else "")
        } else {
            advice += closedAdvice(state, vpn, block, cgnat)
            advice += "Sans port ouvert, vous restez en ID basse : les téléchargements marchent, mais plus lentement et pas avec les autres clients en ID basse."
        }
        if (kadOpen == false) advice += "Kad indique un pare-feu sur l'UDP ${state.ports.kad ?: state.ports.udp} : ouvrez aussi ce port pour la recherche Kad."
        if (open == null) advice += "Le service de test n'a pas répondu : réessayez plus tard ; l'ID haute ou basse donnée par le serveur reste une indication fiable."
        return PortTestResult(ip, open, detail, highId, kadOpen, state.portMapping, cgnat, advice, block, state.externalAddress, testedPort)
    }

    /** What to do when the port is closed: the VPN, then the cause found (CX-37), then the general advice. */
    private fun closedAdvice(state: Ed2kState, vpn: Boolean, block: PortBlock?, cgnat: Boolean): List<String> = when {
        vpn -> listOf(
            "Avec un VPN, seule la redirection de port du fournisseur ouvre un port : activez-la (Proton VPN : NAT-PMP ; AirVPN : port fixe), puis mettez ce port dans Réglages › eMule › Ports.",
        )

        block != null -> listOf(block.explain)

        cgnat -> listOf(
            "Votre opérateur partage votre adresse (CGNAT) : aucun port ne peut s'ouvrir depuis le téléphone. Un VPN avec redirection de port ou une IPv4 dédiée demandée à l'opérateur règle le problème.",
        )

        else -> listOfNotNull(
            "Ouvrez le port TCP ${state.ports.tcp} et UDP ${state.ports.udp} sur la box (UPnP / NAT-PMP dans son interface, ou une redirection manuelle vers l'adresse du téléphone).",
            "L'ouverture automatique a échoué : activez UPnP ou NAT-PMP sur la box, ou autorisez l'accès au réseau local à l'appli."
                .takeIf { state.portMapping?.contains("refus") == true },
        )
    }
}
