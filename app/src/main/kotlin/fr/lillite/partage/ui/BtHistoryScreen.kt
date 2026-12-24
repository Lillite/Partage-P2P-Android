package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtHistoryEntry
import fr.lillite.partage.bittorrent.TorrentHistory
import fr.lillite.partage.bittorrent.TorrentOrigin
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText
import java.text.DateFormat
import java.util.Date

/**
 * Every torrent ever added, kept after it is removed (a file found through the DHT is never lost):
 * add it again in one touch, copy or share its magnet, search, remove a line or everything.
 * A private torrent's passkey is never shown, copied or shared.
 */
@Composable
fun BtHistoryScreen(vm: MainViewModel, onClose: () -> Unit) {
    val all by vm.btHistory.collectAsState()
    val torrents by vm.torrents.collectAsState()
    val present = torrents.map { it.id.lowercase() }.toSet()
    val ctx = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var open by remember { mutableStateOf<String?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<BtHistoryEntry?>(null) }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    // LD-24: finished, removed or still present
    var kind by rememberSaveable { mutableStateOf(fr.lillite.partage.bittorrent.HistoryFilter.Kind.ALL) }
    val list = remember(all, query, kind) { fr.lillite.partage.bittorrent.HistoryFilter.apply(vm.bt.history.search(query), kind) }

    fun copy(e: BtHistoryEntry) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(appText(R.string.bt_bthistoryscreen_magnet), TorrentHistory.shareMagnet(e)))
        vm.say(if (e.isPrivate) appText(R.string.bt_bthistoryscreen_magnet_copie_sans) else appText(R.string.bt_bthistoryscreen_magnet_copie))
    }

    fun share(e: BtHistoryEntry) {
        val text = e.name.ifBlank { e.id } + "\n" + TorrentHistory.shareMagnet(e)
        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), appText(R.string.bt_bthistoryscreen_partager_torrent)))
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.Default.Close, appText(R.string.bt_bittorrentscreen_fermer)) }
                    Text(appText(R.string.bt_bthistoryscreen_historique_bittorrent, all.size), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton({ clearing = true }, enabled = all.isNotEmpty()) { Text(appText(R.string.bt_bthistoryscreen_tout_effacer)) }
                }
                OutlinedTextField(
                    query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
                    placeholder = { Text(appText(R.string.bt_bthistoryscreen_nom_empreinte_tracker)) },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Close, appText(R.string.bt_bthistoryscreen_effacer)) } },
                )
                androidx.compose.foundation.layout.FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                    fr.lillite.partage.bittorrent.HistoryFilter.Kind.entries.forEach { k ->
                        val n = fr.lillite.partage.bittorrent.HistoryFilter.apply(all, k).size
                        androidx.compose.material3.FilterChip(kind == k, { kind = k }, label = { Text("${k.label} ($n)") })
                    }
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    if (list.isEmpty()) {
                        item {
                            Text(
                                if (all.isEmpty()) appText(R.string.bt_bthistoryscreen_aucun_torrent_instant)
                                else appText(R.string.bt_bthistoryscreen_aucun_torrent_correspond),
                                Modifier.padding(16.dp),
                            )
                        }
                    }
                    items(list, key = { it.id }) { e ->
                        val here = e.id.lowercase() in present
                        Column(Modifier.fillMaxWidth().clickable { open = if (open == e.id) null else e.id }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(e.name.ifBlank { appText(R.string.bt_bthistoryscreen_nom_inconnu, e.id.take(12)) }, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        listOfNotNull(
                                            e.size.takeIf { it > 0 }?.let { Format.size(it) },
                                            originLine(e),
                                            appText(R.string.bt_bthistoryscreen_prive).takeIf { e.isPrivate },
                                            when {
                                                here -> appText(R.string.bt_bthistoryscreen_transferts)
                                                e.removedAt > 0 -> appText(R.string.bt_bthistoryscreen_supprime) + fmt.format(Date(e.removedAt))
                                                else -> null
                                            },
                                        ).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                IconButton({ removing = e }) { Icon(Icons.Default.Delete, appText(R.string.bt_bthistoryscreen_effacer_historique)) }
                            }
                            Row {
                                TextButton({ vm.btHistoryAddAgain(e.id) }, enabled = !here) { Text(if (here) appText(R.string.bt_bthistoryscreen_deja_ajoute) else appText(R.string.bt_bthistoryscreen_ajouter_nouveau)) }
                                TextButton({ copy(e) }) { Text(appText(R.string.bt_bthistoryscreen_copier)) }
                                TextButton({ share(e) }) { Text(appText(R.string.bt_bthistoryscreen_partager)) }
                            }
                            if (open == e.id) HistoryDetails(e, fmt)
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    removing?.let { e ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(appText(R.string.bt_bthistoryscreen_effacer_cette_ligne)) },
            text = { Text(appText(R.string.bt_bthistoryscreen_torrent_ses_fichiers, e.name.ifBlank { e.id })) },
            confirmButton = { TextButton({ vm.btHistoryRemove(e.id); removing = null }) { Text(appText(R.string.bt_bthistoryscreen_effacer)) } },
            dismissButton = { TextButton({ removing = null }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
        )
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text(appText(R.string.bt_bthistoryscreen_effacer_tout_historique)) },
            text = { Text(appText(R.string.bt_bthistoryscreen_ligne_torrents_cours, all.size)) },
            confirmButton = { TextButton({ vm.btHistoryClear(); clearing = false }) { Text(appText(R.string.bt_bthistoryscreen_tout_effacer)) } },
            dismissButton = { TextButton({ clearing = false }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
        )
    }
}

private fun originLine(e: BtHistoryEntry): String? = when {
    e.origin == TorrentOrigin.UNKNOWN && e.originDetail.isBlank() -> null
    e.originDetail.isBlank() -> e.origin.label
    else -> e.origin.label + " (" + e.originDetail + ")"
}

@Composable
private fun HistoryDetails(e: BtHistoryEntry, fmt: DateFormat) {
    SelectionContainer {
        Column(Modifier.padding(top = 4.dp)) {
            val lines = buildList {
                e.v1Hash?.let { add(appText(R.string.bt_bthistoryscreen_empreinte, it)) }
                e.v2Hash?.let { add(appText(R.string.bt_bthistoryscreen_empreinte2, it)) }
                if (e.v1Hash == null && e.v2Hash == null) add(appText(R.string.bt_bthistoryscreen_empreinte3, e.id))
                if (e.files > 0) add(appText(R.string.bt_bthistoryscreen_fichiers, e.files))
                add(appText(R.string.bt_bthistoryscreen_ajoute) + fmt.format(Date(e.addedAt)) + if (e.lastAddedAt > e.addedAt + 1000) appText(R.string.bt_bthistoryscreen_puis) + fmt.format(Date(e.lastAddedAt)) else "")
                if (e.metadataAt > 0) add(appText(R.string.bt_bthistoryscreen_liste_fichiers_recue) + fmt.format(Date(e.metadataAt)))
                if (e.finishedAt > 0) add(appText(R.string.bt_bthistoryscreen_termine) + fmt.format(Date(e.finishedAt)))
                if (e.removedAt > 0) add(appText(R.string.bt_bthistoryscreen_supprime_transferts) + fmt.format(Date(e.removedAt)))
                // LD-24: how long it took and the ratio it left with
                fr.lillite.partage.bittorrent.HistoryFilter.downloadTime(e)?.let { add(appText(R.string.bt_bthistoryscreen_duree_telechargement) + fr.lillite.partage.core.Format.eta(it / 1000)) }
                e.finalRatio?.let { add(appText(R.string.bt_bthistoryscreen_ratio_retrait) + "%.2f".format(it)) }
                if (e.savePath.isNotBlank()) add(appText(R.string.bt_bthistoryscreen_dossier, e.savePath))
                add(if (e.hasTorrentFile) appText(R.string.bt_bthistoryscreen_copie_torrent_gardee) else appText(R.string.bt_bthistoryscreen_encore_copie_torrent))
                if (e.isPrivate) add(appText(R.string.bt_bthistoryscreen_torrent_prive_cle))
            }
            lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (e.trackers.isNotEmpty()) {
                Text(appText(R.string.bt_bthistoryscreen_trackers, e.trackers.size), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium)
                e.trackers.forEach { Text(TorrentHistory.shownTracker(it), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (e.webSeeds.isNotEmpty() && !e.isPrivate) {
                Text(appText(R.string.bt_bthistoryscreen_sources_web, e.webSeeds.size), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium)
                e.webSeeds.forEach { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}
