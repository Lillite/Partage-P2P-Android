package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.vuze.vuzeBinds
import java.net.InetAddress

/**
 * LD-40: why the Vuze DHT must not run with these settings (its UDP would leave beside a proxy, the
 * anonymous mode or a turned-off DHT), or null when it may.
 */
fun BtSettings.vuzeDhtStop(): String? = vuzeDhtStopReason()?.text

/** LD-43: why the Vuze DHT stays stopped, for the screens (each one has its own words, FR and EN) and the journal ([text]). */
enum class VuzeStopReason(val text: String) {
    OFF("coupée dans les réglages"),
    DHT_OFF("la DHT de BitTorrent est coupée"),
    PROXY("un proxy est réglé pour BitTorrent : la DHT Vuze passerait à côté"),
    ANONYMOUS("mode anonyme de BitTorrent"),
}

/** The [VuzeStopReason] of these settings, or null when the Vuze DHT may run. */
fun BtSettings.vuzeDhtStopReason(): VuzeStopReason? = when {
    !vuzeDht -> VuzeStopReason.OFF
    !dht -> VuzeStopReason.DHT_OFF
    proxyType != ProxyType.NONE -> VuzeStopReason.PROXY
    anonymousMode -> VuzeStopReason.ANONYMOUS
    else -> null
}

/** LD-40: where the Vuze DHT listens: BitTorrent's interface and IP version ([vuzeBinds]). */
fun BtSettings.vuzeDhtBinds(): List<InetAddress> =
    vuzeBinds(networkInterface, ipVersion != IpVersion.IPV6, vuzeDhtIpv6 && ipVersion != IpVersion.IPV4)
