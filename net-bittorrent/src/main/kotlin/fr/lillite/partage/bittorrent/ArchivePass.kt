package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.ArchiveHarvest
import fr.lillite.partage.core.index.ArchiveState
import fr.lillite.partage.core.index.ImportHistory
import fr.lillite.partage.core.index.ImportSpace

/**
 * RS-101: one pass of the Internet Archive harvest into the index ([HarvestPass]): each collection
 * a part, each page under the list « Internet Archive », with the item's exact .torrent.
 */
internal class ArchivePass(private val index: DhtIndex, private val state: ArchiveState, private val history: ImportHistory) {
    @Suppress("LongParameterList")
    fun run(
        collections: List<String>,
        read: (String) -> String,
        pause: ImportPause,
        onProgress: (Int) -> Unit,
        space: ImportSpace?,
        metered: () -> Boolean,
        clock: () -> Long = System::currentTimeMillis,
        sleep: (Long) -> Unit = Thread::sleep,
    ): Int {
        val ia = ArchiveHarvest(read, state, clock, sleep)
        val parts = collections.filter { ArchiveHarvest.validCollection(it) }.distinct().map { c ->
            HarvestPass.Part(c) { stop -> ia.pages(c, stop).map { HarvestPass.Page(it.torrents, it.links) } }
        }
        return HarvestPass(index, history, ArchiveHarvest.ORIGIN, WIFI).run(parts, pause, onProgress, space, metered, clock())
    }

    companion object {
        const val WIFI = "En données mobiles : la moisson d'Internet Archive attend le Wi-Fi"
    }
}
