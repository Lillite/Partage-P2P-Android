package fr.lillite.partage.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import fr.lillite.partage.PartageApp
import fr.lillite.partage.core.media.NextUp
import fr.lillite.partage.core.media.PlayerSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * LG-31 to LG-34: the file that follows is made ready while the current one plays: its parts are asked
 * of the torrent first, then its first seconds are loaded in memory. The current file always comes
 * first, for the network ([NextUp.spare]) as for the memory ([NextUp.roomy]).
 */
@OptIn(UnstableApi::class)
internal class NextAhead(private val app: PartageApp) {
    private var asked: String? = null
    private var askedAt = 0L
    private var askedTorrent: Pair<String, Int>? = null
    private var last: Answer? = null

    /** What the torrent said, kept a while: reading every part of a file each few seconds costs battery. */
    private class Answer(val current: String?, val next: String, val position: Long, val at: Long, val ready: Boolean) {
        /** Recent, and no jump in the file since: a jump may need the network at once. */
        fun holds(now: Long, time: Long, speed: Float): Boolean {
            val since = time - at
            return since < KEEP_MS && now - position in -PAUSE_SLACK_MS..(since * speed).toLong() + JUMP_MS
        }
    }

    /** Looks at [p] now and prepares, or gives back what was prepared. Main thread. */
    suspend fun look(p: ExoPlayer, s: PlayerSettings) {
        // the finger is on the picture: nothing changes under it
        if (p.isScrubbingModeEnabled) return
        val current = p.currentMediaItem?.mediaId
        val next = next(p, s)
        val roomy = PlayerFactory.roomForNext(p)
        // asked for a file that is neither next nor playing any more: it must not go before what is
        askedTorrent?.let { a ->
            val playing = PlayerSaver.items[current]
            if (a != next?.place && a != playing?.place) withContext(Dispatchers.IO) { runCatching { giveUp(playing) } }
        }
        val ready = next != null && ready(p, next, s)
        // the player may have moved on, or been replaced, while the torrent answered
        if (PlaybackService.current !== p || p.currentMediaItem?.mediaId != current) return
        PlayerFactory.prepareNext(p, next?.key?.takeIf { roomy && ready })
    }

    private fun next(p: ExoPlayer, s: PlayerSettings): PlayItem? {
        if (!s.playNext || !s.prepareNext) return null
        if (p.playbackState != Player.STATE_READY && p.playbackState != Player.STATE_BUFFERING) return null
        val i = p.nextMediaItemIndex
        return if (i == C.INDEX_UNSET) null else PlayerSaver.items[p.getMediaItemAt(i).mediaId]
    }

    /** True when [next] can be loaded without taking anything from the file playing. */
    private suspend fun ready(p: ExoPlayer, next: PlayItem, s: PlayerSettings): Boolean {
        val id = next.torrentId
        if (!next.downloading || id == null) return true
        val now = PlayerSaver.items[p.currentMediaItem?.mediaId]
        val position = p.currentPosition
        val duration = p.duration
        val time = android.os.SystemClock.elapsedRealtime()
        last?.takeIf { it.current == now?.key && it.next == next.key && it.holds(position, time, p.playbackParameters.speed) }?.let { return it.ready }
        // the deadlines given once are left to run: giving them again would push them back
        val ask = asked != next.key || time - askedAt > ASK_AGAIN_MS
        val answer = withContext(Dispatchers.IO) {
            runCatching { if (!spare(now, position, duration)) giveUp(now) else app.engines.torrent.prepareFile(id, next.fileIndex, resumeShare(next, s), ask) }.getOrNull()
        }
        // null: nothing was asked, the current file still needs the network
        if (ask && answer != null) {
            asked = next.key
            askedAt = time
            askedTorrent = id to next.fileIndex
        }
        last = Answer(now?.key, next.key, position, time, answer == true)
        return answer == true
    }

    /** The current file needs the network again (a jump into a missing part): what was asked for the next one no longer goes first. */
    private fun giveUp(now: PlayItem?): Boolean? {
        askedTorrent?.takeIf { it != now?.place }?.let { app.engines.torrent.unprepareFile(it.first, it.second, if (now?.torrentId == it.first) now.fileIndex else -1) }
        askedTorrent = null
        asked = null
        return null
    }

    /** LG-32: [now] is all there, or far enough ahead. Not on the main thread. */
    private fun spare(now: PlayItem?, position: Long, duration: Long): Boolean {
        val id = now?.torrentId
        if (id == null || !now.downloading) return true
        return NextUp.spare(app.engines.torrent.fileAvailability(id, now.fileIndex) ?: BooleanArray(0), position, duration)
    }

    private val PlayItem.place: Pair<String, Int>? get() = torrentId?.let { it to fileIndex }

    /** Where [next] resumes, as a share of its length (0: from its start). Not on the main thread. */
    private fun resumeShare(next: PlayItem, s: PlayerSettings): Double {
        val saved = if (s.resume) ResumeStore.of(app).get(next.key) else null
        return if (saved != null && saved.durationMs > 0) saved.positionMs.toDouble() / saved.durationMs else 0.0
    }

    private companion object {
        const val ASK_AGAIN_MS = 60_000L
        const val KEEP_MS = 15_000L
        const val JUMP_MS = 5_000L
        const val PAUSE_SLACK_MS = 500L
    }
}
