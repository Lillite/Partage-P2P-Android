package fr.lillite.partage.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtDetail
import fr.lillite.partage.bittorrent.BtFileTree
import fr.lillite.partage.bittorrent.BtRename
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.bittorrent.PeerRow
import fr.lillite.partage.bittorrent.PeerSort
import fr.lillite.partage.bittorrent.StreamServer
import fr.lillite.partage.bittorrent.TorrentReport
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File


@Composable
internal fun PeerTools(state: PeerViewState) {
    Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(state.query, { state.query = it }, Modifier.weight(1f), singleLine = true, label = { Text(appText(R.string.zf_tdf_filtrer_client_adresse)) })
        var open by remember { mutableStateOf(false) }
        Box {
            TextButton({ open = true }) { Text(appText(R.string.zf_tdf_tri, state.by.label)) }
            DropdownMenu(open, { open = false }) {
                PeerSort.By.entries.forEach { b -> DropdownMenuItem({ Text(b.label) }, { state.by = b; open = false }) }
            }
        }
    }
}

/** Host names already looked up, kept while the app runs (LB-19). */
private val hostNames = java.util.concurrent.ConcurrentHashMap<String, String>()

/** I2P peers have no IP address to look up. */
internal fun canLookUpHost(p: PeerRow): Boolean = !p.connection.startsWith("I2P") && !p.address.contains(".i2p") && p.flags.split(' ').none { it == "2" }

@Composable
internal fun PeerCard(vm: MainViewModel, p: PeerRow, close: () -> Unit) {
    var host by remember(p.address) { mutableStateOf(hostNames[peerHost(p.address)]) }
    var looking by remember { mutableStateOf(false) }
    if (looking) {
        androidx.compose.runtime.LaunchedEffect(p.address) {
            // VP-5: no name asked while everything is held; nothing kept, so it can be asked again later
            fr.lillite.partage.core.net.NetGuard.why()?.let { host = it; looking = false; return@LaunchedEffect }
            host = withContext(Dispatchers.IO) {
                runCatching { java.net.InetAddress.getByName(peerHost(p.address)).canonicalHostName }.getOrNull()
                    ?.takeIf { it != peerHost(p.address) } ?: appText(R.string.zf_tdf_aucun_nom)
            }.also { hostNames[peerHost(p.address)] = it }
            looking = false
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(vm.flag(peerHost(p.address)) + p.address, fontFamily = FontFamily.Monospace) },
        text = {
            Column {
                @Composable fun l(k: String, v: String) {
                    if (v.isNotBlank()) Text(appText(R.string.zf_tdf_libelle_valeur, k, v), style = MaterialTheme.typography.bodySmall)
                }
                l(appText(R.string.zf_tdf_client), p.client)
                l(appText(R.string.zf_tdf_connexion), p.connection)
                l(appText(R.string.zf_tdf_chiffrement), p.encryption)
                l(appText(R.string.zf_tdf_trouve), p.source)
                l(appText(R.string.zf_tdf_progression), "${(p.progress * 100).toInt()} %")
                l(appText(R.string.zf_tdf_debits), "↓ ${Format.rate(p.downRate.toLong())} · ↑ ${Format.rate(p.upRate.toLong())}")
                l(appText(R.string.zf_tdf_echange), appText(R.string.zf_tdf_recu_envoye, Format.size(p.downloaded), Format.size(p.uploaded)))
                PeerSort.explain(p.flags).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                // LB-19: the lookup is only made on request (it tells the peer's DNS that we look)
                when {
                    host != null -> l(appText(R.string.zf_tdf_nom_hote), host!!)

                    looking -> Text(appText(R.string.zf_tdf_recherche_nom), style = MaterialTheme.typography.bodySmall)

                    !canLookUpHost(p) -> Unit

                    // through a proxy or I2P, the phone's own DNS would tell who we look at
                    (vm.settings.value.bt ?: vm.btSettings()).proxyType != fr.lillite.partage.bittorrent.ProxyType.NONE -> Unit

                    else -> TextButton({ looking = true }) { Text(appText(R.string.zf_tdf_chercher_nom_hote)) }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.zf_reg_fermer)) } },
        dismissButton = { TextButton({ vm.ban(p.address); close() }) { Text(appText(R.string.zf_tdf_bannir), color = MaterialTheme.colorScheme.error) } },
    )
}

/** Peers sorted and filtered for the list (LB-18). */
internal fun sortedPeers(vm: MainViewModel, peers: List<PeerRow>, state: PeerViewState): List<PeerRow> =
    PeerSort.apply(peers.distinctBy { it.address }, state.by, state.query) { vm.flag(peerHost(it.address)) }

/** LB-21, LB-26: piece range priority and the swarm view, under the existing maps. */
@Composable
internal fun PiecesExtras(vm: MainViewModel, id: String, d: BtDetail) {
    var first by remember { mutableStateOf("") }
    var last by remember { mutableStateOf("") }
    Text(appText(R.string.zf_tdf_priorite_plage_pieces), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmall)
    Text(
        appText(R.string.zf_tdf_pieces_utile_avoir, d.pieces - 1),
        style = MaterialTheme.typography.bodySmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val digits = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
        OutlinedTextField(first, { first = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text(appText(R.string.zf_tdf_de)) }, singleLine = true, keyboardOptions = digits)
        OutlinedTextField(last, { last = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text(appText(R.string.zf_tdf_a)) }, singleLine = true, keyboardOptions = digits)
    }
    val a = first.toIntOrNull()
    val b = last.toIntOrNull()
    val ok = a != null && b != null && a <= b && b < d.pieces
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        listOf(FilePriority.MAX, FilePriority.HIGH, FilePriority.NORMAL, FilePriority.SKIP).forEach { p ->
            TextButton({ vm.background { vm.bt.setPieceRange(id, a!!, b!!, p) }; vm.copyMessage(appText(R.string.zf_tdf_pieces, a, b, p.label.lowercase())) }, enabled = ok) { Text(p.label) }
        }
    }
    // LB-21: pieces with a priority of their own, marked over the torrent
    var prios by remember { mutableStateOf(IntArray(0)) }
    WhileVisible(id, "prios") { while (true) { prios = withContext(Dispatchers.Default) { vm.bt.piecePriorities(id) }; delay(3000) } }
    if (prios.isNotEmpty()) {
        val high = MaterialTheme.colorScheme.tertiary
        val skip = MaterialTheme.colorScheme.outlineVariant
        val normal = MaterialTheme.colorScheme.surfaceVariant
        Text(appText(R.string.zf_tdf_priorites_pieces_haut), style = MaterialTheme.typography.bodySmall)
        Canvas(Modifier.fillMaxWidth().height(16.dp).padding(vertical = 2.dp).semantics { contentDescription = appText(R.string.zf_tdf_carte_priorites_pieces) }) {
            val n = prios.size
            val cells = minOf(n, 600).coerceAtLeast(1)
            val w = size.width / cells
            for (c in 0 until cells) {
                val from = (c.toLong() * n / cells).toInt()
                val to = (((c + 1).toLong() * n / cells).toInt()).coerceAtLeast(from + 1)
                val maxP = (from until to).maxOf { prios[it] }
                val color = when {
                    maxP == 0 -> skip
                    maxP > FilePriority.NORMAL.value -> high
                    else -> normal
                }
                drawRect(color, Offset(c * w, 0f), Size(w + 0.5f, size.height))
            }
        }
    }
    // LB-26: which pieces each connected peer has, sorted by progress
    var swarm by remember { mutableStateOf(emptyList<fr.lillite.partage.bittorrent.SwarmView.Line>()) }
    WhileVisible(id) {
        while (true) { swarm = withContext(Dispatchers.Default) { vm.bt.swarm(id) }; delay(3000) }
    }
    Text(appText(R.string.zf_tdf_essaim_pieces_chaque), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmall)
    if (swarm.isEmpty()) Text(appText(R.string.zf_tdf_aucun_pair_connecte), style = MaterialTheme.typography.bodySmall)
    val done = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.surfaceVariant
    swarm.forEach { line ->
        Text("${fr.lillite.partage.bittorrent.TorrentReport.maskAddress(line.address)} · ${line.client}", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Canvas(Modifier.fillMaxWidth().height(10.dp).padding(bottom = 2.dp).semantics { contentDescription = appText(R.string.zf_tdf_pieces_pair, (line.cells.average() * 100).toInt()) }) {
            val w = size.width / line.cells.size.coerceAtLeast(1)
            line.cells.forEachIndexed { i, v -> drawRect(lerp(empty, done, v), Offset(i * w, 0f), Size(w + 0.5f, size.height)) }
        }
    }
}

/**
 * LB-15, LB-16, LB-23, LB-17, LB-28: the Files tab as a tree, with folder priority, folder rename,
 * batch rename and open/share of a finished file. The flat list of before stays one tap away.
 */
@Composable
internal fun FilesTreeTab(vm: MainViewModel, id: String, t: BtTorrent, d: BtDetail, tree: FileTreeState, flat: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val leaves = remember(d.files) { d.files.map { BtFileTree.Leaf(it.index, it.path, it.size, it.done, it.priority, it.availability) } }
    val built = rememberTreeRows(leaves, tree)
    val root = built?.first
    var renamingFolder by remember { mutableStateOf<String?>(null) }
    var batch by remember { mutableStateOf(false) }
    var tool by remember { mutableStateOf<FileTool?>(null) }
    var media by remember { mutableStateOf<fr.lillite.partage.player.MediaTool?>(null) }
    fr.lillite.partage.player.MediaToolDialog(media) { media = null }
    // LE-36: the finished file a temporary link is being made for
    var linking by remember { mutableStateOf<File?>(null) }
    Column(Modifier.fillMaxSize()) {
        FileTreeTools(tree, root, Modifier.padding(horizontal = 16.dp))
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton({ batch = true }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.zf_tdf_renommer_lot)) }
            TextButton({ tool = FileTool.Order }) { Text(appText(R.string.zf_tdf_ordre_fichiers)) }
            TextButton({ tool = FileTool.Relocate }) { Text(appText(R.string.zf_tdf_donnees_sont_ailleurs)) }
        }
        if (!tree.asTree) { flat(); return@Column }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
            fileTreeRows(
                built?.second.orEmpty(), tree,
                FileTreeActions(
                    check = { folder, file, wanted ->
                        vm.background {
                            val all = vm.bt.filePriorities(id)
                            val next = when {
                                folder != null -> BtFileTree.withFolderChecked(all, folder, wanted)
                                file != null -> all.toMutableList().also { if (file.index < it.size) it[file.index] = if (wanted) FilePriority.NORMAL else FilePriority.SKIP }
                                else -> all
                            }
                            vm.bt.setFilePriorities(id, next)
                        }
                    },
                    priority = { folder, file, p ->
                        vm.background {
                            val all = vm.bt.filePriorities(id)
                            val next = when {
                                folder != null -> BtFileTree.withFolderPriority(all, folder, p)
                                file != null -> all.toMutableList().also { if (file.index < it.size) it[file.index] = p }
                                else -> all
                            }
                            vm.bt.setFilePriorities(id, next)
                        }
                    },
                    folderMenu = { folder, close -> DropdownMenuItem({ Text(appText(R.string.zf_tdf_renommer_dossier)) }, { renamingFolder = folder.path; close() }) },
                    fileMenu = { file, close ->
                        val path = File(t.savePath, file.path)
                        if (file.progress >= 1f) {
                            if (fr.lillite.partage.core.media.SubtitleNeighbours.isMedia(path.name)) {
                                DropdownMenuItem({ Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lecteur_lire)) }, { vm.play(id, file.index, file.path)
                                    close() })
                                // LG-8, LG-9: its facts and a contact sheet without playing it
                                DropdownMenuItem({ Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lecteur_infos_media)) }, {
                                    media = fr.lillite.partage.player.MediaTool(fr.lillite.partage.player.PlayItems.single(path), sheet = false)
                                    close()
                                })
                                DropdownMenuItem({ Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lecteur_planche_menu)) }, {
                                    media = fr.lillite.partage.player.MediaTool(fr.lillite.partage.player.PlayItems.single(path), sheet = true)
                                    close()
                                })
                            }
                            DropdownMenuItem({ Text(appText(R.string.zf_tdf_ouvrir)) }, { fr.lillite.partage.FinishedFiles.open(ctx, path)
                                close() })
                            DropdownMenuItem({ Text(appText(R.string.zf_mvm_partager)) }, { shareFile(ctx, path)
                                close() })
                            DropdownMenuItem({ Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.partage_menu)) }, { linking = path
                                close() })
                        }
                        if (fr.lillite.partage.bittorrent.PartSuffix.remove(file.path).substringAfterLast('.', "").lowercase() in StreamServer.playable) {
                            // « Lire » above already covers a finished file
                            if (file.progress < 1f) DropdownMenuItem({ Text(appText(R.string.zf_tdf_lire_pendant_telechargement)) }, { vm.play(id, file.index, file.path)
                                close() })
                            // LG-15: on a TV of the network, finished or still downloading
                            DropdownMenuItem(
                                { Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.tele_lire_sur)) },
                                { vm.play(id, file.index, file.path, tv = true)
                                    close()
                                },
                                Modifier.testTag("torrent-fichier-tele"),
                            )
                            DropdownMenuItem({ Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lecteur_lire_autre_appli)) }, { vm.playWith(id, file.index, file.path)
                                close() })
                        }
                        FileToolItems(t.savePath, file, close) { tool = it }
                    },
                    showProgress = true,
                ),
            )
        }
    }
    renamingFolder?.let { folder ->
        var name by remember(folder) { mutableStateOf(folder.substringAfterLast('/')) }
        AlertDialog(
            onDismissRequest = { renamingFolder = null },
            title = { Text(appText(R.string.zf_tdf_renommer_dossier2)) },
            text = { OutlinedTextField(name, { name = it }, label = { Text(appText(R.string.zf_tdf_nouveau_nom)) }, singleLine = true) },
            confirmButton = {
                TextButton({
                    val n = name
                    vm.background { vm.copyMessage(appText(R.string.zf_tdf_fichier_renomme, vm.bt.renameFolder(id, folder, n))) }
                    renamingFolder = null
                }, enabled = BtRename.clean(name).isNotEmpty()) { Text(appText(R.string.zf_tdf_renommer)) }
            },
            dismissButton = { TextButton({ renamingFolder = null }) { Text(appText(R.string.zf_reg_annuler)) } },
        )
    }
    if (batch) BatchRenameDialog(vm, id, d) { batch = false }
    tool?.let { FileToolDialog(vm, id, d, t.savePath, it) { tool = null } }
    linking?.let { WebShareDialog(vm, it, t.qbtHash) { linking = null } }
}

private fun shareFile(ctx: Context, file: File) = runCatching {
    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".fichiers", file)
    val i = Intent(Intent.ACTION_SEND).setType(fr.lillite.partage.FinishedFiles.mime(file.name)).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, appText(R.string.zf_mvm_partager)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** LB-23: find and replace in the paths (text or regular expression), with numbering and a preview. */
@Composable
private fun BatchRenameDialog(vm: MainViewModel, id: String, d: BtDetail, close: () -> Unit) {
    var find by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    var regex by remember { mutableStateOf(false) }
    var numbering by remember { mutableStateOf("") }
    val paths = remember(d.files) { d.files.associate { it.index to it.path } }
    val plan = remember(find, replace, regex, numbering, paths) {
        if (find.isEmpty() && '#' !in numbering) BtRename.Plan(emptyList(), null) else BtRename.batch(paths, find, replace, regex, numbering)
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.zf_tdf_renommer_lot2)) },
        text = {
            Column {
                OutlinedTextField(find, { find = it }, label = { Text(appText(R.string.zf_tdf_chercher)) }, singleLine = true)
                OutlinedTextField(replace, { replace = it }, label = { Text(appText(R.string.zf_tdf_remplacer)) }, singleLine = true)
                Row(Modifier.switchRow(regex) { regex = it }, verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.zf_tdf_expression_reguliere), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(regex, null, RowControl)
                }
                OutlinedTextField(numbering, { numbering = it }, label = { Text(appText(R.string.zf_tdf_numeroter_episode_vide)) }, singleLine = true)
                plan.problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Text(appText(R.string.zf_tdf_fichier_changeront, plan.changes.size), style = MaterialTheme.typography.labelMedium)
                plan.changes.take(8).forEach { c ->
                    Text("${c.before.substringAfterLast('/')} → ${c.after.substringAfterLast('/')}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        confirmButton = {
            TextButton({ vm.background { vm.copyMessage(appText(R.string.zf_tdf_fichier_renomme, vm.bt.renameMany(id, plan))) }; close() }, enabled = plan.problem == null && plan.changes.isNotEmpty()) {
                Text(appText(R.string.zf_tdf_renommer))
            }
        },
        dismissButton = { TextButton(close) { Text(appText(R.string.zf_reg_annuler)) } },
    )
}
