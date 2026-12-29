package fr.lillite.partage.bittorrent

import java.io.File

/**
 * RS-92: how many torrents may be active at once (libtorrent's active_downloads, active_seeds and
 * active_limit) without hurting the phone. The default is the highest value that stays safe on the
 * phone that runs the app, from the cost of one active torrent measured by the bench
 * (MesuresActifsTest, banc lot14). The user may set any value up to [CEILING]; past the safe value
 * the settings screen and the diagnostic warn, nothing is refused (maintainer's choice, 16 Dec. 2026).
 */
object ActiveLimits {
    /** Highest value the settings accept: very high on purpose, the warning is the guard. */
    const val CEILING = 100_000

    /** Share of the phone's memory active torrents may take. */
    const val RAM_SHARE = 4

    /** Share of the process's descriptors they may hold (the rest: peers, files, eMule, the app). */
    const val FD_SHARE = 2

    /** Time the engine may spend each second reading every torrent, in microseconds. */
    const val LOOP_BUDGET_MICROS = 100_000.0

    /** RLIMIT_NOFILE of an Android app when /proc cannot be read. */
    const val FALLBACK_FDS = 32_768L

    /** Lowest default, whatever the phone: the BALANCED preset's value. */
    const val FLOOR = 13

    /** What one more active torrent costs. */
    data class Cost(val ramBytes: Long, val fds: Double, val loopMicros: Double)

    /** Which resource sets the safe value. */
    enum class Bound { MEMORY, DESCRIPTORS, LOOP, CEILING }

    /** A limit set past what this phone holds safely. */
    data class Warning(val key: String, val value: Int, val safe: Int, val bound: Bound)

    /**
     * Cost from the bench of lot 14 (MesuresActifsTest, GitHub runner, offline, queueing off, steps
     * 0 to 2 000 torrents, slope between the first and the last step), 22 Dec. 2026:
     * - memory 154 KiB a torrent, here 512 KiB: the bench's torrents have one piece and no peer,
     *   a real one carries its piece hashes (20 bytes a piece) and its peers' state;
     * - descriptors 0: a torrent opens no file nor socket of its own (files through libtorrent's
     *   file pool, connections under the session's limit), so the descriptors never set the value.
     *   The WebRTC offers waiting at WebTorrent trackers do hold a socket each, but patch 0018 bounds
     *   them for the whole process (1 024, an eighth of the descriptors at most): a fixed cost, well
     *   inside the half [FD_SHARE] leaves;
     * - reading every torrent once a second 34.7 µs a torrent on the runner; on Android
     *   (MesuresActifsEmulateurTest, emulator API 37 x86_64, 24 Dec. 2026, steps 0 to 1 000)
     *   118.1 µs a torrent, here 120 µs (15 KiB and 0.004 descriptor there, under the values kept).
     */
    val MEASURED = Cost(ramBytes = 512L * 1024, fds = 0.0, loopMicros = 120.0)

    /** The cost used before the Android bench (activeRev 1), to move once what it set ([withMeasuredActive]). */
    val MEASURED_REV1 = Cost(ramBytes = 512L * 1024, fds = 0.0, loopMicros = 70.0)

    /** activeRev of settings already moved to [MEASURED]. */
    const val ACTIVE_REV = 2

    /** Highest number of active torrents for a phone with [totalRam] bytes and [fdLimit] descriptors. */
    fun safe(totalRam: Long, fdLimit: Long, cost: Cost = MEASURED): Int = limits(totalRam, fdLimit, cost).minOf { it.second }

    /** The resource that sets [safe]. */
    fun bound(totalRam: Long, fdLimit: Long, cost: Cost = MEASURED): Bound = limits(totalRam, fdLimit, cost).minBy { it.second }.first

    private fun limits(totalRam: Long, fdLimit: Long, cost: Cost): List<Pair<Bound, Int>> {
        fun clamp(v: Double) = v.coerceIn(1.0, CEILING.toDouble()).toInt()
        return listOf(
            Bound.MEMORY to (if (totalRam <= 0) FLOOR else clamp(totalRam.toDouble() / RAM_SHARE / cost.ramBytes.coerceAtLeast(1))),
            Bound.DESCRIPTORS to (if (cost.fds <= 0) CEILING else clamp(fdLimit.coerceAtLeast(1).toDouble() / FD_SHARE / cost.fds)),
            Bound.LOOP to (if (cost.loopMicros <= 0) CEILING else clamp(LOOP_BUDGET_MICROS / cost.loopMicros)),
            Bound.CEILING to CEILING,
        )
    }

    /** The default for this phone: [safe], never below [FLOOR]. */
    fun default(totalRam: Long, fdLimit: Long, cost: Cost = MEASURED): Int = safe(totalRam, fdLimit, cost).coerceAtLeast(FLOOR)

    /**
     * Warnings for [s]: each of the three limits set past [safe]. Queueing off means every torrent
     * is active: [torrents] (the torrents in the session) is then the value compared.
     */
    fun check(s: BtSettings, totalRam: Long, fdLimit: Long, torrents: Int = 0, cost: Cost = MEASURED): List<Warning> {
        val safe = safe(totalRam, fdLimit, cost)
        val b = bound(totalRam, fdLimit, cost)
        if (!s.queueing) return if (torrents > safe) listOf(Warning("queueing", torrents, safe, b)) else emptyList()
        return listOf("activeLimit" to s.activeLimit, "activeDownloads" to s.activeDownloads, "activeSeeds" to s.activeSeeds)
            .filter { it.second > safe }.map { Warning(it.first, it.second, safe, b) }
    }

    /** The phone the app runs on, given once at start by the app; null in tests and tools (presets unchanged). */
    data class Phone(val totalRam: Long, val fdLimit: Long)

    @Volatile var phone: Phone? = null

    /** Profiles « à fond » whose active limits follow the phone; Batterie and Connexion faible stay low on purpose. */
    val RAISED: Set<BtProfile> = setOf(BtProfile.MAX_SPEED, BtProfile.MOBILE_DATA, BtProfile.BALANCED)

    /** [s] (a preset) with its three active limits raised to [default] for [phone]; unchanged without a phone. */
    fun raised(s: BtSettings, on: Phone? = phone, cost: Cost = MEASURED): BtSettings {
        if (on == null || s.profile !in RAISED) return s
        val d = default(on.totalRam, on.fdLimit, cost)
        return s.copy(activeLimit = maxOf(s.activeLimit, d), activeDownloads = maxOf(s.activeDownloads, d), activeSeeds = maxOf(s.activeSeeds, d))
    }

    /** Descriptors this process may open (soft RLIMIT_NOFILE), from /proc/self/limits. */
    fun fdLimit(): Long = runCatching {
        File("/proc/self/limits").readLines().first { it.startsWith("Max open files") }
            .split(Regex("\\s{2,}")).getOrNull(1)?.trim()?.toLongOrNull()
    }.getOrNull() ?: FALLBACK_FDS

    /** Descriptors open now (entries of /proc/self/fd), -1 when it cannot be read. */
    fun openDescriptors(): Int = File("/proc/self/fd").list()?.size ?: -1

    /** Resident memory of this process (VmRSS) in KiB, -1 when it cannot be read. */
    fun processRssKiB(): Long = runCatching {
        File("/proc/self/status").readLines().first { it.startsWith("VmRSS:") }.filter(Char::isDigit).toLong()
    }.getOrDefault(-1L)
}

/**
 * Saved settings moved once to this phone's safe value: only the limits still at the value their
 * profile shipped with move; a value the user set stays. activeRev 0: the fixed values from before
 * RS-92; activeRev 1: the values from [ActiveLimits.MEASURED_REV1], before the Android bench.
 */
fun BtSettings.withMeasuredActive(): BtSettings {
    if (activeRev >= ActiveLimits.ACTIVE_REV) return this
    val old = if (activeRev == 0) BtSettings.presetBeforeRs92(profile)
    else ActiveLimits.raised(BtSettings.presetBeforeRs92(profile), cost = ActiveLimits.MEASURED_REV1)
    val now = BtSettings.preset(profile)

    // Rev 0 only ever raises; rev 1 also lowers a value the old cost set too high for this phone
    fun m(cur: Int, was: Int, new: Int) = if (cur != was) cur else if (activeRev == 0) maxOf(cur, new) else new
    return copy(
        activeLimit = m(activeLimit, old.activeLimit, now.activeLimit),
        activeDownloads = m(activeDownloads, old.activeDownloads, now.activeDownloads),
        activeSeeds = m(activeSeeds, old.activeSeeds, now.activeSeeds),
        activeRev = ActiveLimits.ACTIVE_REV,
    )
}
