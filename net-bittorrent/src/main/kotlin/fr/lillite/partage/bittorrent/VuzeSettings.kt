package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.vuze.vuzeBinds
import fr.lillite.partage.core.i18n.Texts
import java.net.InetAddress

/**
 * LD-40: why the Vuze DHT must not run with these settings (its UDP would leave beside a proxy, the
 * anonymous mode or a turned-off DHT), or null when it may.
 */
fun BtSettings.vuzeDhtStop(): String? = vuzeDhtStopReason()?.text

/** LD-43: why the Vuze DHT stays stopped, for the screens (each one has its own words, FR and EN) and the journal ([text]). */
enum class VuzeStopReason(private val textKey: String) {
    OFF("bt.vuzeSettings.coupeeReglages"),
    DHT_OFF("bt.vuzeSettings.dhtBittorrentCoupee"),
    PROXY("bt.vuzeSettings.proxyRegleBittorrent"),
    ANONYMOUS("bt.vuzeStopReason.anonymous.text"),
    ;

    val text: String get() = Texts.get(textKey)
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
