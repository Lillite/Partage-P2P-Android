package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.SpeedCurve
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * OPT-20: downloads a free torrent with the user's own engine and settings for a short time, to say what
 * BitTorrent reaches on this line, then removes it with its files, whatever happened.
 */
class SpeedTrial(private val engine: TorrentEngine) {
    /** What is received at most, so that a fast line does not fill the storage or a data plan. */
    data class Plan(val millis: Long, val maxBytes: Long)

    data class Result(
        val curve: SpeedCurve,
        /** What held the download back most of the time once it had started, null when nothing can be said. */
        val brake: SpeedBrake?,
        /** Peers connected at the end. */
        val peers: Int,
    )

    /** The torrent of the trial is already in the user's list: it is theirs, nothing is done to it. */
    class AlreadyThere : IllegalStateException()

    /** BitTorrent stopped, or the trial was paused (by the user or a setting): what was received says nothing of the speed. */
    class Interrupted : IllegalStateException()

    /** Throws [AlreadyThere] when [torrent] is in the list: to ask before anything is received. */
    fun check(torrent: ByteArray) {
        val id = engine.preview(torrent).id
        if (engine.torrents.value.any { it.id == id }) throw AlreadyThere()
    }

    /**
     * Downloads [torrent] into [folder] (one of its own) and follows it. [progress] gets the speed so far
     * twice a second; what it throws ends the trial.
     */
    suspend fun run(torrent: ByteArray, folder: File, plan: Plan, progress: (SpeedCurve) -> Unit = {}): Result {
        withContext(Dispatchers.IO) { check(torrent) }
        // never cancelled halfway: added and not known here, it would download on for good
        val added = withContext(NonCancellable) {
            engine.addTorrentBytesEx(
                torrent,
                AddOptions(
                    savePath = folder.absolutePath, topOfQueue = true, keepPlace = true, trial = true,
                    stopCondition = StopCondition.NONE, endAction = EndAction.NOTHING,
                ),
            )
        }
        if (added.duplicate) throw AlreadyThere()
        try {
            currentCoroutineContext().ensureActive()
            return follow(added.id, plan, progress)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { remove(added.id, folder) }
        }
    }

    private suspend fun follow(id: String, plan: Plan, progress: (SpeedCurve) -> Unit): Result {
        val curve = SpeedCurve()
        val brakes = ArrayList<SpeedBrake>()
        val start = System.nanoTime()
        var forcedAt = -1L
        while (true) {
            val ms = (System.nanoTime() - start) / 1_000_000
            val got = withContext(Dispatchers.IO) { engine.receivedBy(id) }
            // the add is done in the background: out of the queue as soon as it is there
            if (got != null && forcedAt < 0) {
                withContext(Dispatchers.IO) { engine.forceStart(id) }
                forcedAt = ms
            }
            if (forcedAt >= 0 && stopped(id, got, ms - forcedAt)) throw Interrupted()
            val bytes = got ?: 0
            curve.add(ms, bytes)
            progress(curve)
            withContext(Dispatchers.IO) { engine.brake(id) }?.let { brakes += it }
            if (ms >= plan.millis || bytes >= plan.maxBytes) break
            delay(LOOK_MS)
        }
        return Result(curve, mostOften(brakes), engine.torrents.value.firstOrNull { it.id == id }?.peers ?: 0)
    }

    /** Gone, or paused: out of the queue since [TorrentEngine.forceStart], only the user or a setting pauses it. */
    private fun stopped(id: String, got: Long?, sinceForced: Long): Boolean {
        if (got == null || engine.isAllPaused) return true
        return sinceForced > SETTLED_MS && paused(id)
    }

    private fun paused(id: String) = engine.torrents.value.any { it.id == id && it.state == TransferState.PAUSED }

    private fun remove(id: String, folder: File) {
        engine.remove(id, deleteFiles = true)
        // libtorrent deletes the files in the background; the folder only goes once empty
        repeat(REMOVE_LOOKS) {
            if (!folder.exists() || folder.delete()) return
            Thread.sleep(LOOK_MS)
        }
    }

    companion object {
        private const val LOOK_MS = 500L
        private const val REMOVE_LOOKS = 40

        /** The list is refreshed once a second: older states are left out. */
        private const val SETTLED_MS = 3_000L

        private const val MIB = 1L shl 20
        private const val GIB = 1L shl 30

        /** Under this, a fast line would be over before it is at full speed. */
        private const val LEAST = 128 * MIB
        private const val METERED = 200 * MIB
        private const val MILLIS = 60_000L

        /** Room taken: a quarter at most of what is above [keepFree], less on a [metered] link; null when there is too little. */
        fun plan(metered: Boolean, free: Long, keepFree: Long): Plan? =
            minOf(if (metered) METERED else GIB, (free - keepFree) / 4).takeIf { it >= LEAST }?.let { Plan(MILLIS, it) }

        /** What was said most often, the start left out; at its last wording (the numbers change). */
        internal fun mostOften(brakes: List<SpeedBrake>): SpeedBrake? {
            val said = brakes.filter { it.cause != SpeedBrake.Cause.STARTING }.ifEmpty { brakes }
            val cause = said.groupingBy { it.cause }.eachCount().maxByOrNull { it.value }?.key ?: return null
            return said.last { it.cause == cause }
        }
    }
}
