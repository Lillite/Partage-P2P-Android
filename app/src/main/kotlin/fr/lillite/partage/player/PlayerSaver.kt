package fr.lillite.partage.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import fr.lillite.partage.core.media.ResumeBook
import java.util.concurrent.Executors

/**
 * LG-5: keeps the position of what plays. The queue being played is known by key ([items]); the
 * position is read on the main thread (Media3's rule) and written on a thread of its own.
 */
@OptIn(UnstableApi::class)
object PlayerSaver {
    /** Written on the main thread; Compose state, so the player screen follows a subtitle change. */
    var items: Map<String, PlayItem> by androidx.compose.runtime.mutableStateOf(emptyMap())

    /** The place « Reprendre à … » offered, until the user answers: a few seconds of the start never take its place. Main thread. */
    internal var asked: ResumeOffer? = null

    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "lecteur-reprise").apply { isDaemon = true } }

    /** What [p] shows now, as an entry of the book; null when nothing plays. Main thread. */
    fun snapshot(p: Player): ResumeBook.Entry? {
        // under a moving finger the sound track is off and the place is only passed by: the one before is kept (LG-26)
        if (p is androidx.media3.exoplayer.ExoPlayer && p.isScrubbingModeEnabled) return null
        val id = p.currentMediaItem?.mediaId?.takeIf { it.isNotEmpty() } ?: return null
        val item = items[id]
        val duration = p.duration.takeIf { it != C.TIME_UNSET } ?: -1L
        val audio = p.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
        val text = p.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
        fun lang(g: androidx.media3.common.Tracks.Group?) = g?.let { gr -> (0 until gr.length).firstOrNull { gr.isTrackSelected(it) }?.let { gr.getTrackFormat(it).language } }
        return ResumeBook.Entry(
            key = id, title = item?.title ?: p.mediaMetadata.title?.toString().orEmpty(), positionMs = p.currentPosition,
            durationMs = duration, updatedAt = System.currentTimeMillis(), source = item?.path ?: item?.uri.orEmpty(),
            audioLanguage = lang(audio), subtitleLanguage = lang(text),
        )
    }

    /** Keeps [e], unless « Reprendre la lecture » is off. */
    fun save(context: Context, e: ResumeBook.Entry) {
        if (!keeps(asked, e)) return
        val app = context.applicationContext
        if ((app as? fr.lillite.partage.PartageApp)?.prefs?.settings?.value?.player?.resume == false) return
        writer.execute { ResumeStore.of(app).put(e) }
    }

    /** False for a position of the first minutes that would take the place of the one offered without an answer. */
    internal fun keeps(asked: ResumeOffer?, e: ResumeBook.Entry): Boolean =
        asked == null || asked.key != e.key || e.positionMs >= minOf(asked.positionMs, WATCHED_MS)

    /** Watched that long from the start, the file is really seen again. */
    private const val WATCHED_MS = 120_000L

    /** Reads the positions' file ahead, off the main thread, so the player finds it loaded. */
    fun preload(context: Context) {
        val app = context.applicationContext
        writer.execute { ResumeStore.of(app) }
    }

    /**
     * LG-5: the file [old] was left for another one: finished ([finished], the queue went on by
     * itself) it leaves « Reprendre », else its position is kept. Main thread.
     */
    fun left(context: Context, p: Player, old: Player.PositionInfo, finished: Boolean) {
        val id = old.mediaItem?.mediaId?.takeIf { it.isNotEmpty() } ?: return
        val app = context.applicationContext
        if (finished) {
            writer.execute { ResumeStore.of(app).forget(id) }
            return
        }
        val w = androidx.media3.common.Timeline.Window()
        val duration = if (old.mediaItemIndex < p.currentTimeline.windowCount) p.currentTimeline.getWindow(old.mediaItemIndex, w).durationMs else C.TIME_UNSET
        val item = items[id]
        save(
            context,
            ResumeBook.Entry(
                key = id, title = item?.title ?: old.mediaItem?.mediaMetadata?.title?.toString().orEmpty(), positionMs = old.positionMs,
                durationMs = if (duration == C.TIME_UNSET) -1 else duration, updatedAt = System.currentTimeMillis(), source = item?.path ?: item?.uri.orEmpty(),
            ),
        )
    }

    /** Saves what the service's player shows, if anything. Main thread. */
    fun saveNow(context: Context) {
        val p = PlaybackService.current ?: return
        snapshot(p)?.let { save(context, it) }
    }
}

/** The queues handed to [PlayerActivity]: too big for an Intent, they wait here by a ticket. */
object PlayRequests {
    data class Request(val items: List<PlayItem>, val start: Int, val forceBuiltIn: Boolean = false, val tv: Boolean = false)

    private val waiting = java.util.concurrent.ConcurrentHashMap<String, Request>()

    fun put(r: Request): String = java.util.UUID.randomUUID().toString().also { waiting[it] = r }

    fun take(ticket: String?): Request? = ticket?.let { waiting.remove(it) }
}
