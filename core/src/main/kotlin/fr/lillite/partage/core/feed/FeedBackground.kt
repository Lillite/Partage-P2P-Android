package fr.lillite.partage.core.feed

import fr.lillite.partage.core.FeedOrigin
import fr.lillite.partage.core.RecentSource
import fr.lillite.partage.core.i18n.Texts

/**
 * DG-31: the Flux reads the sites of its « En direct » sources in the background too, so that
 * what the user turned on fills the Flux without the live screen open. Polite and careful: never
 * sooner than the site's own rhythm, slower on mobile data or a poor link, nothing while the
 * transfers are held (Wi-Fi only, charger, battery) or offline, and the live screen, when open,
 * reads in its place (one reader at a time, one shared pace: see [fr.lillite.partage.core.FeedPace]).
 */
object FeedBackground {
    const val CONTINUOUS = "continu"
    const val SCREEN = "ecran"
    const val OFF = "coupe"
    val MODES = listOf(CONTINUOUS, SCREEN, OFF)

    /** Choices offered for the rhythm, in minutes. */
    val MINUTES = listOf(15, 30, 60, 120, 240)

    /** Spacing of the first requests of the sources: no burst at start. */
    const val STAGGER_MS = 5_000L

    /** Origins read by asking sites (DHT and Kad come from our own nodes, without requests). */
    val SITE_ORIGINS = setOf(FeedOrigin.SITES, FeedOrigin.ACCOUNTS, FeedOrigin.PEERTUBE, FeedOrigin.ARCHIVE)

    fun mode(value: String): String = value.takeIf { it in MODES } ?: CONTINUOUS

    /** The origins to read in the background, among those turned on in the Flux. */
    fun wanted(mode: String, liveOrigins: Set<String>): Set<FeedOrigin> =
        if (mode(mode) != CONTINUOUS) emptySet() else SITE_ORIGINS.filter { it.name in liveOrigins }.toSet()

    /**
     * How much slower than its rhythm a site is read in the background: 0 for not at all (mode
     * not continuous, offline, transfers held, or the live screen reading already), 3 on mobile
     * data (as the live screen), 2 on a poor link, else 1.
     */
    fun factor(mode: String, online: Boolean, mobile: Boolean, held: Boolean, screenOpen: Boolean, poorLink: Boolean): Int = when {
        mode(mode) != CONTINUOUS || !online || held || screenOpen -> 0
        mobile -> 3
        poorLink -> 2
        else -> 1
    }

    /** Wait between two readings of [source]: the chosen minutes, never below the site's own rhythm. */
    fun everyMillis(minutes: Int, source: RecentSource): Long = maxOf(minutes.coerceAtLeast(MINUTES.first()) * 60_000L, source.recentEveryMillis)

    /** Sources the live screen asks: all of them, except the sites when the user turned the reading of sites off. */
    fun screenSources(mode: String, sources: List<RecentSource>): List<RecentSource> =
        if (mode(mode) == OFF) sources.filter { it.feedOrigin !in SITE_ORIGINS } else sources

    /**
     * DG-33: one line under each « En direct » switch that says what the origin brought and why it
     * may be empty: [received] files seen since launch, the DHT index ([dhtRunning], [dhtSampled]
     * names sampled, [dhtIndexed] torrents indexed), the reading mode and rhythm of the sites.
     */
    fun status(origin: FeedOrigin, received: Long, mode: String, minutes: Int, dhtRunning: Boolean = false, dhtSampled: Long = 0, dhtIndexed: Int = 0): String {
        val got = Texts.get("live.status.got", received)
        return when (origin) {
            FeedOrigin.DHT -> when {
                !dhtRunning -> Texts.get("live.status.dhtOff", got)
                dhtSampled == 0L -> Texts.get("live.status.dhtStarting", got)
                else -> Texts.get("live.status.dht", got, dhtSampled, dhtIndexed)
            }

            FeedOrigin.KAD -> Texts.get("live.status.kad", got)

            FeedOrigin.ACCOUNTS -> Texts.get("live.status.accounts", got, maxOf(minutes, 30)) + modeText(mode)

            else -> Texts.get("live.status.sites", got, maxOf(minutes, MINUTES.first())) + modeText(mode)
        }
    }

    fun modeText(mode: String): String = when (mode(mode)) {
        CONTINUOUS -> Texts.get("live.mode.continuous")
        SCREEN -> Texts.get("live.mode.screen")
        else -> Texts.get("live.mode.off")
    }
}
