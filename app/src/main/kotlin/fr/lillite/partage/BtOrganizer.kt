package fr.lillite.partage

import android.content.Context
import fr.lillite.partage.bittorrent.AddOptions
import fr.lillite.partage.bittorrent.AllDone
import fr.lillite.partage.bittorrent.TorrentOrigin
import fr.lillite.partage.bittorrent.WatchFolder
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * What the « Organisation » page needs while no screen is open (lot 3a): the watched folders
 * (LC-1) and the action once every download is done (LC-10).
 */
class BtOrganizer(private val context: Context, private val engines: Engines) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Organisation"))
    private val org get() = engines.btSettings().organize

    fun start() {
        scope.launch { watchLoop() }
        scope.launch { allDoneLoop() }
    }

    /** LC-1: a file is added once its size and date stayed the same between two looks. */
    private suspend fun watchLoop() {
        var before = emptyMap<String, Pair<Long, Long>>()
        // files added but neither renamed nor deleted (read-only folder): never twice, while the same
        val taken = HashSet<String>()
        while (true) {
            val o = org
            BackgroundErrors.guarded(TAG, "dossiers surveillés") {
                val now = if (engines.torrent.isRunning) look(o.watchFolders) else emptyMap()
                val ready = WatchFolder.stable(before, now).filter { it !in taken }
                for (path in ready) {
                    runCatching { if (!take(File(path), o.watchDelete)) taken += path }
                        .onFailure { Journal.w(TAG, "Dossier surveillé : ${Journal.hidden(File(path).name)} non ajouté : ${it.message}") }
                }
                before = now - ready.toSet()
                taken.retainAll(now.keys)
            }
            delay(o.watchSeconds.coerceIn(15, 3600) * 1000L)
        }
    }

    private fun look(folders: List<String>): Map<String, Pair<Long, Long>> = folders.flatMap { dir ->
        File(dir).listFiles().orEmpty().filter { it.isFile && WatchFolder.isCandidate(it.name) }
    }.associate { it.absolutePath to (it.length() to it.lastModified()) }

    /** Adds [f]; false when it was added but could be neither renamed nor deleted. */
    private suspend fun take(f: File, delete: Boolean): Boolean {
        val opts = AddOptions(origin = TorrentOrigin.FILE, originDetail = "Dossier surveillé")
        if (f.name.endsWith(".magnet", true)) {
            WatchFolder.magnets(f.readText()).forEach { engines.torrent.addMagnet(it, opts) }
        } else {
            require(f.length() <= 10L * 1024 * 1024) { "fichier trop gros" }
            engines.torrent.addTorrentBytesEx(f.readBytes(), opts)
        }
        Journal.i(TAG, "Dossier surveillé : ${Journal.hidden(f.name)} ajouté")
        val moved = if (delete) f.delete() else f.renameTo(File(f.parentFile, f.name + ".added"))
        if (!moved) Journal.w(TAG, "Dossier surveillé : ${Journal.hidden(f.name)} ni renommé ni supprimé (dossier en lecture seule ?), il ne sera pas repris")
        return moved
    }

    /**
     * LC-10: once every download seen wanting data in this run has really completed (a pause, an
     * error, a removal or the checks at start are not completions) and its own end is over (move,
     * processing, end action), the chosen action, once. Looked at every 2 s.
     */
    private suspend fun allDoneLoop() {
        val running = HashSet<String>()
        while (true) {
            delay(2_000)
            BackgroundErrors.guarded(TAG, "tout est terminé") {
                val o = org
                val list = engines.torrent.transfers.value.filter { it.network == NetworkId.BITTORRENT }
                val byId = list.associateBy { it.id }
                list.filter { it.state in WANTING && it.progress < 1f }.forEach { running += it.id }
                // removed, paused or failed before the end: not a completion
                running.retainAll { id -> byId[id]?.let { it.progress >= 1f || it.state !in STOPPED } ?: false }
                val allComplete = running.isNotEmpty() && running.all { id ->
                    val t = byId[id] ?: return@all false
                    t.progress >= 1f && (t.state == TransferState.SEEDING || t.state == TransferState.FINISHED) && engines.torrent.endSettled(id)
                }
                if (allComplete && AllDone.done(list.map { it.state }, o.allDoneIncludesSeeding)) {
                    running.clear()
                    act(o.allDone)
                }
            }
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

    private companion object {
        const val TAG = "Organisation"
        val STOPPED = setOf(TransferState.PAUSED, TransferState.ERROR)
        val WANTING = setOf(TransferState.DOWNLOADING, TransferState.METADATA, TransferState.STALLED, TransferState.QUEUED, TransferState.CHECKING)
    }
}
