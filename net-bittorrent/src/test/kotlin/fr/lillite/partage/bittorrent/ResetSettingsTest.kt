package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Test

/** « Tout rétablir » : les valeurs du profil, sans toucher au chemin du trafic ni aux filtres. */
class ResetSettingsTest {
    private val usual = BtSettings.preset(BtProfile.entries.last())
    private val protective = BtSettings(
        profile = usual.profile, networkInterface = "tun0", encryption = Encryption.REQUIRED, anonymousMode = true,
        proxyType = ProxyType.SOCKS5, proxyHost = "proxy.example.org", proxyPort = 1080, proxyUser = "u", proxyPassword = "p", proxyPeers = false, proxyTrackers = false, proxyHostnames = false,
        ipFilterEnabled = true, ipFilterUrl = "https://example.org/liste.p2p", applyIpFilterToTrackers = false, banOverDownloaders = false,
        dhtIndexerOnMobile = !usual.dhtIndexerOnMobile, dhtFullPowerMobile = !usual.dhtFullPowerMobile, dhtReadOnlyOnMobile = !usual.dhtReadOnlyOnMobile,
        i2pBuiltIn = true, i2pMixed = false, i2pDht = false, i2pCatalogue = false, i2pBandwidthKBps = 64, i2pSharePercent = 7, i2pTransit = false, i2pInboundQuantity = 4, i2pOutboundQuantity = 5, i2pInboundLength = 5, i2pOutboundLength = 6,
        triblerAnswer = false, triblerRelay = true, triblerExit = true, triblerRelayWifiCharging = false, triblerRelayCeilingKiB = 9,
        tribler = false, triblerTunnels = false, triblerHops = 3, triblerAnonymousByDefault = true, triblerSearchThroughTunnels = false,
        rawOverrides = mapOf("anonymous_mode" to "true", "outgoing_interfaces" to "tun0", "proxy_hostname" to "proxy.example.org", "out_enc_policy" to "0"),
        automation = BtAutomationSettings(
            leechBan = true, clientBans = listOf("x"), countryFilter = CountryFilter(countries = setOf("ZZ")), blocklistUrls = listOf("https://example.org/b"), blocklistRefreshHours = 5,
            vpnKillSwitch = false, vpnNatPmp = true, vpnGateway = "10.9.0.1", vpnForwardedPort = 4242,
            quota = MobileQuota(bytes = 5), network = NetworkLimits(mobileDownload = 9),
        ),
    )

    private fun BtSettings.onlyProtections() = BtSettings.preset(profile).copy(
        networkInterface = networkInterface, encryption = encryption, anonymousMode = anonymousMode,
        proxyType = proxyType, proxyHost = proxyHost, proxyPort = proxyPort, proxyUser = proxyUser, proxyPassword = proxyPassword,
        proxyPeers = proxyPeers, proxyTrackers = proxyTrackers, proxyHostnames = proxyHostnames,
        ipFilterEnabled = ipFilterEnabled, ipFilterUrl = ipFilterUrl, applyIpFilterToTrackers = applyIpFilterToTrackers, banOverDownloaders = banOverDownloaders,
        dhtIndexerOnMobile = dhtIndexerOnMobile, dhtFullPowerMobile = dhtFullPowerMobile, dhtReadOnlyOnMobile = dhtReadOnlyOnMobile,
        i2pBuiltIn = i2pBuiltIn, i2pMixed = i2pMixed, i2pDht = i2pDht, i2pCatalogue = i2pCatalogue, i2pBandwidthKBps = i2pBandwidthKBps, i2pSharePercent = i2pSharePercent, i2pTransit = i2pTransit,
        i2pInboundQuantity = i2pInboundQuantity, i2pOutboundQuantity = i2pOutboundQuantity, i2pInboundLength = i2pInboundLength, i2pOutboundLength = i2pOutboundLength,
        triblerAnswer = triblerAnswer, triblerRelay = triblerRelay, triblerExit = triblerExit, triblerRelayWifiCharging = triblerRelayWifiCharging, triblerRelayCeilingKiB = triblerRelayCeilingKiB,
        tribler = tribler, triblerTunnels = triblerTunnels, triblerHops = triblerHops, triblerAnonymousByDefault = triblerAnonymousByDefault,
        triblerSearchThroughTunnels = triblerSearchThroughTunnels, rawOverrides = rawOverrides, automation = automation,
    )

    @Test fun whatProtectsIsKept() = assertEquals(protective.onlyProtections(), protective.reset())

    @Test fun theRestGoesBackToTheProfile() {
        val changed = protective.copy(
            downloadLimit = 5, listenPort = 1234, dht = false, activeDownloads = 1,
            rawOverrides = protective.rawOverrides + ("unchoke_interval" to "10"),
            organize = BtOrganizeSettings(watchSeconds = 99),
            automation = protective.automation.copy(stallMinutes = 3, autoRemove = AutoRemove(enabled = true, ageDays = 3)),
        )
        assertEquals(protective.onlyProtections(), changed.reset())
    }
}
