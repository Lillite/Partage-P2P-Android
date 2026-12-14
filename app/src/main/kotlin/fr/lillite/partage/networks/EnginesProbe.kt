package fr.lillite.partage.networks

import fr.lillite.partage.Link
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.DhtRoutersCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * RX-14: the app's [NetworkProbe]. It only reads what the engines already know, plus three light
 * tests the user asks for: the eMule port test (the same as the eMule tab's), a TCP connection to
 * the proxy the user set, and the DNS names of the DHT bootstrap nodes. It never reconnects a
 * server, signs in to a site or searches anywhere (RX-17).
 */
class EnginesProbe(private val vm: MainViewModel) : NetworkProbe {
    private val engines get() = vm.engines

    /** RX-8: everything outside the settings that the states depend on. Blocking (binder, socket): IO only. */
    suspend fun context(s: UserSettings): NetContext = withContext(Dispatchers.IO) {
        val link = vm.link.value
        val irc = runCatching { engines.irc.state.value }.getOrNull()
        val i2pWanted = s.i2pOn() && s.bittorrent
        NetContext(
            started = vm.networksStarted,
            mobile = link == Link.MOBILE,
            offline = link == Link.NONE,
            localNetwork = vm.localNetwork.value,
            vpn = runCatching { engines.vpnUp() }.getOrDefault(false),
            bt = vm.torrentStatus.value,
            emule = vm.ed2kStatus.value,
            i2p = runCatching { engines.i2pRouterState() }.getOrNull(),
            samAnswers = if (i2pWanted && vm.networksStarted) runCatching { engines.i2pReady() }.getOrDefault(false) else null,
            ircConnected = irc?.connected == true,
            ircError = irc?.error,
            webUiListening = s.webUi && vm.networksStarted && s.webUiPassword.length >= WEB_UI_MIN_PASSWORD && engines.webUiError == null,
            webUiError = engines.webUiError ?: if (s.webUi && s.webUiPassword.length < WEB_UI_MIN_PASSWORD) "mot de passe de $WEB_UI_MIN_PASSWORD caractères au moins à choisir" else null,
        )
    }

    override suspend fun measure(check: Check, s: UserSettings, c: NetContext): Measure = withContext(Dispatchers.IO) {
        when (check) {
            Check.BITTORRENT, Check.BT_PORT, Check.DHT, Check.DHT_INDEX, Check.PUBLIC_TRACKERS, Check.PROXY, Check.I2P_DHT -> bittorrent(check, s, c)

            Check.ED2K, Check.KAD, Check.ED2K_SECONDARY -> Measure(ed2k = engines.ed2k.state.value)

            // the same outside test as the eMule tab's « Tester les ports »
            Check.ED2K_PORTS -> Measure(ed2k = engines.ed2k.state.value, ports = if (engines.ed2k.state.value.running) runCatching { engines.ed2k.testPorts() }.getOrNull() else null)

            Check.IPV6_FIREWALL -> Measure(ipv6Firewall = engines.ipv6Firewall.status)

            Check.IPV6 -> Measure(publicIpv6 = hasPublicIpv6())

            Check.SEARCH_SOURCES -> Measure(sources = sources(s))

            Check.WEB_UI -> Measure(webUi = if (c.webUiListening) engines.webUiAddresses() else emptyList())

            else -> Measure()
        }
    }

    private fun bittorrent(check: Check, s: UserSettings, c: NetContext): Measure {
        val bt = s.btOr()
        val t = engines.torrent
        return when (check) {
            Check.DHT -> Measure(
                dhtNodes = t.stats.value.dhtNodes,
                // the names only, and never beside a proxy, I2P or the anonymous mode (same rule as at start)
                deadRouters = if (DhtRoutersCheck.allowed(bt)) DhtRoutersCheck.check(bt.dhtBootstrapNodes).dead else null,
            )

            Check.DHT_INDEX -> Measure(indexed = t.dhtIndex.size)

            Check.PUBLIC_TRACKERS -> Measure(trackers = t.publicTrackersStatus())

            Check.PROXY -> Measure(proxyReachable = if (bt.proxyHost.isBlank() || bt.proxyPort !in 1..65_535) null else answers(bt.proxyHost, bt.proxyPort))

            Check.I2P_DHT -> Measure(i2pDht = t.i2pDhtStatus)

            else -> Measure(btPort = t.listenPort, btFirewalled = ProbeRules.btFirewalled(c.bt.details), dhtNodes = t.stats.value.dhtNodes)
        }
    }

    private fun sources(s: UserSettings): Pair<Int, Int> {
        val publics = engines.publicSources().map { it.name }
        val on = publics.count { it !in s.disabledSources } + (if (s.internetArchive) 1 else 0) + (if (s.peertube) 1 else 0) + s.indexers.count { it.enabled }
        return on to publics.size + 2 + s.indexers.size
    }

    private fun answers(host: String, port: Int): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(host, port), PROXY_TIMEOUT_MS) }
        true
    }.getOrDefault(false)

    private fun hasPublicIpv6(): Boolean = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet6Address>().any { ProbeRules.isPublicIpv6(it.address) }
    }.getOrDefault(false)

    companion object {
        private const val PROXY_TIMEOUT_MS = 3_000
        private const val WEB_UI_MIN_PASSWORD = 8
    }
}
