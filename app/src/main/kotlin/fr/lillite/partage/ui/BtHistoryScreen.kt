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
import fr.lillite.partage.bittorrent.BtHistoryEntry
import fr.lillite.partage.bittorrent.TorrentHistory
import fr.lillite.partage.bittorrent.TorrentOrigin
import fr.lillite.partage.core.Format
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
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("magnet", TorrentHistory.shareMagnet(e)))
        vm.say(if (e.isPrivate) "Magnet copié (sans la clé personnelle du tracker privé)" else "Magnet copié")
    }

    fun share(e: BtHistoryEntry) {
        val text = e.name.ifBlank { e.id } + "\n" + TorrentHistory.shareMagnet(e)
        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Partager le torrent"))
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.Default.Close, "Fermer") }
                    Text("Historique BitTorrent (${all.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton({ clearing = true }, enabled = all.isNotEmpty()) { Text("Tout effacer") }
                }
                OutlinedTextField(
                    query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
                    placeholder = { Text("Nom, empreinte, tracker ou source") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Close, "Effacer") } },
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
                                if (all.isEmpty()) "Aucun torrent pour l'instant. Chaque torrent ajouté (recherche, DHT, lien, fichier, RSS…) est gardé ici, même après sa suppression."
                                else "Aucun torrent ne correspond à la recherche.",
                                Modifier.padding(16.dp),
                            )
                        }
                    }
                    items(list, key = { it.id }) { e ->
                        val here = e.id.lowercase() in present
                        Column(Modifier.fillMaxWidth().clickable { open = if (open == e.id) null else e.id }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(e.name.ifBlank { "Nom inconnu (${e.id.take(12)}…)" }, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        listOfNotNull(
                                            e.size.takeIf { it > 0 }?.let { Format.size(it) },
                                            originLine(e),
                                            "privé".takeIf { e.isPrivate },
                                            when {
                                                here -> "dans les transferts"
                                                e.removedAt > 0 -> "supprimé le " + fmt.format(Date(e.removedAt))
                                                else -> null
                                            },
                                        ).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                IconButton({ removing = e }) { Icon(Icons.Default.Delete, "Effacer de l'historique") }
                            }
                            Row {
                                TextButton({ vm.btHistoryAddAgain(e.id) }, enabled = !here) { Text(if (here) "Déjà ajouté" else "Ajouter de nouveau") }
                                TextButton({ copy(e) }) { Text("Copier") }
                                TextButton({ share(e) }) { Text("Partager") }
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
            title = { Text("Effacer cette ligne de l'historique ?") },
            text = { Text("« ${e.name.ifBlank { e.id }} » : le torrent et ses fichiers ne sont pas touchés, seule la ligne (et la copie de son .torrent) est effacée.") },
            confirmButton = { TextButton({ vm.btHistoryRemove(e.id); removing = null }) { Text("Effacer") } },
            dismissButton = { TextButton({ removing = null }) { Text("Annuler") } },
        )
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("Effacer tout l'historique BitTorrent ?") },
            text = { Text("${all.size} ligne(s). Les torrents en cours et les fichiers restent ; seule la liste (et les copies des .torrent) est effacée.") },
            confirmButton = { TextButton({ vm.btHistoryClear(); clearing = false }) { Text("Tout effacer") } },
            dismissButton = { TextButton({ clearing = false }) { Text("Annuler") } },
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
                e.v1Hash?.let { add("Empreinte v1 : $it") }
                e.v2Hash?.let { add("Empreinte v2 : $it") }
                if (e.v1Hash == null && e.v2Hash == null) add("Empreinte : ${e.id}")
                if (e.files > 0) add("Fichiers : ${e.files}")
                add("Ajouté le " + fmt.format(Date(e.addedAt)) + if (e.lastAddedAt > e.addedAt + 1000) ", puis le " + fmt.format(Date(e.lastAddedAt)) else "")
                if (e.metadataAt > 0) add("Liste des fichiers reçue le " + fmt.format(Date(e.metadataAt)))
                if (e.finishedAt > 0) add("Terminé le " + fmt.format(Date(e.finishedAt)))
                if (e.removedAt > 0) add("Supprimé des transferts le " + fmt.format(Date(e.removedAt)))
                // LD-24: how long it took and the ratio it left with
                fr.lillite.partage.bittorrent.HistoryFilter.downloadTime(e)?.let { add("Durée du téléchargement : " + fr.lillite.partage.core.Format.eta(it / 1000)) }
                e.finalRatio?.let { add("Ratio au retrait : " + "%.2f".format(it)) }
                if (e.savePath.isNotBlank()) add("Dossier : ${e.savePath}")
                add(if (e.hasTorrentFile) "Copie du .torrent gardée : il peut être rajouté même si plus personne n'a la liste des fichiers" else "Pas encore de copie du .torrent (la liste des fichiers n'est jamais arrivée)")
                if (e.isPrivate) add("Torrent privé : la clé personnelle du tracker n'est jamais affichée, copiée ni partagée")
            }
            lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (e.trackers.isNotEmpty()) {
                Text("Trackers (${e.trackers.size})", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium)
                e.trackers.forEach { Text(TorrentHistory.shownTracker(it), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (e.webSeeds.isNotEmpty() && !e.isPrivate) {
                Text("Sources web (${e.webSeeds.size})", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium)
                e.webSeeds.forEach { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}
