@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package fr.lillite.partage.ui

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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.TextOut
import fr.lillite.partage.bittorrent.BtDetail
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.bittorrent.PeerFlags
import fr.lillite.partage.bittorrent.StreamServer
import fr.lillite.partage.bittorrent.WebTorrentShare
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.resumable
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

// Lot 1b (LB-30): Graphique, Journal and Avancé come after the five tabs of before.
private val tabs: List<String>
    get() = listOf(
        appText(R.string.bt_torrentdetailscreen_infos), appText(R.string.bt_addtorrentscreen_fichiers), appText(R.string.bt_btstatstab_pairs), appText(R.string.bt_btautomationscreen_trackers),
        appText(R.string.bt_torrentdetailscreen_pieces), appText(R.string.bt_torrentdetailscreen_graphique), appText(R.string.bt_bittorrentscreen_journal), appText(R.string.bt_torrentdetailscreen_avance),
    )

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
    // the editor stays open when the screen turns, for this torrent only; the others lose what is typed: closed
    var dialog by androidx.compose.runtime.key(id) {
        rememberSaveable(saver = Saver({ s -> s.value.takeIf { it == "edit" } }, { mutableStateOf<String?>(it) })) { mutableStateOf<String?>(null) }
    }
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
            IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, appText(R.string.bt_torrentdetailscreen_retour)) }
            Text(t?.name ?: appText(R.string.bt_torrentdetailscreen_torrent), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            // LA-17: on which network this torrent finds its peers, when I2P is on
            val badgeOn = btBadgeShown(vm.settings.collectAsState().value)
            if (t != null && badgeOn) {
                Text(btBadge(t, true).label, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
            }
            if (t != null) {
                if (t.state.resumable) {
                    IconButton({ vm.background { vm.bt.resume(id) } }) { Icon(Icons.Default.PlayArrow, appText(R.string.bt_btrows_reprendre)) }
                } else {
                    IconButton({ vm.background { vm.bt.pause(id) } }) { Icon(Icons.Default.Pause, appText(R.string.bt_btrows_pause)) }
                }
            }
            IconButton({ onClose(); onDelete() }) { Icon(Icons.Default.Delete, appText(R.string.bt_seedboxui_supprimer)) }
            androidx.compose.foundation.layout.Box {
                IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, appText(R.string.bt_torrentdetailscreen_plus_actions)) }
                DropdownMenu(menu, { menu = false }) {
                    fun item(label: String, action: () -> Unit) = @Composable { DropdownMenuItem({ Text(label) }, { action(); menu = false }) }
                    item(appText(R.string.bt_torrentdetailscreen_forcer_demarrage)) { vm.background { vm.bt.forceStart(id) } }()
                    val seqLabel = if (t?.sequential == true) appText(R.string.bt_torrentdetailscreen_desactiver_sequentiel) else appText(R.string.bt_seedboxui_telechargement_sequentiel)
                    item(seqLabel) { val s = t?.sequential != true; vm.background { vm.bt.setSequential(id, s) } }()
                    item(appText(R.string.bt_torrentdetailscreen_reverifier_fichiers)) { vm.background { vm.bt.recheck(id) } }()
                    item(appText(R.string.bt_torrentdetailscreen_reannoncer)) { vm.background { vm.bt.reannounce(id) } }()
                    item(appText(R.string.bt_torrentdetailscreen_haut_file)) { vm.background { vm.bt.queueTop(id) } }()
                    item(appText(R.string.bt_torrentdetailscreen_bas_file)) { vm.background { vm.bt.queueBottom(id) } }()
                    item(appText(R.string.bt_torrentdetailscreen_enregistrer_fichier_torrent)) { torrentFiles.fromTransfer(id, t?.name ?: appText(R.string.bt_torrentdetailscreen_torrent), fr.lillite.partage.TorrentFilesModel.Goal.SAVE) }()
                    item(appText(R.string.bt_torrentdetailscreen_partager_fichier_torrent)) { torrentFiles.fromTransfer(id, t?.name ?: appText(R.string.bt_torrentdetailscreen_torrent), fr.lillite.partage.TorrentFilesModel.Goal.SHARE) }()
                    item(appText(R.string.bt_torrentdetailscreen_envoyer_seedbox)) { torrentFiles.fromTransfer(id, t?.name ?: appText(R.string.bt_torrentdetailscreen_torrent), fr.lillite.partage.TorrentFilesModel.Goal.SEEDBOX) }()
                    item(appText(R.string.bt_torrentdetailscreen_limites_debit)) { dialog = "limits" }()
                    item(appText(R.string.bt_torrentdetailscreen_deplacer_fichiers)) { dialog = "move" }()
                    item(appText(R.string.bt_torrentdetailscreen_categorie_etiquettes)) { onClose(); onCategory() }()
                    item(appText(R.string.bt_torrentdetailscreen_copier_lien_magnet)) {
                        (detail?.magnetShort ?: detail?.magnet)?.let {
                            if (TextOut.copy(ctx, appText(R.string.bt_bthistoryscreen_magnet), it)) vm.copyMessage(appText(R.string.bt_torrentdetailscreen_lien_magnet_court))
                        }
                    }()
                    item(appText(R.string.bt_torrentdetailscreen_copier_lien_magnet2)) {
                        detail?.magnet?.let {
                            if (TextOut.copy(ctx, appText(R.string.bt_bthistoryscreen_magnet), it)) vm.copyMessage(appText(R.string.bt_torrentdetailscreen_lien_magnet_complet))
                        }
                    }()
                    // Lot 1b: QR code (LB-7), more values to copy (LB-8)
                    item(appText(R.string.bt_torrentdetailscreen_code_lien_magnet)) { dialog = "qr" }()
                    // LF-6: trackers, web seeds, comment… of its .torrent
                    item(stringResource(R.string.lf_editer_menu)) { dialog = "edit" }()
                    CopyMenuItems(vm, t, detail) { menu = false }
                }
            }
        }
        PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            // LF-8: « Semblables » after the eight tabs of before; LF-20: the torrent's BiglyBT chat room last
            (tabs + stringResource(R.string.lf_semblables) + appText(R.string.chat_bt_onglet)).forEachIndexed { i, name -> Tab(tab == i, { tab = i }, text = { Text(name) }) }
        }
        val d = detail
        if (t == null || d == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else KeptPages(tab) { shown ->
            when (shown) {
                0 -> InfoTab(t, d, { vm.openSettings("mesures") }) { InfoExtras(vm, t, d, adv) }
                1 -> FilesTreeTab(vm, id, t, d, tree) { FilesTab(vm, id, d) }
                2 -> PeersTab(vm, id, d, peerView)
                3 -> TrackersTab(vm, id, d)
                4 -> PiecesTab(d) { PiecesExtras(vm, id, d) }
                5 -> GraphTab(vm, id)
                6 -> JournalTab(vm, id)
                7 -> AdvancedTab(adv)
                8 -> SimilarTab(vm, id)
                else -> BtChatTab(vm, id)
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
                title = { Text(appText(R.string.bt_torrentdetailscreen_limites_torrent)) },
                text = {
                    Column {
                        OutlinedTextField(down, { down = it.filter(Char::isDigit) }, label = { Text(appText(R.string.bt_torrentdetailscreen_reception_max_kio)) }, singleLine = true)
                        OutlinedTextField(up, { up = it.filter(Char::isDigit) }, label = { Text(appText(R.string.bt_torrentdetailscreen_envoi_max_kio)) }, singleLine = true)
                        OutlinedTextField(conns, { conns = it.filter(Char::isDigit) }, label = { Text(appText(R.string.bt_torrentdetailscreen_connexions_max_vide)) }, singleLine = true)
                        // LB-14, LB-5
                        OutlinedTextField(slots, { slots = it.filter(Char::isDigit) }, label = { Text(appText(R.string.bt_torrentdetailscreen_envois_simultanes_max)) }, singleLine = true)
                        OutlinedTextField(ratio, { ratio = it.filter { c -> c.isDigit() || c == ',' || c == '.' } }, label = { Text(appText(R.string.bt_torrentdetailscreen_ratio_puis_pause)) }, singleLine = true)
                        OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit) }, label = { Text(appText(R.string.bt_torrentdetailscreen_partage_max_minutes)) }, singleLine = true)
                        Text(appText(R.string.bt_torrentdetailscreen_ratio_duree_generale), style = MaterialTheme.typography.bodySmall)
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
                    }) { Text(appText(R.string.bt_torrentdetailscreen_appliquer)) }
                },
                dismissButton = { TextButton({ dialog = null }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
            )
        }
        "qr" -> {
            val d = detail
            if (d != null) MagnetQrDialog(d) { dialog = null } else LaunchedEffect(Unit) { dialog = null }
        }
        "move" -> {
            FolderBrowserDialog(
                vm = vm,
                title = appText(R.string.bt_torrentdetailscreen_deplacer_fichiers_vers),
                start = t?.savePath,
                close = { dialog = null },
                pick = { f -> val p = f.absolutePath; vm.background { if (!vm.bt.move(id, p)) vm.copyMessage(appText(R.string.deplacement_refuse_journal)) }; dialog = null },
            )
        }
    }
}

@Composable
private fun Line(label: String, value: String) {
    // LB-8: a long press copies the value
    val ctx = LocalContext.current
    val copy = {
        if (TextOut.copy(ctx, label, value)) {
            android.widget.Toast.makeText(ctx, appText(R.string.bt_torrentdetailextras_copie, label), android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    Row(
        Modifier.fillMaxWidth()
            .pointerInput(label, value) { detectTapGestures(onLongPress = { copy() }) }
            // TalkBack: a « Copier » action instead of a button on every line
            .semantics(mergeDescendants = true) { customActions = listOf(CustomAccessibilityAction(appText(R.string.bt_bthistoryscreen_copier)) { copy(); true }) }
            .padding(vertical = 3.dp),
    ) {
        Text(label, Modifier.width(150.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
}

private fun date(ms: Long) = if (ms <= 0) "—" else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))
private fun duration(s: Long): String = when {
    s < 60 -> "$s s"
    s < 3600 -> appText(R.string.bt_torrentdetailscreen_min, s / 60)
    s < 86400 -> appText(R.string.bt_torrentdetailscreen_min2, s / 3600, (s % 3600) / 60)
    else -> appText(R.string.bt_torrentdetailscreen_jours, s / 86400, (s % 86400) / 3600)
}

@Composable
private fun InfoTab(t: BtTorrent, d: BtDetail, measure: () -> Unit, extras: @Composable () -> Unit = {}) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Text(appText(R.string.bt_pourcent, (t.progress * 100).toInt()) + " · " + torrentStateLabel(t.state), fontWeight = FontWeight.SemiBold)
            LinearProgressIndicator(progress = { t.progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
            Line(appText(R.string.bt_torrentdetailscreen_taille_voulue), appText(R.string.bt_torrentdetailscreen_total, Format.size(t.wantedDone), Format.size(t.totalWanted), Format.size(t.totalSize)))
            Line(appText(R.string.bt_btstatstab_debits), "↓ ${Format.rate(t.downRate)} · ↑ ${Format.rate(t.upRate)}")
            Line(appText(R.string.bt_torrentdetailscreen_temps_restant), if (t.progress >= 1f) appText(R.string.bt_torrentdetailscreen_termine) else Format.eta(t.etaSeconds))
            d.brake?.let { Line(appText(R.string.bt_torrentdetailscreen_ce_qui_freine), it.text) }
            StorageBrakeNote(d.brake, t.savePath, measure)
            Line(appText(R.string.bt_btstatstab_pairs_connectes), appText(R.string.bt_torrentdetailscreen_dont_complets, t.peers, t.seeds))
            // RS-28: how many of them came from browsers (WebRTC)
            WebTorrentShare.of(d.peers.map { it.connection }).let { w ->
                val share = appText(R.string.bt_torrentdetailscreen_part_webtorrent, w.webTorrent, w.peers, w.percent)
                Line(appText(R.string.bt_torrentdetailscreen_pairs_webtorrent), share)
            }
            Line(appText(R.string.bt_torrentdetailscreen_essaim), appText(R.string.bt_torrentdetailscreen_complets_pairs_connus, t.totalSeedsInSwarm, t.totalPeersInSwarm, d.connectCandidates))
            Line(appText(R.string.bt_torrentdetailscreen_disponibilite), appText(R.string.bt_torrentdetailscreen_copies, "%.2f".format(d.distributedCopies)))
            Line(appText(R.string.bt_torrentdetailscreen_recu_envoye), "${Format.size(t.downloadedTotal)} / ${Format.size(t.uploadedTotal)}")
            Line(appText(R.string.bt_btstatstab_ratio), "%.3f".format(t.ratio))
            Line(appText(R.string.bt_torrentdetailscreen_temps_actif), duration(t.activeSeconds) + appText(R.string.bt_torrentdetailscreen_dont_partage, duration(t.seedingSeconds)))
            Line(appText(R.string.bt_torrentdetailscreen_complet), if (d.lastSeenComplete > 0) date(d.lastSeenComplete * 1000) else appText(R.string.bt_torrentdetailscreen_jamais))
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Line(appText(R.string.bt_torrentdetailscreen_pieces), appText(R.string.bt_torrentdetailscreen_pieces_de, d.piecesHave, d.pieces, Format.size(d.pieceLength.toLong())))
            Line(appText(R.string.bt_torrentdetailscreen_version), when { d.v1Hash != null && d.v2Hash != null -> appText(R.string.bt_torrentdetailscreen_hybride); d.v2Hash != null -> "v2"; else -> "v1" })
            d.v1Hash?.let { Line(appText(R.string.bt_torrentdetailscreen_empreinte), it) }
            d.v2Hash?.let { Line(appText(R.string.bt_torrentdetailscreen_empreinte2), it) }
            Line(appText(R.string.bt_torrentdetailscreen_prive), if (t.isPrivate) appText(R.string.bt_torrentdetailscreen_oui_dht_pex) else appText(R.string.bt_btdhttab_non))
            // LH-17: through the Tribler tunnels or in the clear
            Line(appText(R.string.tribler_anonyme_ligne), if (t.anonymousHops > 0) appText(R.string.tribler_anonyme_badge, t.anonymousHops) else appText(R.string.bt_btdhttab_non))
            Line(appText(R.string.bt_torrentdetailscreen_dossier), t.savePath)
            Line(appText(R.string.bt_torrentdetailscreen_file_attente), if (t.queuePosition >= 0) appText(R.string.bt_torrentdetailscreen_numero, t.queuePosition + 1) else appText(R.string.bt_torrentdetailscreen_hors_file))
            Line(appText(R.string.bt_addtorrentscreen_categorie), t.category.ifBlank { "—" })
            Line(appText(R.string.bt_torrentdetailscreen_etiquettes), t.tags.joinToString().ifBlank { "—" })
            Line(appText(R.string.bt_torrentdetailscreen_ajoute), date(t.addedAt))
            Line(appText(R.string.bt_torrentdetailscreen_termine2), date(t.completedAt))
            t.error?.let { Line(appText(R.string.bt_torrentdetailscreen_erreur), it) }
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
                        Text("${Format.size(f.done)} / ${Format.size(f.size)} · " + appText(R.string.bt_pourcent, (f.progress * 100).toInt()), style = MaterialTheme.typography.bodySmall)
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
                            DropdownMenuItem({ Text(appText(R.string.bt_torrentdetailscreen_renommer)) }, { renaming = f.index; open = false })
                            if (f.path.substringAfterLast('.', "").lowercase() in StreamServer.playable) {
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentdetailscreen_lire_pendant_telechargement)) }, { vm.play(id, f.index, f.path)
                                    open = false })
                                DropdownMenuItem({ Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lecteur_lire_autre_appli)) }, { vm.playWith(id, f.index, f.path)
                                    open = false })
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
            title = { Text(appText(R.string.bt_torrentdetailscreen_renommer_fichier)) },
            text = { OutlinedTextField(name, { name = it }, label = { Text(appText(R.string.bt_torrentdetailscreen_chemin_torrent)) }) },
            confirmButton = {
                TextButton({
                    val n = name.trim()
                    vm.background { if (!vm.bt.renameFile(id, idx, n)) vm.copyMessage(appText(R.string.renommage_refuse_journal)) }
                    renaming = null
                }, enabled = name.isNotBlank() && !name.contains("..")) { Text(appText(R.string.bt_torrentdetailscreen_renommer2)) }
            },
            dismissButton = { TextButton({ renaming = null }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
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
                TextButton({ adding = true }) { Text(appText(R.string.bt_torrentdetailscreen_ajouter_pair)) }
                TextButton({ legend = true }) { Text(appText(R.string.bt_torrentdetailscreen_legende_drapeaux)) }
            }
            PeerTools(view)
        }
        if (d.peers.isEmpty()) item { Text(appText(R.string.bt_torrentdetailscreen_aucun_pair_connecte), Modifier.padding(16.dp)) }
        itemsByKey(sortedPeers(vm, d.peers, view), key = { it.address }) { p ->
            Column(Modifier.fillMaxWidth().clickable { view.card = p.address }.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(vm.flag(peerHost(p.address)) + p.address, Modifier.weight(1f), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Text(appText(R.string.bt_pourcent, (p.progress * 100).toInt()), style = MaterialTheme.typography.bodySmall)
                    Text(appText(R.string.bt_btpeerstab_bannir), Modifier.clickable { vm.ban(p.address) }.padding(start = 12.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }
                Text(
                    listOf(p.client, p.connection, p.encryption, p.source).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    appText(R.string.bt_torrentdetailscreen_recu_envoye2, Format.rate(p.downRate.toLong()), Format.rate(p.upRate.toLong()), Format.size(p.downloaded), Format.size(p.uploaded)) +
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
            title = { Text(appText(R.string.bt_torrentdetailscreen_ajouter_pair)) },
            text = { OutlinedTextField(addr, { addr = it.trim() }, label = { Text(appText(R.string.bt_torrentdetailscreen_adresse_port)) }, singleLine = true) },
            confirmButton = {
                TextButton({
                    val host = addr.substringBeforeLast(':').trim('[', ']')
                    addr.substringAfterLast(':').toIntOrNull()?.let { p -> vm.background { vm.bt.connectPeer(id, host, p) } }
                    adding = false
                }, enabled = addr.substringAfterLast(':', "").toIntOrNull() != null) { Text(appText(R.string.bt_torrentdetailscreen_connecter)) }
            },
            dismissButton = { TextButton({ adding = false }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
        )
    }
    view.card?.let { a -> d.peers.firstOrNull { it.address == a }?.let { p -> PeerCard(vm, p) { view.card = null } } }
    if (legend) {
        AlertDialog(
            onDismissRequest = { legend = false },
            title = { Text(appText(R.string.bt_torrentdetailscreen_drapeaux_pairs)) },
            text = { Column { PeerFlags.legend.forEach { (k, v) -> Text("$k : $v", style = MaterialTheme.typography.bodySmall) } } },
            confirmButton = { TextButton({ legend = false }) { Text(appText(R.string.bt_bittorrentscreen_fermer)) } },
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
                TextButton({ adding = true }) { Text(appText(R.string.bt_torrentdetailscreen_ajouter_trackers)) }
                TextButton({ seedAdding = true }) { Text(appText(R.string.bt_torrentdetailscreen_ajouter_web_seed)) }
                // LD-2: ask every tracker for its counts now (BEP 48 scrape)
                TextButton({ vm.background { vm.bt.scrape(id) } }) { Text(appText(R.string.bt_torrentdetailscreen_interroger)) }
            }
            BtTrackerCounts.Summary(d.trackers)
            val added = d.trackers.count { it.addedByApp }
            if (added > 0 || d.restingTrackers > 0) {
                Text(
                    appText(R.string.bt_torrentdetailscreen_tracker_public_ajoute, added) +
                        if (d.restingTrackers > 0) appText(R.string.bt_torrentdetailscreen_repos_torrent_ils, d.restingTrackers) else "",
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(d.trackers.distinctBy { it.url }, key = { it.url }) { tr ->
            Column(Modifier.fillMaxWidth().clickable { editing = tr.url }.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(tr.url, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                val state = when {
                    tr.updating -> appText(R.string.bt_torrentdetailscreen_annonce_cours)
                    tr.working -> appText(R.string.bt_torrentdetailscreen_fonctionne)
                    tr.fails > 0 -> appText(R.string.bt_torrentdetailscreen_echec, tr.fails)
                    else -> appText(R.string.bt_torrentdetailscreen_encore_contacte)
                }
                Text(
                    appText(R.string.bt_torrentdetailscreen_niveau, tr.tier, state) + (if (tr.addedByApp) appText(R.string.bt_torrentdetailscreen_ajoute_appli) else "") +
                        (tr.nextAnnounceIn?.let { appText(R.string.bt_torrentdetailscreen_prochaine_annonce, duration(it)) } ?: "") +
                        if (tr.message.isNotBlank()) " · ${tr.message}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (!tr.working && tr.fails > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BtTrackerCounts.Line(tr)
            }
            HorizontalDivider()
        }
        if (d.webSeeds.isNotEmpty()) {
            item { Text(appText(R.string.bt_torrentdetailscreen_web_seeds), Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall) }
            items(d.webSeeds.distinct(), key = { "ws:$it" }) { ws ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(ws, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton({ vm.background { vm.bt.removeWebSeed(id, ws) } }) { Text(appText(R.string.bt_btautomationparts_retirer)) }
                }
            }
        }
        item {
            Text(
                appText(R.string.bt_torrentdetailscreen_sources_sans_tracker),
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    if (adding) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(appText(R.string.bt_torrentdetailscreen_ajouter_trackers)) },
            text = { OutlinedTextField(text, { text = it }, label = { Text(appText(R.string.bt_torrentdetailscreen_adresse_ligne_udp)) }, minLines = 4) },
            confirmButton = {
                TextButton({
                    val urls = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    vm.background { vm.copyMessage(appText(R.string.bt_torrentdetailscreen_tracker_ajoute, urls.count { vm.bt.addTracker(id, it) })) }
                    adding = false
                }) { Text(appText(R.string.bt_addtorrentscreen_ajouter)) }
            },
            dismissButton = { TextButton({ adding = false }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
        )
    }
    editing?.let { url ->
        var text by remember { mutableStateOf(url) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(appText(R.string.bt_torrentdetailscreen_tracker)) },
            text = { OutlinedTextField(text, { text = it.trim() }, label = { Text(appText(R.string.bt_torrentdetailscreen_adresse)) }) },
            confirmButton = { TextButton({ val u = url; val tx = text; vm.background { vm.bt.editTracker(id, u, tx) }; editing = null }) { Text(appText(R.string.bt_torrentdetailscreen_modifier)) } },
            dismissButton = {
                Row {
                    TextButton({ val u = url; vm.background { vm.bt.removeTracker(id, u) }; editing = null }) { Text(appText(R.string.bt_seedboxui_supprimer), color = MaterialTheme.colorScheme.error) }
                    TextButton({ editing = null }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) }
                }
            },
        )
    }
    if (seedAdding) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { seedAdding = false },
            title = { Text(appText(R.string.bt_torrentdetailscreen_ajouter_web_seed)) },
            text = { OutlinedTextField(text, { text = it.trim() }, label = { Text("https://…") }, singleLine = true) },
            confirmButton = { TextButton({ val tx = text; vm.background { vm.bt.addWebSeed(id, tx) }; seedAdding = false }, enabled = text.startsWith("http")) { Text(appText(R.string.bt_addtorrentscreen_ajouter)) } },
            dismissButton = { TextButton({ seedAdding = false }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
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
            Text(appText(R.string.bt_torrentdetailscreen_pieces_recues, d.piecesHave, d.pieces), fontWeight = FontWeight.SemiBold)
            Text(appText(R.string.bt_torrentdetailscreen_pieces_recues_chaque), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
            // AL-11: each map in one sentence
            val map = appText(R.string.al_carte_pieces, d.piecesHave, d.pieces)
            Canvas(Modifier.fillMaxWidth().height(48.dp).padding(vertical = 4.dp).semantics { contentDescription = map }) {
                val n = d.pieceMap.size.coerceAtLeast(1)
                val w = size.width / n
                d.pieceMap.forEachIndexed { i, v -> drawRect(lerp(empty, done, v), Offset(i * w, 0f), Size(w + 0.5f, size.height)) }
            }
            Text(appText(R.string.bt_torrentdetailscreen_disponibilite_chez_pairs), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
            val missing = d.availabilityMap.count { it == 0 }
            val spread = appText(R.string.al_carte_disponibilite, d.availabilityMap.size, missing, "%.2f".format(d.distributedCopies))
            Canvas(Modifier.fillMaxWidth().height(48.dp).padding(vertical = 4.dp).semantics { contentDescription = spread }) {
                val n = d.availabilityMap.size.coerceAtLeast(1)
                val w = size.width / n
                val max = (d.availabilityMap.maxOrNull() ?: 1).coerceAtLeast(1)
                d.availabilityMap.forEachIndexed { i, v ->
                    val c = if (v == 0) rare else lerp(empty, done, v.toFloat() / max)
                    drawRect(c, Offset(i * w, 0f), Size(w + 0.5f, size.height))
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(appText(R.string.bt_torrentdetailscreen_copies_disponibles_essaim, "%.2f".format(d.distributedCopies)), style = MaterialTheme.typography.bodySmall)
            extras()
        }
    }
}
