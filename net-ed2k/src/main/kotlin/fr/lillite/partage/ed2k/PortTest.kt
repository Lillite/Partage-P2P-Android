package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts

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
    fun appliesTo(s: Ed2kState): Boolean = testedBox == s.externalAddress && (testedPort == null || testedPort == (s.externalTcpPort ?: s.ports.tcp)) &&
        !(publicIp?.contains(':') == true && s.externalAddress?.contains(':') != true)
}

/**
 * CX-37: what keeps a port closed from the Internet, from the router's own answer (its outside
 * address and port) compared with what the test service saw.
 */
enum class PortBlock(private val causeKey: String, private val explainKey: String) {
    VPN(
        "ed2k.portBlock.vpn.cause",
        "ed2k.portTest.emulePasseVpn",
    ),
    CGNAT(
        "ed2k.portTest.adressePartageeOperateur",
        "ed2k.portTest.boxAdressePublique",
    ),
    DOUBLE_NAT(
        "ed2k.portBlock.doubleNat.cause",
        "ed2k.portTest.routeurOuvertPort",
    ),
    NOT_OUR_ADDRESS(
        "ed2k.portTest.equipementAvantBox",
        "ed2k.portTest.adresseDonneBox",
    ),
    PORT_CHANGED(
        "ed2k.portTest.autrePortDonne",
        "ed2k.portTest.boxOuvertAutre",
    ),
    BOX_FILTERS(
        "ed2k.portTest.regleAbsentePare",
        "ed2k.portTest.boxReponduOui",
    ),
    ;

    val cause: String get() = Texts.get(causeKey)

    val explain: String get() = Texts.get(explainKey)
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
        if (url == DEFAULT_URL) fr.lillite.partage.core.net.OutsideTurn.shared.user()
        val body = String(ServerList.download(url + port, 16_384), Charsets.UTF_8)
        // {"ip":"…","port":4662,"reachable":false,"status":"refused"}
        val ip = Regex("\"ip\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)
        val reachable = Regex("\"reachable\"\\s*:\\s*(true|false)").find(body)?.groupValues?.get(1)?.toBoolean()
            ?: error(Texts.get("ed2k.portTest.reponseInattendue"))
        val status = Regex("\"status\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)
        Triple(ip?.ifBlank { null }, reachable, status ?: if (reachable) Texts.get("ed2k.ed2kState.ouvert") else Texts.get("ed2k.portTest.ferme"))
    }.getOrElse { Triple(null, null, Texts.get("ed2k.portTest.testImpossible", it.message)) }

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
            advice += Texts.get("ed2k.portTest.portTcpOuvert", testedPort) +
                (if (testedPort != state.ports.tcp) Texts.get("ed2k.portTest.boxRedirigeVers", state.ports.tcp) else "")
        } else {
            advice += closedAdvice(state, vpn, block, cgnat)
            advice += Texts.get("ed2k.portTest.sansPortOuvert")
        }
        if (kadOpen == false) advice += Texts.get("ed2k.portTest.kadIndiquePare", state.ports.kad ?: state.ports.udp)
        if (open == null) advice += Texts.get("ed2k.portTest.serviceTestRepondu")
        return PortTestResult(ip, open, detail, highId, kadOpen, state.portMapping, cgnat, advice, block, state.externalAddress, testedPort)
    }

    /** What to do when the port is closed: the VPN, then the cause found (CX-37), then the general advice. */
    private fun closedAdvice(state: Ed2kState, vpn: Boolean, block: PortBlock?, cgnat: Boolean): List<String> = when {
        vpn -> listOf(
            Texts.get("ed2k.portTest.vpnSeuleRedirection"),
        )

        block != null -> listOf(block.explain)

        cgnat -> listOf(
            Texts.get("ed2k.portTest.votreOperateurPartage"),
        )

        else -> listOfNotNull(
            Texts.get("ed2k.portTest.ouvrezPortTcp", state.ports.tcp, state.ports.udp),
            Texts.get("ed2k.portTest.ouvertureAutomatiqueEchoue")
                .takeIf { state.portMapping?.contains("refus") == true },
        )
    }
}
