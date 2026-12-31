package fr.lillite.partage.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.util.UnstableApi
import com.google.common.collect.ImmutableList
import fr.lillite.partage.core.media.VoiceBoost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** LG-35, LG-36: the chain the sound goes through, as Media3 runs it. */
@OptIn(UnstableApi::class)
class PlayerSoundTest {
    private val voice = VoiceAudioProcessor()
    private val chain = SoundChain(voice)

    /** One second of a tone, [quiet] seconds at [quietLevel], one second of a tone. */
    private fun sound(quiet: Double, quietLevel: Int): ByteBuffer {
        val n = (RATE * (2 + quiet)).toInt()
        val b = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until n) {
            val level = if (i < RATE || i >= n - RATE) 8_000 else quietLevel
            repeat(2) { b.putShort((level * sin(2 * PI * 500 * i / RATE)).toInt().toShort()) }
        }
        b.flip()
        return b
    }

    /** Seconds coming out of the chain. */
    private fun played(s: ByteBuffer): Double {
        val pipeline = AudioProcessingPipeline(ImmutableList.copyOf(chain.audioProcessors))
        pipeline.configure(AudioProcessor.AudioFormat(RATE, 2, C.ENCODING_PCM_16BIT))
        pipeline.flush()
        var bytes = 0L
        fun drain() {
            while (true) {
                val o = pipeline.output
                if (!o.hasRemaining()) break
                bytes += o.remaining()
                o.position(o.limit())
            }
        }
        var turns = 0
        while (s.hasRemaining()) {
            check(turns++ < 100_000) { "the chain takes nothing more" }
            pipeline.queueInput(s)
            drain()
        }
        pipeline.queueEndOfStream()
        while (!pipeline.isEnded) {
            check(turns++ < 100_000) { "the chain never ends" }
            drain()
        }
        return bytes / 4.0 / RATE
    }

    @Test fun silencesStayByDefault() = assertEquals(5.0, played(sound(3.0, 0)), 0.01)

    @Test fun aLongSilenceIsShortened() {
        chain.applySkipSilenceEnabled(true)
        val s = played(sound(3.0, 0))
        assertTrue("$s s left of 5", s in 2.3..3.1)
    }

    @Test fun aPauseBetweenTwoWordsStays() {
        chain.applySkipSilenceEnabled(true)
        assertEquals(2.4, played(sound(0.4, 0)), 0.01)
    }

    @Test fun aWhisperIsNotASilence() {
        chain.applySkipSilenceEnabled(true)
        // −34 dB: under Media3's own level, over ours
        assertEquals(5.0, played(sound(3.0, 650)), 0.01)
    }

    @Test fun raisedVoicesDoNotHideTheSilences() {
        chain.applySkipSilenceEnabled(true)
        voice.boost = VoiceBoost.STRONG
        val s = played(sound(3.0, 200))
        assertTrue("$s s left of 5", s in 2.3..3.1)
    }

    @Test fun theSpeedStillApplies() {
        chain.applyPlaybackParameters(PlaybackParameters(2f))
        voice.boost = VoiceBoost.NORMAL
        assertEquals(2.5, played(sound(3.0, 0)), 0.05)
    }

    private companion object {
        const val RATE = 48_000
    }
}
