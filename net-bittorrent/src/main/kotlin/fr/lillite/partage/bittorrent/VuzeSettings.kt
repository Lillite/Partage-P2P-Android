package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.vuze.vuzeBinds
import java.net.InetAddress

/**
 * LD-40: why the Vuze DHT must not run with these settings (its UDP would leave beside a proxy, the
 * anonymous mode or a turned-off DHT), or null when it may.
 */
fun BtSettings.vuzeDhtStop(): String? = when {
    !vuzeDht -> "coupée dans les réglages"
    !dht -> "la DHT de BitTorrent est coupée"
    proxyType != ProxyType.NONE -> "un proxy est réglé pour BitTorrent : la DHT Vuze passerait à côté"
    anonymousMode -> "mode anonyme de BitTorrent"
    else -> null
}

/** LD-40: where the Vuze DHT listens: BitTorrent's interface and IP version ([vuzeBinds]). */
fun BtSettings.vuzeDhtBinds(): List<InetAddress> =
    vuzeBinds(networkInterface, ipVersion != IpVersion.IPV6, vuzeDhtIpv6 && ipVersion != IpVersion.IPV4)
