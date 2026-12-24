package fr.lillite.partage.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.MetadataRetriever
import androidx.media3.inspector.frame.FrameExtractor
import fr.lillite.partage.core.media.ContactSheet
import fr.lillite.partage.core.media.MediaFacts
import fr.lillite.partage.core.media.PlayerGestures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withContext

/**
 * LG-8, LG-9: what the Media3 inspector reads of a file without playing it: its tracks, duration
 * and chapters, and frames for the contact sheet. A file still downloading works too when the
 * parts read are there (the local stream asks for them first).
 */
@OptIn(UnstableApi::class)
object MediaInspect {
    data class Facts(val durationMs: Long, val tracks: List<MediaFacts.Track>, val chapters: List<MediaFacts.Chapter>)

    suspend fun facts(context: Context, uri: String): Facts = withContext(Dispatchers.Main) {
        MetadataRetriever.Builder(context, MediaItem.fromUri(uri)).build().use { r ->
            val groups = r.retrieveTrackGroups().await()
            val durationUs = runCatching { r.retrieveDurationUs().await() }.getOrDefault(C.TIME_UNSET)
            val formats = (0 until groups.length).flatMap { g ->
                val tg = groups[g]
                (0 until tg.length).map { tg.getFormat(it) }
            }
            Facts(
                if (durationUs == C.TIME_UNSET) -1 else durationUs / 1000,
                formats.map(::track),
                formats.flatMap { f -> chapters(f.metadata) }.distinctBy { it.startMs }.sortedBy { it.startMs },
            )
        }
    }

    fun track(f: Format): MediaFacts.Track {
        val mime = f.sampleMimeType
        val type = when {
            mime == null -> MediaFacts.Type.OTHER
            mime.startsWith("video/") -> MediaFacts.Type.VIDEO
            mime.startsWith("audio/") -> MediaFacts.Type.AUDIO
            mime.startsWith("text/") || mime.startsWith("application/") -> MediaFacts.Type.TEXT
            else -> MediaFacts.Type.OTHER
        }
        return MediaFacts.Track(
            type = type, mime = mime, codecs = f.codecs, width = f.width, height = f.height, fps = f.frameRate,
            bitrate = f.bitrate, channels = f.channelCount, sampleRate = f.sampleRate, language = f.language,
            label = f.label, colorTransfer = f.colorInfo?.colorTransfer ?: -1, dolbyVision = mime == "video/dolby-vision",
        )
    }

    /**
     * LG-3, LG-8: the chapters Media3 1.11 puts in a track's Metadata (Matroska, MP4 Nero and
     * QuickTime). Read by the entry's own fields so this keeps working if the class moves.
     */
    fun chapters(m: Metadata?): List<MediaFacts.Chapter> {
        if (m == null) return emptyList()
        return (0 until m.length()).mapNotNull { i -> chapter(m[i]) }
    }

    private fun chapter(e: Metadata.Entry): MediaFacts.Chapter? {
        if (e.javaClass.simpleName != "Chapter") return null
        fun field(vararg names: String): Any? = names.firstNotNullOfOrNull { n ->
            runCatching { e.javaClass.getField(n).get(e) }.getOrNull()
                ?: runCatching { e.javaClass.getMethod("get" + n.replaceFirstChar { it.uppercase() }).invoke(e) }.getOrNull()
        }
        val startUs = (field("startTimeUs") as? Number)?.toLong()
        val startMs = startUs?.let { it / 1000 } ?: (field("startTimeMs") as? Number)?.toLong() ?: return null
        val title = (field("title", "name") as? CharSequence)?.toString().orEmpty()
        return MediaFacts.Chapter(startMs, title)
    }

    /**
     * LG-9: a contact sheet of [count] frames (9 to 16), each stamped with its time, the frames
     * laid out by [ContactSheet.grid]. [progress] says how many frames are done.
     */
    suspend fun sheet(context: Context, uri: String, durationMs: Long, count: Int, progress: (Int) -> Unit): Bitmap = withContext(Dispatchers.Main) {
        val times = ContactSheet.times(durationMs, count)
        val frames = ArrayList<Pair<Long, Bitmap>>()
        FrameExtractor.Builder(context, MediaItem.fromUri(uri)).build().use { x ->
            for ((i, t) in times.withIndex()) {
                frames += t to x.getFrame(t).await().bitmap
                progress(i + 1)
            }
        }
        withContext(Dispatchers.Default) { draw(frames, count) }
    }

    private fun draw(frames: List<Pair<Long, Bitmap>>, count: Int): Bitmap {
        val (cols, rows) = ContactSheet.grid(count)
        val w = CELL_W
        val h = frames.firstOrNull()?.second?.let { (w.toFloat() * it.height / it.width.coerceAtLeast(1)).toInt() } ?: (w * 9 / 16)
        val out = Bitmap.createBitmap(cols * (w + GAP) + GAP, rows * (h + GAP) + GAP, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.BLACK)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = h / 9f
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
        }
        frames.forEachIndexed { i, (t, b) ->
            val x = GAP + (i % cols) * (w + GAP)
            val y = GAP + (i / cols) * (h + GAP)
            c.drawBitmap(b, null, android.graphics.Rect(x, y, x + w, y + h), null)
            c.drawText(PlayerGestures.clock(t), x + h / 20f, y + h - h / 20f, text)
        }
        return out
    }

    private const val CELL_W = 480
    private const val GAP = 8
}
