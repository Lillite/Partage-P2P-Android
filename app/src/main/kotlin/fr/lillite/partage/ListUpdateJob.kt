package fr.lillite.partage

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.index.ListCatalog
import fr.lillite.partage.core.index.ListUpdates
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
 *
 * RS-101: the same job harvests Internet Archive when it is on (from where it stopped, at its page).
 */
class ListUpdateJob : JobService() {
    /** Android asked the job to end: the import under way stops at its next look (every 10 000 rows), its line kept. */
    private val stopped = AtomicBoolean(false)

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as PartageApp
        // after a crash, the app starts paused: nothing is downloaded until the user starts it
        if (app.engines.torrent.startPaused) return false
        // the screen imports now: looked at again tomorrow
        if (!ImportGate.enter()) return false
        stopped.set(false)
        app.io.launch {
            try {
                updateDue(app) { stopped.get() }
                // the instance first: short once read, it never waits behind a long first Internet Archive harvest
                instanceDue(app) { stopped.get() }
                harvestDue(app) { stopped.get() }
            } finally {
                ImportGate.leave()
                // a job stopped by Android is rescheduled by onStopJob; one that ended is done
                if (!stopped.get()) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped.set(true)
        return true
    }

    companion object {
        private const val ID = 6_992

        /** RS-103, RS-101: (re)scheduled at each start of the app and when the pace or the harvest changes; removed when the pace is 0 and the harvest off. */
        fun schedule(context: Context, everyDays: Int, archive: Boolean = false) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            // RS-101: the same daily job harvests Internet Archive when it is on
            if (everyDays <= 0 && !archive) {
                js.cancel(ID)
                return
            }
            val info = JobInfo.Builder(ID, ComponentName(context, ListUpdateJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresCharging(true)
                .setPeriodic(DAY_MS)
                .setPersisted(true)
                .build()
            // kept when it is already the same; replaced when a version changes its conditions
            if (js.getPendingJob(ID)?.let { same(it, info) } == true) return
            runCatching { js.schedule(info) }.onFailure { Journal.w("Index", "Mise à jour des listes non planifiée : ${it.message}") }
        }

        private fun same(a: JobInfo, b: JobInfo) =
            a.requiredNetwork == b.requiredNetwork && a.isRequireCharging == b.isRequireCharging && a.intervalMillis == b.intervalMillis

        /** The lists due, imported again if they changed; each failure told in the history. */
        internal fun updateDue(app: PartageApp, stopped: () -> Boolean) {
            val days = app.prefs.settings.value.listUpdateDays
            if (days <= 0) return
            val engine = app.engines.torrent
            val imported = engine.dhtIndex.origins().associate { it.name to it.last }
            val s = app.prefs.settings.value
            val space = engine.defaultImportSpace(s.importMinFreeGb.coerceIn(1, IMPORT_MIN_FREE_GB_MAX).toLong() shl 30, s.importFreePercent.coerceIn(0, IMPORT_PERCENT_MAX))
            val pause = fr.lillite.partage.bittorrent.ImportPause({ null }, stopped = stopped)
            val now = System.currentTimeMillis()
            val lists = dueLists(ListCatalog.bundled(), imported) { url, last ->
                // a list imported before this version has no edition kept: its last import tells
                if (engine.listUpdates.get(url) == null) now - last >= days * ListUpdates.DAY_MS else engine.listUpdates.due(url, days, now)
            }
            for (e in lists) {
                if (stopped()) return
                val at = System.currentTimeMillis()
                runCatching {
                    engine.importListUrl(e.url, e.name, java.io.File(app.cacheDir, "maj-liste.db"), pause = pause, space = space, onlyIfChanged = true)
                }.onSuccess {
                    Journal.i("Index", "Mise à jour de la liste ${e.name} : ${engine.lastImport}")
                }.onFailure {
                    if (it is java.util.concurrent.CancellationException) return
                    engine.recordImportFailure(e.name, at, it.message ?: it.javaClass.simpleName)
                    Journal.w("Index", "Mise à jour de la liste ${e.name} impossible : ${it.message}")
                }
            }
        }

        /**
         * RS-101: a pass of the Internet Archive harvest (the collections chosen, from where the last
         * one stopped), when it is on; a stop by Android leaves it at its page, a failure is told.
         */
        internal fun harvestDue(app: PartageApp, stopped: () -> Boolean) {
            val s = app.prefs.settings.value
            if (!s.archiveHarvest || stopped()) return
            val engine = app.engines.torrent
            val space = engine.defaultImportSpace(s.importMinFreeGb.coerceIn(1, IMPORT_MIN_FREE_GB_MAX).toLong() shl 30, s.importFreePercent.coerceIn(0, IMPORT_PERCENT_MAX))
            val at = System.currentTimeMillis()
            runCatching { engine.harvestArchive(s.archiveCollections, pause = fr.lillite.partage.bittorrent.ImportPause({ null }, stopped = stopped), space = space) }
                .onSuccess { Journal.i("Index", "Moisson d'Internet Archive : $it torrents ajoutés") }
                .onFailure {
                    if (it is java.util.concurrent.CancellationException) return
                    engine.recordImportFailure(fr.lillite.partage.core.index.ArchiveHarvest.ORIGIN, at, it.message ?: it.javaClass.simpleName)
                    Journal.w("Index", "Moisson d'Internet Archive impossible : ${it.message}")
                }
        }

        /** RS-101, RS-102: something the daily job harvests besides the lists (Internet Archive, the user's instance). */
        fun harvests(app: PartageApp): Boolean {
            val s = app.prefs.settings.value
            return s.archiveHarvest || (s.instanceDaily && InstanceStore.isSet(app))
        }

        /** RS-102: the new torrents of the user's own instance, when it is set and asked every day. */
        internal fun instanceDue(app: PartageApp, stopped: () -> Boolean) {
            val s = app.prefs.settings.value
            if (!s.instanceDaily || stopped()) return
            val instance = app.instances.load()?.instance ?: return
            val password = app.instances.password()
            val engine = app.engines.torrent
            val space = engine.defaultImportSpace(s.importMinFreeGb.coerceIn(1, IMPORT_MIN_FREE_GB_MAX).toLong() shl 30, s.importFreePercent.coerceIn(0, IMPORT_PERCENT_MAX))
            val at = System.currentTimeMillis()
            runCatching { engine.harvestInstance(instance, password, pause = fr.lillite.partage.bittorrent.ImportPause({ null }, stopped = stopped), space = space) }
                .onSuccess { Journal.i("Index", "Import de ${instance.origin} : $it torrents ajoutés") }
                .onFailure {
                    if (it is java.util.concurrent.CancellationException) return
                    engine.recordImportFailure(instance.origin, at, it.message ?: it.javaClass.simpleName)
                    Journal.w("Index", "Import de ${instance.origin} impossible : ${it.message}")
                }
        }

        /** RS-103: the lists read by their address, imported once by the user (name → its last import), whose time has come. */
        internal fun dueLists(catalog: ListCatalog, imported: Map<String, Long>, due: (url: String, last: Long) -> Boolean): List<ListCatalog.Entry> =
            catalog.lists.filter { it.direct && it.name in imported && due(it.url, imported.getValue(it.name)) }

        private const val DAY_MS = 86_400_000L
    }
}
