package fr.lillite.partage.bittorrent

/** LH-7, LH-10: why the Tribler node stays stopped, for the screens (FR and EN words) and the journal ([text]). */
enum class TriblerStopReason(val text: String) {
    OFF("coupé dans les réglages"),
    PROXY("un proxy est réglé pour BitTorrent : Tribler passerait à côté"),
    ANONYMOUS("mode anonyme de BitTorrent"),
}

/** The [TriblerStopReason] of these settings, or null when the Tribler node may run. */
fun BtSettings.triblerStopReason(): TriblerStopReason? = when {
    !tribler -> TriblerStopReason.OFF
    proxyType != ProxyType.NONE -> TriblerStopReason.PROXY
    anonymousMode -> TriblerStopReason.ANONYMOUS
    else -> null
}
