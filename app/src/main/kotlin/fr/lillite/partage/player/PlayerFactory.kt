package fr.lillite.partage.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.upstream.DefaultAllocator
import fr.lillite.partage.core.media.Decoding
import fr.lillite.partage.core.media.NextUp
import fr.lillite.partage.core.media.PlayerSettings

/** LG-1, LG-3, LG-10: the ExoPlayer the settings describe. */
@OptIn(UnstableApi::class)
object PlayerFactory {
    fun create(context: Context, s: PlayerSettings, appLanguage: String): ExoPlayer {
        val voice = VoiceAudioProcessor()
        val renderers = SoundRenderers(context, voice)
            // the software decoders of the extensions (FFmpeg audio, dav1d, lot 6c) after the phone's
            // own, or before them when asked; a MediaCodec decoder that fails falls back to the next one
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
        // the seconds asked are a goal under a memory cap: a 4K remux at 80 Mbit/s would need 500 MB for
        // 50 s, more than the app's heap; the cap itself follows the memory the rest of the app leaves
        val load = HeapLoadControl(DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), minOf(MIN_BUFFER_MS, buffer), buffer, START_MS, REBUFFER_MS)
        // LG-17: full ASS (styles, positions, karaoke) by libass when its library loads; else Media3's own
        val ass = AssSupport.handler()
        val builder = ExoPlayer.Builder(context, ass?.let { AssSupport.renderers(it, renderers) } ?: renderers)
        ass?.let { builder.setMediaSourceFactory(AssSupport.sources(context, it)) }
        val player = builder
            .setLoadControl(load)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(s.seekSeconds * 1000L)
            .setSeekForwardIncrementMs(s.seekSeconds * 1000L)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.trackSelectionParameters = tracks(player, s, appLanguage)
        player.setPlaybackSpeed(s.speedPercent / 100f)
        ass?.let { AssSupport.attach(player, it) }
        player.addAnalyticsListener(DecoderNames(player))
        parts[player] = Parts(load, voice)
        sound(player, s)
        return player
    }

    /** What the settings change in a living player, beside the player itself. */
    private class Parts(val load: HeapLoadControl, val voice: VoiceAudioProcessor)

    /** Main thread only, like the players themselves. */
    private val parts = HashMap<androidx.media3.common.Player, Parts>()

    /** LG-35, LG-36: the voices and the silences as [s] says, at once. */
    fun sound(player: ExoPlayer, s: PlayerSettings) {
        parts[player]?.voice?.boost = s.voiceBoost
        player.skipSilenceEnabled = s.skipSilence
    }

    /** LG-33: the memory lets [player] hold the start of the next file too. */
    fun roomForNext(player: ExoPlayer): Boolean = parts[player]?.load?.roomForNext() == true

    /** LG-26, LG-28: Media3's scrubbing mode, reading little ahead while it lasts. */
    fun scrub(player: ExoPlayer, on: Boolean) {
        parts[player]?.load?.scrubbing = on
        player.isScrubbingModeEnabled = on
    }

    /** LG-31: loads the start of the next file ([key]), or gives its memory back (null). */
    fun prepareNext(player: ExoPlayer, key: String?) {
        val load = parts[player]?.load ?: return
        load.allowed = key
        player.preloadConfiguration = if (key != null) ExoPlayer.PreloadConfiguration(NextUp.LOAD_MS * 1_000) else ExoPlayer.PreloadConfiguration.DEFAULT
    }

    /** LG-18: the decoders [player] is using now (MediaCodec names, « ffmpeg… », « libdav1d »). */
    fun decoders(player: androidx.media3.common.Player): List<String> = synchronized(names) { names[player]?.values?.toList().orEmpty() }

    private val names = HashMap<androidx.media3.common.Player, MutableMap<Int, String>>()

    private class DecoderNames(private val player: ExoPlayer) : androidx.media3.exoplayer.analytics.AnalyticsListener {
        private fun put(type: Int, name: String?) {
            synchronized(names) {
                val m = names.getOrPut(player) { mutableMapOf() }
                if (name == null) m.remove(type) else m[type] = name
            }
        }

        override fun onAudioDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) = put(C.TRACK_TYPE_AUDIO, name)
        override fun onVideoDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) = put(C.TRACK_TYPE_VIDEO, name)
        override fun onAudioDecoderReleased(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String) = put(C.TRACK_TYPE_AUDIO, null)
        override fun onVideoDecoderReleased(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String) = put(C.TRACK_TYPE_VIDEO, null)
    }

    /**
     * Releases [player] and what was made for it. The player first: its playback and loading
     * threads stop, so libass is never fed while its tracks are freed. Every player made here must
     * be released through this function.
     */
    fun release(player: androidx.media3.common.Player) {
        player.release()
        AssSupport.release(player)
        synchronized(names) { names.remove(player) }
        parts.remove(player)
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

    private const val MIN_BUFFER_MS = 50_000
    private const val START_MS = 2_500
    private const val REBUFFER_MS = 5_000
}
