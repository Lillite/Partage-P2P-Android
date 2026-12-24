package fr.lillite.partage.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import fr.lillite.partage.core.media.Decoding
import fr.lillite.partage.core.media.PlayerSettings

/** LG-1, LG-3, LG-10: the ExoPlayer the settings describe. */
@OptIn(UnstableApi::class)
object PlayerFactory {
    fun create(context: Context, s: PlayerSettings, appLanguage: String): ExoPlayer {
        val renderers = DefaultRenderersFactory(context)
            // the software decoders of the extensions (FFmpeg, dav1d, lot 6b) after the phone's own,
            // or before them when asked; a decoder that fails falls back to the next one
            .setExtensionRendererMode(
                when (s.decoding) {
                    Decoding.HARDWARE_ONLY -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
                    Decoding.SOFTWARE_FIRST -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                    Decoding.AUTO -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                },
            )
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(selector(s.decoding))
        val buffer = s.bufferSeconds.coerceIn(PlayerSettings.MIN_BUFFER, PlayerSettings.MAX_BUFFER) * 1000
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(minOf(MIN_BUFFER_MS, buffer), buffer, START_MS, REBUFFER_MS)
            // the seconds asked are a goal under a memory cap: a 4K remux at 80 Mbit/s would need
            // 500 MB for 50 s, more than the app's heap
            .setTargetBufferBytes(bufferBytes())
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val player = ExoPlayer.Builder(context, renderers)
            .setLoadControl(load)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(s.seekSeconds * 1000L)
            .setSeekForwardIncrementMs(s.seekSeconds * 1000L)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.trackSelectionParameters = tracks(player, s, appLanguage)
        player.setPlaybackSpeed(s.speedPercent / 100f)
        return player
    }

    /** LG-3: the preferred languages, and subtitles on or off. */
    fun tracks(player: ExoPlayer, s: PlayerSettings, appLanguage: String) =
        player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages(*s.audioOrder(appLanguage).toTypedArray())
            .setPreferredTextLanguages(*s.subtitleOrder(appLanguage).toTypedArray())
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !s.subtitlesOn)
            .build()

    private fun selector(d: Decoding): MediaCodecSelector = MediaCodecSelector { mime, secure, tunneling ->
        val all = MediaCodecUtil.getDecoderInfos(mime, secure, tunneling)
        when (d) {
            // only the phone's own decoders, as the setting says: none = « format not supported »
            Decoding.HARDWARE_ONLY -> all.filter { it.hardwareAccelerated }

            Decoding.SOFTWARE_FIRST -> all.sortedBy { it.hardwareAccelerated }

            Decoding.AUTO -> all
        }
    }

    /** A quarter of the app's heap, between 32 and 150 MB. */
    private fun bufferBytes(): Int = (Runtime.getRuntime().maxMemory() / 4).coerceIn(MIN_BUFFER_BYTES, MAX_BUFFER_BYTES).toInt()

    private const val MIN_BUFFER_BYTES = 32L * 1024 * 1024
    private const val MAX_BUFFER_BYTES = 150L * 1024 * 1024
    private const val MIN_BUFFER_MS = 50_000
    private const val START_MS = 2_500
    private const val REBUFFER_MS = 5_000
}
