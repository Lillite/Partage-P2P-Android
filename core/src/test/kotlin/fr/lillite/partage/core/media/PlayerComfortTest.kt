package fr.lillite.partage.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** LG-26 to LG-37: the rules of the picture under the finger, of the next file and of the voices. */
class PlayerComfortTest {
    private val hour = 3_600_000L

    // ---- LG-26 to LG-29 ----

    @Test fun aSwipeStaysPreciseAndALongBarSnaps() {
        assertEquals(1_200L, Scrub.tolerance(Scrub.swipeSpan(2 * hour)))
        assertEquals(60L, Scrub.tolerance(Scrub.swipeSpan(6_000)))
        assertEquals(15_000L, Scrub.tolerance(2 * hour))
    }

    @Test fun theFileNeverEndsUnderTheFinger() {
        assertEquals(hour - 500, Scrub.shown(hour, hour))
        assertEquals(0L, Scrub.shown(-5, hour))
        assertEquals(0L, Scrub.shown(100, 200))
    }

    @Test fun aMoveShorterThanAFrameAsksForNothing() {
        assertTrue(Scrub.moved(null, 0))
        assertFalse(Scrub.moved(1_000, 1_030))
        assertTrue(Scrub.moved(1_000, 960))
    }

    @Test fun onlyThePartsAlreadyThereAreShown() {
        fun ready(slices: BooleanArray, share: Int, size: Long = 6_400 * MIB, stream: Boolean = true) =
            Scrub.ready(stream, slices, hour * share / 100, hour, size)
        // 100 slices of 64 MiB: the stream's 32 MiB ahead hold in the next one
        val half = BooleanArray(100) { it < 50 }
        assertTrue(ready(half, 25))
        assertTrue(ready(half, 48))
        assertFalse("the stream would ask for what follows", ready(half, 49))
        assertFalse(ready(half, 50))
        assertFalse("the key picture may be before", ready(BooleanArray(100) { it != 34 }, 35))
        // slices of 16 MiB: two more ahead
        assertFalse(ready(half, 47, size = 1_600 * MIB))
        assertTrue(ready(half, 46, size = 1_600 * MIB))
        assertTrue("the end", ready(BooleanArray(100) { it > 90 }, 100))
        // not read yet: nothing is asked of the network
        assertFalse(ready(BooleanArray(0), 0))
        assertTrue("a finished file", ready(BooleanArray(0), 0, stream = false))
    }

    // ---- LG-31 to LG-33 ----

    @Test fun theNextFileWaitsForMemory() {
        assertFalse(NextUp.roomy(39 * MIB, on = false))
        assertTrue(NextUp.roomy(40 * MIB, on = false))
        assertTrue("kept", NextUp.roomy(28 * MIB, on = true))
        assertFalse("given back", NextUp.roomy(27 * MIB, on = true))
        assertEquals(16 * MIB, NextUp.share(64 * MIB))
        assertEquals(7 * MIB, NextUp.share(28 * MIB))
    }

    @Test fun theNextFileWaitsForTheCurrentOne() {
        // 100 slices of 36 s
        assertTrue("all there", NextUp.spare(BooleanArray(100) { true }, 0, hour))
        assertTrue("the rest is there", NextUp.spare(BooleanArray(100) { it >= 50 }, hour / 2, hour))
        assertTrue("6 min ahead", NextUp.spare(BooleanArray(100) { it < 10 }, 0, hour))
        assertFalse("under 5 min ahead", NextUp.spare(BooleanArray(100) { it < 10 }, 90_000, hour))
        assertFalse("a hole just ahead", NextUp.spare(BooleanArray(100) { it != 3 }, 0, hour))
        assertFalse("not known", NextUp.spare(BooleanArray(0), 0, hour))
    }

    @Test fun theNextFileAsksForItsStartItsEndAndWhereItResumes() {
        // a file of 1000 MiB beginning 10 MiB into a torrent of 4 MiB pieces
        val p = NextUp.pieces(10 * MIB, 1_000 * MIB, (4 * MIB).toInt())
        assertEquals(listOf(2, 3, 4, 252), p)
        assertEquals(listOf(127, 128, 129), NextUp.pieces(10 * MIB, 1_000 * MIB, (4 * MIB).toInt(), 0.5) - p.toSet())
        assertEquals("a small file, each piece once", listOf(0), NextUp.pieces(0, 1_000, 16_384, 0.5))
        assertEquals(emptyList<Int>(), NextUp.pieces(0, 0, 16_384))
    }

    @Test fun theNextFileIsLoadedOnlyWhenNothingIsLeftToAsk() {
        // 48 MiB from the start and the last 2, in pieces of 4 MiB
        assertEquals((0..11) + 249, NextUp.toLoad(0, 1_000 * MIB, (4 * MIB).toInt()))
        assertEquals(listOf(0, 1), NextUp.toLoad(0, 5 * MIB, (4 * MIB).toInt()))
    }

    // ---- LG-35 ----

    /** [seconds] of 48 kHz sound, each channel from [wave] (channel, time in seconds) between -1 and 1. */
    private fun sound(channels: Int, seconds: Double, wave: (Int, Double) -> Double): ByteBuffer {
        val n = (RATE * seconds).toInt()
        val b = ByteBuffer.allocate(n * channels * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until n) for (c in 0 until channels) b.putShort((wave(c, i.toDouble() / RATE) * 32767).toInt().toShort())
        b.flip()
        return b
    }

    private fun lifted(input: ByteBuffer, channels: Int, boost: VoiceBoost, lift: VoiceLift = VoiceLift(RATE, channels)): ByteBuffer {
        val out = ByteBuffer.allocate(input.remaining()).order(ByteOrder.nativeOrder())
        lift.process(input.duplicate().order(ByteOrder.nativeOrder()), out, boost)
        out.flip()
        return out
    }

    /** Level of channel [c] in dB over the second half, once the fade and the compressor have settled. */
    private fun level(b: ByteBuffer, channels: Int, c: Int): Double {
        val s = b.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
        val frames = s.remaining() / channels
        var sum = 0.0
        for (i in frames / 2 until frames) (s[i * channels + c] / 32768.0).let { sum += it * it }
        return 20 * log10(sqrt(sum / (frames - frames / 2)) + 1e-9)
    }

    private fun tone(hz: Double, db: Double, t: Double) = Math.pow(10.0, db / 20) * sin(2 * PI * hz * t)

    @Test fun switchedOffTheSoundIsUntouched() {
        val s = sound(2, 0.1) { c, t -> tone(300.0 + c, -1.0, t) }
        assertArrayEquals(s.array(), lifted(s, 2, VoiceBoost.OFF).array())
    }

    @Test fun switchedOffAgainTheSoundIsUntouchedOnceFaded() {
        val lift = VoiceLift(RATE, 2)
        val s = sound(2, 0.2) { _, t -> tone(1_000.0, -10.0, t) }
        lifted(s, 2, VoiceBoost.STRONG, lift)
        lifted(s, 2, VoiceBoost.OFF, lift)
        assertArrayEquals(s.array(), lifted(s, 2, VoiceBoost.OFF, lift).array())
    }

    @Test fun theCentreChannelRisesOverTheOthers() {
        val s = sound(6) { _, t -> tone(1_000.0, -40.0, t) }
        for ((boost, more) in listOf(VoiceBoost.NORMAL to 5.0, VoiceBoost.STRONG to 8.0)) {
            val out = lifted(s, 6, boost)
            assertEquals("$boost", more, level(out, 6, 2) - level(out, 6, 0), 0.5)
            assertTrue("the whole is louder", level(out, 6, 0) > level(s, 6, 0) + 3)
        }
    }

    @Test fun inStereoTheSharedSpeechBandRisesOverBassAndSides() {
        val voice = sound(2) { _, t -> tone(1_000.0, -40.0, t) }
        val bass = sound(2) { _, t -> tone(40.0, -40.0, t) }
        val sides = sound(2) { c, t -> tone(1_000.0, -40.0, t) * if (c == 0) 1 else -1 }
        fun gain(s: ByteBuffer) = level(lifted(s, 2, VoiceBoost.STRONG), 2, 0) - level(s, 2, 0)
        assertTrue("voice ${gain(voice)}, bass ${gain(bass)}", gain(voice) > gain(bass) + 5)
        assertTrue("voice ${gain(voice)}, sides ${gain(sides)}", gain(voice) > gain(sides) + 5)
    }

    @Test fun whispersAndExplosionsComeCloser() {
        fun out(db: Double) = level(lifted(sound(2) { _, t -> tone(1_000.0, db, t) }, 2, VoiceBoost.NORMAL), 2, 0)
        val gap = out(-3.0) - out(-40.0)
        assertTrue("37 dB before, $gap after", gap < 28)
    }

    @Test fun nothingClipsWhateverTheSound() {
        for (channels in listOf(1, 2, 4, 6, 8)) {
            // silence, then full scale at once: the worst case for a compressor
            val s = sound(channels, 0.4) { _, t -> if (t < 0.2) 0.0 else tone(700.0, 0.0, t) }
            val b = lifted(s, channels, VoiceBoost.STRONG).asShortBuffer()
            var peak = 0
            while (b.hasRemaining()) peak = maxOf(peak, abs(b.get().toInt()))
            assertTrue("$channels channels: $peak", peak <= 31_800)
        }
    }

    private fun sound(channels: Int, wave: (Int, Double) -> Double) = sound(channels, 1.0, wave)

    // ---- LG-30, LG-34 to LG-36 ----

    @Test fun theSoundIsLeftAloneByDefaultAndTheRestIsOn() {
        val s = PlayerSettings()
        assertEquals(VoiceBoost.OFF, s.voiceBoost)
        assertFalse(s.skipSilence)
        assertTrue(s.scrubPicture && s.prepareNext)
    }

    private companion object {
        const val RATE = 48_000
        const val MIB = 1024L * 1024
    }
}
