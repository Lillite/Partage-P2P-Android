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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.lillite.partage.BtMonitor
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.PartageApp
import fr.lillite.partage.bittorrent.BtBreakdown
import fr.lillite.partage.bittorrent.BtCounters
import fr.lillite.partage.bittorrent.TrackerTally
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.MetricHistory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class BtMetric(val label: String) { RATES("Débits"), PEERS("Pairs"), DHT("Nœuds DHT"), DISK("File d'écriture du disque") }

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
        Title("Depuis toujours")
        StatLine("Reçu", Format.size(s.allTimeDownload))
        StatLine("Envoyé", Format.size(s.allTimeUpload))
        StatLine("Ratio", "%.2f".format(s.allTimeRatio))
        Title("Cette session")
        StatLine("Reçu", Format.size(s.sessionDownload))
        StatLine("Envoyé", Format.size(s.sessionUpload))
        StatLine("Débit", "↓ ${Format.rate(s.downloadRate)} · ↑ ${Format.rate(s.uploadRate)}")
        StatLine("Vitesse réduite", if (s.altSpeedActive) "active" else "non")
        StatLine("Trafic des trackers", "↓ ${Format.size(s.trackerReceived)} · ↑ ${Format.size(s.trackerSent)}")
        Title("Réseau")
        StatLine("Pairs connectés", s.peers.toString())
        StatLine("Nœuds DHT", s.dhtNodes.toString())
        StatLine("Torrents", "${torrents.size} (${torrents.count { it.isActive }} actifs)")
        StatLine("Index DHT local", if (crawl.running) "${crawl.indexed} torrents indexés" else "arrêté")

        // ---- Graphs (LA-8) ----
        Title("Graphiques")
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
            BtMetric.RATES -> listOf(line("Réception", BtMonitor.DOWN, 0), line("Envoi", BtMonitor.UP, 1))
            BtMetric.PEERS -> listOf(line("Pairs", BtMonitor.PEERS, 0))
            BtMetric.DHT -> listOf(line("Nœuds", BtMonitor.DHT, 0))
            BtMetric.DISK -> listOf(line("En attente", BtMonitor.DISK, 0))
        }
        TimeChart(
            series, period.stepMs * period.points, now,
            if (metric == BtMetric.RATES) { v -> Format.rate(v) } else if (metric == BtMetric.DISK) { v -> Format.size(v) } else { v -> v.toString() },
            "Graphique ${metric.label.lowercase()} sur ${period.label}",
        )

        // ---- Volumes (LA-10) ----
        Title("Volumes")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!months, { months = false }, label = { Text("Par jour") })
            FilterChip(months, { months = true }, label = { Text("Par mois") })
        }
        val rows = remember(tick, months) { if (months) app.btMonitor.volumes.months() else app.btMonitor.volumes.days() }
        VolumeBars(rows, if (months) "Volumes par mois" else "Volumes par jour")
        rows.take(if (months) 24 else 14).forEach { (k, v) ->
            StatLine(k, "↓ ${Format.size(v.totalDown)} (mobile ${Format.size(v.downMobile)}) · ↑ ${Format.size(v.totalUp)} (mobile ${Format.size(v.upMobile)})")
        }

        // ---- By category and tracker (LA-9) ----
        Title("Par catégorie")
        BtBreakdown.byCategory(torrents).forEach { g ->
            StatLine(g.name, "${g.torrents} · ${Format.size(g.size)} · ↓ ${Format.size(g.downloaded)} · ↑ ${Format.size(g.uploaded)} · ratio ${"%.2f".format(g.ratio)}")
        }
        if (torrents.isEmpty()) Text("Aucun torrent.", style = MaterialTheme.typography.bodySmall)
        Title("Par tracker")
        val byTracker = remember(torrents.size, tallies) { BtBreakdown.byTracker(torrents, tallies) }
        byTracker.take(50).forEach { (g, t) ->
            StatLine(g.name, "${g.torrents} torrent(s) · ${g.peers} pairs · ${t.working} en service · ${t.failing} en erreur")
        }
        if (byTracker.size > 50) Text("… et ${byTracker.size - 50} autres trackers.", style = MaterialTheme.typography.bodySmall)

        // ---- Engine counters (LA-7) ----
        Title("Moteur en détail")
        Text("Les compteurs de libtorrent, relus toutes les 2 secondes. Ceux marqués « depuis le démarrage » repartent de zéro à chaque lancement.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val read = BtCounters.read(counters)
        if (read.isEmpty()) Text("Pas encore de compteurs : BitTorrent démarre.", style = MaterialTheme.typography.bodySmall)
        read.forEach { (g, list) ->
            Text(g.title, Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            list.forEach { (c, v) ->
                val shown = if (c.kind == BtCounters.Kind.BYTES) Format.size(v) else Format.count(v)
                Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "${c.label} : $shown. ${c.help}" }) {
                    StatLine(c.label, shown)
                    if (c.help.isNotEmpty()) Text(c.help, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        TextButton({ allCounters = !allCounters }) { Text(if (allCounters) "Masquer les autres compteurs" else "Tous les compteurs de libtorrent (${counters.size})") }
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
    Text(text, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun StatLine(label: String, value: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(label, Modifier.weight(1f).padding(end = 8.dp), style = if (mono) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium)
        Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
}
