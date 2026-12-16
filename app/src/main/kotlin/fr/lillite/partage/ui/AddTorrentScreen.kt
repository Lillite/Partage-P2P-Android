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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.bittorrent.AddOptions
import fr.lillite.partage.bittorrent.BtFileTree
import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.bittorrent.TorrentFileEntry
import fr.lillite.partage.bittorrent.TorrentPreview
import fr.lillite.partage.core.Format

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
                    IconButton({ vm.cancelAdd() }) { Icon(Icons.Default.Close, "Annuler") }
                    Text("Ajouter un torrent", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    val canAdd = req.magnet != null || preview != null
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
                        enabled = canAdd,
                        modifier = Modifier.padding(end = 8.dp),
                    ) { Text("Ajouter") }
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
                            req.loading -> vm.copyMessage("Le fichier .torrent sera prêt dès que la liste des fichiers aura été reçue des pairs")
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
                                "${Format.size(wanted)} sélectionnés sur ${Format.size(preview.totalSize)} · ${files.count { !it.padding }} fichiers · " +
                                    "torrent ${preview.version}" + if (preview.isPrivate) " · privé" else "",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                "${preview.pieces} pièces de ${Format.size(preview.pieceLength.toLong())} · empreinte ${preview.v1Hash ?: preview.v2Hash}",
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        } else if (req.loading) {
                            Text(if (req.magnet == null) "Lecture du fichier .torrent…" else "Recherche de la liste des fichiers auprès des pairs…", style = MaterialTheme.typography.bodySmall)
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
                        FolderField(vm, "Dossier de destination", savePath, { savePath = it }, Modifier.padding(top = 12.dp))
                        OutlinedTextField(category, { category = it }, label = { Text("Catégorie") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        if (categories.isNotEmpty()) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                categories.forEach { c -> AssistChip(onClick = { category = c }, label = { Text(c) }) }
                            }
                        }
                        OutlinedTextField(tags, { tags = it }, label = { Text("Étiquettes (séparées par des virgules)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                        Option("Démarrer tout de suite", start) { start = it }
                        Option("Téléchargement séquentiel (lecture pendant le téléchargement)", sequential) { sequential = it }
                        Option("Placer en haut de la file d'attente", top) { top = it }
                        if (req.magnet == null) Option("Ne pas vérifier les fichiers déjà présents", skipCheck) { skipCheck = it }
                        Option("Super-seeding (pour diffuser un fichier qu'on est seul à avoir)", superSeed) { superSeed = it }
                        Option("Premiers et derniers morceaux d'abord (aperçu plus tôt)", firstLast) { firstLast = it }
                        if (preview != null) {
                            AddNameAndLayout(name, { name = it }, layout, { layout = it }, savePath, preview)
                            FreeSpaceLine(savePath, preview, priorities)
                        }
                        AddLimitsFields(limits) { limits = it }
                        AddStopAndEnd(stop, { stop = it }, end, { end = it })

                        if (preview != null) {
                            HorizontalDivider(Modifier.padding(vertical = 8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Fichiers", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                TextButton({ files.indices.forEach { if (!files[it].padding) priorities[it] = FilePriority.NORMAL } }) { Text("Tout") }
                                TextButton({ files.indices.forEach { priorities[it] = FilePriority.SKIP } }) { Text("Rien") }
                            }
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
                            Checkbox(p != FilePriority.SKIP, { on -> priorities[f.index] = if (on) FilePriority.NORMAL else FilePriority.SKIP })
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

@Composable
private fun Option(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(value, onChange)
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
    TextButton({ open = !open }) { Text(if (open) "Masquer les limites de ce torrent" else "Limites de ce torrent (débits, connexions, partage)") }
    if (!open) return
    val digits = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
    val decimal = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal)
    Text("Vide = réglage général.", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(l.down, { set(l.copy(down = it.filter(Char::isDigit))) }, Modifier.weight(1f), label = { Text("Réception (Ko/s)") }, singleLine = true, keyboardOptions = digits)
        OutlinedTextField(l.up, { set(l.copy(up = it.filter(Char::isDigit))) }, Modifier.weight(1f), label = { Text("Envoi (Ko/s)") }, singleLine = true, keyboardOptions = digits)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(l.conns, { set(l.copy(conns = it.filter(Char::isDigit))) }, Modifier.weight(1f), label = { Text("Connexions") }, singleLine = true, keyboardOptions = digits)
        OutlinedTextField(l.slots, { set(l.copy(slots = it.filter(Char::isDigit))) }, Modifier.weight(1f), label = { Text("Envois simultanés") }, singleLine = true, keyboardOptions = digits)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(l.ratioText, { set(l.copy(ratioText = it.filter { c -> c.isDigit() || c == ',' || c == '.' })) }, Modifier.weight(1f), label = { Text("Ratio puis pause") }, singleLine = true, keyboardOptions = decimal)
        OutlinedTextField(l.minutes, { set(l.copy(minutes = it.filter(Char::isDigit))) }, Modifier.weight(1f), label = { Text("Partage (minutes)") }, singleLine = true, keyboardOptions = digits)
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
    OutlinedTextField(name, setName, label = { Text("Nom du torrent") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
    Text("Disposition du contenu", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        fr.lillite.partage.bittorrent.BtLayout.Mode.entries.forEach { m ->
            androidx.compose.material3.FilterChip(m == layout, { setLayout(m) }, label = { Text(m.label) })
        }
    }
    val where = remember(savePath, name, layout, preview.id) {
        fr.lillite.partage.bittorrent.BtLayout.preview(savePath, preview.files.map { it.path }, preview.files.map { it.padding }, preview.name, name, layout)
    }
    Text("Arrivera dans : $where", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** LB-6: the space the chosen files need against what is free where they land. */
@Composable
private fun FreeSpaceLine(savePath: String, preview: TorrentPreview, priorities: List<FilePriority>) {
    val free = remember(savePath) { runCatching { java.io.File(savePath).let { f -> generateSequence(f) { it.parentFile }.first { it.exists() } }.usableSpace }.getOrDefault(-1L) }
    val wanted = preview.files.indices.filter { priorities.getOrNull(it) != FilePriority.SKIP && !preview.files[it].padding }.sumOf { preview.files[it].size }
    if (free < 0) return
    val short = wanted > free
    Text(
        (if (short) "Espace insuffisant : " else "Espace libre : ") + "${Format.size(free)} disponibles, ${Format.size(wanted)} nécessaires",
        color = if (short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
}
