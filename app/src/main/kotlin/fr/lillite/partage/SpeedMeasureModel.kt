package fr.lillite.partage

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.lillite.partage.bittorrent.SpeedTrial
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.SpeedCurve
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.StorageBench
import fr.lillite.partage.core.net.FreeImage
import fr.lillite.partage.core.net.LineSpeed
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File

/**
 * OPT-19, OPT-20: « Mesurer la vitesse »: the storage of a folder, and a trial of BitTorrent with a free
 * torrent compared with the connection. One measure at a time, stopped on demand or with the app's screen.
 */
class SpeedMeasureModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PartageApp
    private val engine get() = app.engines.torrent

    sealed interface Step {
        data class Writing(val percent: Int) : Step
        data class Checking(val percent: Int) : Step
        data object Looking : Step
        data class Line(val rate: Long) : Step
        data class Torrent(val rate: Long, val share: Float) : Step
        data object Removing : Step
        data object Stopping : Step
    }

    /** What the last trial gave; [line] and [best] in bytes per second. */
    data class Trial(val line: Long, val best: Long, val average: Long, val rampUpSeconds: Int?, val peers: Int, val brake: String?) {
        /** Share of the connection BitTorrent reached, in percent; 0 when the line gave nothing. */
        val percent: Int get() = if (line <= 0) 0 else (best * 100 / line).toInt()
    }

    private val _step = MutableStateFlow<Step?>(null)

    /** What is being measured, null when nothing is. */
    val step: StateFlow<Step?> = _step.asStateFlow()

    private val _trial = MutableStateFlow<Trial?>(null)
    val trial: StateFlow<Trial?> = _trial.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)

    /** Why the last measure gave nothing. */
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _folder = MutableStateFlow(app.engines.btDownloadDir.absolutePath)
    val folder: StateFlow<String> = _folder.asStateFlow()

    private val _storage = MutableStateFlow<StorageBench.Result?>(null)

    /** The last measure of [folder]. */
    val storage: StateFlow<StorageBench.Result?> = _storage.asStateFlow()

    private var job: Job? = null

    init { choose(_folder.value) }

    fun choose(path: String) {
        _folder.value = path
        _storage.value = null
        viewModelScope.launch {
            val known = withContext(Dispatchers.IO) { StorageMeasures.of(app, path) }
            if (_folder.value == path) _storage.value = known
        }
    }

    fun stop() {
        job?.cancel()
        tell(Step.Stopping)
    }

    /** Nothing said by a measure being stopped hides that it is. */
    private fun tell(step: Step) {
        if (job?.isActive == true) _step.value = step else _step.update { if (it == null) null else Step.Stopping }
    }

    val metered: Boolean get() = app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    /** Other downloads share the line and the storage. */
    val othersRunning = app.engines.transfers.map { app.engines.ownTransfers().any { it.state == TransferState.DOWNLOADING } }

    /** What a trial may receive in all on this link: the connection measured first, then the torrent. */
    fun volume(metered: Boolean): Long = lineBytes(metered) + (SpeedTrial.plan(metered, Long.MAX_VALUE, 0)?.maxBytes ?: 0)

    fun measureStorage() = start {
        val dir = File(_folder.value)
        val result = withContext(Dispatchers.IO) {
            val bytes = StorageBench.size(engine.freeSpace(dir.path), keepFree()) ?: throw Told(appText(R.string.mesure_pas_de_place))
            StorageMeasures.during(app, dir) {
                StorageBench.measure(dir, bytes, goOn = { isActive }) { step, share ->
                    val percent = (share * 100).toInt()
                    tell(if (step == StorageBench.Step.WRITING) Step.Writing(percent) else Step.Checking(percent))
                }
            }
        } ?: return@start
        StorageMeasures.keep(app, dir.path, result)
        _storage.value = result
        Journal.i(TAG, "Stockage : écriture ${result.writeRate shr 10} Kio/s, au plus lent ${result.slowestRate shr 10}, vérification ${result.checkRate shr 10}")
    }

    fun tryTorrent() = start {
        if (!engine.isRunning) throw Told(appText(R.string.mesure_bt_arrete))
        if (app.engines.held.value != null || engine.isAllPaused) throw Told(appText(R.string.mesure_retenu))
        val metered = metered

        // agreed for Wi-Fi: not to be spent on a data plan
        fun sameLink() { if (!metered && this@SpeedMeasureModel.metered) throw Told(appText(R.string.mesure_reseau_change)) }
        val root = app.engines.btDownloadDir
        val plan = withContext(Dispatchers.IO) { SpeedTrial.plan(metered, engine.freeSpace(root.path), keepFree()) }
            ?: throw Told(appText(R.string.mesure_pas_de_place))
        tell(Step.Looking)
        val image = runInterruptible(Dispatchers.IO) { FreeImage.find() }
        val size = withContext(Dispatchers.IO) {
            SpeedTrial(engine).check(image.torrent)
            engine.preview(image.torrent).totalSize
        }
        tell(Step.Line(0))
        val line = withContext(Dispatchers.IO) {
            LineSpeed.measure(image.iso, size, LINE_MS, lineBytes(metered), goOn = { isActive }) {
                sameLink()
                tell(Step.Line(it.best(SHORT_MS)))
            }
        } ?: return@start
        ensureActive()
        if (!engine.isRunning) throw Told(appText(R.string.mesure_bt_arrete))
        tell(Step.Torrent(0, 0f))
        val r = SpeedTrial(engine).run(image.torrent, File(root, FOLDER), plan) { c ->
            sameLink()
            val share = maxOf(c.millis.toFloat() / plan.millis, c.bytes.toFloat() / plan.maxBytes).coerceAtMost(1f)
            tell(if (share < 1f) Step.Torrent(c.best(SHORT_MS), share) else Step.Removing)
        }
        val t = Trial(
            line.best(SHORT_MS), r.curve.best(), r.curve.average, r.curve.rampUp()?.let { (it / 1000).toInt() }, r.peers, r.brake?.text,
        )
        _trial.value = t
        Journal.i(TAG, "Essai : connexion ${t.line shr 10} Kio/s, BitTorrent ${t.best shr 10} Kio/s au mieux, ${t.average shr 10} en moyenne, ${r.brake?.french ?: "rien à dire"}")
    }

    /** A reason written for the user. */
    private class Told(message: String) : Exception(message)

    private fun start(measure: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        if (job?.isActive == true) return
        _message.value = null
        job = viewModelScope.launch {
            try {
                measure()
            } catch (e: CancellationException) {
                _message.value = appText(R.string.mesure_arrete)
                throw e
            } catch (e: SpeedTrial.AlreadyThere) {
                Journal.i(TAG, "Essai de vitesse : torrent déjà dans la liste (${e.javaClass.simpleName})")
                _message.value = appText(R.string.mesure_deja)
            } catch (e: SpeedTrial.Interrupted) {
                Journal.i(TAG, "Essai de vitesse interrompu : BitTorrent arrêté ou en pause (${e.javaClass.simpleName})")
                _message.value = appText(R.string.mesure_interrompu)
            } catch (e: Told) {
                _message.value = e.message
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // network, storage or engine: said, never a crash
                Journal.w(TAG, "Mesure de vitesse", e)
                _message.value = appText(R.string.mesure_echec, e.message ?: e.javaClass.simpleName)
            } finally {
                _step.value = null
            }
        }
    }

    /** What the user's own threshold keeps free, and never less than [LEAST_FREE]. */
    private fun keepFree(): Long = maxOf(LEAST_FREE, app.engines.btSettings().minFreeSpaceMiB.toLong() shl 20)

    private fun lineBytes(metered: Boolean): Long = if (metered) LINE_METERED else LINE_BYTES

    companion object {
        private const val TAG = "Mesures"

        /** The trial's own folder, in the BitTorrent folder: only its files are deleted, and it goes once empty. */
        const val FOLDER = "Essai de vitesse"
        private const val LINE_MS = 10_000L
        private const val SHORT_MS = 2_000L
        private const val LINE_BYTES = 1L shl 30
        private const val LINE_METERED = 100L shl 20
        private const val LEAST_FREE = 256L shl 20
    }
}

/** The last measure of each folder, kept so that the page of a torrent held back by its storage can tell it. */
object StorageMeasures {
    private const val NAME = "mesures-stockage"
    private const val PARTS = 6
    private const val KEPT = 20

    /** Folder being measured, so that a test file left by an app killed meanwhile goes at the next start. */
    private fun running(c: Context) = c.getSharedPreferences("mesures-en-cours", Context.MODE_PRIVATE)

    fun <T> during(c: Context, dir: File, measure: () -> T): T {
        running(c).edit(commit = true) { putBoolean(dir.path, true) }
        return measure().also { running(c).edit { remove(dir.path) } }
    }

    /** At the start of the app. A folder that is away keeps its mark. */
    fun cleanLeft(c: Context) = running(c).all.keys.map(::File).filter { it.isDirectory }.forEach { dir ->
        StorageBench.clean(dir)
        running(c).edit { remove(dir.path) }
    }

    private fun prefs(c: Context) = c.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun keep(c: Context, folder: String, r: StorageBench.Result) {
        val all = prefs(c).all.mapValues { read(it.value) }
        prefs(c).edit {
            // the oldest folders give way
            all.entries.sortedByDescending { it.value?.at ?: 0 }.drop(KEPT - 1).forEach { remove(it.key) }
            putString(folder, write(r))
        }
    }

    /** The measure of [path] itself or of the closest folder above it. */
    fun of(c: Context, path: String): StorageBench.Result? = closest(prefs(c).all.keys, path)?.let { read(prefs(c).all[it]) }

    internal fun closest(folders: Set<String>, path: String): String? =
        folders.filter { path == it || path.startsWith("${it.trimEnd('/')}/") }.maxByOrNull { it.length }

    internal fun write(r: StorageBench.Result): String =
        listOf(r.writeRate, r.slowestRate, r.checkRate, if (r.checkedFromStorage) 1L else 0L, r.bytes, r.at).joinToString(";")

    internal fun read(s: Any?): StorageBench.Result? {
        val v = (s as? String)?.split(';')?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == PARTS } ?: return null
        val (write, slowest, check, cold, bytes) = v
        return StorageBench.Result(write, slowest, check, cold == 1L, bytes, v.last())
    }
}
