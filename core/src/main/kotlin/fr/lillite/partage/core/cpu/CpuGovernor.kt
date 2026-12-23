package fr.lillite.partage.core.cpu

/**
 * PF-I2: the heat Android reports, as read by the app. [status] is PowerManager's thermal status
 * (0 none … 6 shutdown, Android 10 and later), [headroom] its thermal headroom (1.0 = Android starts
 * slowing the phone down, Android 11 and later), [batteryCelsius] the battery's temperature (the
 * only measure on Android 9). Any of them may be missing.
 */
data class Heat(val status: Int? = null, val headroom: Float? = null, val batteryCelsius: Float? = null) {
    /**
     * The step the heat alone asks for: none while the phone is cold. [previous]: the step the heat
     * asked for at the last reading; a headroom or a temperature hovering on a threshold keeps it
     * (PF-I4: it goes down only [HEADROOM_MARGIN] or [BATTERY_MARGIN] under). Android's thermal
     * status has its own hysteresis.
     */
    fun step(previous: CpuStep = CpuStep.NONE): CpuStep =
        CpuStep.of(maxOf(byStatus(), byHeadroom(previous.level), byBattery(previous.level)))

    private fun byStatus(): Int = when (status) {
        null, STATUS_NONE -> 0
        STATUS_LIGHT -> 1
        STATUS_MODERATE -> 2
        STATUS_SEVERE -> 3
        STATUS_CRITICAL -> 4
        else -> 5 // emergency, shutdown
    }

    /** Headroom 1.0 = Android starts slowing the phone down: the step rises just before. */
    private fun byHeadroom(previous: Int): Int {
        val h = headroom?.takeIf { !it.isNaN() } ?: return 0
        return HEADROOM_STEPS.withIndex().indexOfLast { (i, th) -> h >= th || (previous > i && h >= th - HEADROOM_MARGIN) } + 1
    }

    /** Android 9, or a phone that gives no headroom: the battery's temperature. */
    private fun byBattery(previous: Int): Int {
        val t = batteryCelsius ?: return 0
        if (headroom != null && !headroom.isNaN()) return 0
        return BATTERY_STEPS.withIndex().indexOfLast { (i, th) -> t >= th || (previous > i && t >= th - BATTERY_MARGIN) } + 1
    }

    val hot: Boolean get() = step() != CpuStep.NONE

    companion object {
        const val STATUS_NONE = 0
        const val STATUS_LIGHT = 1
        const val STATUS_MODERATE = 2
        const val STATUS_SEVERE = 3
        const val STATUS_CRITICAL = 4

        /** Headroom from which steps 1, 2 and 3 apply. */
        private val HEADROOM_STEPS = floatArrayOf(0.85f, 0.95f, 1.0f)

        /** Battery temperature (°C) from which steps 1 to 4 apply (Android 9, or no headroom). */
        private val BATTERY_STEPS = floatArrayOf(40f, 42f, 45f, 48f)

        /** A step reached by the headroom or the battery goes back down only this far under its threshold. */
        const val HEADROOM_MARGIN = 0.05f
        const val BATTERY_MARGIN = 1f
    }
}

/**
 * PF-I3: the app's real processor load, from /proc/self/stat (user + system time of every thread),
 * as a share of the whole processor (all cores): 100 % = every core busy with the app.
 */
class CpuLoad(private val ticksPerSecond: Long = 100, private val cores: Int = Runtime.getRuntime().availableProcessors()) {
    private var lastTicks = -1L
    private var lastNanos = 0L

    /** One sample: [statLine] is the text of /proc/self/stat, [nanos] a monotonic clock. Null on the first sample. */
    fun sample(statLine: String, nanos: Long): Double? {
        val ticks = cpuTicks(statLine) ?: return null
        val before = lastTicks
        val beforeNanos = lastNanos
        lastTicks = ticks
        lastNanos = nanos
        if (before < 0 || nanos <= beforeNanos) return null
        val seconds = (nanos - beforeNanos) / 1e9
        val used = (ticks - before).coerceAtLeast(0) / ticksPerSecond.toDouble()
        return (used / (seconds * cores.coerceAtLeast(1)) * 100).coerceIn(0.0, 100.0)
    }

    companion object {
        /**
         * utime + stime (fields 14 and 15) of a /proc/<pid>/stat line. The process name (field 2)
         * is in parentheses and may hold spaces or parentheses: fields are counted after the last ')'.
         */
        fun cpuTicks(statLine: String): Long? {
            val end = statLine.lastIndexOf(')')
            if (end < 0) return null
            val f = statLine.substring(end + 1).trim().split(' ').filter { it.isNotEmpty() }
            // f[0] is field 3 (state): utime is field 14, so f[11]; stime f[12]
            val u = f.getOrNull(11)?.toLongOrNull() ?: return null
            val s = f.getOrNull(12)?.toLongOrNull() ?: return null
            return u + s
        }
    }
}

/**
 * PF-I4: moves one step up or down according to the gap between the load and the target, with a
 * dead band (no change between [LOW] and [HIGH] of the target) and a pause after each move (at most
 * one move every [holdSamples] readings), so the step never swings back and forth.
 */
class CpuRegulator(private val holdSamples: Int = 2) {
    var step: CpuStep = CpuStep.NONE
        private set
    private var sinceMove = Int.MAX_VALUE / 2

    fun reset() {
        step = CpuStep.NONE
        sinceMove = Int.MAX_VALUE / 2
    }

    fun next(load: Double, target: Int): CpuStep {
        sinceMove++
        if (sinceMove < holdSamples) return step
        val t = target.toDouble()
        val moved = when {
            load > t * HIGH && step != CpuStep.MAX -> CpuStep.of(step.level + 1)
            load < t * LOW && step != CpuStep.NONE -> CpuStep.of(step.level - 1)
            else -> step
        }
        if (moved != step) {
            step = moved
            sinceMove = 0
        }
        return step
    }

    companion object {
        const val HIGH = 1.1
        const val LOW = 0.7
    }
}

/** What the governor decided, for the screens, the notification and the diagnostic (PF-I8, PF-I9). */
data class CpuState(
    val mode: CpuLimitMode = CpuLimitMode.AUTO,
    val step: CpuStep = CpuStep.NONE,
    val heat: Heat = Heat(),
    /** Last measured load of the app, % of the whole processor (null before the second sample). */
    val load: Double? = null,
    /** Why it is limited: the heat, or the chosen share. */
    val becauseHot: Boolean = false,
    /** Time spent limited since the app started, ms. */
    val limitedMs: Long = 0,
) {
    val overlay: CpuOverlay get() = CpuOverlay.of(step)
    val limited: Boolean get() = step != CpuStep.NONE
}

/**
 * PF-I1 to PF-I4 together: one call per sample (every few seconds) gives the step to apply. Pure
 * logic, clock and readings passed in, so the JVM tests drive it.
 */
class CpuGovernor {
    private val regulator = CpuRegulator()
    private var state = CpuState()
    private var heatStep = CpuStep.NONE
    private var lastNanos: Long? = null

    val current: CpuState get() = state

    private fun regulated(load: Double?, target: Int): CpuStep = load?.let { regulator.next(it, target) } ?: regulator.step

    private fun stepFor(settings: CpuLimitSettings, heatStep: CpuStep, load: Double?): CpuStep = when (settings.mode) {
        CpuLimitMode.OFF, CpuLimitMode.AUTO -> {
            regulator.reset()
            if (settings.mode == CpuLimitMode.AUTO) heatStep else CpuStep.NONE
        }

        CpuLimitMode.ALWAYS -> regulated(load, settings.target)

        CpuLimitMode.AUTO_CAPPED -> if (heatStep == CpuStep.NONE) {
            regulator.reset()
            CpuStep.NONE
        } else {
            regulated(load, settings.target)
        }
    }

    fun next(settings: CpuLimitSettings, heat: Heat, load: Double?, nanos: Long): CpuState {
        heatStep = heat.step(heatStep)
        val step = stepFor(settings, heatStep, load)
        val since = lastNanos
        val add = if (since != null && state.limited) (nanos - since).coerceAtLeast(0) / 1_000_000 else 0
        lastNanos = nanos
        state = CpuState(
            mode = settings.mode,
            step = step,
            heat = heat,
            load = load,
            becauseHot = step != CpuStep.NONE && settings.mode != CpuLimitMode.ALWAYS,
            limitedMs = state.limitedMs + add,
        )
        return state
    }
}
