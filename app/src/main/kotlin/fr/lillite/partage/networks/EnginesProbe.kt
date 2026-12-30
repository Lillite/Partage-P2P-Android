package fr.lillite.partage.networks

import fr.lillite.partage.Link
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.DhtRoutersCheck
import fr.lillite.partage.core.net.NetGuard
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * RX-14: the app's [NetworkProbe]. It only reads what the engines already know, plus light tests
 * the user asks for: a TCP connection to the proxy the user set, the DNS names of the DHT
 * bootstrap nodes, and, from its own line only, the eMule port test (the same as the eMule tab's,
 * which asks an outside service). It never reconnects a server, signs in to a site or searches
 * anywhere (RX-17).
 */
class EnginesProbe(private val vm: MainViewModel) : NetworkProbe {
    private val engines get() = vm.engines

    /**
     * The values read at once, without a blocking call: the page's first state, before the
     * slower [context] (binder, SAM handshake) comes back, so it never says « arrêtés » meanwhile.
     */
    fun quick(): NetContext {
        val link = vm.link.value
        return NetContext(
            started = vm.networksStarted,
            mobile = link == Link.MOBILE,
            offline = link == Link.NONE,
            localNetwork = vm.localNetwork.value,
            bt = vm.torrentStatus.value,
            emule = vm.ed2kStatus.value,
        )
    }

    /** RX-8: everything outside the settings that the states depend on. Blocking (binder, socket): IO only. */
    suspend fun context(s: UserSettings): NetContext = withContext(Dispatchers.IO) {
        val irc = runCatching { engines.irc.state.value }.getOrNull()
        val webUiOn = runCatching { engines.webUiRunning }.getOrDefault(false)
        quick().copy(
            vpn = runCatching { engines.vpnUp() }.getOrDefault(false),
            i2p = runCatching { engines.i2pRouterState() }.getOrNull(),
            samAnswers = sam(s),
            ircConnected = irc?.connected == true,
            ircError = irc?.error,
            // read from the server itself: the error of an earlier try stays until a start succeeds
            webUiListening = webUiOn,
            webUiError = if (webUiOn) null else engines.webUiError ?: if (s.webUi && !engines.webUiPasswordSet && s.webUiPassword.length < WEB_UI_MIN_PASSWORD) appText(R.string.rx_enginesprobe_mot_passe_caracteres, WEB_UI_MIN_PASSWORD) else null,
        )
    }

    @Volatile private var samAt = 0L

    @Volatile private var samLast: Boolean? = null

    /** The SAM bridge BitTorrent uses (Engines.i2pReady), asked at most every 10 s: a handshake each time. */
    private fun sam(s: UserSettings): Boolean? {
        if (!(s.i2pOn() && s.bittorrent && vm.networksStarted)) return null.also { samLast = null; samAt = 0 }
        val now = System.currentTimeMillis()
        if (samLast == null || now - samAt >= SAM_EVERY_MS) {
            samLast = runCatching { engines.i2pReady() }.getOrDefault(false)
            samAt = now
        }
        return samLast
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
                deadRouters = if (NetGuard.why() == null && DhtRoutersCheck.allowed(bt)) DhtRoutersCheck.check(bt.dhtBootstrapNodes).dead else null,
                skippedRouters = t.bootstrapPlan.value.skipped,
            )

            Check.DHT_INDEX -> Measure(indexed = t.dhtIndex.size)

            Check.PUBLIC_TRACKERS -> Measure(trackers = t.publicTrackersStatus())

            Check.PROXY -> Measure(proxyReachable = if (NetGuard.why() != null || bt.proxyHost.isBlank() || bt.proxyPort !in 1..65_535) null else answers(bt.proxyHost, bt.proxyPort))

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
        private const val SAM_EVERY_MS = 10_000L
    }
}
