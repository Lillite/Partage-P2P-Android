package fr.lillite.partage.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.SubtitleView
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.AssHandlerConfig
import io.github.peerless2012.ass.media.factory.AssRenderersFactory
import io.github.peerless2012.ass.media.kt.withAssMkvSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import io.github.peerless2012.ass.media.widget.AssSubtitleView
import java.util.WeakHashMap

/**
 * LG-17: ASS and SSA subtitles drawn by libass (ass-media, MIT): styles, positions, rotations,
 * karaoke and animations, in the MKV or as a file beside the film. Drawn by an overlay of the
 * SubtitleView in OpenGL (HDR kept, the UI thread never waits on libass). If libass cannot load on
 * a phone, the player is built as before and Media3 draws the ASS text with its own renderer.
 */
@OptIn(UnstableApi::class)
internal object AssSupport {
    private val handlers = WeakHashMap<Player, AssHandler>()

    /** libass loads (its native library is in the APK and fits this phone). Tried once. */
    val available: Boolean by lazy { runCatching { System.loadLibrary("asskt") }.isSuccess }

    /** A handler for a new player, or null without libass. */
    fun handler(): AssHandler? = if (!available) null else runCatching { AssHandler(AssRenderType.OVERLAY_OPEN_GL, AssHandlerConfig()) }.getOrNull()

    fun renderers(h: AssHandler, base: RenderersFactory): RenderersFactory = AssRenderersFactory(h, base)

    /** MKV tracks and subtitle files in ASS go to libass; every other format as before. */
    fun sources(context: Context, h: AssHandler): MediaSource.Factory {
        val parsers = AssSubtitleParserFactory(h)
        return DefaultMediaSourceFactory(DefaultDataSource.Factory(context), DefaultExtractorsFactory().withAssMkvSupport(parsers, h))
            .setSubtitleParserFactory(parsers)
    }

    @Synchronized fun attach(player: ExoPlayer, h: AssHandler) {
        h.init(player)
        handlers[player] = h
    }

    @Synchronized fun handlerOf(player: Player): AssHandler? = handlers[player]

    @Synchronized fun release(player: Player) {
        handlers.remove(player)?.let { runCatching { it.release() } }
    }

    /** The overlay of [player]'s handler in [view], once; the one of a player before it removed. */
    fun show(view: SubtitleView, player: Player) {
        val h = handlerOf(player)
        for (i in view.childCount - 1 downTo 0) {
            val c = view.getChildAt(i)
            if (c is AssSubtitleView && c.tag !== h) view.removeViewAt(i)
        }
        if (h == null) return
        val shown = (0 until view.childCount).any { (view.getChildAt(it) as? AssSubtitleView)?.tag === h }
        if (!shown) view.addView(AssSubtitleView(view.context, h).apply { tag = h })
    }
}
