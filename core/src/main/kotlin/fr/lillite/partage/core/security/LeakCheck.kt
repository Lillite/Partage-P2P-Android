package fr.lillite.partage.core.security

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
        if (seen.isEmpty()) lines += "Aucun réseau n'a encore dit quelle adresse il voit : lance BitTorrent ou eMule quelques minutes, puis refais le test."
        seen.groupBy { it.address }.forEach { (a, by) -> lines += "$a, vue par : " + by.joinToString { it.by } }
        val leaked = directAddress != null && directAddress in distinct
        if (!vpnUp) {
            lines += "Aucun VPN actif : les autres voient l'adresse de ta connexion" + (directAddress?.let { " ($it)" } ?: "") + "."
        } else if (leaked) {
            lines += "FUITE : l'adresse de ta connexion sans VPN ($directAddress) est vue par " +
                seen.filter { it.address == directAddress }.joinToString { it.by } + "."
        } else if (directAddress != null && distinct.isNotEmpty()) {
            lines += "Aucune fuite : personne ne voit ton adresse sans VPN ($directAddress)."
        }
        if (distinct.size > 1) lines += "Plusieurs adresses vues : une partie du trafic ne passe peut-être pas par le même chemin."
        // DNS
        if (privateDns != null) lines += "DNS privé d'Android : $privateDns (les noms de sites passent par lui, chiffrés)."
        if (vpnUp) {
            if (dnsVpn.isNotEmpty()) lines += "DNS du VPN : " + dnsVpn.joinToString()
            if (dnsVpn.isEmpty() && dnsOther.isNotEmpty() && privateDns == null) lines += "Attention : le VPN ne donne aucun DNS, les noms de sites peuvent partir vers ceux de l'opérateur (" + dnsOther.joinToString() + ")."
        } else if (dnsOther.isNotEmpty()) {
            lines += "DNS utilisés : " + dnsOther.joinToString()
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
