package fr.lillite.partage.core.security

import fr.lillite.partage.core.i18n.Texts

/**
 * The real leak test (CF-82): the addresses the other side of each network really sees (DHT
 * nodes and trackers for BitTorrent, the server and Kad for eMule) compared with the address of
 * the phone's own connection without the VPN, and the DNS servers in use.
 */
object LeakCheck {
    /** One address seen from outside, and who reported it (« DHT », « Serveur eMule »…). */
    data class Seen(val by: String, val address: String)

    enum class Level { OK, LEAK, UNKNOWN }

    data class Verdict(val level: Level, val lines: List<String>)

    /**
     * [vpnUp]: a VPN is active. [directAddress]: the public address of the connection without the
     * VPN (null: not known). [seen]: what the networks report. [dnsVpn]/[dnsOther]: DNS servers of
     * the VPN and of the other networks; [privateDns]: Android's private DNS host, if any.
     */
    fun judge(
        vpnUp: Boolean,
        directAddress: String?,
        seen: List<Seen>,
        dnsVpn: List<String>,
        dnsOther: List<String>,
        privateDns: String?,
    ): Verdict {
        val lines = ArrayList<String>()
        val distinct = seen.map { it.address }.distinct()
        if (seen.isEmpty()) lines += Texts.get("leak.noneSeen")
        seen.groupBy { it.address }.forEach { (a, by) -> lines += Texts.get("leak.seenBy", a, by.joinToString { it.by }) }
        val leaked = directAddress != null && directAddress in distinct
        if (!vpnUp) {
            lines += Texts.get("leak.noVpn", directAddress?.let { " ($it)" } ?: "")
        } else if (leaked) {
            lines += Texts.get("leak.leak", directAddress, seen.filter { it.address == directAddress }.joinToString { it.by })
        } else if (directAddress != null && distinct.isNotEmpty()) {
            lines += Texts.get("leak.none", directAddress)
        }
        if (distinct.size > 1) lines += Texts.get("leak.several")
        // DNS
        if (privateDns != null) lines += Texts.get("leak.privateDns", privateDns)
        if (vpnUp) {
            if (dnsVpn.isNotEmpty()) lines += Texts.get("leak.vpnDns", dnsVpn.joinToString())
            if (dnsVpn.isEmpty() && dnsOther.isNotEmpty() && privateDns == null) lines += Texts.get("leak.noVpnDns", dnsOther.joinToString())
        } else if (dnsOther.isNotEmpty()) {
            lines += Texts.get("leak.dnsUsed", dnsOther.joinToString())
        }
        val dnsLeak = vpnUp && dnsVpn.isEmpty() && dnsOther.isNotEmpty() && privateDns == null
        val level = when {
            leaked || dnsLeak -> Level.LEAK
            !vpnUp -> Level.UNKNOWN
            directAddress == null || distinct.isEmpty() -> Level.UNKNOWN
            else -> Level.OK
        }
        return Verdict(level, lines)
    }
}
