package fr.lillite.partage.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import fr.lillite.partage.core.media.VoiceBoost
import fr.lillite.partage.core.media.VoiceLift
import java.nio.ByteBuffer

/** LG-35: [VoiceLift] in Media3's audio chain. Always in the chain, so a change is heard at once. */
@OptIn(UnstableApi::class)
internal class VoiceAudioProcessor : BaseAudioProcessor() {
    /** Written on the main thread, read by the playback thread at each buffer. */
    @Volatile var boost = VoiceBoost.OFF

    private var lift: VoiceLift? = null

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        // the sink turns every PCM into 16 bits before the chain; anything else goes through untouched
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        lift?.process(inputBuffer, out, boost) ?: out.put(inputBuffer)
        out.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        val f = inputAudioFormat
        lift = if (f == AudioProcessor.AudioFormat.NOT_SET) null else VoiceLift(f.sampleRate, f.channelCount)
    }

    override fun onReset() {
        lift = null
    }
}

/**
 * LG-35, LG-36: silences are looked for in the sound of the file, then the speed applies, then the
 * voices are raised: the other way round, raising a quiet background would hide the silences.
 */
@OptIn(UnstableApi::class)
internal class SoundChain(private val voice: VoiceAudioProcessor) : AudioProcessorChain {
    private val base = DefaultAudioSink.DefaultAudioProcessorChain(
        emptyArray(),
        SilenceSkippingAudioProcessor(MIN_SILENCE_US, KEPT_SHARE, MAX_KEPT_US, KEPT_VOLUME_PERCENT, SILENCE_LEVEL),
        SonicAudioProcessor(),
    )

    override fun getAudioProcessors(): Array<AudioProcessor> = arrayOf(*base.audioProcessors, voice)
    override fun applyPlaybackParameters(playbackParameters: androidx.media3.common.PlaybackParameters) = base.applyPlaybackParameters(playbackParameters)
    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean) = base.applySkipSilenceEnabled(skipSilenceEnabled)
    override fun getMediaDuration(playoutDuration: Long) = base.getMediaDuration(playoutDuration)
    override fun getSkippedOutputFrameCount() = base.skippedOutputFrameCount

    companion object {
        /** A pause between two words stays; Media3's 0,1 s cuts into the breathing of a dialogue. */
        const val MIN_SILENCE_US = 500_000L
        private const val KEPT_SHARE = 0.2f
        private const val MAX_KEPT_US = 500_000L
        private const val KEPT_VOLUME_PERCENT = 10

        /** About −40 dB: a whisper stays (Media3's own level, −30 dB, takes it for silence). */
        const val SILENCE_LEVEL: Short = 328
    }
}

/** The renderers of the phone and of the extensions, their sound going through [SoundChain]. */
@OptIn(UnstableApi::class)
internal class SoundRenderers(context: Context, private val voice: VoiceAudioProcessor) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
        DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
            .setAudioProcessorChain(SoundChain(voice))
            .build()
}
