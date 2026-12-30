package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.resumable
import fr.lillite.partage.i18n.appText

@Composable
fun TransfersScreen(vm: MainViewModel, modifier: Modifier) {
    val list by vm.transfers.collectAsState()
    var deleting by remember { mutableStateOf<TransferInfo?>(null) }

    if (list.isEmpty()) {
        Text(appText(R.string.ux_transfersscreen_aucun_transfert_lancez), modifier.padding(16.dp))
        return
    }
    LazyColumn(modifier.fillMaxSize()) {
        item(key = "held") { HeldBanner(vm) }
        items(list.distinctBy { it.network.name + it.id }, key = { it.network.name + it.id }) { t ->
            TransferRow(t, vm) { deleting = t }
            HorizontalDivider()
        }
    }

    deleting?.let { t ->
        var files by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(appText(R.string.ux_transfersscreen_retirer_transfert)) },
            text = {
                Column {
                    Text(t.name)
                    Row(Modifier.checkRow(files) { files = it }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(files, null, RowControl)
                        Text(appText(R.string.ux_transfersscreen_supprimer_aussi_fichiers))
                    }
                }
            },
            confirmButton = { TextButton({ vm.remove(t, files); deleting = null }) { Text(appText(R.string.ux_rssfeedextras_retirer)) } },
            dismissButton = { TextButton({ deleting = null }) { Text(appText(R.string.ux_emuleschedule_annuler)) } },
        )
    }
}

@Composable
internal fun TransferRow(t: TransferInfo, vm: MainViewModel, onDelete: () -> Unit) {
    Column(Modifier.fillMaxWidth().rowPadding(16.dp, 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "${t.network.label} · ${stateLabel(t.state)} · ${Format.size(t.doneBytes)} / ${Format.size(t.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (t.state.resumable && t.state != TransferState.FINISHED) {
                IconButton({ vm.resume(t) }) { Icon(Icons.Default.PlayArrow, appText(R.string.ux_transfersscreen_reprendre)) }
            } else if (t.state != TransferState.FINISHED) {
                IconButton({ vm.pause(t) }) { Icon(Icons.Default.Pause, appText(R.string.ux_transfersscreen_pause)) }
            }
            IconButton(onDelete) { Icon(Icons.Default.Delete, appText(R.string.ux_rssfeedextras_retirer)) }
        }
        LinearProgressIndicator(progress = { t.progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
        Text(
            appText(R.string.ux_transfersscreen_pairs, Format.rate(t.downRate), Format.rate(t.upRate), t.peers) +
                (if (t.seeds > 0 && t.network.name == "BITTORRENT") appText(R.string.ux_transfersscreen_complets, t.seeds) else "") +
                appText(R.string.ux_transfersscreen_reste, Format.eta(t.etaSeconds)),
            style = MaterialTheme.typography.bodySmall,
        )
        t.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

private fun stateLabel(s: TransferState) = when (s) {
    TransferState.QUEUED -> appText(R.string.ux_transfersscreen_file)
    TransferState.METADATA -> appText(R.string.ux_transfersscreen_recherche_metadonnees)
    TransferState.CHECKING -> appText(R.string.ux_transfersscreen_verification)
    TransferState.DOWNLOADING -> appText(R.string.ux_transfersscreen_telechargement)
    TransferState.STALLED -> appText(R.string.ux_transfersscreen_attente_sources)
    TransferState.SEEDING -> appText(R.string.ux_transfersscreen_partage)
    TransferState.PAUSED -> appText(R.string.ux_transfersscreen_pause2)
    TransferState.FINISHED -> appText(R.string.ux_transfersscreen_termine)
    TransferState.ERROR -> appText(R.string.ux_transfersscreen_erreur)
}

/** Says why every transfer is paused (low battery, no charger, Wi-Fi only) and lets the user go on anyway. */
@Composable
internal fun HeldBanner(vm: MainViewModel) {
    val held by vm.held.collectAsState()
    val reason = held ?: return
    androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(appText(R.string.ux_transfersscreen_transferts_pause, reason), Modifier.weight(1f), style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
            androidx.compose.material3.TextButton({ vm.startAnyway() }) { Text(appText(R.string.ux_transfersscreen_demarrer_quand_meme)) }
        }
    }
}
