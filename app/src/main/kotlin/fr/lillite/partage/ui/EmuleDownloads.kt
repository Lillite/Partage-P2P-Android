package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.Format
import fr.lillite.partage.ed2k.AddOptions
import fr.lillite.partage.ed2k.DownloadStatus
import fr.lillite.partage.ed2k.Ed2kCategory
import fr.lillite.partage.ed2k.Ed2kDownload
import fr.lillite.partage.ed2k.Ed2kPriority
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private enum class Ed2kStateFilter(val label: String) {
    ALL("Tous"), RUNNING("En cours"), WAITING("En file"), PAUSED("En pause"), DONE("Terminés");

    fun accepts(d: Ed2kDownload) = when (this) {
        ALL -> true
        RUNNING -> !d.finished && d.status == DownloadStatus.ACTIVE
        WAITING -> !d.finished && d.status == DownloadStatus.QUEUED
        PAUSED -> !d.finished && (d.status == DownloadStatus.PAUSED || d.status == DownloadStatus.STOPPED)
        DONE -> d.finished
    }
}

private enum class Sort(val label: String, val comparator: Comparator<Ed2kDownload>) {
    ADDED("Ajout", compareBy { it.added }),
    NAME("Nom", compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }),
    PROGRESS("Progression", compareByDescending { it.progress }),
    SPEED("Vitesse", compareByDescending { it.downRate }),
    SOURCES("Sources", compareByDescending { it.sources }),
    PRIORITY("Priorité", compareByDescending { it.effectivePriority.value }),
    SIZE("Taille", compareByDescending { it.size }),
    REMAINING("Restant", compareBy { it.size - it.done }),
}

/** eMule › Transferts: filters by category and state, sort, multi-select, part bars. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Ed2kDownloadsTab(vm: MainViewModel) {
    val all by vm.ed2kDownloads.collectAsState()
    val categories by vm.ed2kCategories.collectAsState()
    var category by rememberSaveable { mutableStateOf(-1) }
    var state by rememberSaveable { mutableStateOf(Ed2kStateFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(Sort.ADDED) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var detail by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }

    val list = all.filter { (category < 0 || it.category == category) && state.accepts(it) }.sortedWith(sort.comparator)
    val selecting = selected.isNotEmpty()

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (selecting) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ selected = emptySet() }) { Icon(Icons.Default.Close, "Fin de la sélection") }
                        Text("${selected.size} choisi(s)", Modifier.weight(1f))
                        IconButton({ vm.ed2kResume(selected) }) { Icon(Icons.Default.PlayArrow, "Reprendre") }
                        IconButton({ vm.ed2kPause(selected) }) { Icon(Icons.Default.Pause, "Pause") }
                        IconButton({ dialog = "delete" }) { Icon(Icons.Default.Delete, "Retirer") }
                        Box {
                            IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Plus d'actions") }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text("Tout sélectionner") }, { selected = list.map { it.id }.toSet(); menu = false })
                                DropdownMenuItem({ Text("Arrêter (oublie les sources)") }, { vm.ed2kStop(selected); menu = false })
                                DropdownMenuItem({ Text("Priorité automatique") }, { vm.ed2kPriority(selected, null); menu = false })
                                Ed2kPriority.entries.reversed().forEach { p ->
                                    DropdownMenuItem({ Text("Priorité ${p.label.lowercase()}") }, { vm.ed2kPriority(selected, p); menu = false })
                                }
                                DropdownMenuItem({ Text("Catégorie…") }, { dialog = "category"; menu = false })
                                DropdownMenuItem({ Text("Renommer en série…") }, { dialog = "rename"; menu = false })
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(category < 0, { category = -1 }, label = { Text("Toutes catégories") })
                categories.filter { it.id != 0 }.forEach { c ->
                    FilterChip(category == c.id, { category = if (category == c.id) -1 else c.id }, label = { Text(c.name) })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Ed2kStateFilter.entries.forEach { f ->
                        val n = all.count { (category < 0 || it.category == category) && f.accepts(it) }
                        FilterChip(state == f, { state = f }, label = { Text("${f.label} ($n)") })
                    }
                }
                Box {
                    IconButton({ sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Trier") }
                    DropdownMenu(sortMenu, { sortMenu = false }) {
                        Sort.entries.forEach { s ->
                            DropdownMenuItem({ Text((if (s == sort) "✓ " else "") + s.label) }, { sort = s; sortMenu = false })
                        }
                        HorizontalDivider()
                        DropdownMenuItem({ Text("Historique") }, { dialog = "history"; sortMenu = false })
                        DropdownMenuItem({ Text("Catégories…") }, { dialog = "categories"; sortMenu = false })
                        DropdownMenuItem({ Text("Retirer les terminés de la liste") }, { vm.ed2kClearFinished(); sortMenu = false })
                    }
                }
            }
            // EM-25: one bubble, at the first eMule download, never again
            val tipSeen by vm.settings.collectAsState()
            if (all.isNotEmpty() && !tipSeen.emuleFirstDownloadTip) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().padding(8.dp), shape = MaterialTheme.shapes.medium) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Les fichiers eMule démarrent parfois lentement : les sources arrivent en quelques minutes, c'est normal.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton({ vm.update { it.copy(emuleFirstDownloadTip = true) } }) { Text("Compris") }
                    }
                }
            }
            if (list.isEmpty()) {
                Text(
                    if (all.isEmpty()) "Aucun téléchargement eMule. Cherche un fichier dans l'onglet Recherche (filtre eMule) ou ajoute un lien ed2k avec le bouton +."
                    else "Aucun téléchargement avec ces filtres.",
                    Modifier.padding(16.dp),
                )
                // EM-24: three ways to start, while there is no eMule download at all
                if (all.isEmpty()) EmuleFirstSteps(vm)
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(list, key = { it.id }) { d ->
                        val isSel = d.id in selected
                        val paused = d.status == fr.lillite.partage.ed2k.DownloadStatus.PAUSED || d.status == fr.lillite.partage.ed2k.DownloadStatus.STOPPED
                        // swipe sideways: pause or resume (CF-33)
                        SwipeToToggle(paused, onSwipe = { if (!d.finished) { if (paused) vm.ed2kResume(listOf(d.id)) else vm.ed2kPause(listOf(d.id)) } }) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .background(if (isSel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                                    .combinedClickable(
                                        onClick = { if (selecting) selected = if (isSel) selected - d.id else selected + d.id else detail = d.id },
                                        onLongClick = { selected = selected + d.id },
                                    ),
                            ) { DownloadRow(d, categories) }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
        if (!selecting) {
            FloatingActionButton({ dialog = "add" }, Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
                Icon(Icons.Default.Add, "Ajouter des liens ed2k")
            }
        }
    }

    val ids = selected
    when (dialog) {
        "add" -> AddEd2kDialog(vm, categories) { dialog = null }
        "delete" -> DeleteDialog(ids.size, { files -> vm.ed2kRemove(ids, files); selected = emptySet(); dialog = null }) { dialog = null }
        "category" -> CategoryPicker(categories, null, { c -> vm.ed2kSetCategory(ids, c); dialog = null }) { dialog = null }
        "rename" -> {
            val chosen = all.filter { it.id in ids }.sortedWith(sort.comparator)
            RenameManyDialog(chosen, { find, repl, pre, suf, from ->
                vm.ed2kRenameMany(chosen.map { it.id }, find, repl, pre, suf, from)
                dialog = null
            }) { dialog = null }
        }
        "history" -> HistoryScreen(vm) { dialog = null }
        "categories" -> CategoriesScreen(vm) { dialog = null }
    }
    detail?.let { id -> Ed2kDetailScreen(vm, id) { detail = null } }
}

@Composable
private fun DownloadRow(d: Ed2kDownload, categories: List<Ed2kCategory>) {
    Column(Modifier.fillMaxWidth().rowPadding(16.dp, 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            categories.firstOrNull { it.id == d.category && it.id != 0 }?.let { c ->
                Box(Modifier.width(4.dp).height(16.dp).background(Color(c.color)))
                Text(" ")
            }
            Text(d.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
        }
        if (!d.finished && d.parts.isNotEmpty()) PartBar(d.parts, d.availability, Modifier.fillMaxWidth().height(8.dp).padding(top = 4.dp))
        Text(rowLine(d), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        d.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

private fun rowLine(d: Ed2kDownload): String {
    if (d.finished) return "Terminé · ${Format.size(d.size)}" + (if (d.finishedAt > 0) " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(d.finishedAt)) else "")
    val pct = (d.progress * 100).toInt()
    val parts = mutableListOf("$pct %", "${Format.size(d.done)} / ${Format.size(d.size)}")
    when (d.status) {
        DownloadStatus.ACTIVE -> {
            if (d.downRate > 0) parts += "↓ " + Format.rate(d.downRate) + " · " + Format.eta(d.etaSeconds)
            parts += "sources ${d.activeSources}/${d.sources}"
            if (d.downRate == 0L && d.bestRank > 0) parts += "rang ${d.bestRank} en file"
        }
        else -> parts += d.status.label
    }
    parts += "priorité " + d.effectivePriority.label.lowercase() + if (d.autoPriority) " (auto)" else ""
    if (d.sequential) parts += "dans l'ordre"
    return parts.joinToString(" · ")
}

/**
 * eMule's part bar: green complete, yellow downloading, red corrupt (being repaired), and for
 * missing parts blue when connected sources have them (darker the more there are), purple when a
 * single source has it (rare), grey when none.
 */
@Composable
fun PartBar(parts: List<Byte>, availability: List<Int>, modifier: Modifier) {
    val complete = Color(0xFF2E7D32)
    val downloading = Color(0xFFF9A825)
    val corrupt = Color(0xFFC62828)
    val rare = Color(0xFF8E24AA)
    val none = MaterialTheme.colorScheme.surfaceVariant
    val maxAvail = (availability.maxOrNull() ?: 0).coerceAtLeast(1)
    Canvas(modifier) {
        if (parts.isEmpty()) return@Canvas
        val w = size.width / parts.size
        parts.forEachIndexed { i, s ->
            val a = availability.getOrElse(i) { 0 }
            val c = when (s.toInt()) {
                2 -> complete
                1 -> downloading
                3 -> corrupt
                else -> when {
                    a == 1 -> rare
                    a > 1 -> Color(0xFF1565C0).copy(alpha = 0.3f + 0.7f * a / maxAvail)
                    else -> none
                }
            }
            // overlap by a pixel so thousands of parts leave no gaps
            drawRect(c, Offset(i * w, 0f), Size(w + 1f, size.height))
        }
    }
}

@Composable
private fun DeleteDialog(count: Int, onConfirm: (Boolean) -> Unit, onClose: () -> Unit) {
    var files by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (count > 1) "Retirer $count téléchargements ?" else "Retirer ce téléchargement ?") },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(files, { files = it })
                Text("Supprimer aussi les fichiers (définitif)")
            }
        },
        confirmButton = { TextButton({ onConfirm(files) }) { Text("Retirer") } },
        dismissButton = { TextButton(onClose) { Text("Annuler") } },
    )
}

/** Category picker; [current] is checked. */
@Composable
private fun CategoryPicker(categories: List<Ed2kCategory>, current: Int?, onPick: (Int) -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Catégorie") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                categories.forEach { c ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(c.id) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(current == c.id, { onPick(c.id) })
                        Text(if (c.id == 0) "Aucune (Tous)" else c.name)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Fermer") } },
    )
}

@Composable
private fun RenameManyDialog(items: List<Ed2kDownload>, onApply: (String, String, String, String, Int?) -> Unit, onClose: () -> Unit) {
    var find by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    var prefix by remember { mutableStateOf("") }
    var suffix by remember { mutableStateOf("") }
    var number by remember { mutableStateOf("") }
    val preview = fr.lillite.partage.ed2k.MassRename.apply(items.map { it.name }, find, replace, prefix, suffix, number.toIntOrNull())
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Renommer ${items.size} fichier(s)") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), label = { Text("Remplacer ce texte") }, singleLine = true)
                OutlinedTextField(replace, { replace = it }, Modifier.fillMaxWidth(), label = { Text("par") }, singleLine = true)
                OutlinedTextField(prefix, { prefix = it }, Modifier.fillMaxWidth(), label = { Text("Ajouter au début") }, singleLine = true)
                OutlinedTextField(suffix, { suffix = it }, Modifier.fillMaxWidth(), label = { Text("Ajouter à la fin (avant l'extension)") }, singleLine = true)
                OutlinedTextField(number, { number = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), label = { Text("Numéroter à partir de (vide : non)") }, singleLine = true)
                Text("Aperçu", Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                preview.take(8).forEach { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (preview.size > 8) Text("…", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ onApply(find, replace, prefix, suffix, number.toIntOrNull()) }, enabled = items.isNotEmpty()) { Text("Renommer") } },
        dismissButton = { TextButton(onClose) { Text("Annuler") } },
    )
}

/** Add screen: ed2k links (one per line), category, priority, paused, order; or import of a .part. */
@Composable
private fun AddEd2kDialog(vm: MainViewModel, categories: List<Ed2kCategory>, onClose: () -> Unit) {
    val settings by vm.settings.collectAsState()
    var text by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<Int?>(null) }
    var priority by remember { mutableStateOf<Ed2kPriority?>(null) }
    var paused by remember { mutableStateOf(settings.emule.addPaused) }
    var sequential by remember { mutableStateOf(false) }
    var metUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var presetName by remember { mutableStateOf<String?>(null) }
    var savingPreset by remember { mutableStateOf(false) }
    val links = text.lines().map { it.trim() }.filter { it.startsWith("ed2k://", ignoreCase = true) }
    val opts = AddOptions(category = category, priority = priority, paused = paused, sequential = sequential)

    val pickPart = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val met = metUri
        if (uri != null && met != null) { vm.ed2kImportPart(met, uri, opts); onClose() }
    }
    val pickMet = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { metUri = uri; pickPart.launch(arrayOf("*/*")) }
    }
    var collection by remember { mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val pickCollection = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            vm.readCollection(uri)?.let { c ->
                text = (text.lines().filter { it.isNotBlank() } + c.files.map { it.link() }).joinToString("\n")
                collection = "« ${c.name} »" + (if (c.author.isNotBlank()) " de ${c.author}" else "") + " : ${c.files.size} fichier(s). Retire les lignes que tu ne veux pas."
            }
        }
    }

    if (savingPreset) SavePresetDialog(presetName.orEmpty(), { n ->
        vm.savePreset(fr.lillite.partage.AddPreset(n, category, priority?.name, paused, sequential))
        presetName = n
    }) { savingPreset = false }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.Default.Close, "Annuler") }
                    Text("Ajouter à eMule", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton({ vm.ed2kAdd(links, opts); onClose() }, enabled = links.isNotEmpty()) {
                        Text(if (links.size > 1) "Ajouter ${links.size} liens" else "Ajouter")
                    }
                }
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Liens ed2k://|file|… (un par ligne)") }, minLines = 3)
                    TextButton({ pickCollection.launch(arrayOf("*/*")) }) { Text("Ouvrir une collection (.emulecollection)…") }
                    collection?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    // named presets (CF-35): one tap fills category, priority, pause and order
                    Text("Préréglages", Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        settings.emule.addPresets.forEach { p ->
                            FilterChip(presetName == p.name, {
                                presetName = p.name
                                category = p.category
                                priority = p.priority?.let { n -> Ed2kPriority.entries.firstOrNull { it.name == n } }
                                paused = p.paused
                                sequential = p.sequential
                            }, label = { Text(p.name) })
                        }
                        TextButton({ savingPreset = true }) { Text("Enregistrer ces choix…") }
                    }
                    presetName?.let { n ->
                        TextButton({ vm.removePreset(n); presetName = null }) { Text("Supprimer le préréglage « $n »") }
                    }
                    Text("Catégorie", Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth().clickable { category = null }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(category == null, { category = null }); Text("Automatique (règles des catégories)")
                    }
                    categories.forEach { c ->
                        Row(Modifier.fillMaxWidth().clickable { category = c.id }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(category == c.id, { category = c.id }); Text(if (c.id == 0) "Aucune" else c.name)
                        }
                    }
                    Text("Priorité", Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth().clickable { priority = null }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(priority == null, { priority = null }); Text("Automatique (haute si rare, basse si très répandu)")
                    }
                    Ed2kPriority.entries.reversed().forEach { p ->
                        Row(Modifier.fillMaxWidth().clickable { priority = p }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(priority == p, { priority = p }); Text(p.label)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(paused, { paused = it }); Text("Ajouter en pause")
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(sequential, { sequential = it })
                        Column {
                            Text("Télécharger dans l'ordre")
                            Text("Pour lire une vidéo pendant le téléchargement ; moins bon pour les fichiers rares.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    Text("Reprendre un téléchargement d'eMule ou d'aMule", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Choisis d'abord le fichier NNN.part.met, puis le fichier NNN.part du même numéro (dossier Temp d'eMule). " +
                            "Les parties déjà reçues sont vérifiées une à une, puis le téléchargement continue ici.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton({ pickMet.launch(arrayOf("*/*")) }) { Text("Importer un .part.met et son .part…") }
                }
            }
        }
    }
}

@Composable
private fun SavePresetDialog(initial: String, onSave: (String) -> Unit, onClose: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Nouveau préréglage") },
        text = {
            Column {
                Text("Garde la catégorie (et son dossier), la priorité, la pause et l'ordre choisis, sous un nom.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it.take(30) }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("Nom (ex. Séries, Musique)") }, singleLine = true)
            }
        },
        confirmButton = { TextButton({ onSave(name.trim()); onClose() }, enabled = name.isNotBlank()) { Text("Enregistrer") } },
        dismissButton = { TextButton(onClose) { Text("Annuler") } },
    )
}

// ---------------------------------------------------------------- detail screen

private val DETAIL_TABS = listOf("Infos", "Sources", "Parties", "Notes", "Liens")

/** Full-screen detail of one eMule download: Infos, Sources, Parties, Notes, Liens. */
@Composable
fun Ed2kDetailScreen(vm: MainViewModel, id: String, onClose: () -> Unit) {
    val all by vm.ed2kDownloads.collectAsState()
    val categories by vm.ed2kCategories.collectAsState()
    val d = all.firstOrNull { it.id == id }
    var tab by rememberSaveable { mutableStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") }
                    Text(d?.name ?: "Téléchargement", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    if (d != null && !d.finished) {
                        if (d.status == DownloadStatus.ACTIVE) IconButton({ vm.ed2kPause(listOf(id)) }) { Icon(Icons.Default.Pause, "Pause") }
                        else IconButton({ vm.ed2kResume(listOf(id)) }) { Icon(Icons.Default.PlayArrow, "Reprendre") }
                    }
                    IconButton({ dialog = "delete" }) { Icon(Icons.Default.Delete, "Retirer") }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Plus d'actions") }
                        DropdownMenu(menu, { menu = false }) {
                            if (d != null && fr.lillite.partage.core.media.SubtitleNeighbours.isMedia(d.name)) {
                                DropdownMenuItem({ Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lecteur_lire)) }, { vm.ed2kPlay(id); menu = false })
                            }
                            DropdownMenuItem({ Text(if (d?.finished == true) "Ouvrir" else "Aperçu (ouvrir le début)") }, { vm.ed2kOpen(id); menu = false })
                            if (d != null && !d.finished) {
                                DropdownMenuItem({ Text("Arrêter (oublie les sources)") }, { vm.ed2kStop(listOf(id)); menu = false })
                                DropdownMenuItem({ Text("Prendre les sources partagées maintenant (A4AF)") }, { vm.ed2kForceA4af(id); menu = false })
                                DropdownMenuItem({ Text("Rendre les sources partagées (A4AF auto)") }, { vm.ed2kForceA4af(null); menu = false })
                                if (d.name.lowercase().endsWith(".zip")) {
                                    DropdownMenuItem({ Text("Récupérer l'archive partielle") }, { vm.ed2kRecover(id); menu = false })
                                }
                            }
                            DropdownMenuItem({ Text("Renommer…") }, { dialog = "rename"; menu = false })
                            DropdownMenuItem({ Text("Dossier de destination…") }, { dialog = "folder"; menu = false })
                            DropdownMenuItem({ Text("Catégorie…") }, { dialog = "category"; menu = false })
                        }
                    }
                }
                androidx.compose.material3.PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                    DETAIL_TABS.forEachIndexed { i, name -> androidx.compose.material3.Tab(tab == i, { tab = i }, text = { Text(name) }) }
                }
                if (d == null) {
                    Text("Ce téléchargement n'est plus dans la liste.", Modifier.padding(16.dp))
                } else {
                    Box(Modifier.weight(1f)) {
                        KeptPages(tab) { shown ->
                            when (shown) {
                                0 -> InfosTab(vm, d, categories)
                                1 -> SourcesTab(vm, d)
                                2 -> PartsTab(d)
                                3 -> NotesTab(vm, d)
                                else -> LinksTab(vm, d)
                            }
                        }
                    }
                }
            }
        }
    }

    when (dialog) {
        "delete" -> {
            var files by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text("Retirer ce téléchargement ?") },
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(files, { files = it }); Text("Supprimer aussi le fichier (définitif)")
                    }
                },
                confirmButton = { TextButton({ vm.ed2kRemove(listOf(id), files); dialog = null; onClose() }) { Text("Retirer") } },
                dismissButton = { TextButton({ dialog = null }) { Text("Annuler") } },
            )
        }
        "rename" -> TextDialog("Renommer", "Nouveau nom", d?.name.orEmpty(), { vm.ed2kRename(id, it); dialog = null }) { dialog = null }
        "folder" -> SubFolderDialog(
            vm, "Dossier de destination (dans le dossier eMule)", "", vm.engines.ed2k.downloadDir, close = { dialog = null },
        ) { vm.ed2kFolder(id, it.ifBlank { null }); dialog = null }
        "category" -> CategoryPicker(categories, d?.category, { c -> vm.ed2kSetCategory(listOf(id), c); dialog = null }) { dialog = null }
    }
}

@Composable
private fun TextDialog(title: String, label: String, initial: String, onOk: (String) -> Unit, onClose: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true) },
        confirmButton = { TextButton({ onOk(text.trim()) }) { Text("OK") } },
        dismissButton = { TextButton(onClose) { Text("Annuler") } },
    )
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, Modifier.width(150.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SwitchLine(title: String, help: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(help, style = MaterialTheme.typography.bodySmall)
        }
        androidx.compose.material3.Switch(on, onChange)
    }
}

@Composable
private fun InfosTab(vm: MainViewModel, d: Ed2kDownload, categories: List<Ed2kCategory>) {
    var info by remember(d.id) { mutableStateOf<fr.lillite.partage.ed2k.Ed2kFileInfo?>(null) }
    androidx.compose.runtime.LaunchedEffect(d.id) { info = vm.ed2kFileInfo(d.id) }
    val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(d.name, fontWeight = FontWeight.SemiBold)
        if (!d.finished && d.parts.isNotEmpty()) PartBar(d.parts, d.availability, Modifier.fillMaxWidth().height(14.dp).padding(vertical = 4.dp))
        InfoLine("État", if (d.finished) "Terminé" else d.status.label)
        d.warnings.forEach { w -> Text("⚠ $w", Modifier.padding(vertical = 2.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        InfoLine("Progression", "${(d.progress * 100).toInt()} % · ${Format.size(d.done)} sur ${Format.size(d.size)}")
        if (!d.finished) {
            InfoLine("Vitesse", Format.rate(d.downRate) + if (d.downRate > 0) " · reste ${Format.eta(d.etaSeconds)}" else "")
            InfoLine("Sources", "${d.sources} connues · ${d.activeSources} envoient · ${d.queuedSources} en file" + if (d.bestRank > 0) " (meilleur rang ${d.bestRank})" else "")
            InfoLine("Parties", "${d.parts.count { it.toInt() == 2 }} complètes sur ${d.parts.size}")
        }
        InfoLine("Ajouté", fmt.format(Date(d.added)))
        if (d.finishedAt > 0) InfoLine("Terminé le", fmt.format(Date(d.finishedAt)))
        InfoLine("Catégorie", categories.firstOrNull { it.id == d.category }?.name ?: "Tous")
        info?.let { i ->
            InfoLine("MD4", i.md4.uppercase())
            InfoLine("AICH", i.aich ?: "pas encore de racine de confiance")
            i.path?.let { InfoLine("Fichier", it) }
        }
        if (!d.finished) {
            Text("Priorité", Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth().clickable { vm.ed2kPriority(listOf(d.id), null) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(d.autoPriority, { vm.ed2kPriority(listOf(d.id), null) })
                Text("Automatique" + if (d.autoPriority) " (en ce moment : ${d.effectivePriority.label.lowercase()})" else "")
            }
            Ed2kPriority.entries.reversed().forEach { p ->
                Row(Modifier.fillMaxWidth().clickable { vm.ed2kPriority(listOf(d.id), p) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(!d.autoPriority && d.priority == p, { vm.ed2kPriority(listOf(d.id), p) }); Text(p.label)
                }
            }
            Text("Ordre des parties", Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
            SwitchLine("Dans l'ordre", "Pour lire pendant le téléchargement ; les parties rares d'abord sinon.", d.sequential) { vm.ed2kSequential(d.id, it) }
            SwitchLine("Première et dernière parties d'abord", "L'aperçu des vidéos et des archives marche plus tôt.", d.firstLast) { vm.ed2kFirstLast(d.id, it) }
            SwitchLine("Sources partagées vers ce fichier (A4AF)", "Une source qui a aussi un autre de tes fichiers sert d'abord celui-ci.", d.a4af) { vm.ed2kA4af(d.id, it) }
            FileSettings(vm, d)
        }
    }
}

/** This file's own settings (Sivka): they override the global ones for this download only. */
@Composable
private fun FileSettings(vm: MainViewModel, d: Ed2kDownload) {
    var editing by remember { mutableStateOf<String?>(null) }
    Text("Réglages de ce fichier", Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
    Text("Ils remplacent les réglages généraux pour ce téléchargement seulement.", style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth().clickable { editing = "max" }.padding(vertical = 6.dp)) {
        Text("Sources au plus", Modifier.weight(1f))
        Text(if (d.maxSources <= 0) "comme le réglage général" else d.maxSources.toString(), color = MaterialTheme.colorScheme.primary)
    }
    Row(Modifier.fillMaxWidth().clickable { editing = "nnp" }.padding(vertical = 6.dp)) {
        Text("Retirer une source sans partie utile après", Modifier.weight(1f))
        Text(
            when { d.dropNoNeeded < 0 -> "réglage général"; d.dropNoNeeded == 0 -> "jamais"; else -> "${d.dropNoNeeded} min" },
            color = MaterialTheme.colorScheme.primary,
        )
    }
    if (d.forbiddenCount > 0) Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${d.forbiddenCount} source(s) retirée(s) pour de bon", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton({ vm.ed2kUnforbidSources(d.id) }) { Text("Les reprendre") }
    }
    when (editing) {
        "max" -> TextDialog("Sources au plus", "0 = comme le réglage général (illimité par défaut)", d.maxSources.coerceAtLeast(0).toString(), { t ->
            t.trim().toIntOrNull()?.let { vm.ed2kFileSettings(d.id, it.coerceAtLeast(0), d.dropNoNeeded) }
            editing = null
        }) { editing = null }
        "nnp" -> TextDialog("Sans partie utile", "Minutes ; vide = réglage général, 0 = jamais", if (d.dropNoNeeded < 0) "" else d.dropNoNeeded.toString(), { t ->
            vm.ed2kFileSettings(d.id, d.maxSources, t.trim().toIntOrNull()?.coerceAtLeast(0) ?: -1)
            editing = null
        }) { editing = null }
    }
}

@Composable
private fun SourcesTab(vm: MainViewModel, d: Ed2kDownload) {
    var sources by remember(d.id) { mutableStateOf<List<fr.lillite.partage.ed2k.SourceInfo>>(emptyList()) }
    var sx by remember { mutableStateOf<fr.lillite.partage.ed2k.SxStats?>(null) }
    var picked by remember { mutableStateOf<fr.lillite.partage.ed2k.SourceInfo?>(null) }
    var adding by remember { mutableStateOf(false) }
    var graph by remember(d.id) { mutableStateOf<List<fr.lillite.partage.ed2k.GraphPoint>>(emptyList()) }
    var dropped by remember(d.id) { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var showDropped by remember { mutableStateOf(false) }
    WhileVisible(d.id) {
        while (true) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { vm.ed2kSources(d.id) to vm.ed2kSxStats() }
                .let { (a, b) -> sources = a; sx = b }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { vm.ed2kGraph(d.id) to vm.ed2kDroppedSources(d.id) }
                .let { (g, dr) -> graph = g; dropped = dr }
            kotlinx.coroutines.delay(2_000)
        }
    }
    val friendHashes = vm.friends.collectAsState().value.mapNotNull { it.userHash }.toSet()
    val sorted = sources.sortedWith(compareByDescending<fr.lillite.partage.ed2k.SourceInfo> { it.downRate }.thenByDescending { it.connected }.thenBy { if (it.queueRank > 0) it.queueRank else Int.MAX_VALUE })
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(16.dp)) {
                Text("${sources.size} sources · ${sources.count { it.connected }} connectées · ${sources.count { it.downRate > 0 }} envoient", fontWeight = FontWeight.SemiBold)
                val byOrigin = fr.lillite.partage.ed2k.SourceOrigin.entries.map { o -> o to sources.count { o in it.origins } }.filter { it.second > 0 }
                if (byOrigin.isNotEmpty()) Text("Origine : " + byOrigin.joinToString(" · ") { "${it.first.label} ${it.second}" }, style = MaterialTheme.typography.bodySmall)
                sx?.let { s ->
                    Text(
                        "Échange de sources (toute la session) : ${s.requestsSent} demandes, ${s.sourcesReceived} sources reçues ; ${s.requestsReceived} demandes reçues, ${s.sourcesSent} sources données",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (!d.finished) TextButton({ adding = true }) { Text("Ajouter une source (IP:port)…") }
                if (graph.size >= 2) {
                    Text("Dernière heure : sources et vitesse (moyenne ${Format.rate(graph.sumOf { it.rate } / graph.size)})", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
                    SourceGraph(graph, Modifier.fillMaxWidth().height(72.dp).padding(vertical = 4.dp))
                }
                if (!d.finished) {
                    Text("Retirer d'un coup les sources non connectées :", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton({ vm.ed2kDropSources(d.id, 0) }) { Text("Sans partie utile") }
                        TextButton({ vm.ed2kDropSources(d.id, 1) }) { Text("File pleine") }
                        TextButton({ vm.ed2kDropSources(d.id, 3) }) { Text("Injoignables") }
                    }
                    if (dropped.isNotEmpty()) TextButton({ showDropped = !showDropped }) { Text("${dropped.size} source(s) mise(s) de côté" + if (showDropped) " ▾" else " ▸") }
                    if (showDropped) dropped.take(200).forEach { (a, min) -> Text("$a · revient dans $min min", style = MaterialTheme.typography.bodySmall) }
                }
            }
            HorizontalDivider()
        }
        if (sources.isEmpty()) item { Text(if (d.finished) "Fichier terminé : plus de sources." else "Aucune source pour l'instant. Elles arrivent des serveurs, de Kad et des autres clients.", Modifier.padding(16.dp)) }
        items(sorted, key = { it.address + ":" + it.port }) { s ->
            Column(Modifier.fillMaxWidth().clickable { picked = s }.padding(horizontal = 16.dp, vertical = 6.dp)) {
                val friend = s.userHash != null && s.userHash in friendHashes
                Text(
                    (if (friend) "★ " else "") + listOfNotNull(s.software, s.client?.takeIf { it.isNotBlank() }).joinToString(" · ").ifEmpty { "Client pas encore contacté" } +
                        " · " + vm.flagOf(s.country) + s.address + ":" + s.port + if (s.lowId) " (ID basse)" else "",
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (friend) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Unspecified,
                )
                val state = when {
                    s.downRate > 0 -> "envoie ↓ " + Format.rate(s.downRate)
                    s.noNeededParts -> "n'a aucune partie utile"
                    s.queueFull -> "file pleine"
                    s.queueRank > 0 -> "en file, rang ${s.queueRank}"
                    s.a4af -> "demandée pour un autre fichier (A4AF)"
                    s.connected -> "connectée"
                    s.failures > 0 -> "injoignable (${s.failures} échec(s))"
                    else -> "en attente de connexion"
                }
                val parts = s.parts?.let { " · parties $it/${s.totalParts}" } ?: ""
                Text(
                    state + parts + (if (s.downloaded > 0) " · reçu ${Format.size(s.downloaded)}" else "") +
                        " · " + s.origins.joinToString("+") { it.label } + if (s.obfuscation) " · chiffrée" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            HorizontalDivider()
        }
    }
    picked?.let { s -> SourceDialog(vm, s, onForbid = if (d.finished) null else ({ vm.ed2kForbidSource(d.id, s.address, s.port) })) { picked = null } }
    if (adding) {
        TextDialog("Ajouter des sources", "IP:port, séparées par des virgules", "", { t ->
            vm.ed2kAddSources(d.id, t.split(',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() })
            adding = false
        }) { adding = false }
    }
}

/**
 * One source of a download, with what eMule and its mods let one do with it: message, browse
 * its shared files, add it as a friend, ban it. A low ID source can only be reached through
 * its server or Kad buddy, so the message may not get through.
 */
@Composable
private fun SourceDialog(vm: MainViewModel, s: fr.lillite.partage.ed2k.SourceInfo, onForbid: (() -> Unit)? = null, close: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val name = s.client?.takeIf { it.isNotBlank() } ?: s.address
    val chats by vm.conversations.collectAsState()
    val browse by vm.remoteFiles.collectAsState()
    var chatting by remember { mutableStateOf(false) }
    var banning by remember { mutableStateOf(false) }
    var noting by remember { mutableStateOf(false) }
    val notes by vm.clientNotes.collectAsState()
    val noteKey = s.userHash ?: "${s.address}:${s.port}"
    val note = notes[noteKey]
    androidx.compose.material3.AlertDialog(
        onDismissRequest = close,
        title = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                listOfNotNull(
                    "Logiciel : " + (s.software ?: "pas encore connu"),
                    "Adresse : " + vm.flagOf(s.country) + s.address + ":" + s.port + if (s.lowId) " (ID basse)" else "",
                    "Origine : " + s.origins.joinToString(", ") { it.label },
                    s.parts?.let { "Parties : $it sur ${s.totalParts}" },
                    if (s.downloaded > 0) "Reçu de lui : " + Format.size(s.downloaded) else null,
                    if (s.queueRank > 0) "Ton rang dans sa file : ${s.queueRank}" else null,
                    if (s.obfuscation) "Connexion chiffrée" else null,
                    s.userHash?.let { "Empreinte : $it" },
                ).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (!note.isNullOrBlank()) Text("Ta note : $note", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                if (s.lowId) Text("ID basse : il n'est joignable que par son serveur ou par Kad ; un message peut ne pas arriver.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                TextButton({ chatting = true }) { Text("Envoyer un message") }
                TextButton({ vm.askShared(s.address, s.port, name) }) { Text("Voir ses fichiers partagés") }
                TextButton({ vm.addFriend(name, s.address, s.port); vm.copyMessage("$name ajouté à tes amis") }) { Text("Ajouter en ami") }
                TextButton({
                    (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText("ed2k", fr.lillite.partage.core.Links.friendLink(name, s.address, s.port)))
                    vm.copyMessage("Lien ami copié")
                }) { Text("Copier son lien ami") }
                TextButton({ noting = true }) { Text(if (note.isNullOrBlank()) "Ajouter une note privée" else "Modifier ta note") }
                if (onForbid != null) TextButton({ onForbid(); vm.copyMessage("Source retirée : elle ne sera plus demandée pour ce fichier"); close() }) { Text("Retirer et ne plus la demander") }
                TextButton({ banning = true }) { Text("Bannir…", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(close) { Text("Fermer") } },
    )
    if (chatting) {
        val existing = chats.firstOrNull { it.host == s.address && it.port == s.port }
        ChatDialog(
            name, existing?.messages.orEmpty(), onSend = { vm.sendMessage(s.address, s.port, name, it) }, onForget = null,
            conversation = existing, onCaptcha = existing?.let { e -> { a: String -> vm.answerCaptcha(e.key, a) } },
        ) { chatting = false }
    }
    browse?.let { b -> RemoteFilesDialog(vm, b) { vm.clearRemoteFiles() } }
    if (noting) ClientNoteDialog(name, note.orEmpty(), save = { vm.setClientNote(noteKey, it) }) { noting = false }
    if (banning) androidx.compose.material3.AlertDialog(
        onDismissRequest = { banning = false },
        title = { Text("Bannir $name ?") },
        text = { Text("Plus aucun échange avec lui : ni envoi, ni téléchargement de ses parties. Si c'est la seule source d'un fichier rare, ce fichier s'arrête.") },
        confirmButton = {
            TextButton({ vm.ed2kBanClient(s.userHash, s.address, name, 24); banning = false; close() }) { Text("Bannir 24 h") }
        },
        dismissButton = { TextButton({ banning = false }) { Text("Annuler") } },
    )
}

/** Sources (line) and speed (area) over the last hour, each on its own scale. */
@Composable
private fun SourceGraph(points: List<fr.lillite.partage.ed2k.GraphPoint>, modifier: Modifier) {
    val speed = MaterialTheme.colorScheme.primary
    val count = MaterialTheme.colorScheme.tertiary
    androidx.compose.foundation.Canvas(modifier) {
        val maxRate = (points.maxOf { it.rate }).coerceAtLeast(1)
        val maxSrc = (points.maxOf { it.sources }).coerceAtLeast(1)
        val step = size.width / (points.size - 1).coerceAtLeast(1)
        val area = androidx.compose.ui.graphics.Path().apply {
            moveTo(0f, size.height)
            points.forEachIndexed { i, p -> lineTo(i * step, size.height * (1 - p.rate.toFloat() / maxRate)) }
            lineTo((points.size - 1) * step, size.height); close()
        }
        drawPath(area, speed.copy(alpha = 0.25f))
        val line = androidx.compose.ui.graphics.Path().apply {
            points.forEachIndexed { i, p ->
                val y = size.height * (1 - p.sources.toFloat() / maxSrc)
                if (i == 0) moveTo(0f, y) else lineTo(i * step, y)
            }
        }
        drawPath(line, count, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
    }
    Row {
        Text("━ sources (max ${points.maxOf { it.sources }})", style = MaterialTheme.typography.labelSmall, color = count)
        Text("   ▇ vitesse (max ${Format.rate(points.maxOf { it.rate })})", style = MaterialTheme.typography.labelSmall, color = speed)
    }
}

@Composable
private fun PartsTab(d: Ed2kDownload) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        if (d.finished || d.parts.isEmpty()) {
            Text("Toutes les parties sont là.")
            return@Column
        }
        val counts = IntArray(4).also { c -> d.parts.forEach { c[it.toInt().coerceIn(0, 3)]++ } }
        Text("${d.parts.size} parties de 9,28 Mo : ${counts[2]} complètes, ${counts[1]} en cours, ${counts[0]} manquantes" + if (counts[3] > 0) ", ${counts[3]} corrompues en réparation" else "")
        val noSource = d.parts.indices.count { d.parts[it].toInt() == 0 && d.availability.getOrElse(it) { 0 } == 0 }
        if (noSource > 0) Text("$noSource partie(s) manquante(s) qu'aucune source connectée n'a pour l'instant.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        PartBar(d.parts, d.availability, Modifier.fillMaxWidth().height(24.dp).padding(vertical = 6.dp))
        Legend()
        // one cell per part, 20 per row, with the number of connected sources having it
        val perRow = 20
        d.parts.indices.chunked(perRow).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                row.forEach { i ->
                    Box(Modifier.weight(1f).height(18.dp)) {
                        PartBar(listOf(d.parts[i]), listOf(d.availability.getOrElse(i) { 0 }), Modifier.fillMaxSize())
                        val a = d.availability.getOrElse(i) { 0 }
                        if (d.parts[i].toInt() == 0 && a > 0) Text("$a", Modifier.align(Alignment.Center), style = MaterialTheme.typography.labelSmall, color = Color.White)
                    }
                }
                repeat(perRow - row.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Legend() {
    @Composable
    fun item(c: Color, label: String) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(12.dp).height(12.dp).background(c))
            Text(" $label  ", style = MaterialTheme.typography.bodySmall)
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        item(Color(0xFF2E7D32), "complète")
        item(Color(0xFFF9A825), "en cours")
        item(Color(0xFF1565C0), "chez des sources")
        item(Color(0xFF8E24AA), "rare (une source)")
        item(MaterialTheme.colorScheme.surfaceVariant, "chez aucune source")
        item(Color(0xFFC62828), "corrompue")
    }
}

/**
 * Our own rating and comment of a file being downloaded: eMule sends it to the clients that
 * take parts of it from us, and it is published on Kad once the file is complete.
 */
@Composable
private fun MyNoteEditor(vm: MainViewModel, md4: String) {
    val saved = remember(md4) { vm.myNote(md4) }
    var rating by remember(md4) { mutableIntStateOf(saved?.first ?: 0) }
    var comment by remember(md4) { mutableStateOf(saved?.second ?: "") }
    val changed = rating != (saved?.first ?: 0) || comment.trim() != (saved?.second ?: "")
    Text("Ma note et mon commentaire", fontWeight = FontWeight.SemiBold)
    Text("Visibles par ceux qui téléchargent ce fichier chez toi, puis publiés dans Kad quand il sera terminé.", style = MaterialTheme.typography.bodySmall)
    fr.lillite.partage.ed2k.KadNote.RATINGS.forEachIndexed { i, label ->
        Row(Modifier.fillMaxWidth().clickable { rating = i }, verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.RadioButton(rating == i, { rating = i })
            Text(label)
        }
    }
    androidx.compose.material3.OutlinedTextField(
        comment, { comment = it.take(fr.lillite.partage.ed2k.SharedFiles.MAX_COMMENT) },
        Modifier.fillMaxWidth(), label = { Text("Commentaire") }, singleLine = true,
        supportingText = { Text("${comment.length}/${fr.lillite.partage.ed2k.SharedFiles.MAX_COMMENT}") },
    )
    TextButton({ vm.setNote(md4, rating, comment.trim()); vm.copyMessage("Note enregistrée") }, enabled = changed) { Text("Enregistrer ma note") }
}

@Composable
private fun NotesTab(vm: MainViewModel, d: Ed2kDownload) {
    var notes by remember(d.id) { mutableStateOf<List<fr.lillite.partage.ed2k.KadNote>?>(null) }
    var loading by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun load() {
        loading = true
        scope.launch { notes = runCatching { vm.kadNotes(d.id, d.size) }.getOrDefault(emptyList()); loading = false }
    }
    androidx.compose.runtime.LaunchedEffect(d.id) { load() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        val fromSources = remember(d.id, loading) { vm.commentsFor(d.id) }
        if (fromSources.isNotEmpty()) {
            Text("Envoyés par les sources", fontWeight = FontWeight.SemiBold)
            fromSources.forEach { c ->
                Text(
                    c.client + " : " + fr.lillite.partage.ed2k.KadNote.RATINGS.getOrElse(c.rating) { "?" } + if (c.comment.isNotBlank()) " « ${c.comment} »" else "",
                    Modifier.padding(vertical = 3.dp),
                    color = if (c.rating == 1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
        }
        MyNoteEditor(vm, d.id)
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Notes et commentaires publiés dans Kad par ceux qui ont ce fichier.", style = MaterialTheme.typography.bodySmall)
        TextButton({ load() }, enabled = !loading) { Text(if (loading) "Recherche dans Kad… (jusqu'à 40 s)" else "Chercher à nouveau") }
        val list = notes
        when {
            list == null -> {}
            list.isEmpty() -> Text("Aucune note trouvée. Kad doit être connecté ; les fichiers peu répandus en ont rarement.")
            else -> {
                val rated = list.filter { it.rating > 0 }
                if (rated.isNotEmpty()) Text("Moyenne : " + "%.1f".format(rated.map { it.rating }.average()) + " / 5 sur ${rated.size} note(s)", fontWeight = FontWeight.SemiBold)
                val fakes = list.count { it.rating == 1 }
                if (fakes > 0) Text("⚠ $fakes personne(s) signalent un faux.", color = MaterialTheme.colorScheme.error)
                list.forEach { n ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(fr.lillite.partage.ed2k.KadNote.RATINGS.getOrElse(n.rating) { "?" } + if (n.comment.isNotBlank()) " : « ${n.comment} »" else "")
                        if (n.fileName.isNotBlank() && n.fileName != d.name) Text("nommé « ${n.fileName} »", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun LinksTab(vm: MainViewModel, d: Ed2kDownload) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var info by remember(d.id) { mutableStateOf<fr.lillite.partage.ed2k.Ed2kFileInfo?>(null) }
    androidx.compose.runtime.LaunchedEffect(d.id) { info = vm.ed2kFileInfo(d.id) }
    val i = info ?: run { Text("Chargement…", Modifier.padding(16.dp)); return }
    val formats = listOf(
        "Lien ed2k" to i.link,
        "Lien avec ma source" to i.linkWithSources,
        "HTML" to "<a href=\"${i.link}\">${htmlEscape(i.name)}</a>",
        "BBCode (forums)" to "[url=${i.link}]${i.name}[/url]",
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        formats.forEach { (label, value) ->
            Text(label, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            Text(value, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
            Row {
                TextButton({
                    (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText(label, value))
                    vm.copyMessage("$label copié")
                }) { Text("Copier") }
                TextButton({
                    ctx.startActivity(
                        android.content.Intent.createChooser(
                            android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, value), null,
                        ),
                    )
                }) { Text("Partager") }
            }
        }
        Text("Rapport de fichier", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        Text("Résumé à coller sur un forum ou à envoyer à qui a partagé le fichier : progression, parties, sources par logiciel et par pays. Aucune adresse ni pseudo n'y figure.", style = MaterialTheme.typography.bodySmall)
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        Row {
            TextButton({
                scope.launch {
                    val r = vm.ed2kReport(d.id) ?: return@launch
                    (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText("Rapport", r))
                    vm.copyMessage("Rapport copié")
                }
            }) { Text("Copier le rapport") }
            TextButton({
                scope.launch {
                    val r = vm.ed2kReport(d.id) ?: return@launch
                    ctx.startActivity(
                        android.content.Intent.createChooser(
                            android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, r), null,
                        ),
                    )
                }
            }) { Text("Partager") }
        }
        if (i.partHashes.isNotEmpty()) Text("Le lien ed2k contient les empreintes des ${i.partHashes.size} parties (p=) et la racine AICH (h=) quand elle est sûre.", style = MaterialTheme.typography.bodySmall)
        Text("QR code", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        // the QR code holds the short link (without part hashes): a long one would not fit
        val short = fr.lillite.partage.core.Links.ed2kLink(i.name, i.size, i.md4, i.aich, emptyList(), emptyList())
        QrCode(short, Modifier.fillMaxWidth().padding(vertical = 8.dp).height(260.dp))
    }
}

private fun htmlEscape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** A QR code drawn module by module (ZXing only builds the matrix). */
@Composable
fun QrCode(text: String, modifier: Modifier) {
    val matrix = remember(text) {
        runCatching {
            val hints = mapOf(com.google.zxing.EncodeHintType.ERROR_CORRECTION to com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.L, com.google.zxing.EncodeHintType.MARGIN to 2)
            com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0, hints)
        }.getOrNull()
    }
    if (matrix == null) {
        Text("Lien trop long pour un QR code.", style = MaterialTheme.typography.bodySmall)
        return
    }
    Canvas(modifier) {
        val side = minOf(size.width, size.height)
        val cell = side / matrix.width
        val left = (size.width - side) / 2
        drawRect(Color.White, Offset(left, 0f), Size(side, side))
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix.get(x, y)) drawRect(Color.Black, Offset(left + x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

// ---------------------------------------------------------------- history and categories

@Composable
private fun HistoryScreen(vm: MainViewModel, onClose: () -> Unit) {
    val history by vm.ed2kHistory.collectAsState()
    val categories by vm.ed2kCategories.collectAsState()
    var query by remember { mutableStateOf("") }
    var clearing by remember { mutableStateOf(false) }
    val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    val list = history.filter { query.isBlank() || fr.lillite.partage.core.normalize(query) in fr.lillite.partage.core.normalize(it.name) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.Default.Close, "Fermer") }
                    Text("Historique (${history.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton({ clearing = true }, enabled = history.isNotEmpty()) { Text("Tout effacer") }
                }
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text("Filtrer") }, singleLine = true)
                LazyColumn(Modifier.fillMaxSize()) {
                    items(list, key = { it.md4 + it.finished }) { h ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(h.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    Format.size(h.size) + " · terminé le " + fmt.format(Date(h.finished)) +
                                        (categories.firstOrNull { it.id == h.category && it.id != 0 }?.let { " · ${it.name}" } ?: "") +
                                        if (java.io.File(h.path).isFile) "" else " · fichier supprimé ou déplacé",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            IconButton({ vm.ed2kRemoveHistory(h.md4) }) { Icon(Icons.Default.Delete, "Effacer de l'historique") }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("Effacer tout l'historique ?") },
            text = { Text("Les fichiers restent ; seule la liste est effacée.") },
            confirmButton = { TextButton({ vm.ed2kClearHistory(); clearing = false }) { Text("Effacer") } },
            dismissButton = { TextButton({ clearing = false }) { Text("Annuler") } },
        )
    }
}

private val CATEGORY_COLORS = listOf(0xFF607D8B, 0xFF1565C0, 0xFF2E7D32, 0xFFC62828, 0xFF6A1B9A, 0xFFEF6C00, 0xFF00838F, 0xFF4E342E)

@Composable
private fun CategoriesScreen(vm: MainViewModel, onClose: () -> Unit) {
    val categories by vm.ed2kCategories.collectAsState()
    var editing by remember { mutableStateOf<Ed2kCategory?>(null) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.Default.Close, "Fermer") }
                    Text("Catégories eMule", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton({ editing = Ed2kCategory(0, "", color = CATEGORY_COLORS[categories.size % CATEGORY_COLORS.size]) }) { Text("Nouvelle") }
                }
                Text(
                    "Chaque catégorie a son dossier dans Téléchargements/eMule. Un nouveau téléchargement va dans la première catégorie dont une règle (extension ou mot du nom) correspond.",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                )
                LazyColumn(Modifier.fillMaxSize()) {
                    items(categories.filter { it.id != 0 }, key = { it.id }) { c ->
                        Row(Modifier.fillMaxWidth().clickable { editing = c }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(8.dp).height(32.dp).background(Color(c.color)))
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(c.name, fontWeight = FontWeight.Medium)
                                Text(
                                    "Dossier : " + c.folder.ifEmpty { "eMule" } +
                                        (if (c.extensions.isNotEmpty()) " · extensions : " + c.extensions.joinToString(", ") else "") +
                                        (if (c.words.isNotEmpty()) " · mots : " + c.words.joinToString(", ") else "") +
                                        (c.priority?.let { " · priorité ${it.label.lowercase()}" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
    editing?.let { c -> CategoryEditor(vm, c) { editing = null } }
}

@Composable
private fun CategoryEditor(vm: MainViewModel, c: Ed2kCategory, onClose: () -> Unit) {
    var name by remember { mutableStateOf(c.name) }
    var folder by remember { mutableStateOf(c.folder) }
    var exts by remember { mutableStateOf(c.extensions.joinToString(", ")) }
    var words by remember { mutableStateOf(c.words.joinToString(", ")) }
    var color by remember { mutableStateOf(c.color) }
    var priority by remember { mutableStateOf(c.priority) }
    fun split(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (c.id == 0) "Nouvelle catégorie" else "Catégorie") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Nom") }, singleLine = true)
                SubFolderField(vm, "Dossier", folder, { folder = it }, vm.engines.ed2k.downloadDir, emptyLabel = "Un dossier au nom de la catégorie")
                OutlinedTextField(exts, { exts = it }, Modifier.fillMaxWidth(), label = { Text("Extensions (mkv, mp4…)") }, singleLine = true)
                OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth(), label = { Text("Mots du nom") }, singleLine = true)
                Text("Couleur", Modifier.padding(top = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CATEGORY_COLORS.forEach { k ->
                        Box(
                            Modifier.width(28.dp).height(28.dp).background(Color(k)).clickable { color = k },
                            contentAlignment = Alignment.Center,
                        ) { if (k == color) Text("✓", color = Color.White) }
                    }
                }
                Text("Priorité des nouveaux téléchargements", Modifier.padding(top = 8.dp))
                (listOf<Ed2kPriority?>(null) + Ed2kPriority.entries.reversed()).forEach { p ->
                    Row(Modifier.fillMaxWidth().clickable { priority = p }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(priority == p, { priority = p }); Text(p?.label ?: "Habituelle")
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                vm.ed2kSaveCategory(c.copy(name = name.trim(), folder = folder.trim().ifEmpty { name.trim() }, extensions = split(exts), words = split(words), color = color, priority = priority))
                onClose()
            }, enabled = name.isNotBlank()) { Text("Enregistrer") }
        },
        dismissButton = {
            Row {
                if (c.id != 0) TextButton({ vm.ed2kDeleteCategory(c.id); onClose() }) { Text("Supprimer") }
                TextButton(onClose) { Text("Annuler") }
            }
        },
    )
}

/** EM-24: the empty eMule Transfers tab says how to begin: search, paste an ed2k link, or import a collection. */
@Composable
private fun EmuleFirstSteps(vm: MainViewModel) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val collection = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.openCollection(it) }
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Text("Pour commencer", style = MaterialTheme.typography.titleSmall)
        TextButton({ vm.update { it.copy(searchEmule = true) }; vm.goTo(fr.lillite.partage.Tabs.SEARCH) }) { Text("Chercher un fichier sur eMule") }
        TextButton({ vm.checkClipboard(clipboard.getText()?.text, force = true) }) { Text("Coller un lien ed2k copié") }
        TextButton({ collection.launch(arrayOf("*/*")) }) { Text("Importer une collection eMule") }
    }
}
