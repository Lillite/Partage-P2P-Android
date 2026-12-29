package fr.lillite.partage.mutable

import android.os.Build
import android.os.FileObserver
import fr.lillite.partage.bittorrent.mutable.MutableFolders
import fr.lillite.partage.core.BackgroundErrors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

/**
 * LF-12: Android tells when a shared folder changes (files written, moved, deleted), so that its
 * new version comes without waiting for the next pass (every 5 min, which stays: Android does not
 * watch the sub-folders, nor a folder of another storage on every phone).
 */
class MutableFolderWatch(private val folders: MutableFolders, scope: CoroutineScope) {
    private val watching = HashMap<String, FileObserver>()

    init {
        scope.launch { folders.list.collect { list -> BackgroundErrors.guarded("BitTorrent", "dossiers partagés") { follow(list.map { it.path }.toSet()) } } }
    }

    @Synchronized
    private fun follow(paths: Set<String>) {
        (watching.keys - paths).forEach { watching.remove(it)?.stopWatching() }
        for (p in paths - watching.keys) {
            val o = observer(p) { folders.poke(p) }
            runCatching { o.startWatching() }.onSuccess { watching[p] = o }
        }
    }

    private fun observer(path: String, changed: () -> Unit): FileObserver {
        val mask = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.MOVED_FROM or FileObserver.DELETE or FileObserver.CREATE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(File(path), mask) {
                override fun onEvent(event: Int, name: String?) = changed()
            }
        } else {
            @Suppress("DEPRECATION")
            object : FileObserver(path, mask) {
                override fun onEvent(event: Int, name: String?) = changed()
            }
        }
    }
}
