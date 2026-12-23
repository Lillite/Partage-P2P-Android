package fr.lillite.partage.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.TorrentAdvanced
import fr.lillite.partage.bittorrent.TorrentRates
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** LB-12: speed of this torrent, two minutes second by second, then an hour minute by minute. */
@Composable
internal fun GraphTab(vm: MainViewModel, id: String) {
    var seconds by remember { mutableStateOf(emptyList<TorrentRates.Point>()) }
    var minutes by remember { mutableStateOf(emptyList<TorrentRates.Point>()) }
    WhileVisible(id) {
        while (true) {
            seconds = vm.bt.torrentRates.seconds(id)
            minutes = vm.bt.torrentRates.minutes(id)
            delay(1000)
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Text(appText(R.string.bt_torrentdetailtabs_deux_dernieres_minutes), style = MaterialTheme.typography.titleSmall)
            RateChart(seconds, TorrentRates.SECONDS, appText(R.string.bt_torrentdetailtabs_debits_torrent_deux))
            Text(appText(R.string.bt_torrentdetailtabs_derniere_heure_moyenne), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
            RateChart(minutes, TorrentRates.MINUTES, appText(R.string.bt_torrentdetailtabs_debits_torrent_heure))
            val last = seconds.lastOrNull()
            Text(
                appText(R.string.bt_torrentdetailtabs_reception_bleu_envoi) + (last?.let { appText(R.string.bt_torrentdetailtabs_maintenant, Format.rate(it.down), Format.rate(it.up)) } ?: ""),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun RateChart(points: List<TorrentRates.Point>, slots: Int, description: String) {
    val down = MaterialTheme.colorScheme.primary
    val up = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val max = (points.maxOfOrNull { maxOf(it.down, it.up) } ?: 0L).coerceAtLeast(1L)
    Text(appText(R.string.bt_torrentdetailtabs_max, Format.rate(max)), style = MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(120.dp).padding(vertical = 4.dp).semantics { contentDescription = description }) {
        drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height))
        drawLine(grid, Offset(0f, size.height / 2), Offset(size.width, size.height / 2))
        if (points.size < 2) return@Canvas
        val step = size.width / (slots - 1).coerceAtLeast(1)
        val start = (slots - points.size).coerceAtLeast(0)
        fun line(v: (TorrentRates.Point) -> Long) = Path().apply {
            points.forEachIndexed { i, p ->
                val x = (start + i) * step
                val y = size.height - size.height * v(p) / max
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
        }
        drawPath(line { it.down }, down, style = Stroke(3f))
        drawPath(line { it.up }, up, style = Stroke(3f))
    }
}

/** LB-13: what happened to this torrent, newest first. */
@Composable
internal fun JournalTab(vm: MainViewModel, id: String) {
    var errorsOnly by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf(vm.bt.torrentLog.of(id)) }
    WhileVisible(id, errorsOnly) {
        while (true) { lines = vm.bt.torrentLog.of(id, errorsOnly); delay(1000) }
    }
    val ctx = LocalContext.current
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(errorsOnly, { errorsOnly = !errorsOnly }, label = { Text(appText(R.string.bt_torrentdetailtabs_erreurs_seulement)) })
                TextButton({
                    val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
                    copyText(ctx, vm, appText(R.string.bt_bittorrentscreen_journal), lines.joinToString("\n") { fmt.format(Date(it.time)) + " " + it.text })
                }) { Text(appText(R.string.bt_bthistoryscreen_copier)) }
            }
        }
        if (lines.isEmpty()) item { Text(appText(R.string.bt_torrentdetailtabs_rien_encore_torrent), Modifier.padding(16.dp)) }
        items(lines, key = { it.seq }) { l ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(l.time)), style = MaterialTheme.typography.labelSmall)
                Text(l.text, style = MaterialTheme.typography.bodySmall, color = if (l.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

/** LB-25: counters qBittorrent and Deluge show in their « Avancé » panels. */
@Composable
internal fun AdvancedTab(adv: TorrentAdvanced?) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            if (adv == null) { Text(appText(R.string.bt_torrentdetailtabs_torrent_introuvable_moteur)); return@item }
            @Composable fun line(k: String, v: String) = Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(k, Modifier.width(190.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(v, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            }
            fun ago(s: Long) = if (s < 0) appText(R.string.bt_torrentdetailscreen_jamais) else appText(R.string.bt_torrentdetailtabs_il_y_a, Format.eta(s))
            fun limit(v: Int) = if (v <= 0) appText(R.string.bt_torrentdetailtabs_illimite) else Format.rate(v.toLong())
            line(appText(R.string.bt_torrentdetailtabs_donnees_rejetees_pieces), Format.size(adv.failedBytes))
            line(appText(R.string.bt_torrentdetailtabs_donnees_recues_double), Format.size(adv.redundantBytes))
            line(appText(R.string.bt_torrentdetailtabs_total_gaspille), Format.size(adv.wastedBytes))
            line(appText(R.string.bt_torrentdetailtabs_dernier_envoi), ago(adv.secondsSinceUpload))
            line(appText(R.string.bt_torrentdetailtabs_derniere_reception), ago(adv.secondsSinceDownload))
            line(appText(R.string.bt_torrentdetailtabs_pairs_contacter), adv.connectCandidates.toString())
            line(appText(R.string.bt_addtorrentscreen_connexions), "${adv.connections} / " + if (adv.connectionsLimit <= 0) appText(R.string.bt_torrentdetailtabs_illimite) else adv.connectionsLimit.toString())
            line(appText(R.string.bt_torrentdetailtabs_envois_simultanes_max), if (adv.uploadsLimit <= 0) appText(R.string.bt_torrentdetailtabs_illimite) else adv.uploadsLimit.toString())
            line(appText(R.string.bt_torrentdetailtabs_reception_max), limit(adv.downloadLimit))
            line(appText(R.string.bt_torrentdetailtabs_envoi_max), limit(adv.uploadLimit))
            line(appText(R.string.bt_torrentdetailextras_super_seeding), if (adv.superSeeding) appText(R.string.bt_mot_oui) else appText(R.string.bt_btdhttab_non))
            line(appText(R.string.bt_torrentdetailtabs_premiers_derniers_morceaux), if (adv.firstLast) appText(R.string.bt_torrentdetailtabs_dabord) else appText(R.string.bt_torrentdetailtabs_ordre_normal))
            line(appText(R.string.bt_torrentdetailtabs_dht_pex_lsd), listOf(adv.sources.dht, adv.sources.pex, adv.sources.lsd).joinToString(" / ") { if (it) appText(R.string.bt_mot_oui) else appText(R.string.bt_btdhttab_non) })
        }
    }
}
