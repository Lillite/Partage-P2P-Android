package fr.lillite.partage.core.cpu

import kotlinx.serialization.Serializable

/**
 * PF-I1: what the user chose in Réglages › Limite du processeur. The default never limits a cold
 * phone. The limit is always laid OVER the settings (PF-I6): nothing here is ever written into
 * them, so they stay at their maximum and come back by themselves.
 */
@Serializable
data class CpuLimitSettings(
    /** Off, automatic (the heat decides, default), always held at the target, or held at the target only while hot. */
    val mode: CpuLimitMode = CpuLimitMode.AUTO,
    /** Target share of the whole processor (all cores) for [CpuLimitMode.ALWAYS] and [CpuLimitMode.AUTO_CAPPED], 10 to 100 %. */
    val targetPercent: Int = 30,
) {
    val target: Int get() = targetPercent.coerceIn(MIN_TARGET, MAX_TARGET)

    companion object {
        const val MIN_TARGET = 10
        const val MAX_TARGET = 100
    }
}

@Serializable
enum class CpuLimitMode {
    /** Never limited, even hot (Android may still slow the app down by itself). */
    OFF,

    /** Default: nothing while the phone is cold; steps follow the heat Android reports. */
    AUTO,

    /** Always held near the chosen share of the processor, whatever the temperature. */
    ALWAYS,

    /** Held near the chosen share only while the phone is hot. */
    AUTO_CAPPED,
}

/**
 * PF-I5: the steps, from the gentlest to the strongest. Each step keeps the effects of the steps
 * below it. Transfers, engines, network, peers and sources are never stopped (PF-I7): the last
 * step only lowers the rates for a while.
 */
enum class CpuStep(val level: Int) {
    NONE(0),

    /** Screen, widgets and notification refreshed less often. */
    DISPLAY(1),

    /** Fewer searches at once. */
    SEARCHES(2),

    /** eMule and AICH hashing, and BitTorrent rechecks, wait. */
    HASHING(3),

    /** Fewer new connections per second (libtorrent and eMule). */
    CONNECTIONS(4),

    /** A temporary rate limit, removed as soon as the step goes down. */
    RATES(5),
    ;

    companion object {
        val MAX: CpuStep = RATES

        fun of(level: Int): CpuStep = entries[level.coerceIn(0, MAX.level)]
    }
}

/**
 * What a step changes, applied by the engines over their own settings (PF-I6). Factors are
 * multiplied with the user's values and never go below a working floor: nothing reaches zero.
 */
data class CpuOverlay(
    /** Multiplier of the screen and widget refresh period (1 = unchanged). */
    val refreshFactor: Int = 1,
    /** Share of the searches run at once (1.0 = unchanged). */
    val searchShare: Double = 1.0,
    /** Hashing and rechecks wait while true. */
    val hashingPaused: Boolean = false,
    /** Share of the new connections per second (1.0 = unchanged). */
    val connectShare: Double = 1.0,
    /** Share of the rates measured when the step began (1.0 = no limit added). */
    val rateShare: Double = 1.0,
) {
    val limited: Boolean get() = this != NONE

    companion object {
        val NONE = CpuOverlay()

        fun of(step: CpuStep): CpuOverlay {
            val l = step.level
            return CpuOverlay(
                refreshFactor = if (l >= CpuStep.DISPLAY.level) 3 else 1,
                searchShare = if (l >= CpuStep.SEARCHES.level) 0.5 else 1.0,
                hashingPaused = l >= CpuStep.HASHING.level,
                connectShare = if (l >= CpuStep.CONNECTIONS.level) 0.25 else 1.0,
                rateShare = if (l >= CpuStep.RATES.level) 0.6 else 1.0,
            )
        }
    }
}

/** At least one, whatever the share: a search, a connection, a byte still go through. */
fun scaled(value: Int, share: Double): Int = if (value <= 0 || share >= 1.0) value else maxOf(1, (value * share).toInt())

/** PF-I5: the temporary rate limit never goes under this, bytes/s: a transfer always moves. */
const val CPU_RATE_FLOOR = 64 * 1024L

/**
 * PF-I5: the strongest step's temporary rate cap of one network (bytes/s, 0 = none): a share of
 * that network's rate measured when the step began ([base]), never under [CPU_RATE_FLOOR]. No cap
 * while nothing was measured (nothing moved yet): the base is measured again at the next reading.
 */
fun cpuRateCap(base: Long, share: Double): Long =
    if (share >= 1.0 || base <= 0) 0 else maxOf(CPU_RATE_FLOOR, (base * share).toLong())

/** A user's [limit] (0 = none) under a [cap] (0 = none): never above either. */
fun underCap(limit: Long, cap: Long): Long = when {
    cap <= 0 -> limit
    limit <= 0 -> cap
    else -> minOf(limit, cap)
}
