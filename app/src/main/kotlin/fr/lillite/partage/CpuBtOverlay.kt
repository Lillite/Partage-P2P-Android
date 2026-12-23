package fr.lillite.partage

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.core.cpu.CpuOverlay
import fr.lillite.partage.core.cpu.cpuRateLimit
import fr.lillite.partage.core.cpu.scaled

/**
 * PF-I4/I5/I6: the processor limit's step laid over the user's BitTorrent settings, for the engine
 * only; the settings saved by the user are never written (PF-I6). [baseDown]/[baseUp]: the total
 * rates measured when the rate step began (bytes/s).
 */
internal fun BtSettings.underCpuLimit(o: CpuOverlay, baseDown: Long, baseUp: Long): BtSettings {
    if (!o.limited) return this
    return copy(
        connectionsPerSecond = scaled(connectionsPerSecond, o.connectShare),
        // rechecks and hashing go on, on a single thread: a torrent being checked is never stopped (PF-I7)
        hashingThreads = if (o.hashingPaused) 1 else hashingThreads,
        downloadLimit = cpuRateLimit(downloadLimit.toLong(), baseDown, o.rateShare).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        uploadLimit = cpuRateLimit(uploadLimit.toLong(), baseUp, o.rateShare).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
    )
}
