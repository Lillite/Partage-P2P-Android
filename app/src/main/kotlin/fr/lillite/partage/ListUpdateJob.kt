package fr.lillite.partage

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.index.ListCatalog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * RS-103: one import of a list at a time, whoever asks (the screen, or the update below).
 */
object ImportGate {
    private val busy = AtomicBoolean(false)

    fun enter(): Boolean = busy.compareAndSet(false, true)

    fun leave() = busy.set(false)
}

/**
 * RS-103: the lists of the catalogue read by their address that the user imported once are looked
 * at again at the pace set (every 30 days by default, never when 0), by Android's JobScheduler:
 * on Wi-Fi (unmetered) and charging only. The server is asked « only if it changed »: an unchanged
 * list is not read again and nothing is written. Android may stop a job after some minutes: the
 * import then resumes at its line next time (RS-99).
 */
class ListUpdateJob : JobService() {
    @Volatile private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as PartageApp
        if (!ImportGate.enter()) return false
        running = app.io.launch {
            var cut = false
            try {
                updateDue(app)
            } catch (e: kotlinx.coroutines.CancellationException) {
                cut = true
                throw e
            } finally {
                ImportGate.leave()
                // a job stopped by Android is rescheduled by onStopJob; one that ended is done
                if (!cut) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return true
    }

    companion object {
        private const val ID = 6_992

        /** RS-103: (re)scheduled at each start of the app and when the pace changes; removed when it is 0. */
        fun schedule(context: Context, everyDays: Int) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            if (everyDays <= 0) {
                js.cancel(ID)
                return
            }
            if (js.getPendingJob(ID) != null) return
            val info = JobInfo.Builder(ID, ComponentName(context, ListUpdateJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresCharging(true)
                .setPeriodic(DAY_MS)
                .setPersisted(true)
                .build()
            runCatching { js.schedule(info) }.onFailure { Journal.w("Index", "Mise à jour des listes non planifiée : ${it.message}") }
        }

        /** The lists due, imported again if they changed; each failure told in the history. */
        internal fun updateDue(app: PartageApp) {
            val days = app.prefs.settings.value.listUpdateDays
            if (days <= 0) return
            val engine = app.engines.torrent
            val imported = engine.dhtIndex.origins().map { it.name }.toSet()
            val s = app.prefs.settings.value
            val space = engine.defaultImportSpace(s.importMinFreeGb.coerceIn(1, IMPORT_MIN_FREE_GB_MAX).toLong() shl 30, s.importFreePercent.coerceIn(0, IMPORT_PERCENT_MAX))
            for (e in dueLists(ListCatalog.bundled(), imported) { engine.listUpdates.due(it, days) }) {
                val at = System.currentTimeMillis()
                runCatching {
                    engine.importListUrl(e.url, e.name, java.io.File(app.cacheDir, "maj-liste.db"), space = space, onlyIfChanged = true)
                }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    engine.recordImportFailure(e.name, at, it.message ?: it.javaClass.simpleName)
                }
                Journal.i("Index", "Mise à jour de la liste ${e.name} : ${engine.lastImport}")
            }
        }

        /** RS-103: the lists read by their address, imported once by the user, whose time has come. */
        internal fun dueLists(catalog: ListCatalog, imported: Set<String>, due: (String) -> Boolean): List<ListCatalog.Entry> =
            catalog.lists.filter { it.direct && it.name in imported && due(it.url) }

        private const val DAY_MS = 86_400_000L
    }
}
