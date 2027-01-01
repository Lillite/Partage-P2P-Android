package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.trackers.TrackerUrl
import java.net.URI

/**
 * RS-28: the public WebTorrent trackers (wss://) of the catalogue may be added to this torrent, so
 * that it meets the peers of browser swarms. Only with WebTorrent and its trackers on; never for a
 * private torrent (flag or private tracker, [PrivateTrackers]); never for a torrent kept on I2P
 * (marked I2P, or with I2P trackers while mixed torrents are not allowed); never in anonymous mode
 * nor with every connection through I2P: a WebRTC connection leaves straight from the phone and
 * would show its address. Never behind a proxy that carries the peers or the trackers either:
 * libtorrent refuses WebRTC then (aux::webrtc_allowed), and a WSS tracker would only fail. Never
 * for a torrent sent through the Tribler tunnels either (LH-14, [anonymousTorrent]): its WebRTC
 * connection would leave beside the circuit.
 */
fun webTorrentAllowed(
    s: BtSettings,
    privateTorrent: Boolean,
    i2pFlag: Boolean,
    trackerUrls: List<String> = emptyList(),
    anonymousTorrent: Boolean = false,
): Boolean {
    if (anonymousTorrent) return false
    val on = s.webtorrent && s.addWebTorrentTrackers
    val anonymous = s.anonymousMode || s.proxyType == ProxyType.I2P
    val keptOnI2p = i2pFlag || (!s.i2pMixed && trackerUrls.any(::isI2pUrl))
    return on && !privateTorrent && !anonymous && !keptOnI2p && !webTorrentProxied(s)
}

/**
 * BD-7: the STUN fallback check may run. Only with WebRTC offers on, a STUN server set (an empty one
 * means no STUN at all: no fallback then either), fallbacks listed, a direct connection (no proxy,
 * nothing through I2P) and no interface chosen by the user: the check's socket follows the default
 * route, which would leave beside that interface.
 */
fun stunCheckAllowed(s: BtSettings): Boolean =
    webTorrentOffers(s) > 0 && s.addWebTorrentTrackers && s.proxyType == ProxyType.NONE && !webTorrentProxied(s) &&
        s.networkInterface.isBlank() && s.webtorrentStunFallbacks.isNotEmpty() &&
        fr.lillite.partage.core.net.StunFallback.server(s.webtorrentStunServer) != null

/** BD-7: what the STUN fallback depends on; another value drops the fallback in use. */
internal fun stunInputs(s: BtSettings) = listOf(s.webtorrentStunServer, s.webtorrentStunFallbacks, stunCheckAllowed(s))

/** A proxy carries the peer or the tracker connections: no WebRTC through it. */
internal fun webTorrentProxied(s: BtSettings): Boolean = s.proxyType != ProxyType.NONE && (s.proxyPeers || s.proxyTrackers)

/**
 * libtorrent's max_webtorrent_offers: 0 (no WebRTC offer at all, so no browser peer) when
 * WebTorrent is off or in anonymous mode, where a WebRTC connection would show the phone's address.
 */
internal fun webTorrentOffers(s: BtSettings): Int = if (s.webtorrent && !s.anonymousMode) s.webtorrentOffers.coerceIn(1, 100) else 0

/** A tracker or peer address on the I2P network (host ending in .i2p). */
internal fun isI2pUrl(url: String): Boolean = runCatching { URI(url).host?.lowercase()?.endsWith(".i2p") == true }.getOrDefault(false)

/** A WebTorrent tracker address (wss:// or ws://). */
internal fun isWebTorrentTracker(url: String): Boolean = TrackerUrl.parse(url)?.family?.isWebTorrent == true

/**
 * RS-28: how many connected peers came over WebRTC (browsers), out of every connected peer. Web
 * seeds are not peers: they count in neither.
 */
data class WebTorrentShare(val webTorrent: Int, val peers: Int) {
    /** Rounded percent; at least 1 as soon as one WebTorrent peer is there. */
    val percent: Int get() = when {
        peers <= 0 || webTorrent <= 0 -> 0
        else -> ((webTorrent * 100 + peers / 2) / peers).coerceIn(1, 100)
    }

    companion object {
        /** From the transports of the connected peers ([PeerRow.connection], [GlobalPeer.connection]). */
        fun of(connections: List<String>): WebTorrentShare {
            val peers = connections.filter { it != PeerFlags.WEB_SEED }
            return WebTorrentShare(peers.count { it.startsWith(PeerFlags.WEBTORRENT) }, peers.size)
        }
    }
}
