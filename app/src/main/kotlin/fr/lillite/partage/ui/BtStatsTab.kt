package fr.lillite.partage.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.lillite.partage.BtMonitor
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.PartageApp
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtBreakdown
import fr.lillite.partage.bittorrent.BtCounters
import fr.lillite.partage.bittorrent.TrackerTally
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.MetricHistory
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class BtMetric(@androidx.annotation.StringRes private val labelRes: Int) {
    RATES(R.string.bt_btstatstab_debits), PEERS(R.string.bt_btstatstab_pairs), DHT(R.string.bt_btstatstab_nuds_dht), DISK(R.string.bt_btstatstab_file_ecriture_disque);

    /** Lot L3: read in the app's language when shown. */
    val label: String get() = appText(labelRes)
}

/**
 * Statistics of the BitTorrent tab: totals (LA-6), graphs over time (LA-8), volumes per day
 * and month (LA-10), engine counters explained (LA-7), by category and by tracker (LA-9).
 */
@Composable
fun BtStatsTab(vm: MainViewModel) {
    val app = LocalContext.current.applicationContext as PartageApp
    val s by vm.stats.collectAsState()
    val torrents by vm.torrents.collectAsState()
    val counters by vm.bt.insights.counters.collectAsState()
    val crawl by vm.bt.crawl.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    var period by rememberSaveable { mutableStateOf(MetricHistory.Period.HOUR) }
    var metric by rememberSaveable { mutableStateOf(BtMetric.RATES) }
    var months by rememberSaveable { mutableStateOf(false) }
    var tallies by remember { mutableStateOf<Map<String, TrackerTally>>(emptyMap()) }
    var allCounters by rememberSaveable { mutableStateOf(false) }
    WhileVisible {
        while (true) {
            if (tick % 6 == 0) tallies = withContext(Dispatchers.IO) { runCatching { vm.bt.trackerTallies() }.getOrDefault(emptyMap()) }
            tick++
            kotlinx.coroutines.delay(5_000)
        }
    }
    val colors = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Title(appText(R.string.bt_btstatstab_depuis_toujours))
        StatLine(appText(R.string.bt_btstatstab_recu), Format.size(s.allTimeDownload))
        StatLine(appText(R.string.bt_btstatstab_envoye), Format.size(s.allTimeUpload))
        StatLine(appText(R.string.bt_btstatstab_ratio), "%.2f".format(s.allTimeRatio))
        Title(appText(R.string.bt_btstatstab_cette_session))
        StatLine(appText(R.string.bt_btstatstab_recu), Format.size(s.sessionDownload))
        StatLine(appText(R.string.bt_btstatstab_envoye), Format.size(s.sessionUpload))
        StatLine(appText(R.string.bt_btstatstab_debit), "↓ ${Format.rate(s.downloadRate)} · ↑ ${Format.rate(s.uploadRate)}")
        StatLine(appText(R.string.bt_btstatstab_vitesse_reduite), if (s.altSpeedActive) appText(R.string.bt_mot_active) else appText(R.string.bt_btdhttab_non))
        StatLine(appText(R.string.bt_btstatstab_trafic_trackers), "↓ ${Format.size(s.trackerReceived)} · ↑ ${Format.size(s.trackerSent)}")
        Title(appText(R.string.bt_btstatstab_reseau))
        StatLine(appText(R.string.bt_btstatstab_pairs_connectes), s.peers.toString())
        StatLine(appText(R.string.bt_btstatstab_nuds_dht), s.dhtNodes.toString())
        StatLine(appText(R.string.bt_bittorrentscreen_torrents), appText(R.string.bt_btstatstab_actifs, torrents.size, torrents.count { it.isActive }))
        StatLine(appText(R.string.bt_btdhttab_index_dht_local), if (crawl.running) appText(R.string.bt_btstatstab_torrents_indexes, crawl.indexed) else appText(R.string.bt_btstatstab_arrete))

        // ---- Graphs (LA-8) ----
        Title(appText(R.string.bt_btstatstab_graphiques))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MetricHistory.Period.entries.forEach { p -> FilterChip(period == p, { period = p }, label = { Text(p.label) }) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BtMetric.entries.forEach { m -> FilterChip(metric == m, { metric = m }, label = { Text(m.label) }) }
        }
        val now = remember(tick) { System.currentTimeMillis() }
        val h = app.btMonitor.history
        val points = remember(tick, period) { h.series(period, now) }
        fun line(name: String, key: String, i: Int) = ChartSeries(name, colors[i], points.map { it.t }.zip(h.values(points, key)))
        val series = when (metric) {
            BtMetric.RATES -> listOf(line(appText(R.string.bt_btstatstab_reception), BtMonitor.DOWN, 0), line(appText(R.string.bt_btstatstab_envoi), BtMonitor.UP, 1))
            BtMetric.PEERS -> listOf(line(appText(R.string.bt_btstatstab_pairs), BtMonitor.PEERS, 0))
            BtMetric.DHT -> listOf(line(appText(R.string.bt_btdhttab_nuds), BtMonitor.DHT, 0))
            BtMetric.DISK -> listOf(line(appText(R.string.bt_btstatstab_attente), BtMonitor.DISK, 0))
        }
        TimeChart(
            series, period.stepMs * period.points, now,
            if (metric == BtMetric.RATES) { v -> Format.rate(v) } else if (metric == BtMetric.DISK) { v -> Format.size(v) } else { v -> v.toString() },
            appText(R.string.bt_btstatstab_graphique, metric.label.lowercase(), period.label),
        )

        // ---- Volumes (LA-10) ----
        Title(appText(R.string.bt_btstatstab_volumes))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!months, { months = false }, label = { Text(appText(R.string.bt_btstatstab_jour)) })
            FilterChip(months, { months = true }, label = { Text(appText(R.string.bt_btstatstab_mois)) })
        }
        val rows = remember(tick, months) { if (months) app.btMonitor.volumes.months() else app.btMonitor.volumes.days() }
        VolumeBars(rows, if (months) appText(R.string.bt_btstatstab_volumes_mois) else appText(R.string.bt_btstatstab_volumes_jour))
        rows.take(if (months) 24 else 14).forEach { (k, v) ->
            StatLine(k, appText(R.string.bt_btstatstab_mobile_mobile, Format.size(v.totalDown), Format.size(v.downMobile), Format.size(v.totalUp), Format.size(v.upMobile)))
        }

        // ---- By category and tracker (LA-9) ----
        Title(appText(R.string.bt_btstatstab_categorie))
        BtBreakdown.byCategory(torrents).forEach { g ->
            StatLine(g.name, appText(R.string.bt_btstatstab_ratio2, g.torrents, Format.size(g.size), Format.size(g.downloaded), Format.size(g.uploaded), "%.2f".format(g.ratio)))
        }
        if (torrents.isEmpty()) Text(appText(R.string.bt_btstatstab_aucun_torrent), style = MaterialTheme.typography.bodySmall)
        Title(appText(R.string.bt_btstatstab_tracker))
        val byTracker = remember(torrents.size, tallies) { BtBreakdown.byTracker(torrents, tallies) }
        byTracker.take(50).forEach { (g, t) ->
            StatLine(g.name, appText(R.string.bt_btstatstab_torrent_pairs_service, g.torrents, g.peers, t.working, t.failing))
        }
        if (byTracker.size > 50) Text(appText(R.string.bt_btstatstab_autres_trackers, byTracker.size - 50), style = MaterialTheme.typography.bodySmall)

        // ---- Engine counters (LA-7) ----
        Title(appText(R.string.bt_btstatstab_moteur_detail))
        Text(appText(R.string.bt_btstatstab_compteurs_libtorrent_relus), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val read = BtCounters.read(counters)
        if (read.isEmpty()) Text(appText(R.string.bt_btstatstab_encore_compteurs_bittorrent), style = MaterialTheme.typography.bodySmall)
        read.forEach { (g, list) ->
            Text(g.title, Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            list.forEach { (c, v) ->
                val shown = if (c.kind == BtCounters.Kind.BYTES) Format.size(v) else Format.count(v)
                Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = appText(R.string.em_libelle_valeur, c.label, "$shown. ${c.help}") }) {
                    StatLine(c.label, shown)
                    if (c.help.isNotEmpty()) Text(c.help, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        TextButton({ allCounters = !allCounters }) { Text(if (allCounters) appText(R.string.bt_btstatstab_masquer_autres_compteurs) else appText(R.string.bt_btstatstab_tous_compteurs_libtorrent, counters.size)) }
        if (allCounters) {
            val known = BtCounters.names.toSet()
            counters.entries.filter { it.key !in known }.sortedBy { it.key }.forEach { (k, v) -> StatLine(k, Format.count(v), mono = true) }
        }
        // OA-23, lot 3b: the page « Statistiques » of Réglages lives here now, whole: the local DHT
        // index in detail and the import of public data sets come with it
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        DhtIndexDetails(vm)
    }
}

@Composable
private fun Title(text: String) {
    HorizontalDivider(Modifier.padding(top = 8.dp))
    Text(text, Modifier.padding(top = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun StatLine(label: String, value: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(label, Modifier.weight(1f).padding(end = 8.dp), style = if (mono) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium)
        Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
}
