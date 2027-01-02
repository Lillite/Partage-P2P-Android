package fr.lillite.partage.bittorrent

/** libtorrent settings forced by name that [reset] keeps: parts of their names. */
private val PROTECTIVE = listOf("proxy", "anonymous", "interfaces", "ip_filter", "i2p", "_enc_", "rc4")

/**
 * « Tout rétablir »: the values of the profile, except what says how the traffic leaves the phone and
 * who is kept out (encryption, proxy, interface, anonymity, filters), or spares the mobile data plan: undone only by hand, one by one.
 */
fun BtSettings.reset(): BtSettings = BtSettings.preset(profile).let { base ->
    val a = automation
    base.copy(
        networkInterface = networkInterface, encryption = encryption, anonymousMode = anonymousMode,
        proxyType = proxyType, proxyHost = proxyHost, proxyPort = proxyPort, proxyUser = proxyUser, proxyPassword = proxyPassword,
        proxyPeers = proxyPeers, proxyTrackers = proxyTrackers, proxyHostnames = proxyHostnames,
        ipFilterEnabled = ipFilterEnabled, ipFilterUrl = ipFilterUrl, applyIpFilterToTrackers = applyIpFilterToTrackers,
        banOverDownloaders = banOverDownloaders,
        dhtIndexerOnMobile = dhtIndexerOnMobile, dhtFullPowerMobile = dhtFullPowerMobile, dhtReadOnlyOnMobile = dhtReadOnlyOnMobile,
        i2pBuiltIn = i2pBuiltIn, i2pMixed = i2pMixed, i2pDht = i2pDht, i2pCatalogue = i2pCatalogue, i2pBandwidthKBps = i2pBandwidthKBps, i2pSharePercent = i2pSharePercent,
        i2pTransit = i2pTransit, i2pInboundQuantity = i2pInboundQuantity, i2pOutboundQuantity = i2pOutboundQuantity,
        i2pInboundLength = i2pInboundLength, i2pOutboundLength = i2pOutboundLength,
        tribler = tribler, triblerTunnels = triblerTunnels, triblerHops = triblerHops, triblerAnswer = triblerAnswer,
        triblerRelay = triblerRelay, triblerExit = triblerExit, triblerRelayWifiCharging = triblerRelayWifiCharging, triblerRelayCeilingKiB = triblerRelayCeilingKiB,
        triblerAnonymousByDefault = triblerAnonymousByDefault, triblerSearchThroughTunnels = triblerSearchThroughTunnels,
        rawOverrides = rawOverrides.filterKeys { name -> PROTECTIVE.any { it in name } },
        automation = base.automation.copy(
            leechBan = a.leechBan, clientBans = a.clientBans, countryFilter = a.countryFilter,
            blocklistUrls = a.blocklistUrls, blocklistRefreshHours = a.blocklistRefreshHours,
            vpnKillSwitch = a.vpnKillSwitch, vpnNatPmp = a.vpnNatPmp, vpnGateway = a.vpnGateway, vpnForwardedPort = a.vpnForwardedPort,
            quota = a.quota, network = a.network,
        ),
    )
}
