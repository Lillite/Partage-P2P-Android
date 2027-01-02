package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Test

/** « Tout rétablir » : les valeurs du profil, sans toucher au chemin du trafic ni aux filtres. */
class ResetSettingsTest {
    private val protective = BtSettings(
        profile = BtProfile.entries.last(), networkInterface = "tun0", encryption = Encryption.REQUIRED, anonymousMode = true,
        proxyType = ProxyType.SOCKS5, proxyHost = "proxy.example.org", proxyPort = 1080, proxyUser = "u", proxyPassword = "p", proxyPeers = false, proxyTrackers = false, proxyHostnames = false,
        ipFilterEnabled = true, ipFilterUrl = "https://example.org/liste.p2p", applyIpFilterToTrackers = false, banOverDownloaders = false,
        i2pBuiltIn = true, i2pMixed = false, i2pInboundLength = 5, i2pOutboundLength = 6,
        tribler = false, triblerTunnels = false, triblerHops = 3, triblerAnonymousByDefault = true, triblerSearchThroughTunnels = false,
        rawOverrides = mapOf("anonymous_mode" to "true", "outgoing_interfaces" to "tun0", "proxy_hostname" to "proxy.example.org", "out_enc_policy" to "0"),
        automation = BtAutomationSettings(
            leechBan = true, clientBans = listOf("x"), countryFilter = CountryFilter(countries = setOf("ZZ")), blocklistUrls = listOf("https://example.org/b"), blocklistRefreshHours = 5,
            vpnKillSwitch = false, vpnNatPmp = true, vpnGateway = "10.9.0.1", vpnForwardedPort = 4242,
        ),
    )

    private fun BtSettings.onlyProtections() = BtSettings.preset(profile).copy(
        networkInterface = networkInterface, encryption = encryption, anonymousMode = anonymousMode,
        proxyType = proxyType, proxyHost = proxyHost, proxyPort = proxyPort, proxyUser = proxyUser, proxyPassword = proxyPassword,
        proxyPeers = proxyPeers, proxyTrackers = proxyTrackers, proxyHostnames = proxyHostnames,
        ipFilterEnabled = ipFilterEnabled, ipFilterUrl = ipFilterUrl, applyIpFilterToTrackers = applyIpFilterToTrackers, banOverDownloaders = banOverDownloaders,
        i2pBuiltIn = i2pBuiltIn, i2pMixed = i2pMixed, i2pInboundLength = i2pInboundLength, i2pOutboundLength = i2pOutboundLength,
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
