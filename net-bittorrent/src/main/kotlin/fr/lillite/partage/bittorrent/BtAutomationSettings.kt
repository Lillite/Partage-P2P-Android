package fr.lillite.partage.bittorrent

import kotlinx.serialization.Serializable

/**
 * Lot 3b (LD-1 to LD-38): trackers, rates, planning, automation and security of BitTorrent
 * (Réglages › BitTorrent › Automatisation, Débits avancés, Sécurité). At their maximum by default,
 * except what removes, deletes or bans, which is off until chosen. A private torrent never gets a
 * tracker nor a source from here; limits and security apply to it like to any other (LD-36).
 */
@Serializable
data class BtAutomationSettings(
    /** LD-4: trackers of the user's own, added to every public torrent with the catalogue's. */
    val userTrackers: List<String> = emptyList(),
    /** LD-5: trackers the app added that the daily catalogue now refuses are taken off (never a torrent's own). */
    val pruneDeadTrackers: Boolean = false,
    /** LD-6: settings per tracker host, applied at the add. */
    val trackerRules: List<TrackerRule> = emptyList(),
    /** LD-7: a warning when a tracker or a feed says that a torrent was replaced by a newer one. */
    val supersededWarnings: Boolean = true,
    /** LD-9, LD-10: limits shared by a category, a tag or a named group of torrents. */
    val rateGroups: List<RateGroup> = emptyList(),
    /** LD-11: limits of the µTP connections only, bytes/s (0 = none). */
    val utpDownloadLimit: Int = 0,
    val utpUploadLimit: Int = 0,
    /** LD-12: floor, ceiling and tolerance of the upload limit from latency. */
    val autoUpload: AutoUploadBounds = AutoUploadBounds(),
    /** LD-14, LD-15, LD-17, LD-18: limits by network, roaming, calls, Wi-Fi or charger only. */
    val network: NetworkLimits = NetworkLimits(),
    /** LD-16: monthly mobile data budget (0 = none). */
    val quota: MobileQuota = MobileQuota(),
    /** LD-19: the week hour by hour. */
    val grid: WeekGrid = WeekGrid(),
    /** LD-20: torrents removed by themselves (off). */
    val autoRemove: AutoRemove = AutoRemove(),
    /** LD-21: the seeds with the fewest complete sources go first in the queue. */
    val smartSeeding: Boolean = true,
    /** LD-22: a download with no peer for this many minutes is announced again, then restarted (0 = never). */
    val stallMinutes: Int = 15,
    /** LD-23: complete torrents checked again every this many days, on the charger (0 = never). */
    val recheckDays: Int = 0,
    /** LD-26: peers that only take (known clients, faked progress) are banned for 3 hours (off). */
    val leechBan: Boolean = false,
    /** LD-27: clients banned by name, regular expressions. */
    val clientBans: List<String> = emptyList(),
    /** LD-28: peers kept out by country. */
    val countryFilter: CountryFilter = CountryFilter(),
    /** LD-29: several block list addresses (P2P, DAT, CIDR; gzip accepted), merged. */
    val blocklistUrls: List<String> = emptyList(),
    /** LD-29: hours between two downloads of the block lists. */
    val blocklistRefreshHours: Int = 24,
    /** LD-30: everything pauses when the chosen network interface (a VPN) goes away, and resumes when it is back. */
    val vpnKillSwitch: Boolean = true,
    /** LD-31: the listening port is asked of the VPN gateway by NAT-PMP (Proton VPN's way). */
    val vpnNatPmp: Boolean = false,
    /** LD-31: the VPN gateway (10.2.0.1 for Proton VPN). */
    val vpnGateway: String = "10.2.0.1",
    /** LD-31: the port another VPN forwards, typed from its site (0 = none). */
    val vpnForwardedPort: Int = 0,
    /** LD-25: archives of finished torrents are unpacked; null = the general choice (Réglages › Fichiers). */
    val extract: Boolean? = null,
    /** LD-25: only torrents of these categories are unpacked (a sub-category is covered); empty = all. */
    val extractCategories: Set<String> = emptySet(),
) {
    /** LD-25: whether the archives of a finished torrent of [category] are unpacked. */
    fun extractChoice(general: Boolean, category: String): Boolean {
        if (!(extract ?: general)) return false
        return extractCategories.isEmpty() || extractCategories.any { category == it || category.startsWith("$it/") }
    }
}
