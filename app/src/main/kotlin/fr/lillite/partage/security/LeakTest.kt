package fr.lillite.partage.security

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import fr.lillite.partage.Engines
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.security.LeakCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * CF-82, the real leak test. What the other side of each network sees comes from the networks
 * themselves (libtorrent's external address learnt from DHT nodes, trackers and peers; the eMule
 * server's HighID; the address Kad contacts report). The phone's address WITHOUT the VPN is asked
 * once, on the user's request, to api.ipify.org over the underlying network (Wi-Fi or mobile),
 * never through the VPN. The DNS servers are read from Android's own network settings.
 */
object LeakTest {
    /** Plain-text « what is my address » services (IPv4, IPv6). */
    private val ECHO = listOf("https://api.ipify.org", "https://api6.ipify.org")

    data class Report(val verdict: LeakCheck.Verdict, val vpnUp: Boolean, val direct: String?, val at: Long = System.currentTimeMillis())

    suspend fun run(context: Context, engines: Engines): Report = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val nets = runCatching { cm.allNetworks.toList() }.getOrDefault(emptyList())
        fun caps(n: Network) = runCatching { cm.getNetworkCapabilities(n) }.getOrNull()
        val vpnNets = nets.filter { caps(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
        val others = nets.filter { n ->
            val c = caps(n) ?: return@filter false
            !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        val vpnUp = vpnNets.isNotEmpty()
        // The connection without the VPN: Wi-Fi first, then mobile data.
        val under = others.sortedBy { if (caps(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) 0 else 1 }.firstOrNull()
        // while everything is held nothing leaves, this test included
        fr.lillite.partage.core.net.NetGuard.why()?.let { return@withContext Report(LeakCheck.Verdict(LeakCheck.Level.UNKNOWN, listOf(it)), vpnUp, null) }
        val directs = if (under == null) emptyList() else ECHO.mapNotNull { ask(under, it) }
        val seen = buildList {
            engines.torrent.externalIps.forEach { add(LeakCheck.Seen("BitTorrent (DHT, trackers, pairs)", it)) }
            addAll(runCatching { engines.ed2k.seenAddresses() }.getOrDefault(emptyList()))
        }
        fun dns(list: List<Network>) = list.flatMap { n -> runCatching { cm.getLinkProperties(n)?.dnsServers.orEmpty() }.getOrDefault(emptyList()) }
            .mapNotNull { it.hostAddress }.distinct()
        val lp = runCatching { cm.getLinkProperties(cm.activeNetwork) }.getOrNull()
        val privateDns = if (android.os.Build.VERSION.SDK_INT >= 28) lp?.takeIf { it.isPrivateDnsActive }?.let { it.privateDnsServerName ?: "automatique" } else null
        // Several direct addresses (IPv4 and IPv6): a leak on either counts.
        val verdicts = (directs.ifEmpty { listOf(null) }).map { LeakCheck.judge(vpnUp, it, seen, dns(vpnNets), dns(others), privateDns) }
        val worst = verdicts.firstOrNull { it.level == LeakCheck.Level.LEAK } ?: verdicts.firstOrNull { it.level == LeakCheck.Level.OK } ?: verdicts.first()
        val extra = buildList {
            if (directs.isEmpty()) add(
                if (under == null) "Adresse sans VPN inconnue : aucune connexion hors VPN n'est joignable (VPN « toujours actif » avec blocage, sans doute : c'est bien)."
                else "Adresse sans VPN inconnue : le service api.ipify.org n'a pas répondu."
            )
            else add("Ta connexion sans VPN : " + directs.joinToString())
        }
        Journal.i("Test de fuite", "Résultat : ${worst.level}")
        Report(LeakCheck.Verdict(worst.level, extra + worst.lines), vpnUp, directs.firstOrNull())
    }

    private fun ask(net: Network, url: String): String? = runCatching {
        val c = net.openConnection(URL(url)) as HttpURLConnection
        c.connectTimeout = 8_000; c.readTimeout = 8_000
        c.instanceFollowRedirects = false
        try {
            if (c.responseCode != 200) return null
            c.inputStream.use { it.readBytes() }.decodeToString().trim().takeIf { it.length in 3..45 && it.all { ch -> ch.isLetterOrDigit() || ch == '.' || ch == ':' } }
        } finally { c.disconnect() }
    }.getOrNull()
}
