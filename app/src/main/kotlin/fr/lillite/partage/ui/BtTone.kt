package fr.lillite.partage.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import fr.lillite.partage.BtTabSettings
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.NetBadge
import fr.lillite.partage.bittorrent.ProxyType
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.i18n.appText

// What a torrent row of the BitTorrent tab shows (lot 1a), apart from how it is drawn (BtRows.kt).

/** Colour family of a torrent's state (LA-16); the colours themselves come from the theme. */
enum class BtTone { ACTIVE, SEEDING, PAUSED, WAITING, CHECKING, ERROR, DONE }

fun btTone(t: BtTorrent): BtTone = when {
    t.error != null || t.state == TransferState.ERROR -> BtTone.ERROR
    t.state == TransferState.DOWNLOADING -> BtTone.ACTIVE
    t.state == TransferState.SEEDING -> BtTone.SEEDING
    t.state == TransferState.PAUSED -> BtTone.PAUSED
    t.state == TransferState.FINISHED -> BtTone.DONE
    t.state == TransferState.CHECKING || t.state == TransferState.METADATA -> BtTone.CHECKING
    else -> BtTone.WAITING
}

@Composable
fun btToneColor(tone: BtTone): Color = when (tone) {
    BtTone.ACTIVE -> MaterialTheme.colorScheme.primary
    BtTone.SEEDING -> Color(0xFF2E7D32)
    BtTone.PAUSED -> MaterialTheme.colorScheme.outline
    BtTone.WAITING -> Color(0xFFB26A00)
    BtTone.CHECKING -> MaterialTheme.colorScheme.tertiary
    BtTone.ERROR -> MaterialTheme.colorScheme.error
    BtTone.DONE -> Color(0xFF2E7D32)
}

/** Whether I2P can be used by the engine (built-in router or an external SAM bridge). */
fun MainViewModel.i2pOn(): Boolean = (settings.value.bt ?: btSettings()).let { it.i2pBuiltIn || it.proxyType == ProxyType.I2P }

/** The badge is shown when the user keeps it and I2P can be used (LA-17); [s.bt] null means the defaults, I2P off. */
fun btBadgeShown(s: fr.lillite.partage.UserSettings): Boolean =
    s.btTab.networkBadge && (s.bt?.let { it.i2pBuiltIn || it.proxyType == ProxyType.I2P } ?: false)

/** Network badge of a torrent in the list (LA-17). A private torrent only uses its trackers. */
fun btBadge(t: BtTorrent, i2pOn: Boolean): NetBadge {
    val i2pOnly = t.trackerHosts.isNotEmpty() && t.trackerHosts.all { NetBadge.host(it).endsWith(".i2p") }
    return NetBadge.of(t.trackerHosts, emptyList(), i2pOn, dhtOrPublicSources = !t.isPrivate && !i2pOnly)
}

/** The first line under the name, with only the pieces of information the user asked for (LA-14). */
fun btStatusLine(t: BtTorrent, s: BtTabSettings): String = buildList {
    add(torrentStateLabel(t.state))
    add(appText(R.string.bt_pourcent, (t.progress * 100).toInt()))
    if (s.showSize) add("${Format.size(t.wantedDone)} / ${Format.size(t.totalWanted)}")
    if (s.showQueue && t.queuePosition >= 0 && t.progress < 1f) add(appText(R.string.bt_bttone_file, t.queuePosition + 1))
}.joinToString(" · ")

/** The second line: rates, peers, ratio, time left, as chosen (LA-14). Empty when nothing is shown. */
fun btActivityLine(t: BtTorrent, s: BtTabSettings): String = buildList {
    if (s.showRates) add("↓ ${Format.rate(t.downRate)} · ↑ ${Format.rate(t.upRate)}")
    if (s.showPeers) add(appText(R.string.bt_bttone_pairs_complets, t.peers, t.seeds))
    if (s.showRatio) add(appText(R.string.bt_bttone_ratio, "%.2f".format(t.ratio)))
    if (s.showEta && t.progress < 1f) add(appText(R.string.bt_bttone_reste, Format.eta(t.etaSeconds)))
}.joinToString(" · ")

/** Labels under a torrent (category, tags, private, anonymous, sequential). */
fun btLabels(t: BtTorrent): List<String> =
    listOfNotNull(t.category.ifBlank { null }) + t.tags + listOfNotNull(
        if (t.isPrivate) appText(R.string.bt_bthistoryscreen_prive) else null,
        // LH-17: an anonymous torrent says so, with its relays
        if (t.anonymousHops > 0) appText(R.string.tribler_anonyme_badge, t.anonymousHops) else null,
        if (t.sequential) appText(R.string.bt_bttone_sequentiel) else null,
    )

/** True when the classic row shows exactly what the user chose: then it is kept as it is. */
fun btUsesClassicRow(s: BtTabSettings): Boolean =
    BtDensity.of(s.density) == BtDensity.COMFORTABLE &&
        s.showRates && s.showPeers && s.showRatio && s.showEta && s.showLabels && s.showQueue && s.showSize

/** I2P badge of a search result (LA-17): from the trackers of its magnet links; null when public only. */
fun btResultBadge(hit: fr.lillite.partage.core.MergedHit): NetBadge? = hit.links
    .filter { it.network == fr.lillite.partage.core.NetworkId.BITTORRENT && it.link.startsWith("magnet:", ignoreCase = true) }
    .map { NetBadge.ofMagnet(it.link, i2pOn = true) }
    .let { b -> when { b.isEmpty() -> null; NetBadge.MIXED in b || (NetBadge.I2P in b && NetBadge.PUBLIC in b) -> NetBadge.MIXED; NetBadge.I2P in b -> NetBadge.I2P; else -> null } }
