package fr.lillite.partage

import android.content.Context
import fr.lillite.partage.bittorrent.AddOptions
import fr.lillite.partage.bittorrent.AllDone
import fr.lillite.partage.bittorrent.TorrentOrigin
import fr.lillite.partage.bittorrent.WatchFolder
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.NetworkId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/**
 * What the « Organisation » page needs while no screen is open (lot 3a): the watched folders
 * (LC-1) and the action once every download is done (LC-10).
 */
class BtOrganizer(private val context: Context, private val engines: Engines) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val org get() = engines.btSettings().organize

    fun start() {
        scope.launch { watchLoop() }
        scope.launch { allDoneLoop() }
    }

    /** LC-1: a file is added once its size and date stayed the same between two looks. */
    private suspend fun watchLoop() {
        var before = emptyMap<String, Pair<Long, Long>>()
        while (true) {
            val o = org
            val now = if (engines.torrent.isRunning) look(o.watchFolders) else emptyMap()
            val ready = WatchFolder.stable(before, now)
            for (path in ready) {
                runCatching { take(File(path), o.watchDelete) }
                    .onFailure { Journal.w(TAG, "Dossier surveillé : ${File(path).name} non ajouté : ${it.message}") }
            }
            before = now - ready.toSet()
            delay(o.watchSeconds.coerceIn(15, 3600) * 1000L)
        }
    }

    private fun look(folders: List<String>): Map<String, Pair<Long, Long>> = folders.flatMap { dir ->
        File(dir).listFiles().orEmpty().filter { it.isFile && WatchFolder.isCandidate(it.name) }
    }.associate { it.absolutePath to (it.length() to it.lastModified()) }

    private suspend fun take(f: File, delete: Boolean) {
        val opts = AddOptions(origin = TorrentOrigin.FILE, originDetail = "Dossier surveillé")
        if (f.name.endsWith(".magnet", true)) {
            WatchFolder.magnets(f.readText()).forEach { engines.torrent.addMagnet(it, opts) }
        } else {
            require(f.length() <= 10L * 1024 * 1024) { "fichier trop gros" }
            engines.torrent.addTorrentBytesEx(f.readBytes(), opts)
        }
        Journal.i(TAG, "Dossier surveillé : ${f.name} ajouté")
        if (delete) f.delete() else f.renameTo(File(f.parentFile, f.name + ".added"))
    }

    /** LC-10: when downloads go from « some running » to « all done », the chosen action, once. */
    private suspend fun allDoneLoop() {
        var wasBusy = false
        engines.torrent.transfers.map { list -> list.filter { it.network == NetworkId.BITTORRENT }.map { it.state } }
            .distinctUntilChanged().collect { states ->
                val o = org
                val done = AllDone.done(states, o.allDoneIncludesSeeding)
                if (wasBusy && done) act(o.allDone)
                wasBusy = states.isNotEmpty() && !done
            }
    }

    private fun act(mode: AllDone.Mode) {
        when (mode) {
            AllDone.Mode.NOTHING -> return
            AllDone.Mode.PAUSE_ALL -> engines.torrent.transfers.value.forEach { runCatching { engines.torrent.pause(it.id) } }
            AllDone.Mode.QUIT -> TransferService.stopAll(context)
        }
        Journal.i(TAG, "Tous les téléchargements sont terminés : ${mode.label}")
    }

    private companion object { const val TAG = "Organisation" }
}
