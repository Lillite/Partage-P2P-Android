@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtDetail
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.bittorrent.StreamServer
import fr.lillite.partage.bittorrent.PeerFlags
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

// Lot 1b (LB-30): Graphique, Journal and Avancé come after the five tabs of before.
private val tabs = listOf("Infos", "Fichiers", "Pairs", "Trackers", "Pièces", "Graphique", "Journal", "Avancé")

/** Full-screen detail of one torrent: Infos, Files, Peers, Trackers, Pieces. Refreshed every second. */
@Composable
fun TorrentDetailScreen(vm: MainViewModel, id: String, onClose: () -> Unit, onDelete: () -> Unit, onCategory: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) { TorrentDetailPane(vm, id, onClose, onDelete, onCategory) }
    }
}

/**
 * The detail of one torrent: in its own full-screen window on a phone, beside the list on a wide
 * screen (LF-9). [onClose] closes the window, or empties the side pane.
 */
@Composable
fun TorrentDetailPane(vm: MainViewModel, id: String, onClose: () -> Unit, onDelete: () -> Unit, onCategory: () -> Unit, modifier: Modifier = Modifier) {
    val torrents by vm.torrents.collectAsState()
    val t = torrents.firstOrNull { it.id == id }
    var detail by remember(id) { mutableStateOf<BtDetail?>(null) }
    var tab by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    val torrentFiles: fr.lillite.partage.TorrentFilesModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val adv = rememberAdvanced(vm, id)
    val tree = remember(id) { FileTreeState() }
    val peerView = remember(id) { PeerViewState() }

    WhileVisible(id) {
        while (true) {
            detail = withContext(Dispatchers.Default) { runCatching { vm.bt.detail(id) }.getOrNull() }
            delay(1000)
        }
    }

    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") }
            Text(t?.name ?: "Torrent", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            // LA-17: on which network this torrent finds its peers, when I2P is on
            val badgeOn = btBadgeShown(vm.settings.collectAsState().value)
            if (t != null && badgeOn) {
                Text(btBadge(t, true).label, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
            }
            if (t != null) {
                if (t.state == TransferState.PAUSED || t.state == TransferState.FINISHED) {
                    IconButton({ vm.background { vm.bt.resume(id) } }) { Icon(Icons.Default.PlayArrow, "Reprendre") }
                } else {
                    IconButton({ vm.background { vm.bt.pause(id) } }) { Icon(Icons.Default.Pause, "Pause") }
                }
            }
            IconButton({ onClose(); onDelete() }) { Icon(Icons.Default.Delete, "Supprimer") }
            androidx.compose.foundation.layout.Box {
                IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Plus d'actions") }
                DropdownMenu(menu, { menu = false }) {
                    fun item(label: String, action: () -> Unit) = @Composable { DropdownMenuItem({ Text(label) }, { action(); menu = false }) }
                    item("Forcer le démarrage") { vm.background { vm.bt.forceStart(id) } }()
                    item(if (t?.sequential == true) "Désactiver le séquentiel" else "Téléchargement séquentiel") { val s = t?.sequential != true; vm.background { vm.bt.setSequential(id, s) } }()
                    item("Revérifier les fichiers") { vm.background { vm.bt.recheck(id) } }()
                    item("Réannoncer") { vm.background { vm.bt.reannounce(id) } }()
                    item("Haut de la file") { vm.background { vm.bt.queueTop(id) } }()
                    item("Bas de la file") { vm.background { vm.bt.queueBottom(id) } }()
                    item("Enregistrer le fichier .torrent…") { torrentFiles.fromTransfer(id, t?.name ?: "Torrent", fr.lillite.partage.TorrentFilesModel.Goal.SAVE) }()
                    item("Partager le fichier .torrent…") { torrentFiles.fromTransfer(id, t?.name ?: "Torrent", fr.lillite.partage.TorrentFilesModel.Goal.SHARE) }()
                    item("Envoyer à ma seedbox…") { torrentFiles.fromTransfer(id, t?.name ?: "Torrent", fr.lillite.partage.TorrentFilesModel.Goal.SEEDBOX) }()
                    item("Limites de débit…") { dialog = "limits" }()
                    item("Déplacer les fichiers…") { dialog = "move" }()
                    item("Catégorie et étiquettes…") { onClose(); onCategory() }()
                    item("Copier le lien magnet court") {
                        (detail?.magnetShort ?: detail?.magnet)?.let {
                            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("magnet", it))
                            vm.copyMessage("Lien magnet court copié (trackers du torrent et 20 meilleurs trackers publics)")
                        }
                    }()
                    item("Copier le lien magnet complet") {
                        detail?.magnet?.let {
                            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("magnet", it))
                            vm.copyMessage("Lien magnet complet copié (tous les trackers)")
                        }
                    }()
                    // Lot 1b: QR code (LB-7), more values to copy (LB-8)
                    item("Code QR du lien magnet…") { dialog = "qr" }()
                    // LF-6: trackers, web seeds, comment… of its .torrent
                    item(stringResource(R.string.lf_editer_menu)) { dialog = "edit" }()
                    CopyMenuItems(vm, t, detail) { menu = false }
                }
            }
        }
        PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            // LF-8: « Semblables » after the eight tabs of before
            (tabs + stringResource(R.string.lf_semblables)).forEachIndexed { i, name -> Tab(tab == i, { tab = i }, text = { Text(name) }) }
        }
        val d = detail
        if (t == null || d == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else KeptPages(tab) { shown ->
            when (shown) {
                0 -> InfoTab(t, d) { InfoExtras(vm, t, d, adv) }
                1 -> FilesTreeTab(vm, id, t, d, tree) { FilesTab(vm, id, d) }
                2 -> PeersTab(vm, id, d, peerView)
                3 -> TrackersTab(vm, id, d)
                4 -> PiecesTab(d) { PiecesExtras(vm, id, d) }
                5 -> GraphTab(vm, id)
                6 -> JournalTab(vm, id)
                7 -> AdvancedTab(adv)
                else -> SimilarTab(vm, id)
            }
        }
    }

    when (dialog) {
        "edit" -> TorrentEditDialog(vm, id) { dialog = null }
        "limits" -> {
            var down by remember { mutableStateOf("") }
            var up by remember { mutableStateOf("") }
            var conns by remember { mutableStateOf("") }
            var slots by remember { mutableStateOf("") }
            // this torrent's own ratio and time, shown so that they can be kept, changed or emptied
            val own = remember(id) { vm.bt.shareLimits(id) }
            var ratio by remember { mutableStateOf(own.first?.toString().orEmpty()) }
            var minutes by remember { mutableStateOf(own.second?.toString().orEmpty()) }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text("Limites de ce torrent") },
                text = {
                    Column {
                        OutlinedTextField(down, { down = it.filter(Char::isDigit) }, label = { Text("Réception max. (Kio/s, vide = illimité)") }, singleLine = true)
                        OutlinedTextField(up, { up = it.filter(Char::isDigit) }, label = { Text("Envoi max. (Kio/s, vide = illimité)") }, singleLine = true)
                        OutlinedTextField(conns, { conns = it.filter(Char::isDigit) }, label = { Text("Connexions max. (vide = réglage général)") }, singleLine = true)
                        // LB-14, LB-5
                        OutlinedTextField(slots, { slots = it.filter(Char::isDigit) }, label = { Text("Envois simultanés max. (vide = réglage général)") }, singleLine = true)
                        OutlinedTextField(ratio, { ratio = it.filter { c -> c.isDigit() || c == ',' || c == '.' } }, label = { Text("Ratio puis pause (vide = réglage général)") }, singleLine = true)
                        OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit) }, label = { Text("Partage max. en minutes (vide = réglage général)") }, singleLine = true)
                        Text("Un ratio ou une durée générale plus basse arrête aussi ce torrent.", style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = {
                    TextButton({
                        val d = (down.toIntOrNull() ?: 0).coerceIn(0, AddLimits.MAX_KIB) * 1024; val u = (up.toIntOrNull() ?: 0).coerceIn(0, AddLimits.MAX_KIB) * 1024; val c = conns.toIntOrNull()
                        val sl = slots.toIntOrNull()
                        val r = ratio.replace(',', '.').toFloatOrNull()?.takeIf { it > 0f }
                        val m = minutes.toIntOrNull()?.takeIf { it > 0 }
                        vm.background {
                            vm.bt.setLimits(id, d, u, c, sl)
                            vm.bt.setShareLimits(id, r, m)
                        }
                        dialog = null
                    }) { Text("Appliquer") }
                },
                dismissButton = { TextButton({ dialog = null }) { Text("Annuler") } },
            )
        }
        "qr" -> {
            val d = detail
            if (d != null) MagnetQrDialog(d) { dialog = null } else LaunchedEffect(Unit) { dialog = null }
        }
        "move" -> {
            FolderBrowserDialog(
                vm = vm,
                title = "Déplacer les fichiers vers…",
                start = t?.savePath,
                close = { dialog = null },
                pick = { f -> val p = f.absolutePath; vm.background { vm.bt.move(id, p) }; dialog = null },
            )
        }
    }
}

@Composable
private fun Line(label: String, value: String) {
    // LB-8: a long press copies the value
    val ctx = LocalContext.current
    val copy = {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, value))
        android.widget.Toast.makeText(ctx, "$label copié", android.widget.Toast.LENGTH_SHORT).show()
    }
    Row(
        Modifier.fillMaxWidth()
            .pointerInput(label, value) { detectTapGestures(onLongPress = { copy() }) }
            // TalkBack: a « Copier » action instead of a button on every line
            .semantics(mergeDescendants = true) { customActions = listOf(CustomAccessibilityAction("Copier") { copy(); true }) }
            .padding(vertical = 3.dp),
    ) {
        Text(label, Modifier.width(150.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
}

private fun date(ms: Long) = if (ms <= 0) "—" else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))
private fun duration(s: Long): String = when {
    s < 60 -> "$s s"
    s < 3600 -> "${s / 60} min"
    s < 86400 -> "${s / 3600} h ${(s % 3600) / 60} min"
    else -> "${s / 86400} j ${(s % 86400) / 3600} h"
}

@Composable
private fun InfoTab(t: BtTorrent, d: BtDetail, extras: @Composable () -> Unit = {}) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Text("${(t.progress * 100).toInt()} % · ${torrentStateLabel(t.state)}", fontWeight = FontWeight.SemiBold)
            LinearProgressIndicator(progress = { t.progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
            Line("Taille voulue", "${Format.size(t.wantedDone)} / ${Format.size(t.totalWanted)} (total ${Format.size(t.totalSize)})")
            Line("Débits", "↓ ${Format.rate(t.downRate)} · ↑ ${Format.rate(t.upRate)}")
            Line("Temps restant", if (t.progress >= 1f) "terminé" else Format.eta(t.etaSeconds))
            Line("Pairs connectés", "${t.peers} dont ${t.seeds} complets")
            Line("Essaim", "${t.totalSeedsInSwarm} complets · ${t.totalPeersInSwarm} pairs connus · ${d.connectCandidates} à contacter")
            Line("Disponibilité", "%.2f copies".format(d.distributedCopies))
            Line("Reçu / envoyé", "${Format.size(t.downloadedTotal)} / ${Format.size(t.uploadedTotal)}")
            Line("Ratio", "%.3f".format(t.ratio))
            Line("Temps actif", duration(t.activeSeconds) + " (dont partage ${duration(t.seedingSeconds)})")
            Line("Vu complet", if (d.lastSeenComplete > 0) date(d.lastSeenComplete * 1000) else "jamais")
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Line("Pièces", "${d.piecesHave} / ${d.pieces} de ${Format.size(d.pieceLength.toLong())}")
            Line("Version", when { d.v1Hash != null && d.v2Hash != null -> "hybride (v1 + v2)"; d.v2Hash != null -> "v2"; else -> "v1" })
            d.v1Hash?.let { Line("Empreinte v1", it) }
            d.v2Hash?.let { Line("Empreinte v2", it) }
            Line("Privé", if (t.isPrivate) "oui (DHT, PEX et LSD coupés)" else "non")
            Line("Dossier", t.savePath)
            Line("File d'attente", if (t.queuePosition >= 0) "n° ${t.queuePosition + 1}" else "hors file")
            Line("Catégorie", t.category.ifBlank { "—" })
            Line("Étiquettes", t.tags.joinToString().ifBlank { "—" })
            Line("Ajouté le", date(t.addedAt))
            Line("Terminé le", date(t.completedAt))
            t.error?.let { Line("Erreur", it) }
            extras()
        }
    }
}

@Composable
private fun FilesTab(vm: MainViewModel, id: String, d: BtDetail) {
    var renaming by remember { mutableStateOf<Int?>(null) }
    LazyColumn(Modifier.fillMaxSize()) {
        items(d.files, key = { it.index }) { f ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.path.substringAfterLast('/'), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${Format.size(f.done)} / ${Format.size(f.size)} · ${(f.progress * 100).toInt()} %", style = MaterialTheme.typography.bodySmall)
                    }
                    var open by remember { mutableStateOf(false) }
                    androidx.compose.foundation.layout.Box {
                        Text(f.priority.label, Modifier.clickable { open = true }.padding(8.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                        DropdownMenu(open, { open = false }) {
                            FilePriority.entries.forEach { p ->
                                DropdownMenuItem({ Text(p.label) }, {
                                    val i = f.index
                                    vm.background {
                                        val all = vm.bt.filePriorities(id).toMutableList()
                                        if (i < all.size) { all[i] = p; vm.bt.setFilePriorities(id, all) }
                                    }
                                    open = false
                                })
                            }
                            DropdownMenuItem({ Text("Renommer…") }, { renaming = f.index; open = false })
                            if (f.path.substringAfterLast('.', "").lowercase() in StreamServer.playable) {
                                DropdownMenuItem({ Text("Lire pendant le téléchargement") }, { vm.play(id, f.index, f.path); open = false })
                            }
                        }
                    }
                }
                LinearProgressIndicator(progress = { f.progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
            HorizontalDivider()
        }
    }
    renaming?.let { idx ->
        val f = d.files.firstOrNull { it.index == idx } ?: return@let
        var name by remember { mutableStateOf(f.path) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Renommer le fichier") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Chemin dans le torrent") }) },
            confirmButton = { TextButton({ val n = name.trim(); vm.background { vm.bt.renameFile(id, idx, n) }; renaming = null }, enabled = name.isNotBlank() && !name.contains("..")) { Text("Renommer") } },
            dismissButton = { TextButton({ renaming = null }) { Text("Annuler") } },
        )
    }
}

/** Address without the port: "1.2.3.4:6881" → "1.2.3.4", "[2001:db8::1]:6881" → "2001:db8::1". */
internal fun peerHost(address: String): String =
    if (address.startsWith("[")) address.substringAfter('[').substringBefore(']') else address.substringBeforeLast(':')

@Composable
private fun PeersTab(vm: MainViewModel, id: String, d: BtDetail, view: PeerViewState = PeerViewState()) {
    var adding by remember { mutableStateOf(false) }
    var legend by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.padding(horizontal = 8.dp)) {
                TextButton({ adding = true }) { Text("Ajouter un pair") }
                TextButton({ legend = true }) { Text("Légende des drapeaux") }
            }
            PeerTools(view)
        }
        if (d.peers.isEmpty()) item { Text("Aucun pair connecté.", Modifier.padding(16.dp)) }
        items(sortedPeers(vm, d.peers, view), key = { it.address }) { p ->
            Column(Modifier.fillMaxWidth().clickable { view.card = p.address }.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(vm.flag(peerHost(p.address)) + p.address, Modifier.weight(1f), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Text("${(p.progress * 100).toInt()} %", style = MaterialTheme.typography.bodySmall)
                    Text("Bannir", Modifier.clickable { vm.ban(p.address) }.padding(start = 12.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }
                Text(
                    listOf(p.client, p.connection, p.encryption, p.source).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "↓ ${Format.rate(p.downRate.toLong())} · ↑ ${Format.rate(p.upRate.toLong())} · reçu ${Format.size(p.downloaded)} · envoyé ${Format.size(p.uploaded)}" +
                        if (p.flags.isNotEmpty()) " · ${p.flags}" else "",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            HorizontalDivider()
        }
    }
    if (adding) {
        var addr by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Ajouter un pair") },
            text = { OutlinedTextField(addr, { addr = it.trim() }, label = { Text("adresse:port (ex. 192.168.1.20:6881)") }, singleLine = true) },
            confirmButton = {
                TextButton({
                    val host = addr.substringBeforeLast(':').trim('[', ']')
                    addr.substringAfterLast(':').toIntOrNull()?.let { p -> vm.background { vm.bt.connectPeer(id, host, p) } }
                    adding = false
                }, enabled = addr.substringAfterLast(':', "").toIntOrNull() != null) { Text("Connecter") }
            },
            dismissButton = { TextButton({ adding = false }) { Text("Annuler") } },
        )
    }
    view.card?.let { a -> d.peers.firstOrNull { it.address == a }?.let { p -> PeerCard(vm, p) { view.card = null } } }
    if (legend) {
        AlertDialog(
            onDismissRequest = { legend = false },
            title = { Text("Drapeaux des pairs") },
            text = { Column { PeerFlags.legend.forEach { (k, v) -> Text("$k : $v", style = MaterialTheme.typography.bodySmall) } } },
            confirmButton = { TextButton({ legend = false }) { Text("Fermer") } },
        )
    }
}

@Composable
private fun TrackersTab(vm: MainViewModel, id: String, d: BtDetail) {
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    var seedAdding by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.padding(horizontal = 8.dp)) {
                TextButton({ adding = true }) { Text("Ajouter des trackers") }
                TextButton({ seedAdding = true }) { Text("Ajouter un web seed") }
                // LD-2: ask every tracker for its counts now (BEP 48 scrape)
                TextButton({ vm.background { vm.bt.scrape(id) } }) { Text("Interroger") }
            }
            BtTrackerCounts.Summary(d.trackers)
            val added = d.trackers.count { it.addedByApp }
            if (added > 0 || d.restingTrackers > 0) {
                Text(
                    "$added tracker(s) public(s) ajouté(s) par l'appli" +
                        if (d.restingTrackers > 0) " · ${d.restingTrackers} au repos pour ce torrent (ils ne connaissent personne ; retour dans 24 h, ou tout de suite si le torrent manque de pairs)" else "",
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(d.trackers.distinctBy { it.url }, key = { it.url }) { tr ->
            Column(Modifier.fillMaxWidth().clickable { editing = tr.url }.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(tr.url, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                val state = when {
                    tr.updating -> "annonce en cours"
                    tr.working -> "fonctionne"
                    tr.fails > 0 -> "échec ×${tr.fails}"
                    else -> "pas encore contacté"
                }
                Text(
                    "Niveau ${tr.tier} · $state" + (if (tr.addedByApp) " · ajouté par l'appli" else "") + (tr.nextAnnounceIn?.let { " · prochaine annonce dans ${duration(it)}" } ?: "") +
                        if (tr.message.isNotBlank()) " · ${tr.message}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (!tr.working && tr.fails > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BtTrackerCounts.Line(tr)
            }
            HorizontalDivider()
        }
        if (d.webSeeds.isNotEmpty()) {
            item { Text("Web seeds", Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall) }
            items(d.webSeeds.distinct(), key = { "ws:$it" }) { ws ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(ws, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton({ vm.background { vm.bt.removeWebSeed(id, ws) } }) { Text("Retirer") }
                }
            }
        }
        item {
            Text(
                "Sources sans tracker : DHT, PEX et découverte locale (LSD) selon les réglages ; jamais pour un torrent privé.",
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    if (adding) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Ajouter des trackers") },
            text = { OutlinedTextField(text, { text = it }, label = { Text("Une adresse par ligne (udp://, https://)") }, minLines = 4) },
            confirmButton = {
                TextButton({
                    val urls = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    vm.background { vm.copyMessage("${urls.count { vm.bt.addTracker(id, it) }} tracker(s) ajouté(s)") }
                    adding = false
                }) { Text("Ajouter") }
            },
            dismissButton = { TextButton({ adding = false }) { Text("Annuler") } },
        )
    }
    editing?.let { url ->
        var text by remember { mutableStateOf(url) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Tracker") },
            text = { OutlinedTextField(text, { text = it.trim() }, label = { Text("Adresse") }) },
            confirmButton = { TextButton({ val u = url; val tx = text; vm.background { vm.bt.editTracker(id, u, tx) }; editing = null }) { Text("Modifier") } },
            dismissButton = {
                Row {
                    TextButton({ val u = url; vm.background { vm.bt.removeTracker(id, u) }; editing = null }) { Text("Supprimer", color = MaterialTheme.colorScheme.error) }
                    TextButton({ editing = null }) { Text("Annuler") }
                }
            },
        )
    }
    if (seedAdding) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { seedAdding = false },
            title = { Text("Ajouter un web seed") },
            text = { OutlinedTextField(text, { text = it.trim() }, label = { Text("https://…") }, singleLine = true) },
            confirmButton = { TextButton({ val tx = text; vm.background { vm.bt.addWebSeed(id, tx) }; seedAdding = false }, enabled = text.startsWith("http")) { Text("Ajouter") } },
            dismissButton = { TextButton({ seedAdding = false }) { Text("Annuler") } },
        )
    }
}

@Composable
private fun PiecesTab(d: BtDetail, extras: @Composable () -> Unit = {}) {
    val done = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.surfaceVariant
    val rare = MaterialTheme.colorScheme.error
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Text("${d.piecesHave} pièces reçues sur ${d.pieces}", fontWeight = FontWeight.SemiBold)
            Text("Pièces reçues (chaque case regroupe plusieurs pièces)", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
            Canvas(Modifier.fillMaxWidth().height(48.dp).padding(vertical = 4.dp)) {
                val n = d.pieceMap.size.coerceAtLeast(1)
                val w = size.width / n
                d.pieceMap.forEachIndexed { i, v -> drawRect(lerp(empty, done, v), Offset(i * w, 0f), Size(w + 0.5f, size.height)) }
            }
            Text("Disponibilité chez les pairs (rouge : aucun pair connecté ne l'a)", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
            Canvas(Modifier.fillMaxWidth().height(48.dp).padding(vertical = 4.dp)) {
                val n = d.availabilityMap.size.coerceAtLeast(1)
                val w = size.width / n
                val max = (d.availabilityMap.maxOrNull() ?: 1).coerceAtLeast(1)
                d.availabilityMap.forEachIndexed { i, v ->
                    val c = if (v == 0) rare else lerp(empty, done, v.toFloat() / max)
                    drawRect(c, Offset(i * w, 0f), Size(w + 0.5f, size.height))
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Copies disponibles dans l'essaim : %.2f".format(d.distributedCopies), style = MaterialTheme.typography.bodySmall)
            extras()
        }
    }
}
