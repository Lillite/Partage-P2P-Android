package fr.lillite.partage.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BandwidthPriority
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.TrackerFilter
import fr.lillite.partage.bittorrent.TrackerHealth
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.delay

/** Lot 3b additions to the torrent list: tracker health chips (LD-1), priority (LD-8), superseded badge (LD-7). */
object BtListAutomation {
    private const val REFRESH_MS = 5_000L

    /** The health of each torrent's trackers, read again every 5 s (the engine computes it every 30 s). */
    @Composable
    fun health(vm: MainViewModel): Map<String, TrackerHealth> {
        val h by produceState(emptyMap<String, TrackerHealth>(), vm) {
            while (true) {
                value = runCatching { vm.bt.trackerHealth() }.getOrDefault(emptyMap())
                delay(REFRESH_MS)
            }
        }
        return h
    }

    /** LD-1: one chip per tracker state (with its count); hosts stay in the filter menu. */
    @Composable
    fun Chips(torrents: List<BtTorrent>, health: Map<String, TrackerHealth>, current: TrackerFilter, onPick: (TrackerFilter) -> Unit) {
        val counts = androidx.compose.runtime.remember(torrents, health) {
            TrackerFilter.counts(torrents, health).filterKeys { it.kind != TrackerFilter.Kind.HOST }
        }
        if (counts.filterKeys { it.kind != TrackerFilter.Kind.ALL }.values.all { it == 0 } && current.kind == TrackerFilter.Kind.ALL) return
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            counts.forEach { (f, n) ->
                val label = if (f.kind == TrackerFilter.Kind.ALL) appText(R.string.bt_btlistautomation_trackers_tous) else f.kind.label
                FilterChip(current == f, { onPick(f) }, label = { Text("$label ($n)") })
            }
        }
    }

    /** LD-8: the bandwidth priority of the selected torrents. */
    @Composable
    fun PriorityItems(vm: MainViewModel, ids: Set<String>, close: () -> Unit) {
        BandwidthPriority.entries.forEach { p ->
            DropdownMenuItem({ Text(appText(R.string.bt_btlistautomation_priorite_debit, p.label.lowercase())) }, {
                vm.background { ids.forEach { vm.bt.setPriority(it, p) } }
                close()
            })
        }
    }

    /** LD-7, LD-8: a line under the torrent when a newer version exists or its priority is not normal. */
    @Composable
    fun Badges(vm: MainViewModel, t: BtTorrent) {
        // put away at once on « Ignorer » (the engine saves it in the background)
        var hidden by androidx.compose.runtime.remember(t.id) { androidx.compose.runtime.mutableStateOf(false) }
        val superseded = if (hidden) "" else runCatching { vm.bt.supersededOf(t.id) }.getOrDefault("")
        val priority = runCatching { vm.bt.priorityOf(t.id) }.getOrDefault(BandwidthPriority.NORMAL)
        if (priority != BandwidthPriority.NORMAL) {
            Text(appText(R.string.bt_btlistautomation_priorite_debit2, priority.label.lowercase()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
        }
        if (superseded.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(appText(R.string.bt_btlistautomation_remplace_version_plus, superseded), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                TextButton({ hidden = true; vm.background { vm.bt.clearSuperseded(t.id) } }) { Text(appText(R.string.bt_btlistautomation_ignorer)) }
            }
        }
    }
}
