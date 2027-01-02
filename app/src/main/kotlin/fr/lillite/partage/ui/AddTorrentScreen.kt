package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.AddOptions
import fr.lillite.partage.bittorrent.BtFileTree
import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.bittorrent.TorrentFileEntry
import fr.lillite.partage.bittorrent.TorrentPreview
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText

/** Full-screen add screen: torrent details, files to download, folder, category and options. */
@Composable
fun AddTorrentScreen(vm: MainViewModel, req: MainViewModel.AddRequest) {
    val preview = req.preview
    val files = preview?.files.orEmpty()
    val priorities = remember(preview?.id) {
        mutableStateListOf<FilePriority>().apply { addAll(files.map { if (it.padding) FilePriority.SKIP else FilePriority.NORMAL }) }
    }
    var savePath by remember { mutableStateOf(vm.defaultSavePath()) }
    var category by remember { mutableStateOf("") }
    var tags by remember { mutableStateOf("") }
    var start by remember { mutableStateOf(true) }
    var sequential by remember { mutableStateOf(false) }
    var top by remember { mutableStateOf(false) }
    var skipCheck by remember { mutableStateOf(false) }
    var superSeed by remember { mutableStateOf(false) }
    val categories = remember { vm.bt.meta.categories.toList() }
    // Lot 1b: name and layout (LB-2, LB-3), first/last (LB-4), limits (LB-5), tree (LB-1, LB-20)
    var name by remember(preview?.id) { mutableStateOf(preview?.name.orEmpty()) }
    var layout by remember { mutableStateOf(fr.lillite.partage.bittorrent.BtLayout.Mode.ORIGINAL) }
    var firstLast by remember { mutableStateOf(vm.btSettings().firstLastPiecesFirst) }
    var limits by remember { mutableStateOf(AddLimits()) }
    // Lot 3a: stop and end of this torrent (LC-8, LC-11), presets (LC-13)
    var stop by remember { mutableStateOf<fr.lillite.partage.bittorrent.StopCondition?>(null) }
    var end by remember { mutableStateOf<fr.lillite.partage.bittorrent.EndAction?>(null) }
    val organize = remember { vm.btSettings().organize }
    val tree = remember(preview?.id) { FileTreeState() }
    val treeBuilt = rememberTreeRows(leavesOf(files, priorities), tree)
    val treeRoot = treeBuilt?.first

    Dialog(onDismissRequest = { vm.cancelAdd() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ vm.cancelAdd() }) { Icon(Icons.Default.Close, appText(R.string.bt_addtorrentscreen_annuler)) }
                    Text(appText(R.string.bt_addtorrentscreen_ajouter_torrent), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    val canAdd = req.magnet != null || preview != null
                    val ready = settled(req, canAdd)
                    Button(
                        onClick = {
                            vm.confirmAdd(
                                AddOptions(
                                    // the default folder untouched: the category's folder (LC-3) and the rules (LC-9) may choose
                                    savePath = savePath.trim().ifEmpty { null }?.takeIf { it != vm.defaultSavePath() },
                                    filePriorities = if (preview != null) priorities.toList() else null,
                                    startPaused = !start,
                                    sequential = sequential,
                                    skipHashCheck = skipCheck,
                                    topOfQueue = top,
                                    superSeeding = superSeed,
                                    category = category.trim(),
                                    tags = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
                                    downloadLimit = limits.downKb() * 1024,
                                    uploadLimit = limits.upKb() * 1024,
                                    renames = if (preview != null) {
                                        fr.lillite.partage.bittorrent.BtLayout.renames(
                                            files.map { it.path }, files.map { it.padding }, preview.name, name, layout,
                                        )
                                    } else emptyMap(),
                                    maxConnections = limits.connections(),
                                    maxUploads = limits.uploads(),
                                    firstLast = firstLast.takeIf { it != vm.btSettings().firstLastPiecesFirst },
                                    ratioTarget = limits.ratio(),
                                    seedMinutes = limits.seedMinutes(),
                                    stopCondition = stop,
                                    endAction = end,
                                ),
                            )
                        },
                        enabled = canAdd && ready,
                        modifier = Modifier.padding(end = 8.dp),
                    ) { Text(appText(R.string.bt_addtorrentscreen_ajouter)) }
                }
                if (req.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                // In addition to « Ajouter » : keep the .torrent on the device, share it, copy the magnet.
                val torrentFiles: fr.lillite.partage.TorrentFilesModel = androidx.lifecycle.viewmodel.compose.viewModel()
                TorrentFileChips(
                    act = { goal ->
                        when {
                            preview != null -> torrentFiles.fromBytes(preview.torrentBytes, req.magnet, goal)
                            req.magnet != null && (!req.loading || goal == fr.lillite.partage.TorrentFilesModel.Goal.MAGNET || goal == fr.lillite.partage.TorrentFilesModel.Goal.SEEDBOX) ->
                                torrentFiles.fromLink(req.magnet, req.label, goal)
                            req.loading -> vm.copyMessage(appText(R.string.bt_addtorrentscreen_fichier_torrent_sera))
                        }
                    },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    enabled = preview != null || req.magnet != null,
                )

                LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                    item {
                        Text(preview?.name ?: req.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (preview != null) {
                            val wanted = files.indices.filter { priorities.getOrNull(it) != FilePriority.SKIP }.sumOf { files[it].size }
                            Text(
                                appText(R.string.bt_addtorrentscreen_selectionnes_fichiers_torrent, Format.size(wanted), Format.size(preview.totalSize), files.count { !it.padding }, preview.version) +
                                    if (preview.isPrivate) appText(R.string.bt_addtorrentscreen_prive) else "",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                appText(R.string.bt_addtorrentscreen_pieces_empreinte, preview.pieces, Format.size(preview.pieceLength.toLong()), preview.v1Hash ?: preview.v2Hash),
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        } else if (req.loading) {
                            Text(if (req.magnet == null) appText(R.string.bt_addtorrentscreen_lecture_fichier_torrent) else appText(R.string.bt_addtorrentscreen_recherche_liste_fichiers), style = MaterialTheme.typography.bodySmall)
                        }
                        req.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

                        AddFakeWarnings(organize, preview)
                        AddPresets(organize) { p ->
                            if (p.folder.isNotBlank()) savePath = p.folder
                            if (p.category.isNotBlank()) category = p.category
                            if (p.tags.isNotEmpty()) tags = (tags.split(',').map { it.trim() }.filter { it.isNotEmpty() } + p.tags).distinct().joinToString(", ")
                            sequential = p.sequential; start = !p.startPaused
                            p.firstLast?.let { firstLast = it }
                            limits = limits.copy(
                                down = p.downloadLimitKib.takeIf { it > 0 }?.toString() ?: limits.down,
                                up = p.uploadLimitKib.takeIf { it > 0 }?.toString() ?: limits.up,
                                ratioText = p.ratioTarget?.toString() ?: limits.ratioText,
                                minutes = p.seedMinutes?.toString() ?: limits.minutes,
                            )
                            p.stopCondition?.let { stop = it }
                            p.endAction?.let { end = it }
                        }
                        FolderField(vm, appText(R.string.bt_addtorrentscreen_dossier_destination), savePath, { savePath = it }, Modifier.padding(top = 12.dp))
                        OutlinedTextField(category, { category = it }, label = { Text(appText(R.string.bt_addtorrentscreen_categorie)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        if (categories.isNotEmpty()) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                categories.forEach { c -> AssistChip(onClick = { category = c }, label = { Text(c) }) }
                            }
                        }
                        OutlinedTextField(tags, { tags = it }, label = { Text(appText(R.string.bt_addtorrentscreen_etiquettes_separees_virgules)) }, singleLine = true, modifier = Modifier.fillMaxWidth())

                        Option(appText(R.string.bt_addtorrentscreen_demarrer_tout_suite), start) { start = it }
                        Option(appText(R.string.bt_addtorrentscreen_telechargement_sequentiel_lecture), sequential) { sequential = it }
                        Option(appText(R.string.bt_addtorrentscreen_placer_haut_file), top) { top = it }
                        if (req.magnet == null) Option(appText(R.string.bt_addtorrentscreen_verifier_fichiers_deja), skipCheck) { skipCheck = it }
                        Option(appText(R.string.bt_addtorrentscreen_super_seeding_diffuser), superSeed) { superSeed = it }
                        Option(appText(R.string.bt_addtorrentscreen_premiers_derniers_morceaux), firstLast) { firstLast = it }
                        AddAnonymous(vm, req)
                        if (preview != null) {
                            AddNameAndLayout(name, { name = it }, layout, { layout = it }, savePath, preview)
                            FreeSpaceLine(savePath, preview, priorities)
                        }
                        AddLimitsFields(limits) { limits = it }
                        AddStopAndEnd(stop, { stop = it }, end, { end = it })

                        if (preview != null) {
                            HorizontalDivider(Modifier.padding(vertical = 8.dp))
                            TextAndButtons(buttons = {
                                TextButton({ files.indices.forEach { if (!files[it].padding) priorities[it] = FilePriority.NORMAL } }) { Text(appText(R.string.bt_addtorrentscreen_tout)) }
                                TextButton({ files.indices.forEach { priorities[it] = FilePriority.SKIP } }) { Text(appText(R.string.bt_addtorrentscreen_rien)) }
                            }) { Text(appText(R.string.bt_addtorrentscreen_fichiers), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall) }
                            FileTreeTools(tree, treeRoot)
                        }
                    }
                    if (preview != null && tree.asTree) {
                        fileTreeRows(
                            treeBuilt?.second.orEmpty(), tree,
                            FileTreeActions(
                                check = { folder, file, wanted ->
                                    if (folder != null) {
                                        val next = BtFileTree.withFolderChecked(priorities.toList(), folder, wanted)
                                        next.forEachIndexed { i, p -> if (priorities[i] != p) priorities[i] = p }
                                    } else if (file != null) priorities[file.index] = if (wanted) FilePriority.NORMAL else FilePriority.SKIP
                                },
                                priority = { folder, file, p ->
                                    if (folder != null) {
                                        val next = BtFileTree.withFolderPriority(priorities.toList(), folder, p)
                                        next.forEachIndexed { i, q -> if (priorities[i] != q) priorities[i] = q }
                                    } else if (file != null) priorities[file.index] = p
                                },
                            ),
                        )
                    }
                    if (!tree.asTree || preview == null) itemsIndexed(
                        files.filter { !it.padding }.let { all ->
                            val keep = BtFileTree.flat(leavesOf(all, priorities), tree.sort, tree.query, tree.kinds).map { it.index }
                            val byIndex = all.associateBy { it.index }
                            keep.mapNotNull { byIndex[it] }
                        },
                        key = { _, f -> f.index },
                    ) { _, f ->
                        val p = priorities.getOrElse(f.index) { FilePriority.NORMAL }
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(p != FilePriority.SKIP, { on -> priorities[f.index] = if (on) FilePriority.NORMAL else FilePriority.SKIP }, Modifier.named(f.path.substringAfterLast('/')))
                            Column(Modifier.weight(1f)) {
                                Text(f.path.substringAfterLast('/'), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    Format.size(f.size) + " · " + f.path.substringBeforeLast('/', ""),
                                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (p != FilePriority.SKIP) {
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    p.label,
                                    Modifier.clickable {
                                        priorities[f.index] = when (p) {
                                            FilePriority.NORMAL -> FilePriority.HIGH
                                            FilePriority.HIGH -> FilePriority.MAX
                                            FilePriority.MAX -> FilePriority.LOW
                                            else -> FilePriority.NORMAL
                                        }
                                    }.padding(6.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * LH-14: « Anonyme » through the Tribler tunnels, and how many relays. Never offered for a private
 * torrent; said plainly when the tunnels are off. Its file list is then asked through them too.
 */
@Composable
private fun AddAnonymous(vm: MainViewModel, req: MainViewModel.AddRequest) {
    val bt = remember { vm.btSettings() }
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    if (req.preview?.isPrivate == true) {
        Text(appText(R.string.tribler_anonyme_prive), Modifier.padding(vertical = 2.dp), style = small, color = muted)
        return
    }
    if (!bt.tribler || !bt.triblerTunnels) {
        Text(appText(R.string.tribler_anonyme_coupe), Modifier.padding(vertical = 2.dp), style = small, color = muted)
        return
    }
    Column(Modifier.fillMaxWidth().testTag("ajout-anonyme")) {
        Option(appText(R.string.tribler_anonyme_ajout), req.anonymousHops > 0) { on -> vm.setAddAnonymous(if (on) bt.triblerHops.coerceIn(1, 3) else 0) }
        if (req.anonymousHops > 0) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(appText(R.string.tribler_anonyme_relais), style = small)
                for (n in 1..3) {
                    androidx.compose.material3.FilterChip(
                        selected = req.anonymousHops == n,
                        onClick = { vm.setAddAnonymous(n) },
                        label = { Text("$n") },
                        modifier = Modifier.testTag("ajout-anonyme-$n"),
                    )
                }
            }
            Text(appText(R.string.tribler_anonyme_aide), style = small, color = muted)
        }
    }
}

@Composable
private fun Option(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = onChange).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(value, null)
    }
}

/** The files of the add window as tree leaves, padding files left out. */
internal fun leavesOf(files: List<TorrentFileEntry>, priorities: List<FilePriority>): List<BtFileTree.Leaf> =
    files.filter { !it.padding }.map { BtFileTree.Leaf(it.index, it.path, it.size, priority = priorities.getOrElse(it.index) { FilePriority.NORMAL }) }

/** Limits typed on the add window (LB-5); blank = the general setting. */
data class AddLimits(
    val down: String = "",
    val up: String = "",
    val conns: String = "",
    val slots: String = "",
    val ratioText: String = "",
    val minutes: String = "",
) {
    fun downKb() = down.trim().toIntOrNull()?.coerceIn(0, MAX_KIB) ?: 0
    fun upKb() = up.trim().toIntOrNull()?.coerceIn(0, MAX_KIB) ?: 0
    fun connections() = conns.trim().toIntOrNull()?.takeIf { it > 0 }
    fun uploads() = slots.trim().toIntOrNull()?.takeIf { it > 0 }
    fun ratio() = ratioText.trim().replace(',', '.').toFloatOrNull()?.takeIf { it > 0f }
    fun seedMinutes() = minutes.trim().toIntOrNull()?.takeIf { it > 0 }

    companion object {
        /** KiB/s that still fit in libtorrent's int of bytes per second once multiplied. */
        const val MAX_KIB = Int.MAX_VALUE / 1024
    }
}

@Composable
private fun AddLimitsFields(l: AddLimits, set: (AddLimits) -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = !open }) { Text(if (open) appText(R.string.bt_addtorrentscreen_masquer_limites_torrent) else appText(R.string.bt_addtorrentscreen_limites_torrent_debits)) }
    if (!open) return
    val digits = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
    val decimal = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal)
    Text(appText(R.string.bt_addtorrentscreen_vide_reglage_general), style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(l.down, { set(l.copy(down = it.filter(Char::isDigit))) }, Modifier.weight(1f), label = { Text(appText(R.string.bt_addtorrentscreen_reception)) }, singleLine = true, keyboardOptions = digits)
        OutlinedTextField(l.up, { set(l.copy(up = it.filter(Char::isDigit))) }, Modifier.weight(1f), label = { Text(appText(R.string.bt_addtorrentscreen_envoi)) }, singleLine = true, keyboardOptions = digits)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(l.conns, { set(l.copy(conns = it.filter(Char::isDigit))) }, Modifier.weight(1f), label = { Text(appText(R.string.bt_addtorrentscreen_connexions)) }, singleLine = true, keyboardOptions = digits)
        OutlinedTextField(l.slots, { set(l.copy(slots = it.filter(Char::isDigit))) }, Modifier.weight(1f), label = { Text(appText(R.string.bt_addtorrentscreen_envois_simultanes)) }, singleLine = true, keyboardOptions = digits)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            l.ratioText, { set(l.copy(ratioText = it.filter { c -> c.isDigit() || c == ',' || c == '.' })) }, Modifier.weight(1f),
            label = { Text(appText(R.string.bt_addtorrentscreen_ratio_puis_pause)) }, singleLine = true, keyboardOptions = decimal,
        )
        OutlinedTextField(l.minutes, { set(l.copy(minutes = it.filter(Char::isDigit))) }, Modifier.weight(1f), label = { Text(appText(R.string.bt_addtorrentscreen_partage_minutes)) }, singleLine = true, keyboardOptions = digits)
    }
}

@Composable
private fun AddNameAndLayout(
    name: String,
    setName: (String) -> Unit,
    layout: fr.lillite.partage.bittorrent.BtLayout.Mode,
    setLayout: (fr.lillite.partage.bittorrent.BtLayout.Mode) -> Unit,
    savePath: String,
    preview: TorrentPreview,
) {
    OutlinedTextField(name, setName, label = { Text(appText(R.string.bt_addtorrentscreen_nom_torrent)) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
    Text(appText(R.string.bt_addtorrentscreen_disposition_contenu), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        fr.lillite.partage.bittorrent.BtLayout.Mode.entries.forEach { m ->
            androidx.compose.material3.FilterChip(m == layout, { setLayout(m) }, label = { Text(m.label) })
        }
    }
    val where = remember(savePath, name, layout, preview.id) {
        fr.lillite.partage.bittorrent.BtLayout.preview(savePath, preview.files.map { it.path }, preview.files.map { it.padding }, preview.name, name, layout)
    }
    Text(appText(R.string.bt_addtorrentscreen_arrivera, where), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** LB-6: the space the chosen files need against what is free where they land. */
@android.annotation.SuppressLint("UsableSpace") // the space really free now, not what clearing the caches could give
@Composable
private fun FreeSpaceLine(savePath: String, preview: TorrentPreview, priorities: List<FilePriority>) {
    // DG-63: read off the main thread; the line shows once it is known
    val free by androidx.compose.runtime.produceState(-1L, savePath) {
        value = -1L // never the last folder's while this one is read
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { java.io.File(savePath).let { f -> generateSequence(f) { it.parentFile }.first { it.exists() } }.usableSpace }.getOrDefault(-1L)
        }
    }
    val wanted = preview.files.indices.filter { priorities.getOrNull(it) != FilePriority.SKIP && !preview.files[it].padding }.sumOf { preview.files[it].size }
    val limit by androidx.compose.runtime.produceState<Long?>(null, savePath) {
        value = null
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fr.lillite.partage.core.files.FileLimit.of(java.io.File(savePath)) }
    }
    val largest = preview.files.filterIndexed { i, f -> priorities.getOrNull(i) != FilePriority.SKIP && !f.padding }.maxByOrNull { it.size }
    limit?.takeIf { largest != null && largest.size > it }?.let { max ->
        Text(
            appText(R.string.carte_fichier_trop_grand_texte, largest!!.path.substringAfterLast('/'), Format.size(largest.size), Format.size(max)),
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
        )
    }
    if (free < 0) return
    val short = wanted > free
    Text(
        (if (short) appText(R.string.bt_addtorrentscreen_espace_insuffisant) else appText(R.string.bt_addtorrentscreen_espace_libre)) + appText(R.string.bt_addtorrentscreen_disponibles_necessaires, Format.size(free), Format.size(wanted)),
        color = if (short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
}

/**
 * DG-79: false for a moment when a web page made the sheet open: the page chose that moment, perhaps
 * under a finger that was touching it again and again at the place of « Ajouter ».
 */
@Composable
private fun settled(req: MainViewModel.AddRequest, canAdd: Boolean): Boolean {
    var ready by remember(req.token, canAdd) { mutableStateOf(!req.fromPage) }
    LaunchedEffect(req.token, canAdd) {
        if (!canAdd || !req.fromPage) return@LaunchedEffect
        kotlinx.coroutines.delay(SETTLED_MS)
        ready = true
    }
    return ready
}

private const val SETTLED_MS = 700L
