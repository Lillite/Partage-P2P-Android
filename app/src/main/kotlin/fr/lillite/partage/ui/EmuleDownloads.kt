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
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.TextOut
import fr.lillite.partage.core.Format
import fr.lillite.partage.ed2k.AddOptions
import fr.lillite.partage.ed2k.DownloadStatus
import fr.lillite.partage.ed2k.Ed2kCategory
import fr.lillite.partage.ed2k.Ed2kDownload
import fr.lillite.partage.ed2k.Ed2kPriority
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private enum class Ed2kStateFilter(@androidx.annotation.StringRes private val labelRes: Int) {
    ALL(R.string.em_emuledownloads_tous), RUNNING(R.string.em_emuledownloads_cours), WAITING(R.string.em_emuledownloads_file), PAUSED(R.string.em_emuledownloads_pause), DONE(R.string.em_emuledownloads_termines);

    /** Lot L3: read in the app's language when shown. */
    val label: String get() = appText(labelRes)

    fun accepts(d: Ed2kDownload) = when (this) {
        ALL -> true
        RUNNING -> !d.finished && d.status == DownloadStatus.ACTIVE
        WAITING -> !d.finished && d.status == DownloadStatus.QUEUED
        PAUSED -> !d.finished && (d.status == DownloadStatus.PAUSED || d.status == DownloadStatus.STOPPED)
        DONE -> d.finished
    }
}

private enum class Sort(@androidx.annotation.StringRes private val labelRes: Int, val comparator: Comparator<Ed2kDownload>) {
    ADDED(R.string.em_emuledownloads_ajout, compareBy { it.added }),
    NAME(R.string.em_emuledownloads_nom, compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }),
    PROGRESS(R.string.em_emuledownloads_progression, compareByDescending { it.progress }),
    SPEED(R.string.em_emuledownloads_vitesse, compareByDescending { it.downRate }),
    SOURCES(R.string.em_emulescreen_sources, compareByDescending { it.sources }),
    PRIORITY(R.string.em_emuledownloads_priorite, compareByDescending { it.effectivePriority.value }),
    SIZE(R.string.em_emuledownloads_taille, compareByDescending { it.size }),
    REMAINING(R.string.em_emuledownloads_restant, compareBy { it.size - it.done }),
    ;

    /** Lot L3: read in the app's language when shown. */
    val label: String get() = appText(labelRes)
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
    // GE-3/GE-5: the open download is kept across a rotation or a fold
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    // a download removed while its detail is open (from the selection bar beside it): the detail closes
    androidx.compose.runtime.LaunchedEffect(detail, all) { if (detail != null && all.isNotEmpty() && all.none { it.id == detail }) detail = null }
    var dialog by remember { mutableStateOf<String?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }

    val list = all.filter { (category < 0 || it.category == category) && state.accepts(it) }.sortedWith(sort.comparator)
    val selecting = selected.isNotEmpty()

    // GE-6: keyboard shortcuts (Ctrl+A select all, Space pause or resume, Delete, Escape); no search field here
    fun pauseOrResume() {
        val chosen = all.filter { it.id in selected }
        val resume = chosen.all { it.status == fr.lillite.partage.ed2k.DownloadStatus.PAUSED || it.status == fr.lillite.partage.ed2k.DownloadStatus.STOPPED }
        if (resume) vm.ed2kResume(selected) else vm.ed2kPause(selected)
    }
    val keys = Modifier.onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (ListKeys.action(e.key, e.isCtrlPressed, selecting)) {
            ListKeys.Action.SELECT_ALL -> selected = list.map { it.id }.toSet()
            ListKeys.Action.PAUSE_OR_RESUME -> pauseOrResume()
            ListKeys.Action.DELETE -> dialog = "delete"
            ListKeys.Action.END_SELECTION -> selected = emptySet()
            ListKeys.Action.SEARCH, null -> return@onKeyEvent false
        }
        true
    }
    // GE-2 / LF-9: on a wide screen the detail of the touched download opens beside the list
    val layout = rememberListDetail()
    val wide = layout.wide
    ListDetailLayout(
        layout, paneOpen = detail != null, onClosePane = { detail = null }, Modifier.then(keys).keyboardFocusHere(),
        pane = {
            // keyed by id: another download starts on its own first tab
            detail?.let { id -> androidx.compose.runtime.key(id) { Ed2kDetailScreen(vm, id, inline = true) { detail = null } } }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            if (selecting) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ selected = emptySet() }) { Icon(Icons.Default.Close, appText(R.string.em_emuledownloads_fin_selection)) }
                        Text(appText(R.string.em_emuledownloads_choisi, selected.size), Modifier.weight(1f))
                        IconButton({ vm.ed2kResume(selected) }) { Icon(Icons.Default.PlayArrow, appText(R.string.em_emuledownloads_reprendre)) }
                        IconButton({ vm.ed2kPause(selected) }) { Icon(Icons.Default.Pause, appText(R.string.em_emuledownloads_pause2)) }
                        IconButton({ dialog = "delete" }) { Icon(Icons.Default.Delete, appText(R.string.em_emuledownloads_retirer)) }
                        Box {
                            IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, appText(R.string.em_emuledownloads_plus_actions)) }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_tout_selectionner)) }, { selected = list.map { it.id }.toSet(); menu = false })
                                DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_arreter_oublie_sources)) }, { vm.ed2kStop(selected); menu = false })
                                DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_priorite_automatique)) }, { vm.ed2kPriority(selected, null); menu = false })
                                Ed2kPriority.entries.reversed().forEach { p ->
                                    DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_priorite2, p.label.lowercase())) }, { vm.ed2kPriority(selected, p); menu = false })
                                }
                                DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_categorie)) }, { dialog = "category"; menu = false })
                                DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_renommer_serie)) }, { dialog = "rename"; menu = false })
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(category < 0, { category = -1 }, label = { Text(appText(R.string.em_emuledownloads_toutes_categories)) })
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
                    IconButton({ sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, appText(R.string.em_emuledownloads_trier)) }
                    DropdownMenu(sortMenu, { sortMenu = false }) {
                        Sort.entries.forEach { s ->
                            DropdownMenuItem({ Text((if (s == sort) "✓ " else "") + s.label) }, { sort = s; sortMenu = false })
                        }
                        HorizontalDivider()
                        DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_historique)) }, { dialog = "history"; sortMenu = false })
                        DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_categories)) }, { dialog = "categories"; sortMenu = false })
                        DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_retirer_termines_liste)) }, { vm.ed2kClearFinished(); sortMenu = false })
                    }
                }
            }
            // EM-25: one bubble, at the first eMule download, never again
            val tipSeen by vm.settings.collectAsState()
            if (all.isNotEmpty() && !tipSeen.emuleFirstDownloadTip) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().padding(8.dp), shape = MaterialTheme.shapes.medium) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(appText(R.string.em_emuledownloads_fichiers_emule_demarrent), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton({ vm.update { it.copy(emuleFirstDownloadTip = true) } }) { Text(appText(R.string.em_emuledownloads_compris)) }
                    }
                }
            }
            if (list.isEmpty()) {
                Text(
                    if (all.isEmpty()) appText(R.string.em_emuledownloads_aucun_telechargement_emule)
                    else appText(R.string.em_emuledownloads_aucun_telechargement_ces),
                    Modifier.padding(16.dp),
                )
                // EM-24: three ways to start, while there is no eMule download at all
                if (all.isEmpty()) EmuleFirstSteps(vm)
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    itemsByKey(list, key = { it.id }) { d ->
                        val isSel = d.id in selected
                        val paused = d.status == fr.lillite.partage.ed2k.DownloadStatus.PAUSED || d.status == fr.lillite.partage.ed2k.DownloadStatus.STOPPED
                        // swipe sideways: pause or resume (CF-33)
                        SwipeToToggle(paused, onSwipe = { if (!d.finished) { if (paused) vm.ed2kResume(listOf(d.id)) else vm.ed2kPause(listOf(d.id)) } }) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .background(if (isSel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                                    .combinedClickable(
                                        // AC-3: TalkBack says what a tap and a long press do, and offers pause and selection
                                        onClickLabel = appText(if (!selecting) R.string.ac_ouvrir else if (isSel) R.string.ac_deselectionner else R.string.ac_selectionner),
                                        onLongClickLabel = appText(R.string.ac_selectionner),
                                        onClick = { if (selecting) selected = if (isSel) selected - d.id else selected + d.id else detail = d.id },
                                        onLongClick = { selected = selected + d.id },
                                    )
                                    .rowActions(
                                        if (d.finished) null
                                        else appText(if (paused) R.string.em_emuledownloads_reprendre else R.string.em_emuledownloads_pause2) to {
                                            if (paused) vm.ed2kResume(listOf(d.id)) else vm.ed2kPause(listOf(d.id))
                                        },
                                        appText(if (isSel) R.string.ac_action_deselectionner else R.string.ac_action_selectionner) to { selected = if (isSel) selected - d.id else selected + d.id },
                                    ),
                            ) { DownloadRow(d, categories, vm) }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
        if (!selecting) {
            FloatingActionButton({ dialog = "add" }, Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
                Icon(Icons.Default.Add, appText(R.string.em_emuledownloads_ajouter_liens))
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
    detail?.takeIf { !wide }?.let { id -> androidx.compose.runtime.key(id) { Ed2kDetailScreen(vm, id) { detail = null } } }
}

@Composable
private fun DownloadRow(d: Ed2kDownload, categories: List<Ed2kCategory>, vm: MainViewModel) {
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
        if (d.finished) d.path?.let { FailedCopyLine(vm, it) }
    }
}

private fun rowLine(d: Ed2kDownload): String {
    if (d.finished) return appText(R.string.em_emuledownloads_termine, Format.size(d.size)) + (if (d.finishedAt > 0) " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(d.finishedAt)) else "")
    val pct = (d.progress * 100).toInt()
    val parts = mutableListOf("$pct %", "${Format.size(d.done)} / ${Format.size(d.size)}")
    when (d.status) {
        DownloadStatus.ACTIVE -> {
            if (d.downRate > 0) parts += "↓ " + Format.rate(d.downRate) + " · " + Format.eta(d.etaSeconds)
            parts += appText(R.string.em_emuledownloads_sources, d.activeSources, d.sources)
            if (d.downRate == 0L && d.bestRank > 0) parts += appText(R.string.em_emuledownloads_rang_file, d.bestRank)
            // not in the first hour: the sources are still being found
            if (!d.wholeNow && System.currentTimeMillis() - d.added > 3_600_000L) parts += wholeLabel(d)
        }
        else -> parts += d.status.label
    }
    parts += appText(R.string.em_emuledownloads_priorite3) + d.effectivePriority.label.lowercase() + if (d.autoPriority) " (auto)" else ""
    if (d.sequential) parts += appText(R.string.em_emuledownloads_ordre)
    return parts.joinToString(" · ")
}

/** ED-97: whether the file can be finished: now, or when it last could. */
private fun wholeLabel(d: Ed2kDownload): String = when {
    d.wholeNow -> appText(R.string.em_complet_maintenant)
    d.lastSeenComplete > 0 -> appText(R.string.em_complet_vu, android.text.format.DateUtils.getRelativeTimeSpanString(d.lastSeenComplete).toString())
    else -> appText(R.string.em_complet_jamais)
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
        title = { Text(if (count > 1) appText(R.string.em_emuledownloads_retirer_telechargements, count) else appText(R.string.em_emuledownloads_retirer_telechargement)) },
        text = {
            Row(Modifier.checkRow(files) { files = it }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(files, null, RowControl)
                Text(appText(R.string.em_emuledownloads_supprimer_aussi_fichiers))
            }
        },
        confirmButton = { TextButton({ onConfirm(files) }) { Text(appText(R.string.em_emuledownloads_retirer)) } },
        dismissButton = { TextButton(onClose) { Text(appText(R.string.em_emuledownloads_annuler)) } },
    )
}

/** Category picker; [current] is checked. */
@Composable
private fun CategoryPicker(categories: List<Ed2kCategory>, current: Int?, onPick: (Int) -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(appText(R.string.em_emuledownloads_categorie2)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                categories.forEach { c ->
                    Row(Modifier.fillMaxWidth().radioRow(current == c.id) { onPick(c.id) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(current == c.id, null, RowControl)
                        Text(if (c.id == 0) appText(R.string.em_emuledownloads_aucune_tous) else c.name)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text(appText(R.string.em_emuledownloads_fermer)) } },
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
        title = { Text(appText(R.string.em_emuledownloads_renommer_fichier, items.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledownloads_remplacer_texte)) }, singleLine = true)
                OutlinedTextField(replace, { replace = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledownloads_text)) }, singleLine = true)
                OutlinedTextField(prefix, { prefix = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledownloads_ajouter_debut)) }, singleLine = true)
                OutlinedTextField(suffix, { suffix = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledownloads_ajouter_fin_avant)) }, singleLine = true)
                OutlinedTextField(number, { number = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledownloads_numeroter_partir_vide)) }, singleLine = true)
                Text(appText(R.string.em_emuledownloads_apercu), Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                preview.take(8).forEach { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (preview.size > 8) Text("…", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ onApply(find, replace, prefix, suffix, number.toIntOrNull()) }, enabled = items.isNotEmpty()) { Text(appText(R.string.em_emuledownloads_renommer)) } },
        dismissButton = { TextButton(onClose) { Text(appText(R.string.em_emuledownloads_annuler)) } },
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
                collection = appText(R.string.em_citation, c.name) + (if (c.author.isNotBlank()) appText(R.string.em_emuledownloads_collection_auteur, c.author) else "") + appText(R.string.em_emuledownloads_fichier_retire_lignes, c.files.size)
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
                    IconButton(onClose) { Icon(Icons.Default.Close, appText(R.string.em_emuledownloads_annuler)) }
                    Text(appText(R.string.em_emuledownloads_ajouter_emule), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton({ vm.ed2kAdd(links, opts); onClose() }, enabled = links.isNotEmpty()) {
                        Text(if (links.size > 1) appText(R.string.em_emuledownloads_ajouter_liens2, links.size) else appText(R.string.em_emuledownloads_ajouter))
                    }
                }
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledownloads_liens_file_ligne)) }, minLines = 3)
                    TextButton({ pickCollection.launch(arrayOf("*/*")) }) { Text(appText(R.string.em_emuledownloads_ouvrir_collection_emulecollection)) }
                    collection?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    // named presets (CF-35): one tap fills category, priority, pause and order
                    Text(appText(R.string.em_emuledownloads_prereglages), Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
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
                        TextButton({ savingPreset = true }) { Text(appText(R.string.em_emuledownloads_enregistrer_ces_choix)) }
                    }
                    presetName?.let { n ->
                        TextButton({ vm.removePreset(n); presetName = null }) { Text(appText(R.string.em_emuledownloads_supprimer_prereglage, n)) }
                    }
                    Text(appText(R.string.em_emuledownloads_categorie2), Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth().radioRow(category == null) { category = null }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(category == null, null, RowControl)
                        Text(appText(R.string.em_emuledownloads_automatique_regles_categories))
                    }
                    categories.forEach { c ->
                        Row(Modifier.fillMaxWidth().radioRow(category == c.id) { category = c.id }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(category == c.id, null, RowControl)
                            Text(if (c.id == 0) appText(R.string.em_emuledownloads_aucune) else c.name)
                        }
                    }
                    Text(appText(R.string.em_emuledownloads_priorite), Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth().radioRow(priority == null) { priority = null }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(priority == null, null, RowControl)
                        Text(appText(R.string.em_emuledownloads_automatique_haute_rare))
                    }
                    Ed2kPriority.entries.reversed().forEach { p ->
                        Row(Modifier.fillMaxWidth().radioRow(priority == p) { priority = p }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(priority == p, null, RowControl)
                            Text(p.label)
                        }
                    }
                    Row(Modifier.fillMaxWidth().checkRow(paused) { paused = it }.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(paused, null, RowControl)
                        Text(appText(R.string.em_emuledownloads_ajouter_pause))
                    }
                    Row(Modifier.fillMaxWidth().checkRow(sequential) { sequential = it }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(sequential, null, RowControl)
                        Column {
                            Text(appText(R.string.em_emuledownloads_telecharger_ordre))
                            Text(appText(R.string.em_emuledownloads_lire_video_pendant), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    Text(appText(R.string.em_emuledownloads_reprendre_telechargement_emule), fontWeight = FontWeight.SemiBold)
                    Text(
                        appText(R.string.em_emuledownloads_choisis_abord_fichier),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton({ pickMet.launch(arrayOf("*/*")) }) { Text(appText(R.string.em_emuledownloads_importer_part_met)) }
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
        title = { Text(appText(R.string.em_emuledownloads_nouveau_prereglage)) },
        text = {
            Column {
                Text(appText(R.string.em_emuledownloads_garde_categorie_son), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it.take(30) }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(appText(R.string.em_emuledownloads_nom_series_musique)) }, singleLine = true)
            }
        },
        confirmButton = { TextButton({ onSave(name.trim()); onClose() }, enabled = name.isNotBlank()) { Text(appText(R.string.em_emuledownloads_enregistrer)) } },
        dismissButton = { TextButton(onClose) { Text(appText(R.string.em_emuledownloads_annuler)) } },
    )
}

// ---------------------------------------------------------------- detail screen

private val DETAIL_TABS: List<String>
    get() = listOf(appText(R.string.em_emuledownloads_infos), appText(R.string.em_emulescreen_sources), appText(R.string.em_emuledownloads_parties), appText(R.string.em_emuledownloads_notes), appText(R.string.em_emuledownloads_liens))

/** Full-screen detail of one eMule download: Infos, Sources, Parties, Notes, Liens. */
@Composable
fun Ed2kDetailScreen(vm: MainViewModel, id: String, inline: Boolean = false, onClose: () -> Unit) {
    val all by vm.ed2kDownloads.collectAsState()
    val categories by vm.ed2kCategories.collectAsState()
    val d = all.firstOrNull { it.id == id }
    var tab by rememberSaveable { mutableStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }

    // GE-2: on a wide screen the detail sits beside the list (inline); elsewhere it covers the screen, as before
    val page: @Composable () -> Unit = {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, appText(R.string.em_emuledownloads_retour)) }
                    Text(d?.name ?: appText(R.string.em_emuledownloads_telechargement), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    if (d != null && !d.finished) {
                        if (d.status == DownloadStatus.ACTIVE) IconButton({ vm.ed2kPause(listOf(id)) }) { Icon(Icons.Default.Pause, appText(R.string.em_emuledownloads_pause2)) }
                        else IconButton({ vm.ed2kResume(listOf(id)) }) { Icon(Icons.Default.PlayArrow, appText(R.string.em_emuledownloads_reprendre)) }
                    }
                    IconButton({ dialog = "delete" }) { Icon(Icons.Default.Delete, appText(R.string.em_emuledownloads_retirer)) }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, appText(R.string.em_emuledownloads_plus_actions)) }
                        DropdownMenu(menu, { menu = false }) {
                            if (d != null && fr.lillite.partage.core.media.SubtitleNeighbours.isMedia(d.name)) {
                                DropdownMenuItem({ Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lecteur_lire)) }, { vm.ed2kPlay(id)
                                    menu = false })
                            }
                            DropdownMenuItem({ Text(if (d?.finished == true) appText(R.string.em_emuledownloads_ouvrir) else appText(R.string.em_emuledownloads_apercu_ouvrir_debut)) }, { vm.ed2kOpen(id); menu = false })
                            if (d != null && !d.finished) {
                                DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_arreter_oublie_sources)) }, { vm.ed2kStop(listOf(id)); menu = false })
                                DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_prendre_sources_partagees)) }, { vm.ed2kForceA4af(id); menu = false })
                                DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_rendre_sources_partagees)) }, { vm.ed2kForceA4af(null); menu = false })
                                if (d.name.lowercase().endsWith(".zip")) {
                                    DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_recuperer_archive_partielle)) }, { vm.ed2kRecover(id); menu = false })
                                }
                            }
                            DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_renommer2)) }, { dialog = "rename"; menu = false })
                            DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_dossier_destination)) }, { dialog = "folder"; menu = false })
                            DropdownMenuItem({ Text(appText(R.string.em_emuledownloads_categorie)) }, { dialog = "category"; menu = false })
                        }
                    }
                }
                androidx.compose.material3.PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                    DETAIL_TABS.forEachIndexed { i, name -> androidx.compose.material3.Tab(tab == i, { tab = i }, text = { Text(name) }) }
                }
                if (d == null) {
                    Text(appText(R.string.em_emuledownloads_telechargement_plus_liste), Modifier.padding(16.dp))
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
    if (inline) {
        // beside the list: ListDetailLayout gives the back gesture to its close
        page()
    } else {
        Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) { page() }
    }

    when (dialog) {
        "delete" -> {
            var files by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(appText(R.string.em_emuledownloads_retirer_telechargement)) },
                text = {
                    Row(Modifier.checkRow(files) { files = it }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(files, null, RowControl)
                        Text(appText(R.string.em_emuledownloads_supprimer_aussi_fichier))
                    }
                },
                confirmButton = { TextButton({ vm.ed2kRemove(listOf(id), files); dialog = null; onClose() }) { Text(appText(R.string.em_emuledownloads_retirer)) } },
                dismissButton = { TextButton({ dialog = null }) { Text(appText(R.string.em_emuledownloads_annuler)) } },
            )
        }
        "rename" -> TextDialog(appText(R.string.em_emuledownloads_renommer), appText(R.string.em_emuledownloads_nouveau_nom), d?.name.orEmpty(), { vm.ed2kRename(id, it); dialog = null }) { dialog = null }
        "folder" -> SubFolderDialog(
            vm, appText(R.string.em_emuledownloads_dossier_destination_dossier), "", vm.engines.ed2k.downloadDir, close = { dialog = null },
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
        dismissButton = { TextButton(onClose) { Text(appText(R.string.em_emuledownloads_annuler)) } },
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
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(help, style = MaterialTheme.typography.bodySmall)
        }
        androidx.compose.material3.Switch(on, null)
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
        InfoLine(appText(R.string.em_emuledownloads_etat), if (d.finished) appText(R.string.em_emuledownloads_termine2) else d.status.label)
        d.warnings.forEach { w -> Text("⚠ $w", Modifier.padding(vertical = 2.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        InfoLine(appText(R.string.em_emuledownloads_progression), appText(R.string.em_emuledownloads_text2, (d.progress * 100).toInt(), Format.size(d.done), Format.size(d.size)))
        if (!d.finished) {
            InfoLine(appText(R.string.em_emuledownloads_vitesse), Format.rate(d.downRate) + if (d.downRate > 0) appText(R.string.em_emuledownloads_reste, Format.eta(d.etaSeconds)) else "")
            InfoLine(
                appText(R.string.em_emulescreen_sources),
                appText(R.string.em_emuledownloads_connues_envoient_file, d.sources, d.activeSources, d.queuedSources) +
                    if (d.bestRank > 0) appText(R.string.em_emuledownloads_meilleur_rang, d.bestRank) else "",
            )
            InfoLine(appText(R.string.em_emuledownloads_parties), appText(R.string.em_emuledownloads_completes, d.parts.count { it.toInt() == 2 }, d.parts.size))
            InfoLine(appText(R.string.em_complet_titre), wholeLabel(d).replaceFirstChar { it.uppercase() })
        }
        InfoLine(appText(R.string.em_emuledownloads_ajoute), fmt.format(Date(d.added)))
        if (d.finishedAt > 0) InfoLine(appText(R.string.em_emuledownloads_termine3), fmt.format(Date(d.finishedAt)))
        InfoLine(appText(R.string.em_emuledownloads_categorie2), categories.firstOrNull { it.id == d.category }?.name ?: appText(R.string.em_emuledownloads_tous))
        info?.let { i ->
            InfoLine("MD4", i.md4.uppercase())
            InfoLine("AICH", i.aich ?: appText(R.string.em_emuledownloads_encore_racine_confiance))
            i.path?.let { InfoLine(appText(R.string.em_emuledownloads_fichier), it) }
        }
        if (!d.finished) {
            Text(appText(R.string.em_emuledownloads_priorite), Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth().radioRow(d.autoPriority) { vm.ed2kPriority(listOf(d.id), null) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(d.autoPriority, null, RowControl)
                Text(appText(R.string.em_emuledownloads_automatique) + if (d.autoPriority) appText(R.string.em_emuledownloads_moment, d.effectivePriority.label.lowercase()) else "")
            }
            Ed2kPriority.entries.reversed().forEach { p ->
                Row(Modifier.fillMaxWidth().radioRow(!d.autoPriority && d.priority == p) { vm.ed2kPriority(listOf(d.id), p) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(!d.autoPriority && d.priority == p, null, RowControl)
                    Text(p.label)
                }
            }
            Text(appText(R.string.em_emuledownloads_ordre_parties), Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
            SwitchLine(appText(R.string.em_emuledownloads_ordre2), appText(R.string.em_emuledownloads_lire_pendant_telechargement), d.sequential) { vm.ed2kSequential(d.id, it) }
            SwitchLine(appText(R.string.em_emuledownloads_premiere_derniere_parties), appText(R.string.em_emuledownloads_apercu_videos_archives), d.firstLast) { vm.ed2kFirstLast(d.id, it) }
            SwitchLine(appText(R.string.em_emuledownloads_sources_partagees_vers), appText(R.string.em_emuledownloads_source_aussi_autre), d.a4af) { vm.ed2kA4af(d.id, it) }
            FileSettings(vm, d)
        }
    }
}

/** This file's own settings (Sivka): they override the global ones for this download only. */
@Composable
private fun FileSettings(vm: MainViewModel, d: Ed2kDownload) {
    var editing by remember { mutableStateOf<String?>(null) }
    Text(appText(R.string.em_emuledownloads_reglages_fichier), Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
    Text(appText(R.string.em_emuledownloads_ils_remplacent_reglages), style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth().clickable { editing = "max" }.padding(vertical = 6.dp)) {
        Text(appText(R.string.em_emuledownloads_sources_plus), Modifier.weight(1f))
        Text(if (d.maxSources <= 0) appText(R.string.em_emuledownloads_comme_reglage_general) else d.maxSources.toString(), color = MaterialTheme.colorScheme.primary)
    }
    Row(Modifier.fillMaxWidth().clickable { editing = "nnp" }.padding(vertical = 6.dp)) {
        Text(appText(R.string.em_emuledownloads_retirer_source_sans), Modifier.weight(1f))
        Text(
            when { d.dropNoNeeded < 0 -> appText(R.string.em_emuledownloads_reglage_general); d.dropNoNeeded == 0 -> appText(R.string.em_emuledownloads_jamais); else -> appText(R.string.em_emuledownloads_min, d.dropNoNeeded) },
            color = MaterialTheme.colorScheme.primary,
        )
    }
    if (d.forbiddenCount > 0) Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(appText(R.string.em_emuledownloads_source_retiree_bon, d.forbiddenCount), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton({ vm.ed2kUnforbidSources(d.id) }) { Text(appText(R.string.em_emuledownloads_reprendre2)) }
    }
    when (editing) {
        "max" -> TextDialog(appText(R.string.em_emuledownloads_sources_plus), appText(R.string.em_emuledownloads_comme_reglage_general2), d.maxSources.coerceAtLeast(0).toString(), { t ->
            t.trim().toIntOrNull()?.let { vm.ed2kFileSettings(d.id, it.coerceAtLeast(0), d.dropNoNeeded) }
            editing = null
        }) { editing = null }
        "nnp" -> TextDialog(appText(R.string.em_emuledownloads_sans_partie_utile), appText(R.string.em_emuledownloads_minutes_vide_reglage), if (d.dropNoNeeded < 0) "" else d.dropNoNeeded.toString(), { t ->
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
                Text(appText(R.string.em_emuledownloads_sources_connectees_envoient, sources.size, sources.count { it.connected }, sources.count { it.downRate > 0 }), fontWeight = FontWeight.SemiBold)
                val byOrigin = fr.lillite.partage.ed2k.SourceOrigin.entries.map { o -> o to sources.count { o in it.origins } }.filter { it.second > 0 }
                if (byOrigin.isNotEmpty()) Text(appText(R.string.em_emuledownloads_origine) + byOrigin.joinToString(" · ") { "${it.first.label} ${it.second}" }, style = MaterialTheme.typography.bodySmall)
                // BD-13: what each origin brings, and what only it brought
                fr.lillite.partage.ed2k.SourceTally.of(sources).forEach { o ->
                    Text(appText(R.string.origine_personnes, o.origin.label, o.found, o.reached, o.alone), style = MaterialTheme.typography.bodySmall)
                }
                sx?.let { s ->
                    Text(
                        appText(R.string.em_emuledownloads_echange_sources_toute, s.requestsSent, s.sourcesReceived, s.requestsReceived, s.sourcesSent),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (!d.finished) TextButton({ adding = true }) { Text(appText(R.string.em_emuledownloads_ajouter_source_port)) }
                if (graph.size >= 2) {
                    Text(appText(R.string.em_emuledownloads_derniere_heure_sources, Format.rate(graph.sumOf { it.rate } / graph.size)), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
                    SourceGraph(graph, Modifier.fillMaxWidth().height(72.dp).padding(vertical = 4.dp))
                }
                if (!d.finished) {
                    Text(appText(R.string.em_emuledownloads_retirer_coup_sources), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton({ vm.ed2kDropSources(d.id, 0) }) { Text(appText(R.string.em_emuledownloads_sans_partie_utile)) }
                        TextButton({ vm.ed2kDropSources(d.id, 1) }) { Text(appText(R.string.em_emuledownloads_file_pleine)) }
                        TextButton({ vm.ed2kDropSources(d.id, 3) }) { Text(appText(R.string.em_emuledownloads_injoignables)) }
                    }
                    if (dropped.isNotEmpty()) TextButton({ showDropped = !showDropped }) { Text(appText(R.string.em_emuledownloads_source_mise_cote, dropped.size) + if (showDropped) " ▾" else " ▸") }
                    if (showDropped) dropped.take(200).forEach { (a, min) -> Text(appText(R.string.em_emuledownloads_revient_min, a, min), style = MaterialTheme.typography.bodySmall) }
                }
            }
            HorizontalDivider()
        }
        if (sources.isEmpty()) item { Text(if (d.finished) appText(R.string.em_emuledownloads_fichier_termine_plus) else appText(R.string.em_emuledownloads_aucune_source_instant), Modifier.padding(16.dp)) }
        itemsByKey(sorted, key = { it.address + ":" + it.port }) { s ->
            Column(Modifier.fillMaxWidth().clickable { picked = s }.padding(horizontal = 16.dp, vertical = 6.dp)) {
                val friend = s.userHash != null && s.userHash in friendHashes
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SoftwareBadge(s.software)
                    Text(
                        (if (friend) "★ " else "") + listOfNotNull(s.software, s.client?.takeIf { it.isNotBlank() }).joinToString(" · ").ifEmpty { appText(R.string.em_emuledownloads_client_encore_contacte) } +
                            " · " + vm.flagOf(s.country) + s.address + ":" + s.port + if (s.lowId) appText(R.string.em_emuledownloads_basse) else "",
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (friend) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Unspecified,
                    )
                }
                val state = when {
                    s.downRate > 0 -> appText(R.string.em_emuledownloads_envoie) + Format.rate(s.downRate)
                    s.noNeededParts -> appText(R.string.em_emuledownloads_aucune_partie_utile)
                    s.queueFull -> appText(R.string.em_emuledownloads_file_pleine2)
                    s.queueRank > 0 -> appText(R.string.em_emuledownloads_file_rang, s.queueRank)
                    s.a4af -> appText(R.string.em_emuledownloads_demandee_autre_fichier)
                    s.connected -> appText(R.string.em_emuledownloads_connectee)
                    s.failures > 0 -> appText(R.string.em_emuledownloads_injoignable_echec, s.failures)
                    else -> appText(R.string.em_emuledownloads_attente_connexion)
                }
                val parts = s.parts?.let { appText(R.string.em_emuledownloads_parties2, it, s.totalParts) } ?: ""
                Text(
                    state + askedLabel(s) + parts + (if (s.downloaded > 0) appText(R.string.em_emuledownloads_recu, Format.size(s.downloaded)) else "") +
                        " · " + s.origins.joinToString("+") { it.label } + if (s.obfuscation) appText(R.string.em_emuledownloads_chiffree) else "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            HorizontalDivider()
        }
    }
    picked?.let { s -> SourceDialog(vm, s, onForbid = if (d.finished) null else ({ vm.ed2kForbidSource(d.id, s.address, s.port) })) { picked = null } }
    if (adding) {
        TextDialog(appText(R.string.em_emuledownloads_ajouter_sources), appText(R.string.em_emuledownloads_port_separees_virgules), "", { t ->
            vm.ed2kAddSources(d.id, t.split(',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() })
            adding = false
        }) { adding = false }
    }
}

/** ED-99: the parts a source is asked for, or sends when its data comes, counted from 1 as people do; empty when nothing is asked. */
internal fun askedLabel(s: fr.lillite.partage.ed2k.SourceInfo): String {
    if (s.askedParts.isEmpty()) return ""
    val parts = s.askedParts.joinToString(", ") { "${it + 1}" }
    return appText(if (s.downRate > 0) R.string.em_source_parties_recues else R.string.em_source_parties_demandees, parts)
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
                    appText(R.string.em_emuledownloads_logiciel) + (s.software ?: appText(R.string.em_emuledownloads_encore_connu)),
                    appText(R.string.em_emuledownloads_adresse) + vm.flagOf(s.country) + s.address + ":" + s.port + if (s.lowId) appText(R.string.em_emuledownloads_basse) else "",
                    appText(R.string.em_emuledownloads_origine) + s.origins.joinToString(", ") { it.label },
                    s.parts?.let { appText(R.string.em_emuledownloads_parties3, it, s.totalParts) },
                    askedLabel(s).removePrefix(" · ").ifEmpty { null },
                    if (s.downloaded > 0) appText(R.string.em_emuledownloads_recu_lui) + Format.size(s.downloaded) else null,
                    if (s.queueRank > 0) appText(R.string.em_emuledownloads_ton_rang_file, s.queueRank) else null,
                    if (s.obfuscation) appText(R.string.em_emuledownloads_connexion_chiffree) else null,
                    s.userHash?.let { appText(R.string.em_emuledownloads_empreinte, it) },
                ).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (!note.isNullOrBlank()) Text(appText(R.string.em_emuledownloads_note, note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                if (s.lowId) Text(appText(R.string.em_emuledownloads_basse_joignable_son), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                TextButton({ chatting = true }) { Text(appText(R.string.em_emuledownloads_envoyer_message)) }
                TextButton({ vm.askShared(s.address, s.port, name) }) { Text(appText(R.string.em_emuledownloads_voir_ses_fichiers)) }
                TextButton({ vm.addFriend(name, s.address, s.port); vm.copyMessage(appText(R.string.em_emuledownloads_ajoute_tes_amis, name)) }) { Text(appText(R.string.em_emuledownloads_ajouter_ami)) }
                TextButton({
                    (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText("ed2k", fr.lillite.partage.core.Links.friendLink(name, s.address, s.port)))
                    vm.copyMessage(appText(R.string.em_emuledownloads_lien_ami_copie))
                }) { Text(appText(R.string.em_emuledownloads_copier_son_lien)) }
                TextButton({ noting = true }) { Text(if (note.isNullOrBlank()) appText(R.string.em_emuledownloads_ajouter_note_privee) else appText(R.string.em_emuledownloads_modifier_note)) }
                if (onForbid != null) TextButton({ onForbid(); vm.copyMessage(appText(R.string.em_emuledownloads_source_retiree_elle)); close() }) { Text(appText(R.string.em_emuledownloads_retirer_plus_demander)) }
                TextButton({ banning = true }) { Text(appText(R.string.em_emuledownloads_bannir), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.em_emuledownloads_fermer)) } },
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
        title = { Text(appText(R.string.em_emuledownloads_bannir2, name)) },
        text = { Text(appText(R.string.em_emuledownloads_plus_aucun_echange)) },
        confirmButton = {
            TextButton({ vm.ed2kBanClient(s.userHash, s.address, name, 24); banning = false; close() }) { Text(appText(R.string.em_emuledownloads_bannir3)) }
        },
        dismissButton = { TextButton({ banning = false }) { Text(appText(R.string.em_emuledownloads_annuler)) } },
    )
}

/** Sources (line) and speed (area) over the last hour, each on its own scale. */
@Composable
private fun SourceGraph(points: List<fr.lillite.partage.ed2k.GraphPoint>, modifier: Modifier) {
    val speed = MaterialTheme.colorScheme.primary
    val count = MaterialTheme.colorScheme.tertiary
    // AL-11: the curves in one sentence
    val last = points.last()
    val spoken = appText(R.string.al_graphique_sources, last.sources, points.maxOf { it.sources }, Format.rate(last.rate), Format.rate(points.maxOf { it.rate }))
    androidx.compose.foundation.Canvas(modifier.semantics { contentDescription = spoken }) {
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
        Text(appText(R.string.em_emuledownloads_sources_max, points.maxOf { it.sources }), style = MaterialTheme.typography.labelSmall, color = count)
        Text(appText(R.string.em_emuledownloads_vitesse_max, Format.rate(points.maxOf { it.rate })), style = MaterialTheme.typography.labelSmall, color = speed)
    }
}

@Composable
private fun PartsTab(d: Ed2kDownload) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        if (d.finished || d.parts.isEmpty()) {
            Text(appText(R.string.em_emuledownloads_toutes_parties_sont))
            return@Column
        }
        val counts = IntArray(4).also { c -> d.parts.forEach { c[it.toInt().coerceIn(0, 3)]++ } }
        Text(appText(R.string.em_emuledownloads_parties_completes_cours, d.parts.size, counts[2], counts[1], counts[0]) + if (counts[3] > 0) appText(R.string.em_emuledownloads_corrompues_reparation, counts[3]) else "")
        val noSource = d.parts.indices.count { d.parts[it].toInt() == 0 && d.availability.getOrElse(it) { 0 } == 0 }
        if (noSource > 0) Text(appText(R.string.em_emuledownloads_partie_manquante_aucune, noSource), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        Text(wholeLabel(d).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall)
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
        item(Color(0xFF2E7D32), appText(R.string.em_emuledownloads_complete))
        item(Color(0xFFF9A825), appText(R.string.em_emuledownloads_cours2))
        item(Color(0xFF1565C0), appText(R.string.em_emuledownloads_chez_sources))
        item(Color(0xFF8E24AA), appText(R.string.em_emuledownloads_rare_source))
        item(MaterialTheme.colorScheme.surfaceVariant, appText(R.string.em_emuledownloads_chez_aucune_source))
        item(Color(0xFFC62828), appText(R.string.em_emuledownloads_legende_corrompue))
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
    Text(appText(R.string.em_emuledownloads_note_mon_commentaire), fontWeight = FontWeight.SemiBold)
    Text(appText(R.string.em_emuledownloads_visibles_ceux_telechargent), style = MaterialTheme.typography.bodySmall)
    fr.lillite.partage.ed2k.KadNote.RATINGS.forEachIndexed { i, label ->
        Row(Modifier.fillMaxWidth().clickable { rating = i }, verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.RadioButton(rating == i, { rating = i })
            Text(label)
        }
    }
    androidx.compose.material3.OutlinedTextField(
        comment, { comment = it.take(fr.lillite.partage.ed2k.SharedFiles.MAX_COMMENT) },
        Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledownloads_commentaire)) }, singleLine = true,
        supportingText = { Text("${comment.length}/${fr.lillite.partage.ed2k.SharedFiles.MAX_COMMENT}") },
    )
    TextButton({ vm.setNote(md4, rating, comment.trim()); vm.copyMessage(appText(R.string.em_emuledownloads_note_enregistree)) }, enabled = changed) { Text(appText(R.string.em_emuledownloads_enregistrer_note)) }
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
            Text(appText(R.string.em_emuledownloads_envoyes_sources), fontWeight = FontWeight.SemiBold)
            fromSources.forEach { c ->
                Text(
                    appText(R.string.em_libelle_valeur, c.client, fr.lillite.partage.ed2k.KadNote.RATINGS.getOrElse(c.rating) { "?" }) + if (c.comment.isNotBlank()) " " + appText(R.string.em_citation, c.comment) else "",
                    Modifier.padding(vertical = 3.dp),
                    color = if (c.rating == 1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
        }
        MyNoteEditor(vm, d.id)
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text(appText(R.string.em_emuledownloads_notes_commentaires_publies), style = MaterialTheme.typography.bodySmall)
        TextButton({ load() }, enabled = !loading) { Text(if (loading) appText(R.string.em_emuledownloads_recherche_kad_jusqu) else appText(R.string.em_emuledownloads_chercher_nouveau)) }
        val list = notes
        when {
            list == null -> {}
            list.isEmpty() -> Text(appText(R.string.em_emuledownloads_aucune_note_trouvee))
            else -> {
                val rated = list.filter { it.rating > 0 }
                if (rated.isNotEmpty()) Text(appText(R.string.em_emuledownloads_moyenne) + "%.1f".format(rated.map { it.rating }.average()) + appText(R.string.em_emuledownloads_note2, rated.size), fontWeight = FontWeight.SemiBold)
                val fakes = list.count { it.rating == 1 }
                if (fakes > 0) Text(appText(R.string.em_emuledownloads_personne_signalent_faux, fakes), color = MaterialTheme.colorScheme.error)
                list.forEach { n ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(fr.lillite.partage.ed2k.KadNote.RATINGS.getOrElse(n.rating) { "?" }.let { r -> if (n.comment.isNotBlank()) appText(R.string.em_libelle_valeur, r, appText(R.string.em_citation, n.comment)) else r })
                        if (n.fileName.isNotBlank() && n.fileName != d.name) Text(appText(R.string.em_emuledownloads_nomme, n.fileName), style = MaterialTheme.typography.bodySmall)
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
    val i = info ?: run { Text(appText(R.string.em_emuledownloads_chargement), Modifier.padding(16.dp)); return }
    val formats = listOf(
        appText(R.string.em_emuledownloads_lien) to i.link,
        appText(R.string.em_emuledownloads_lien_source) to i.linkWithSources,
        "HTML" to appText(R.string.em_emuledownloads_href, i.link, htmlEscape(i.name)),
        appText(R.string.em_emuledownloads_bbcode_forums) to "[url=${i.link}]${i.name}[/url]",
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        formats.forEach { (label, value) ->
            Text(label, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            Text(value, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
            Row {
                TextButton({
                    if (TextOut.copy(ctx, label, value)) vm.copyMessage(appText(R.string.em_emuledownloads_copie, label))
                }) { Text(appText(R.string.em_emuledownloads_copier)) }
                TextButton({
                    TextOut.share(ctx, null, value)
                }) { Text(appText(R.string.em_emuledownloads_partager)) }
            }
        }
        Text(appText(R.string.em_emuledownloads_rapport_fichier), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        Text(appText(R.string.em_emuledownloads_resume_coller_forum), style = MaterialTheme.typography.bodySmall)
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        Row {
            TextButton({
                scope.launch {
                    val r = vm.ed2kReport(d.id) ?: return@launch
                    if (TextOut.copy(ctx, appText(R.string.em_emuledownloads_rapport), r)) vm.copyMessage(appText(R.string.em_emuledownloads_rapport_copie))
                }
            }) { Text(appText(R.string.em_emuledownloads_copier_rapport)) }
            TextButton({
                scope.launch {
                    val r = vm.ed2kReport(d.id) ?: return@launch
                    TextOut.share(ctx, null, r)
                }
            }) { Text(appText(R.string.em_emuledownloads_partager)) }
        }
        if (i.partHashes.isNotEmpty()) Text(appText(R.string.em_emuledownloads_lien_contient_empreintes, i.partHashes.size), style = MaterialTheme.typography.bodySmall)
        Text(appText(R.string.em_emuledownloads_code), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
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
        Text(appText(R.string.em_emuledownloads_lien_trop_long), style = MaterialTheme.typography.bodySmall)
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
                    IconButton(onClose) { Icon(Icons.Default.Close, appText(R.string.em_emuledownloads_fermer)) }
                    Text(appText(R.string.em_emuledownloads_historique2, history.size), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton({ clearing = true }, enabled = history.isNotEmpty()) { Text(appText(R.string.em_emuledownloads_tout_effacer)) }
                }
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text(appText(R.string.em_emuledownloads_filtrer)) }, singleLine = true)
                LazyColumn(Modifier.fillMaxSize()) {
                    itemsByKey(list, key = { it.md4 + it.finished }) { h ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(h.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    Format.size(h.size) + appText(R.string.em_emuledownloads_termine4) + fmt.format(Date(h.finished)) +
                                        (categories.firstOrNull { it.id == h.category && it.id != 0 }?.let { " · ${it.name}" } ?: "") +
                                        if (java.io.File(h.path).isFile) "" else appText(R.string.em_emuledownloads_fichier_supprime_deplace),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            IconButton({ vm.ed2kRemoveHistory(h.md4) }) { Icon(Icons.Default.Delete, appText(R.string.em_emuledownloads_effacer_historique)) }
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
            title = { Text(appText(R.string.em_emuledownloads_effacer_tout_historique)) },
            text = { Text(appText(R.string.em_emuledownloads_fichiers_restent_seule)) },
            confirmButton = { TextButton({ vm.ed2kClearHistory(); clearing = false }) { Text(appText(R.string.em_emuledownloads_effacer)) } },
            dismissButton = { TextButton({ clearing = false }) { Text(appText(R.string.em_emuledownloads_annuler)) } },
        )
    }
}

private val CATEGORY_COLORS = listOf(0xFF607D8B, 0xFF1565C0, 0xFF2E7D32, 0xFFC62828, 0xFF6A1B9A, 0xFFEF6C00, 0xFF00838F, 0xFF4E342E)

/** AL-10: the name of each colour of [CATEGORY_COLORS], in the same order. */
private val CATEGORY_COLOR_NAMES = listOf(
    R.string.al_couleur_gris, R.string.al_couleur_bleu, R.string.al_couleur_vert, R.string.al_couleur_rouge,
    R.string.al_couleur_violet, R.string.al_couleur_orange, R.string.al_couleur_turquoise, R.string.al_couleur_marron,
)

@Composable
private fun CategoriesScreen(vm: MainViewModel, onClose: () -> Unit) {
    val categories by vm.ed2kCategories.collectAsState()
    var editing by remember { mutableStateOf<Ed2kCategory?>(null) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.Default.Close, appText(R.string.em_emuledownloads_fermer)) }
                    Text(appText(R.string.em_emuledownloads_categories_emule), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton({ editing = Ed2kCategory(0, "", color = CATEGORY_COLORS[categories.size % CATEGORY_COLORS.size]) }) { Text(appText(R.string.em_emuledownloads_nouvelle)) }
                }
                Text(
                    appText(R.string.em_emuledownloads_chaque_categorie_son),
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                )
                LazyColumn(Modifier.fillMaxSize()) {
                    items(categories.filter { it.id != 0 }, key = { it.id }) { c ->
                        Row(Modifier.fillMaxWidth().clickable { editing = c }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(8.dp).height(32.dp).background(Color(c.color)))
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(c.name, fontWeight = FontWeight.Medium)
                                Text(
                                    appText(R.string.em_emuledownloads_dossier) + c.folder.ifEmpty { "eMule" } +
                                        (if (c.extensions.isNotEmpty()) appText(R.string.em_emuledownloads_extensions) + c.extensions.joinToString(", ") else "") +
                                        (if (c.words.isNotEmpty()) appText(R.string.em_emuledownloads_mots) + c.words.joinToString(", ") else "") +
                                        (c.priority?.let { appText(R.string.em_emuledownloads_priorite4, it.label.lowercase()) } ?: ""),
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
        title = { Text(if (c.id == 0) appText(R.string.em_emuledownloads_nouvelle_categorie) else appText(R.string.em_emuledownloads_categorie2)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledownloads_nom)) }, singleLine = true)
                SubFolderField(vm, appText(R.string.em_emuledownloads_dossier2), folder, { folder = it }, vm.engines.ed2k.downloadDir, emptyLabel = appText(R.string.em_emuledownloads_dossier_nom_categorie))
                OutlinedTextField(exts, { exts = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledownloads_extensions_mkv)) }, singleLine = true)
                OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledownloads_mots_nom)) }, singleLine = true)
                Text(appText(R.string.em_emuledownloads_couleur), Modifier.padding(top = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CATEGORY_COLORS.forEachIndexed { i, k ->
                        // AL-10: its name and whether it is the chosen one, for TalkBack
                        val name = appText(CATEGORY_COLOR_NAMES[i])
                        Box(
                            Modifier.width(28.dp).height(28.dp).background(Color(k)).radioRow(k == color) { color = k }.clearAndSetSemantics {
                                contentDescription = name
                                role = Role.RadioButton
                                selected = k == color
                                onClick {
                                    color = k
                                    true
                                }
                            },
                            contentAlignment = Alignment.Center,
                        ) { if (k == color) Text("✓", color = Color.White) }
                    }
                }
                Text(appText(R.string.em_emuledownloads_priorite_nouveaux_telechargements), Modifier.padding(top = 8.dp))
                (listOf<Ed2kPriority?>(null) + Ed2kPriority.entries.reversed()).forEach { p ->
                    Row(Modifier.fillMaxWidth().radioRow(priority == p) { priority = p }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(priority == p, null, RowControl)
                        Text(p?.label ?: appText(R.string.em_emuledownloads_habituelle))
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                vm.ed2kSaveCategory(c.copy(name = name.trim(), folder = folder.trim().ifEmpty { name.trim() }, extensions = split(exts), words = split(words), color = color, priority = priority))
                onClose()
            }, enabled = name.isNotBlank()) { Text(appText(R.string.em_emuledownloads_enregistrer)) }
        },
        dismissButton = {
            Row {
                if (c.id != 0) TextButton({ vm.ed2kDeleteCategory(c.id); onClose() }) { Text(appText(R.string.em_emuledownloads_supprimer)) }
                TextButton(onClose) { Text(appText(R.string.em_emuledownloads_annuler)) }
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
        Text(appText(R.string.em_emuledownloads_commencer), style = MaterialTheme.typography.titleSmall)
        TextButton({ vm.update { it.copy(searchEmule = true) }; vm.goTo(fr.lillite.partage.Tabs.SEARCH) }) { Text(appText(R.string.em_emuledownloads_chercher_fichier_emule)) }
        TextButton({ vm.checkClipboard(clipboard.getText()?.text, force = true) }) { Text(appText(R.string.em_emuledownloads_coller_lien_copie)) }
        TextButton({ collection.launch(arrayOf("*/*")) }) { Text(appText(R.string.em_emuledownloads_importer_collection_emule)) }
    }
}
