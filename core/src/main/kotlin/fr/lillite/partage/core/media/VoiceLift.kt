package fr.lillite.partage.core.media

import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** LG-35: how much the voices are raised. */
@Serializable
enum class VoiceBoost { OFF, NORMAL, STRONG }

/**
 * LG-35: voices easier to hear, on 16-bit PCM. The voice is raised where films put it: the centre
 * channel when there is one, else the speech band of what left and right share. Then the gap between
 * whispers and explosions narrows (a compressor with a fixed gain), and a limiter keeps every sample
 * under full scale. Switched off, the samples pass untouched, bit for bit; a change fades in 50 ms.
 */
class VoiceLift(private val sampleRate: Int, private val channels: Int) {
    private class Level(voiceDb: Double, val ratio: Double, makeupDb: Double) {
        val voice = db(voiceDb).toFloat()
        val makeup = db(makeupDb).toFloat()
    }

    private val low = Biquad.highPass(sampleRate, BAND_LOW_HZ)
    private val high = Biquad.lowPass(sampleRate, BAND_HIGH_HZ)
    private val attack = smoothing(ATTACK_S)
    private val release = smoothing(RELEASE_S)
    private val limitRelease = smoothing(LIMIT_RELEASE_S)
    private val fadeStep = 1f / (FADE_S * sampleRate).toFloat().coerceAtLeast(1f)

    private var level: Level? = null
    private var mix = 0f
    private var power = 0.0
    private var limiter = 1f
    private val frame = FloatArray(channels)
    private val before = FloatArray(channels)

    /** Where the voice is alone: FC in 3.0, 5.0, 5.1, 6.1 and 7.1; quad and stereo have no centre. */
    private val centre = if (channels == 3 || channels >= 5) 2 else -1

    /** Forgets the sound heard so far (a seek, another file). */
    fun reset() {
        low.reset()
        high.reset()
        power = 0.0
        limiter = 1f
        mix = if (level == null) 0f else 1f
    }

    /** Reads the whole frames of [input] into [output], raised as [boost] says. */
    fun process(input: ByteBuffer, output: ByteBuffer, boost: VoiceBoost) {
        val wanted = LEVELS[boost]
        if (wanted == null && mix == 0f) {
            level = null
            output.put(input)
            return
        }
        // going off, the last level fades out; it is only forgotten once silent
        if (wanted != null) level = wanted
        val target = if (wanted == null) 0f else 1f
        val l = level ?: return
        while (input.remaining() >= channels * 2) {
            for (c in 0 until channels) frame[c] = input.getShort() / FULL
            val gain = raise(l)
            mix = if (mix < target) minOf(target, mix + fadeStep) else maxOf(target, mix - fadeStep)
            for (c in 0 until channels) {
                val dry = before[c]
                val wet = (frame[c] * gain).coerceIn(-CEILING, CEILING)
                output.putShort(((dry + (wet - dry) * mix) * FULL).roundToInt().coerceIn(-32768, 32767).toShort())
            }
        }
        if (mix == 0f) {
            level = null
            reset()
        }
    }

    /** Raises the voice inside [frame] and returns the gain the whole frame then takes. */
    private fun raise(l: Level): Float {
        frame.copyInto(before)
        if (centre >= 0) {
            frame[centre] *= l.voice
        } else {
            val mid = if (channels == 1) frame[0] else (frame[0] + frame[1]) / 2
            val add = high.next(low.next(mid)) * (l.voice - 1)
            frame[0] += add
            if (channels > 1) frame[1] += add
        }
        var peak = 0f
        for (v in frame) peak = maxOf(peak, abs(v))
        val p = (peak * peak).toDouble()
        power += (p - power) * (if (p > power) attack else release)
        val over = 10 * log10(power + TINY) - THRESHOLD_DB
        val squeeze = if (over > 0) db(-over * (1 - 1 / l.ratio)).toFloat() else 1f
        val gain = squeeze * l.makeup
        // down at once so nothing clips, back slowly so it is not heard
        val room = if (peak * gain > CEILING) CEILING / (peak * gain) else 1f
        limiter = if (room < limiter) room else limiter + (minOf(1f, room) - limiter) * limitRelease.toFloat()
        return gain * limiter
    }

    private fun smoothing(seconds: Double) = 1 - exp(-1.0 / (seconds * sampleRate))

    private class Biquad(private val b0: Float, private val b1: Float, private val b2: Float, private val a1: Float, private val a2: Float) {
        private var z1 = 0f
        private var z2 = 0f

        fun next(x: Float): Float {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        fun reset() {
            z1 = 0f
            z2 = 0f
        }

        companion object {
            fun lowPass(rate: Int, hz: Double) = of(rate, hz) { c -> Triple((1 - c) / 2, 1 - c, (1 - c) / 2) }

            fun highPass(rate: Int, hz: Double) = of(rate, hz) { c -> Triple((1 + c) / 2, -(1 + c), (1 + c) / 2) }

            private fun of(rate: Int, hz: Double, b: (Double) -> Triple<Double, Double, Double>): Biquad {
                // a very low rate (telephone sound) has no room for the band's top
                val w = 2 * PI * minOf(hz, rate * 0.45) / rate
                val alpha = sin(w) / sqrt(2.0)
                val c = cos(w)
                val (b0, b1, b2) = b(c)
                val a0 = 1 + alpha
                return Biquad((b0 / a0).toFloat(), (b1 / a0).toFloat(), (b2 / a0).toFloat(), (-2 * c / a0).toFloat(), ((1 - alpha) / a0).toFloat())
            }
        }
    }

    private companion object {
        const val FULL = 32768f
        const val CEILING = 0.97f
        const val BAND_LOW_HZ = 200.0
        const val BAND_HIGH_HZ = 4_500.0
        const val THRESHOLD_DB = -24.0
        const val ATTACK_S = 0.005
        const val RELEASE_S = 0.2
        const val LIMIT_RELEASE_S = 0.05
        const val FADE_S = 0.05
        const val TINY = 1e-12

        fun db(d: Double) = 10.0.pow(d / 20)

        val LEVELS = mapOf(
            VoiceBoost.NORMAL to Level(voiceDb = 5.0, ratio = 2.5, makeupDb = 5.0),
            VoiceBoost.STRONG to Level(voiceDb = 8.0, ratio = 4.0, makeupDb = 10.0),
        )
    }
}
