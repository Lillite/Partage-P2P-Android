package fr.lillite.partage.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.i18n.appText

private enum class StateFilter(@androidx.annotation.StringRes private val labelRes: Int) {
    ALL(R.string.bt_torrentsscreen_tous), DOWNLOADING(R.string.bt_torrentsscreen_cours), SEEDING(R.string.bt_torrentsscreen_partage), DONE(R.string.bt_torrentsscreen_termines),
    PAUSED(R.string.bt_torrentsscreen_pause), ACTIVE(R.string.bt_torrentsscreen_actifs), INACTIVE(R.string.bt_torrentsscreen_inactifs), ERROR(R.string.bt_torrentsscreen_erreurs);

    /** Lot L3: read in the app's language when shown. */
    val label: String get() = appText(labelRes)

    fun accepts(t: BtTorrent) = when (this) {
        ALL -> true
        DOWNLOADING -> t.state in setOf(TransferState.DOWNLOADING, TransferState.METADATA, TransferState.STALLED, TransferState.QUEUED, TransferState.CHECKING)
        SEEDING -> t.state == TransferState.SEEDING
        DONE -> t.progress >= 1f
        PAUSED -> t.state == TransferState.PAUSED || t.state == TransferState.FINISHED
        ACTIVE -> t.isActive
        INACTIVE -> !t.isActive
        ERROR -> t.state == TransferState.ERROR
    }
}

private enum class SortKey(@androidx.annotation.StringRes private val labelRes: Int) {
    QUEUE(R.string.bt_torrentdetailscreen_file_attente), NAME(R.string.bt_torrentsscreen_nom), SIZE(R.string.bt_torrentsscreen_taille), PROGRESS(R.string.bt_torrentsscreen_progression), DOWN(R.string.bt_torrentsscreen_vitesse_reception),
    UP(R.string.bt_torrentsscreen_vitesse_envoi), RATIO(R.string.bt_btstatstab_ratio), ADDED(R.string.bt_torrentsscreen_date_ajout), PEERS(R.string.bt_btstatstab_pairs), ETA(R.string.bt_torrentdetailscreen_temps_restant);

    /** Lot L3: read in the app's language when shown. */
    val label: String get() = appText(labelRes)

    fun comparator(): Comparator<BtTorrent> = when (this) {
        QUEUE -> compareBy { if (it.queuePosition < 0) Int.MAX_VALUE else it.queuePosition }
        NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        SIZE -> compareByDescending { it.totalWanted }
        PROGRESS -> compareByDescending { it.progress }
        DOWN -> compareByDescending { it.downRate }
        UP -> compareByDescending { it.upRate }
        RATIO -> compareByDescending { it.ratio }
        ADDED -> compareByDescending { it.addedAt }
        PEERS -> compareByDescending { it.peers }
        ETA -> compareBy { it.etaSeconds ?: Long.MAX_VALUE }
    }
}

/** The torrent list: search, filters, sort, multiple selection, queue and the add button. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TorrentsScreen(vm: MainViewModel, modifier: Modifier) {
    // LA-14/LA-21: display choices of the BitTorrent tab, list refreshed at the chosen pace
    val btTab = vm.settings.collectAsState().value.btTab
    val torrents by collectSampled(vm.torrents, btTab.refreshSeconds)
    val i2p = vm.i2pOn()
    val ctx = LocalContext.current

    var query by rememberSaveable { mutableStateOf("") }
    var stateFilter by rememberSaveable { mutableStateOf(StateFilter.ALL) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    var tracker by rememberSaveable { mutableStateOf<String?>(null) }
    var trackerState by remember { mutableStateOf(fr.lillite.partage.bittorrent.TrackerFilter()) }
    val health = BtListAutomation.health(vm)
    var sort by rememberSaveable { mutableStateOf(SortKey.QUEUE) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var movingMany by remember { mutableStateOf(setOf<String>()) }
    // GE-3/GE-5: the open torrent is kept by id, so it stays open across a rotation or a fold
    var actionsForId by rememberSaveable { mutableStateOf<String?>(null) }
    val actionsFor = actionsForId?.let { id -> torrents.firstOrNull { it.id == id } }
    // a torrent removed while its detail is open (from the selection bar beside it): the detail closes
    androidx.compose.runtime.LaunchedEffect(actionsForId, torrents) { if (actionsForId != null && torrents.isNotEmpty() && actionsFor == null) actionsForId = null }
    var deleting by remember { mutableStateOf<Set<String>>(emptySet()) }
    var categoryFor by remember { mutableStateOf<Set<String>>(emptySet()) }
    var addMenu by remember { mutableStateOf(false) }
    var pasteLink by remember { mutableStateOf(false) }
    var filterMenu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var history by rememberSaveable { mutableStateOf(false) }
    var listMenu by remember { mutableStateOf(false) }
    var display by rememberSaveable { mutableStateOf(false) }
    var removeDone by remember { mutableStateOf<List<String>?>(null) }
    val pasteAsked by fr.lillite.partage.BtRequests.paste.collectAsState()
    androidx.compose.runtime.LaunchedEffect(pasteAsked) { if (pasteAsked) { pasteLink = true; fr.lillite.partage.BtRequests.paste.value = false } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        vm.openAddUri(uri)
    }

    val shown = torrents
        .filter { stateFilter.accepts(it) }
        .filter { category == null || it.category == category }
        .filter { tag == null || tag in it.tags }
        .filter { tracker == null || tracker in it.trackerHosts }
        .filter { trackerState.matches(it, health[it.id]) }
        .filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
        .sortedWith(sort.comparator())
    val ids = selected.intersect(torrents.map { it.id }.toSet())
    val torrentFiles: fr.lillite.partage.TorrentFilesModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val selecting = ids.isNotEmpty()

    // GE-6: keyboard shortcuts (Ctrl+F search, Ctrl+A select all, Space pause or resume, Delete, Escape)
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    var focusSearch by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(focusSearch) {
        if (focusSearch) {
            kotlinx.coroutines.delay(50) // the field comes back once the selection bar has gone
            runCatching { searchFocus.requestFocus() }
            focusSearch = false
        }
    }
    fun pauseOrResume() {
        val chosen = torrents.filter { it.id in ids }
        val resume = chosen.all { it.state == TransferState.PAUSED || it.state == TransferState.FINISHED }
        vm.background { chosen.forEach { if (resume) vm.bt.resume(it.id) else vm.bt.pause(it.id) } }
    }
    val keys = Modifier.onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (ListKeys.action(e.key, e.isCtrlPressed, selecting)) {
            ListKeys.Action.SEARCH -> { selected = emptySet(); focusSearch = true }
            ListKeys.Action.SELECT_ALL -> selected = shown.map { it.id }.toSet()
            ListKeys.Action.PAUSE_OR_RESUME -> pauseOrResume()
            ListKeys.Action.DELETE -> deleting = ids
            ListKeys.Action.END_SELECTION -> selected = emptySet()
            null -> return@onKeyEvent false
        }
        true
    }
    // GE-2: on a wide screen the detail of the touched torrent opens beside the list
    val wide = listDetailWide()
    Row(modifier.fillMaxSize().then(keys).keyboardFocusHere()) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            Column(Modifier.fillMaxSize()) {
                HeldBanner(vm)
                CreationBanner(vm)
                if (selecting) {
                    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ selected = emptySet() }) { Icon(Icons.Default.Close, appText(R.string.bt_torrentsscreen_annuler_selection)) }
                        Text(appText(R.string.bt_torrentsscreen_selectionne, ids.size), Modifier.weight(1f))
                        IconButton({ vm.background { ids.forEach { vm.bt.resume(it) } } }) { Icon(Icons.Default.PlayArrow, appText(R.string.bt_btrows_reprendre)) }
                        IconButton({ vm.background { ids.forEach { vm.bt.pause(it) } } }) { Icon(Icons.Default.Pause, appText(R.string.bt_btrows_pause)) }
                        IconButton({ deleting = ids }) { Icon(Icons.Default.Delete, appText(R.string.bt_seedboxui_supprimer)) }
                        Box {
                            IconButton({ moreMenu = true }) { Icon(Icons.Default.MoreVert, appText(R.string.bt_torrentdetailscreen_plus_actions)) }
                            DropdownMenu(moreMenu, { moreMenu = false }) {
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_tout_selectionner)) }, { selected = shown.map { it.id }.toSet(); moreMenu = false })
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentdetailscreen_forcer_demarrage)) }, { vm.background { ids.forEach { vm.bt.forceStart(it) } }; moreMenu = false })
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_reverifier)) }, { vm.background { ids.forEach { vm.bt.recheck(it) } }; moreMenu = false })
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentdetailscreen_reannoncer)) }, { vm.background { ids.forEach { vm.bt.reannounce(it) } }; moreMenu = false })
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentdetailscreen_haut_file)) }, { vm.background { ids.forEach { vm.bt.queueTop(it) } }; moreMenu = false })
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentdetailscreen_bas_file)) }, { vm.background { ids.forEach { vm.bt.queueBottom(it) } }; moreMenu = false })
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentdetailscreen_categorie_etiquettes)) }, { categoryFor = ids; moreMenu = false })
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_enregistrer_fichiers_torrent)) }, { torrentFiles.manyTransfers(ids); moreMenu = false })
                                // LB-9: move the files of every selected torrent at once
                                BtListAutomation.PriorityItems(vm, ids) { moreMenu = false }
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_deplacer)) }, { movingMany = ids; moreMenu = false })
                            }
                        }
                    }
                } else {
                    Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            query, { query = it }, Modifier.weight(1f).focusRequester(searchFocus), singleLine = true,
                            placeholder = { Text(appText(R.string.bt_torrentsscreen_rechercher_torrents)) },
                            leadingIcon = { Icon(Icons.Default.Search, null) },
                            trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Close, appText(R.string.bt_bthistoryscreen_effacer)) } },
                        )
                        IconButton({ history = true }) { Icon(Icons.Default.History, appText(R.string.bt_torrentsscreen_historique_telechargements)) }
                        Box {
                            IconButton({ filterMenu = true }) { Icon(Icons.Default.FilterList, appText(R.string.bt_torrentsscreen_filtrer)) }
                            DropdownMenu(filterMenu, { filterMenu = false }) {
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_aucun_filtre), fontWeight = FontWeight.SemiBold) }, { category = null; tag = null; tracker = null; filterMenu = false })
                                vm.bt.meta.categories.forEach { c ->
                                    DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_categorie, c)) }, { category = c; filterMenu = false })
                                }
                                vm.bt.meta.tags.forEach { t ->
                                    DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_etiquette, t)) }, { tag = t; filterMenu = false })
                                }
                                torrents.flatMap { it.trackerHosts }.distinct().sorted().forEach { h ->
                                    DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_tracker, h)) }, { tracker = h; filterMenu = false })
                                }
                            }
                        }
                        Box {
                            IconButton({ sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, appText(R.string.bt_torrentsscreen_trier)) }
                            DropdownMenu(sortMenu, { sortMenu = false }) {
                                SortKey.entries.forEach { k ->
                                    DropdownMenuItem({ Text(if (k == sort) "✓ ${k.label}" else k.label) }, { sort = k; sortMenu = false })
                                }
                            }
                        }
                        Box {
                            IconButton({ listMenu = true }) { Icon(Icons.Default.MoreVert, appText(R.string.bt_torrentsscreen_plus_options_liste)) }
                            DropdownMenu(listMenu, { listMenu = false }) {
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_affichage_liste)) }, { display = true; listMenu = false })
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_retirer_termines_liste)) }, { removeDone = btFinished(torrents); listMenu = false })
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_tout_mettre_pause)) }, { vm.background { vm.bt.pauseAll() }; listMenu = false })
                                DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_tout_reprendre)) }, { vm.background { vm.bt.resumeAll() }; listMenu = false })
                            }
                        }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StateFilter.entries.forEach { f ->
                            val n = torrents.count { f.accepts(it) }
                            FilterChip(stateFilter == f, { stateFilter = f }, label = { Text("${f.label} ($n)") })
                        }
                    }
                    BtListAutomation.Chips(torrents, health, trackerState) { trackerState = it }
                    val extra = listOfNotNull(category?.let { appText(R.string.bt_torrentsscreen_categorie, it) }, tag?.let { appText(R.string.bt_torrentsscreen_etiquette, it) }, tracker?.let { appText(R.string.bt_torrentsscreen_tracker, it) })
                    if (extra.isNotEmpty()) {
                        Text(extra.joinToString(" · ") + appText(R.string.bt_torrentsscreen_touchez_icone_filtre), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelSmall)
                    }
                }

                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    if (shown.isEmpty()) {
                        item {
                            Text(
                                if (torrents.isEmpty()) appText(R.string.bt_torrentsscreen_aucun_torrent_touchez)
                                else appText(R.string.bt_torrentsscreen_aucun_torrent_correspond),
                                Modifier.padding(16.dp),
                            )
                        }
                    }
                    items(shown.distinctBy { it.id }, key = { it.id }) { t ->
                        val isSel = t.id in ids
                        val paused = t.state == TransferState.PAUSED || t.state == TransferState.FINISHED
                        Box(
                            Modifier.fillMaxWidth()
                                .background(if (isSel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                                .combinedClickable(
                                    // AC-3: TalkBack says what a tap and a long press do
                                    onClickLabel = appText(if (!selecting) R.string.ac_ouvrir_actions else if (isSel) R.string.ac_deselectionner else R.string.ac_selectionner),
                                    onLongClickLabel = appText(R.string.ac_selectionner),
                                    onClick = { if (selecting) selected = if (isSel) selected - t.id else selected + t.id else actionsForId = t.id },
                                    onLongClick = { selected = selected + t.id },
                                )
                                .rowActions(
                                    appText(if (paused) R.string.bt_btrows_reprendre else R.string.bt_btrows_pause) to { vm.background { if (paused) vm.bt.resume(t.id) else vm.bt.pause(t.id) } },
                                    appText(if (isSel) R.string.ac_action_deselectionner else R.string.ac_action_selectionner) to { selected = if (isSel) selected - t.id else selected + t.id },
                                ),
                        ) { BtListRow(t, vm, btTab, i2p) { TorrentRow(t, vm) } }
                        HorizontalDivider()
                    }
                }
                val down = torrents.sumOf { it.downRate }
                val up = torrents.sumOf { it.upRate }
                Text(
                    appText(R.string.bt_torrentsscreen_torrents, Format.rate(down), Format.rate(up), torrents.size),
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 16.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                )
            }

            Box(Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 44.dp)) {
                FloatingActionButton({ addMenu = true }) { Icon(Icons.Default.Add, appText(R.string.bt_addtorrentscreen_ajouter_torrent)) }
                DropdownMenu(addMenu, { addMenu = false }) {
                    DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_coller_lien_magnet)) }, { pasteLink = true; addMenu = false })
                    DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_ouvrir_fichier_torrent)) }, { picker.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*")); addMenu = false })
                    // CT-1: create one from the phone's files, as eMule's « + » shares a file
                    DropdownMenuItem({ Text(fr.lillite.partage.CreateTorrentWindow.Entry.TORRENTS_MENU.shownLabel) }, { vm.openCreateTorrent(); addMenu = false })
                    DropdownMenuItem({ Text(appText(R.string.bt_torrentsscreen_reprendre_depuis_historique)) }, { history = true; addMenu = false })
                }
            }
        }
        actionsFor?.takeIf { wide }?.let { t ->
            VerticalDivider()
            Box(Modifier.weight(1.3f).fillMaxHeight()) {
                // keyed by id: another torrent starts on its own first tab, never with the previous one's figures
                androidx.compose.runtime.key(t.id) {
                    TorrentDetailScreen(vm, t.id, onClose = { actionsForId = null }, onDelete = { deleting = setOf(t.id) }, onCategory = { categoryFor = setOf(t.id) }, inline = true)
                }
            }
        }
    }

    if (history) BtHistoryScreen(vm) { history = false }
    if (display) BtDisplayDialog(vm) { display = false }
    removeDone?.let { RemoveFinishedDialog(vm, it) { removeDone = null } }

    actionsFor?.takeIf { !wide }?.let { t ->
        androidx.compose.runtime.key(t.id) { TorrentDetailScreen(vm, t.id, onClose = { actionsForId = null }, onDelete = { deleting = setOf(t.id) }, onCategory = { categoryFor = setOf(t.id) }) }
    }

    if (pasteLink) {
        val clip = remember { (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString().orEmpty() }
        var link by remember { mutableStateOf(if (clip.startsWith("magnet:") || clip.startsWith("http")) clip else "") }
        AlertDialog(
            onDismissRequest = { pasteLink = false },
            title = { Text(appText(R.string.bt_torrentsscreen_ajouter_liens)) },
            text = { OutlinedTextField(link, { link = it }, label = { Text(appText(R.string.bt_torrentsscreen_coller_aide)) }, minLines = 3) },
            confirmButton = {
                TextButton({
                    val lines = link.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    if (lines.size == 1) vm.openAddLink(lines[0]) else lines.forEach { vm.download(it) }
                    pasteLink = false
                }, enabled = link.isNotBlank()) { Text(appText(R.string.bt_torrentsscreen_continuer)) }
            },
            dismissButton = { TextButton({ pasteLink = false }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
        )
    }

    if (movingMany.isNotEmpty()) {
        FolderBrowserDialog(
            vm = vm,
            title = appText(R.string.bt_torrentsscreen_deplacer_torrent_vers, movingMany.size),
            start = torrents.firstOrNull { it.id in movingMany }?.savePath,
            close = { movingMany = emptySet() },
            pick = { f -> val p = f.absolutePath; val m = movingMany; vm.background { vm.bt.moveMany(m, p) }; movingMany = emptySet() },
        )
    }

    if (deleting.isNotEmpty()) {
        var files by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { deleting = emptySet() },
            title = { Text(if (deleting.size == 1) appText(R.string.bt_torrentsscreen_supprimer_torrent) else appText(R.string.bt_torrentsscreen_supprimer_torrents, deleting.size)) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(files, { files = it })
                    Text(appText(R.string.bt_torrentsscreen_supprimer_aussi_fichiers))
                }
            },
            confirmButton = {
                TextButton({ val d = deleting; vm.background { d.forEach { vm.bt.remove(it, files) } }; selected = selected - deleting; deleting = emptySet() }) { Text(appText(R.string.bt_seedboxui_supprimer)) }
            },
            dismissButton = { TextButton({ deleting = emptySet() }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
        )
    }

    if (categoryFor.isNotEmpty()) {
        val first = torrents.firstOrNull { it.id in categoryFor }
        var cat by remember { mutableStateOf(first?.category.orEmpty()) }
        var tagText by remember { mutableStateOf(first?.tags?.joinToString(", ").orEmpty()) }
        AlertDialog(
            onDismissRequest = { categoryFor = emptySet() },
            title = { Text(appText(R.string.bt_torrentsscreen_categorie_etiquettes)) },
            text = {
                Column {
                    OutlinedTextField(cat, { cat = it }, label = { Text(appText(R.string.bt_addtorrentscreen_categorie)) }, singleLine = true)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        vm.bt.meta.categories.forEach { c -> TextButton({ cat = c }) { Text(c) } }
                    }
                    OutlinedTextField(tagText, { tagText = it }, label = { Text(appText(R.string.bt_torrentsscreen_etiquettes_virgules)) }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton({
                    val tags = tagText.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                    val targets = categoryFor; val c = cat; val tg = tags; vm.background { targets.forEach { vm.bt.setCategoryAndMove(it, c); vm.bt.setTags(it, tg) } }
                    categoryFor = emptySet()
                }) { Text(appText(R.string.bt_btautomationparts_enregistrer)) }
            },
            dismissButton = { TextButton({ categoryFor = emptySet() }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
        )
    }
}

@Composable
private fun TorrentRow(t: BtTorrent, vm: MainViewModel) {
    Column(Modifier.fillMaxWidth().rowPadding(16.dp, 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            if (t.state == TransferState.PAUSED || t.state == TransferState.FINISHED) {
                IconButton({ vm.background { vm.bt.resume(t.id) } }) { Icon(Icons.Default.PlayArrow, appText(R.string.bt_btrows_reprendre)) }
            } else {
                IconButton({ vm.background { vm.bt.pause(t.id) } }) { Icon(Icons.Default.Pause, appText(R.string.bt_btrows_pause)) }
            }
        }
        Text(
            torrentStateLabel(t.state) + " · " + appText(R.string.bt_pourcent, (t.progress * 100).toInt()) + " · ${Format.size(t.wantedDone)} / ${Format.size(t.totalWanted)}" +
                if (t.queuePosition >= 0 && t.progress < 1f) appText(R.string.bt_torrentsscreen_file, t.queuePosition + 1) else "",
            style = MaterialTheme.typography.bodySmall,
        )
        LinearProgressIndicator(progress = { t.progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
        Text(
            appText(R.string.bt_torrentsscreen_pairs_complets_ratio, Format.rate(t.downRate), Format.rate(t.upRate), t.peers, t.seeds, "%.2f".format(t.ratio)) +
                if (t.progress < 1f) appText(R.string.bt_torrentsscreen_reste, Format.eta(t.etaSeconds)) else "",
            style = MaterialTheme.typography.bodySmall,
        )
        val labels = listOfNotNull(t.category.ifBlank { null }) + t.tags + listOfNotNull(if (t.isPrivate) appText(R.string.bt_bthistoryscreen_prive) else null, if (t.sequential) appText(R.string.bt_bttone_sequentiel) else null)
        if (labels.isNotEmpty()) Text(labels.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        t.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        BtListAutomation.Badges(vm, t)
    }
}

internal fun torrentStateLabel(s: TransferState) = when (s) {
    TransferState.QUEUED -> appText(R.string.bt_torrentsscreen_file2)
    TransferState.METADATA -> appText(R.string.bt_torrentsscreen_metadonnees)
    TransferState.CHECKING -> appText(R.string.bt_torrentsscreen_verification)
    TransferState.DOWNLOADING -> appText(R.string.bt_torrentsscreen_telechargement)
    TransferState.STALLED -> appText(R.string.bt_torrentsscreen_attente_sources)
    TransferState.SEEDING -> appText(R.string.bt_torrentsscreen_partage2)
    TransferState.PAUSED -> appText(R.string.bt_torrentsscreen_pause2)
    TransferState.FINISHED -> appText(R.string.bt_torrentdetailscreen_termine)
    TransferState.ERROR -> appText(R.string.bt_torrentfileactions_erreur)
}
