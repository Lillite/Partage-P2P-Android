package fr.lillite.partage

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.core.cpu.CpuOverlay
import fr.lillite.partage.core.cpu.scaled
import fr.lillite.partage.core.cpu.underCap

/**
 * PF-I4/I5/I6: the processor limit's step laid over the user's BitTorrent settings, for the engine
 * only; the settings saved by the user are never written (PF-I6). [capDown]/[capUp]: BitTorrent's
 * temporary rate caps (bytes/s, 0 = none), also laid over the alternative rates and schedules.
 */
internal fun BtSettings.underCpuLimit(o: CpuOverlay, capDown: Long, capUp: Long): BtSettings {
    if (!o.limited) return this
    fun cap(limit: Int, c: Long) = underCap(limit.toLong(), c).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    // the start follows the user's own values, not those lowered here
    val s = withStartResolved()
    return s.copy(
        connectionsPerSecond = scaled(connectionsPerSecond, o.connectShare),
        connectBurstPerSecond = scaled(s.connectBurstPerSecond, o.connectShare),
        // rechecks and hashing go on, on a single thread: a torrent being checked is never stopped (PF-I7)
        hashingThreads = if (o.hashingPaused) 1 else hashingThreads,
        downloadLimit = cap(downloadLimit, capDown),
        uploadLimit = cap(uploadLimit, capUp),
        altDownloadLimit = cap(altDownloadLimit, capDown),
        altUploadLimit = cap(altUploadLimit, capUp),
    )
}
