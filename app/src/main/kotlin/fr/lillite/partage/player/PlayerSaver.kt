package fr.lillite.partage.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Player
import fr.lillite.partage.core.media.ResumeBook
import java.util.concurrent.Executors

/**
 * LG-5: keeps the position of what plays. The queue being played is known by key ([items]); the
 * position is read on the main thread (Media3's rule) and written on a thread of its own.
 */
object PlayerSaver {
    @Volatile var items: Map<String, PlayItem> = emptyMap()

    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "lecteur-reprise").apply { isDaemon = true } }

    /** What [p] shows now, as an entry of the book; null when nothing plays. Main thread. */
    fun snapshot(p: Player): ResumeBook.Entry? {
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

    fun save(context: Context, e: ResumeBook.Entry) {
        val app = context.applicationContext
        writer.execute { ResumeStore.of(app).put(e) }
    }

    /** Saves what the service's player shows, if anything. Main thread. */
    fun saveNow(context: Context) {
        val p = PlaybackService.current ?: return
        snapshot(p)?.let { save(context, it) }
    }
}

/** The queues handed to [PlayerActivity]: too big for an Intent, they wait here by a ticket. */
object PlayRequests {
    data class Request(val items: List<PlayItem>, val start: Int, val forceBuiltIn: Boolean = false)

    private val waiting = java.util.concurrent.ConcurrentHashMap<String, Request>()

    fun put(r: Request): String = java.util.UUID.randomUUID().toString().also { waiting[it] = r }

    fun take(ticket: String?): Request? = ticket?.let { waiting.remove(it) }
}
