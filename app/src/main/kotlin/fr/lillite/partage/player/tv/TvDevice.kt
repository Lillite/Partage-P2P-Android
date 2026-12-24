package fr.lillite.partage.player.tv

import java.net.InetAddress

/** LG-12, LG-13: a TV of the local network, found by mDNS (Chromecast) or SSDP (DLNA). */
data class TvDevice(
    /** Stable for one TV: the Chromecast's id, the DLNA device's USN. */
    val id: String,
    val name: String,
    val kind: Kind,
    val host: InetAddress,
    val port: Int,
    /** DLNA only: the address of its description. */
    val location: String? = null,
    val model: String? = null,
    /** Chromecast only: its mDNS service name, to see it go (onServiceLost names only that). */
    val service: String? = null,
) {
    enum class Kind { CHROMECAST, DLNA }
}
