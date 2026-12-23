package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts
import java.time.LocalDateTime

/**
 * eMule's cross limits (ED-74): with a small upload limit, the download is capped to a
 * multiple of it, so that nobody takes without giving. eMule's rule, kept as is:
 * upload under 4 KiB/s → download at most 3 times the upload (1:3);
 * under 10 KiB/s → at most 4 times (1:4); from 10 KiB/s on, no cap.
 */
object CrossLimit {
    /** Download cap in bytes/s for an upload limit in bytes/s; 0 = no cap. */
    fun downCap(upLimit: Long): Long = when {
        upLimit <= 0 -> 0 // unlimited upload: nothing to cap
        upLimit < 4 * 1024 -> upLimit * 3
        upLimit < 10 * 1024 -> upLimit * 4
        else -> 0
    }

    /** "1:3", "1:4" or null, for the screens. */
    fun ratio(upLimit: Long): String? = when {
        upLimit <= 0 -> null
        upLimit < 4 * 1024 -> "1:3"
        upLimit < 10 * 1024 -> "1:4"
        else -> null
    }
}

/**
 * One line of the scheduler (ED-75): from [startMinute] to [endMinute] (minutes since
 * midnight; an end before the start runs past midnight) on the [days] (bit 0 = Monday),
 * the non-null values replace the usual ones. Rates are in KiB/s, 0 = unlimited.
 */
data class ScheduleRule(
    val name: String = "",
    val enabled: Boolean = true,
    val days: Int = 0x7F,
    val startMinute: Int = 0,
    val endMinute: Int = 0,
    val upKiB: Int? = null,
    val downKiB: Int? = null,
    val slots: Int? = null,
    val connections: Int? = null,
    /** Stops eMule's downloads and uploads for the whole range (the night, the office…). */
    val pause: Boolean = false,
    /** One-time event (ScarAngel): only on this date (the days are then ignored); null = every week. */
    val date: java.time.LocalDate? = null,
) {
    fun matches(t: LocalDateTime): Boolean {
        if (!enabled) return false
        val m = t.hour * 60 + t.minute
        if (date != null) {
            return when {
                startMinute == endMinute -> t.toLocalDate() == date
                startMinute < endMinute -> t.toLocalDate() == date && m >= startMinute && m < endMinute
                else -> (t.toLocalDate() == date && m >= startMinute) || (t.toLocalDate() == date.plusDays(1) && m < endMinute)
            }
        }
        val day = t.dayOfWeek.value - 1 // Monday = 0
        val prev = (day + 6) % 7
        fun on(d: Int) = days and (1 shl d) != 0
        return when {
            startMinute == endMinute -> on(day) // the whole day
            startMinute < endMinute -> on(day) && m >= startMinute && m < endMinute
            // Past midnight: the evening part belongs to today, the morning to yesterday's rule.
            else -> (on(day) && m >= startMinute) || (on(prev) && m < endMinute)
        }
    }

    fun describe(): String {
        fun hm(v: Int) = "%02d:%02d".format(v / 60 % 24, v % 60)
        val names = listOf("lun", "mar", "mer", "jeu", "ven", "sam", "dim")
        val d = if (date != null) Texts.get("ed2k.rateControl.text") + date.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")) else when (days and 0x7F) {
            0x7F -> Texts.get("ed2k.rateControl.tousJours")
            0x1F -> "en semaine"
            0x60 -> Texts.get("ed2k.rateControl.weekEnd")
            else -> names.filterIndexed { i, _ -> days and (1 shl i) != 0 }.joinToString(", ")
        }
        val range = if (startMinute == endMinute) Texts.get("ed2k.rateControl.touteJournee") else Texts.get("ed2k.rateControl.text2", hm(startMinute), hm(endMinute))
        val what = buildList {
            if (pause) add("eMule en pause")
            upKiB?.let { add(if (it == 0) Texts.get("ed2k.rateControl.envoiIllimite") else Texts.get("ed2k.rateControl.envoiKio", it)) }
            downKiB?.let { add(if (it == 0) Texts.get("ed2k.rateControl.receptionIllimitee") else Texts.get("ed2k.rateControl.receptionKio", it)) }
            slots?.let { add("$it slots") }
            connections?.let { add("$it connexions") }
        }.ifEmpty { listOf("rien ne change") }
        return "$d, $range : ${what.joinToString(", ")}"
    }
}

object Schedule {
    /** The rule in force at [t]: the last matching one wins, as in eMule's list. */
    fun active(rules: List<ScheduleRule>, t: LocalDateTime = LocalDateTime.now()): ScheduleRule? =
        rules.lastOrNull { it.matches(t) }

    /** Rules as text lines, one per rule (saved with the settings). */
    fun encode(r: ScheduleRule): String = listOf(
        r.name.replace('|', '/'), if (r.enabled) "1" else "0", r.days, r.startMinute, r.endMinute,
        r.upKiB ?: "", r.downKiB ?: "", r.slots ?: "", r.connections ?: "", if (r.pause) "1" else "0", r.date?.toString() ?: "",
    ).joinToString("|")

    fun decode(line: String): ScheduleRule? {
        val f = line.split('|')
        if (f.size < 10) return null
        return runCatching {
            ScheduleRule(
                name = f[0], enabled = f[1] == "1", days = f[2].toInt(), startMinute = f[3].toInt(), endMinute = f[4].toInt(),
                upKiB = f[5].toIntOrNull(), downKiB = f[6].toIntOrNull(), slots = f[7].toIntOrNull(),
                connections = f[8].toIntOrNull(), pause = f[9] == "1",
                date = f.getOrNull(10)?.takeIf { it.isNotBlank() }?.let { java.time.LocalDate.parse(it) },
            )
        }.getOrNull()
    }
}

/** How the upload limit follows the line (ED-73). */
enum class SpeedSenseMode(private val labelKey: String) {
    OFF("ed2k.rateControl.nonLimiteChoisie"),
    LATENCY("ed2k.rateControl.selonLatenceUss"),
    DEVICE("ed2k.rateControl.selonToutTelephone"),
    ;

    val label: String get() = Texts.get(labelKey)
}

/** Settings of the rate control, read every few seconds. */
data class RateConfig(
    /** User's download limit for the current network, bytes/s; 0 = none. */
    val downLimit: Long = 0,
    val crossLimits: Boolean = true,
    val schedule: List<ScheduleRule> = emptyList(),
    val speedSense: SpeedSenseMode = SpeedSenseMode.OFF,
    /** Extra latency allowed over the quietest one seen, in ms (USS). */
    val pingTolerance: Int = 80,
    /** Floor of the adaptive upload, bytes/s: eMule's credit system needs some upload. */
    val minUpload: Long = 3 * 1024,
    /** Ceiling when the user set no upload limit (USS / NAFC still need one). */
    val maxUpload: Long = 2 * 1024 * 1024,
    /**
     * Enforce Ratio (ScarAngel, StulleMule; off by default): the download is held to this many
     * times what we really send (0 = off). Fair, but never imposed: the user's choice only.
     */
    val enforceRatio: Int = 0,
    /**
     * PF-I5: the processor limit's temporary caps, bytes/s (0 = none), laid over everything else,
     * schedules and alternative rates included. Never written in the user's settings.
     */
    val cpuDownCap: Long = 0,
    val cpuUpCap: Long = 0,
)

/** What the rates are now and why, for the screens. */
data class RateStatus(
    val upLimit: Long = 0,
    val downLimit: Long = 0,
    val crossRatio: String? = null,
    val rule: String? = null,
    val paused: Boolean = false,
    val senseLimit: Long = 0,
    val latencyMs: Long? = null,
    val baselineMs: Long? = null,
    val otherAppsUp: Long = 0,
    /** Enforce Ratio in force: the download cap it sets, else 0. */
    val ratioCap: Long = 0,
)

/**
 * Upload Speed Sense and Network Adapter Feedback Control (ED-73), as in the Xtreme and
 * ScarAngel mods. USS: the latency to a host past the router grows as soon as the upload
 * fills the line (the modem's buffer); the limit goes down while it is high and creeps
 * back up while the line is quiet and the limit is used. NAFC: the phone's whole upload
 * (other apps too) must stay under the user's limit; eMule gets what is left.
 */
class SpeedSense {
    @Volatile var limit: Long = 0
        private set
    @Volatile var lastLatency: Long? = null
        private set
    @Volatile var otherUp: Long = 0
        private set
    private val samples = ArrayDeque<Long>()

    /** Lowest recent latency: the line when nothing waits in the modem. */
    val baseline: Long? get() = samples.minOrNull()

    fun reset() { limit = 0; samples.clear(); lastLatency = null; otherUp = 0 }

    /**
     * One step, about once a second. [userLimit] = the user's upload limit (0 = none),
     * [ourRate] = what eMule sends now, [latency] = measured round trip (null = no answer),
     * [deviceUpRate] = the whole phone's upload rate (null = unknown).
     */
    fun step(mode: SpeedSenseMode, c: RateConfig, userLimit: Long, ourRate: Long, latency: Long?, deviceUpRate: Long?): Long {
        val ceiling = if (userLimit > 0) userLimit else c.maxUpload
        val floor = minOf(c.minUpload, ceiling)
        if (limit <= 0) limit = ceiling
        when (mode) {
            SpeedSenseMode.OFF -> { limit = 0; return 0 }
            SpeedSenseMode.LATENCY -> {
                lastLatency = latency
                if (latency != null) {
                    samples.addLast(latency)
                    while (samples.size > 120) samples.removeFirst()
                }
                val base = baseline
                limit = when {
                    // No answer at all: the line is saturated or the host is gone. Go down, gently.
                    latency == null -> limit * 9 / 10
                    base == null || samples.size < 5 -> limit
                    latency > base + c.pingTolerance -> limit * 85 / 100
                    // Room left and the limit is used: grow by 5 % (at least 512 B/s).
                    ourRate >= limit * 85 / 100 -> limit + maxOf(limit / 20, 512)
                    else -> limit
                }.coerceIn(floor, ceiling)
            }
            SpeedSenseMode.DEVICE -> {
                val other = if (deviceUpRate == null) 0 else (deviceUpRate - ourRate).coerceAtLeast(0)
                otherUp = other
                // Smooth: half the way to the target each second.
                val target = (ceiling - other).coerceIn(floor, ceiling)
                limit = ((limit + target) / 2).coerceIn(floor, ceiling)
            }
        }
        return limit
    }
}

/** Smallest non-zero value; 0 when both are 0 (= unlimited). */
internal fun minLimit(a: Long, b: Long): Long = when {
    a <= 0 -> b.coerceAtLeast(0)
    b <= 0 -> a
    else -> minOf(a, b)
}
