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
    fun status(
        origin: FeedOrigin,
        received: Long,
        mode: String,
        minutes: Int,
        dhtRunning: Boolean = false,
        dhtSampled: Long = 0,
        dhtIndexed: Int = 0,
        net: NetworkView? = null,
    ): String {
        val got = Texts.get("live.status.got", received) + (net?.let { Texts.get("live.status.hour", it.perHour) } ?: "")
        val low = net?.low?.let { Texts.get("live.status.low", Texts.get(it.key)) } ?: ""
        return when (origin) {
            FeedOrigin.DHT -> when {
                !dhtRunning -> Texts.get("live.status.dhtOff", got)
                dhtSampled == 0L -> Texts.get("live.status.dhtStarting", got)
                else -> Texts.get("live.status.dht", got, dhtSampled, dhtIndexed)
            }

            FeedOrigin.KAD -> kadStatus(got, low, net)

            FeedOrigin.ED2K -> Texts.get("live.status.ed2k", got) + low

            FeedOrigin.ACCOUNTS -> Texts.get("live.status.accounts", got, maxOf(minutes, 30)) + modeText(mode)

            else -> Texts.get("live.status.sites", got, maxOf(minutes, MINUTES.first())) + modeText(mode)
        }
    }

    /** RS-77: Kad's line: what it brought, and either what holds it or what reached our node within the hour. */
    private fun kadStatus(got: String, low: String, net: NetworkView?): String =
        if (net == null || net.low != null) Texts.get("live.status.kad", got) + low else Texts.get("live.status.kadOpen", got, net.published)

    /**
     * RS-81: why a network brings little, said under its line: Kad or eMule off, Kad behind a
     * firewall (few publications reach us), no server connected, the harvest held on mobile data
     * or turned off, or stopped because a server refused it.
     */
    enum class Low(val key: String) {
        OFF("live.low.off"),
        FIREWALLED("live.low.firewalled"),
        NO_SERVER("live.low.noServer"),
        MOBILE("live.low.mobile"),
        BACKGROUND("live.low.background"),
        SETTING("live.low.setting"),
        REFUSED("live.low.refused"),
    }

    /**
     * RS-81: the first reason that keeps Kad or the servers from filling the live feed, in order of
     * weight (the network is off, then the harvest setting, then the phone's state, then the network
     * itself); null while nothing holds it.
     */
    fun lowReason(
        networkOn: Boolean,
        harvestOn: Boolean,
        held: Low?,
        kad: Boolean,
        kadOpen: Boolean = true,
        serverConnected: Boolean = true,
        serverRefused: Boolean = false,
    ): Low? = when {
        !networkOn -> Low.OFF
        !harvestOn -> Low.SETTING
        held != null -> held
        kad && !kadOpen -> Low.FIREWALLED
        !kad && serverRefused -> Low.REFUSED
        !kad && !serverConnected -> Low.NO_SERVER
        else -> null
    }

    /** RS-77, RS-81: what the eMule engine says of a network for its « En direct » line. */
    data class NetworkView(
        /** New files of this origin within the hour. */
        val perHour: Long,
        /** Kad only: files other clients published at our node within the hour. */
        val published: Long = 0,
        val low: Low? = null,
    )

    fun modeText(mode: String): String = when (mode(mode)) {
        CONTINUOUS -> Texts.get("live.mode.continuous")
        SCREEN -> Texts.get("live.mode.screen")
        else -> Texts.get("live.mode.off")
    }
}
