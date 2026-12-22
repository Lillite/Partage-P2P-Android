package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.Serializable

// Lot 3b, rates (LD-8 to LD-18). libtorrent 2.1 has no public way to put a torrent in a peer
// class of its own, so priorities and shared limits are given as per-torrent limits, worked out
// again every few seconds from what each torrent uses (RateShare). Speeds in bytes per second,
// 0 = no limit.

/** LD-8: share of the bandwidth of one torrent against the others. */
@Serializable
enum class BandwidthPriority(val label: String, val weight: Int) {
    HIGH("Haute", 4),
    NORMAL("Normale", 2),
    LOW("Basse", 1),
}

/** LD-9, LD-10: a limit shared by every torrent of a category, a tag or a named group. */
@Serializable
data class RateGroup(
    val name: String,
    /** Torrents of this category (« Films » covers « Films/HD »), empty = not by category. */
    val category: String = "",
    /** Torrents with this tag, empty = not by tag. */
    val tag: String = "",
    /** Torrents put in this group by hand (LD-10). */
    val members: Set<String> = emptySet(),
    val downloadLimit: Int = 0,
    val uploadLimit: Int = 0,
) {
    fun contains(id: String, category: String, tags: Set<String>): Boolean =
        id in members ||
            (this.category.isNotBlank() && (category == this.category || category.startsWith(this.category + "/"))) ||
            (tag.isNotBlank() && tag in tags)
}

/** LD-8 to LD-10: per-torrent limits that make priorities and shared limits real. */
object RateShare {
    /** What one torrent wants: its weight and what it used during the last seconds. */
    data class Demand(val id: String, val weight: Int, val used: Long)

    /** Never less than this per active torrent (4 KiB/s): a torrent with a share must keep moving. */
    const val FLOOR = 4 * 1024L

    /**
     * Shares [limit] among [demands] by weight (water filling): a torrent that uses less than its
     * share gives the rest to the others; each one may grow by half again of what it used, so a
     * torrent that speeds up is not held at its old rate. 0 = no limit (every torrent unlimited).
     */
    fun share(limit: Long, demands: List<Demand>): Map<String, Long> {
        if (limit <= 0 || demands.isEmpty()) return demands.associate { it.id to 0L }
        val out = HashMap<String, Long>()
        var left = limit
        var open = demands.filter { it.weight > 0 }
        while (open.isNotEmpty()) {
            val weights = open.sumOf { it.weight }.toLong()
            val wants = open.associateWith { (it.used + it.used / 2).coerceAtLeast(FLOOR) }
            val satisfied = open.filter { wants.getValue(it) <= left * it.weight / weights }
            satisfied.forEach { out[it.id] = wants.getValue(it); left -= wants.getValue(it) }
            open = open - satisfied.toSet()
            // nobody else is under its share (or nothing is left): the rest get theirs, at least the floor
            if (satisfied.isEmpty() || left <= 0) {
                open.forEach { out[it.id] = if (left <= 0) FLOOR else (left * it.weight / weights).coerceAtLeast(FLOOR) }
                open = emptyList()
            }
        }
        // the torrents with nothing left to give get what is left, by weight: no bandwidth wasted
        val spare = limit - out.values.sum()
        if (spare > 0) {
            val w = demands.sumOf { it.weight }.coerceAtLeast(1)
            demands.forEach { d -> out[d.id] = (out[d.id] ?: 0L) + spare * d.weight / w }
        }
        return out
    }

    /**
     * The limit of each torrent from its own limit, its priority and its groups: the smallest
     * non-zero value wins (0 = no limit).
     */
    fun combine(vararg limits: Long): Long = limits.filter { it > 0 }.minOrNull() ?: 0L
}

/**
 * LD-12: the upload limit from latency is [AutoUpload] (OPT-3, on by default). Lot 3b adds its
 * ceiling, floor and tolerance as settings ([AutoUploadBounds]).
 */
@Serializable
data class AutoUploadBounds(
    /** Never below, KiB/s (16 = the value of OPT-3). */
    val floorKiB: Int = 16,
    /** Never above, KiB/s, 0 = no ceiling. */
    val ceilingKiB: Int = 0,
    /** Extra delay (ms) that means the uplink queue fills (150 = the value of OPT-3). */
    val highDeltaMs: Int = 150,
) {
    /** The limit to apply from the controller's [limit] (bytes/s, 0 = none). */
    fun bound(limit: Int): Int {
        val ceil = ceilingKiB.coerceAtLeast(0) * 1024
        return when {
            limit <= 0 -> ceil
            ceil > 0 -> limit.coerceAtMost(ceil)
            else -> limit
        }
    }
}

/** LD-13: limits proposed from a speed test (nothing is applied without the user's yes). */
object SpeedAdvice {
    data class Advice(val downloadLimit: Int, val uploadLimit: Int, val explanation: String)

    /**
     * From the measured rates (bytes/s): downloads keep their full speed (0), the upload keeps
     * 80 % of what was measured so that acknowledgements are not stuck behind it.
     */
    fun of(downMeasured: Long, upMeasured: Long): Advice {
        val up = (upMeasured * 8 / 10).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        val text = Texts.get("bt.btRates.receptionMesureeKio", downMeasured / 1024, upMeasured / 1024, up / 1024)
        return Advice(0, if (upMeasured <= 0) 0 else up, text)
    }

    /** Bytes per second of a transfer of [bytes] in [millis]. */
    fun rate(bytes: Long, millis: Long): Long = if (millis <= 0) 0 else bytes * 1000 / millis
}

/** LD-14, LD-15, LD-17, LD-18: what the network and the phone allow right now. */
@Serializable
data class NetworkLimits(
    /** LD-14: limits on mobile data, in bytes/s (0 = the general ones). */
    val mobileDownload: Int = 0,
    val mobileUpload: Int = 0,
    /** LD-15: sharing only on Wi-Fi, only on the charger. */
    val uploadOnlyOnWifi: Boolean = false,
    val uploadOnlyCharging: Boolean = false,
    /** LD-17: what roaming does. */
    val roaming: Roaming = Roaming.LIMIT,
    val roamingDownload: Int = 64 * 1024,
    val roamingUpload: Int = 16 * 1024,
    /** LD-18: during a call or while another app plays sound. */
    val duringCall: CallMode = CallMode.NOTHING,
    val callUpload: Int = 16 * 1024,
    val callDownload: Int = 128 * 1024,
    /** LD-18: sound played by another app (a video, music) counts as a call. */
    val duringMedia: Boolean = false,
) {
    enum class Roaming(private val labelKey: String) {
        NOTHING("bt.roaming.nothing.label"),
        LIMIT("bt.btAutomation.limitesReduites"),
        PAUSE("bt.btRates.toutPause"),
        ;

        val label: String get() = Texts.get(labelKey)
    }
    enum class CallMode(private val labelKey: String) {
        NOTHING("bt.callMode.nothing.label"),
        LIMIT("bt.btRates.debitsReduits"),
        PAUSE("bt.btRates.toutPause"),
        ;

        val label: String get() = Texts.get(labelKey)
    }

    /** The state of the phone that the decision depends on. */
    data class Now(
        val wifi: Boolean,
        val mobile: Boolean,
        val roaming: Boolean,
        val charging: Boolean,
        val inCall: Boolean,
        val quotaPaused: Boolean = false,
    )

    /** What to apply: limits (0 = none), the upload stopped, everything paused, and why. */
    data class Decision(val download: Int, val upload: Int, val noUpload: Boolean, val pause: Boolean, val reason: String)

    fun decide(now: Now, generalDown: Int, generalUp: Int): Decision {
        pauseOf(now)?.let { return Decision(0, 0, true, true, it) }
        var down = generalDown
        var up = generalUp
        val why = ArrayList<String>()
        for ((label, d, u) in reductions(now)) {
            if (d > 0) down = RateShare.combine(down.toLong(), d.toLong()).toInt()
            if (u > 0) up = RateShare.combine(up.toLong(), u.toLong()).toInt()
            if (d > 0 || u > 0) why += label
        }
        val noUp = (uploadOnlyOnWifi && !now.wifi) || (uploadOnlyCharging && !now.charging)
        if (noUp) why += if (uploadOnlyOnWifi && !now.wifi) Texts.get("bt.btRates.partageSeulement") else Texts.get("bt.btRates.partageSeulementChargeur")
        return Decision(down, up, noUp, false, why.joinToString(", "))
    }

    /** Why everything stops now, null = it does not. */
    private fun pauseOf(now: Now): String? = when {
        now.quotaPaused -> Texts.get("bt.btRates.quotaDonneesMobiles")
        now.mobile && now.roaming && roaming == Roaming.PAUSE -> Texts.get("bt.btRates.itinerance")
        now.inCall && duringCall == CallMode.PAUSE -> "Appel en cours"
        else -> null
    }

    /** The reduced limits that apply now: why, download, upload (0 = not reduced). */
    private fun reductions(now: Now): List<Triple<String, Int, Int>> = buildList {
        if (now.mobile && !now.wifi) add(Triple(Texts.get("bt.btRates.donneesMobiles"), mobileDownload, mobileUpload))
        if (now.mobile && now.roaming && roaming == Roaming.LIMIT) add(Triple(Texts.get("bt.btRates.itinerance"), roamingDownload, roamingUpload))
        if (now.inCall && duringCall == CallMode.LIMIT) add(Triple("Appel en cours", callDownload, callUpload))
    }
}

/** LD-16: monthly mobile data budget for BitTorrent. */
@Serializable
data class MobileQuota(
    /** Bytes per month, 0 = no quota. */
    val bytes: Long = 0,
    /** Day of the month the count starts again (1 to 28). */
    val startDay: Int = 1,
    /** Share (percent) at which a warning is shown. */
    val warnPercent: Int = 80,
) {
    /** Start (epoch day) of the period that holds [today] (epoch day). */
    fun periodStart(today: java.time.LocalDate): java.time.LocalDate {
        val d = startDay.coerceIn(1, 28)
        val thisMonth = today.withDayOfMonth(d)
        return if (today.dayOfMonth >= d) thisMonth else thisMonth.minusMonths(1)
    }

    enum class Level { OK, WARN, REACHED }

    fun level(used: Long): Level = when {
        bytes <= 0 -> Level.OK
        used >= bytes -> Level.REACHED
        used * 100 >= bytes * warnPercent.coerceIn(1, 100) -> Level.WARN
        else -> Level.OK
    }
}

/** LD-16: the count of one period, kept by the app. */
@Serializable
data class QuotaCount(val periodStart: String = "", val used: Long = 0, val warned: Boolean = false) {
    /** Adds [bytes] used on mobile data; a new period starts the count again. */
    fun add(quota: MobileQuota, today: java.time.LocalDate, bytes: Long): QuotaCount {
        val start = quota.periodStart(today).toString()
        val base = if (start == periodStart) this else QuotaCount(start, 0, false)
        return base.copy(used = base.used + bytes.coerceAtLeast(0))
    }
}
