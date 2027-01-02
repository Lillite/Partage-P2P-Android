package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WatchLater
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import fr.lillite.partage.FeedModel
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.Tabs
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.feed.FeedFilter
import fr.lillite.partage.core.feed.FeedItem
import fr.lillite.partage.core.feed.FeedMutable
import fr.lillite.partage.core.feed.FeedSearch
import fr.lillite.partage.core.feed.FeedSort
import fr.lillite.partage.core.feed.ReleaseInfo
import fr.lillite.partage.core.uniqueKeys
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.flow.debounce
import java.text.DateFormat
import java.util.Date

/**
 * The Flux tab (cahier FX): everything that arrives by itself, from every network. Three
 * sub-tabs: « Tout » (the list, its search and filters), « Alertes » (the « prévenez-moi »
 * searches and the saved searches) and « Flux » (the sources, folders, OPML, history). The RSS
 * screen (« Flux RSS et règles ») lives here since lot 3b of the cahier OA; its old route opens it.
 */
@Composable
fun FeedScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val model: FeedModel = viewModel()
    // RS-43: the Flux's entries are enriched while this tab is shown (the model outlives it)
    DisposableEffect(model) {
        model.screenShown(true)
        onDispose { model.screenShown(false) }
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var manage by rememberSaveable { mutableStateOf(false) }
    val unread by model.unread.collectAsState()
    val settings by model.settings.collectAsState()
    // OA-23, OA-90: the RSS page asked by its old route (Réglages, the search) opens here, its
    // single place; closing it goes back to the tab it was asked from
    val askedDone = rememberAskedWindows(vm, fr.lillite.partage.Tabs.FEED, "rss".takeIf { manage }) { manage = it != null }
    // OA-93: the Flux comes back as it was left behind its rules page
    KeptPages(manage, forget = { it }) { rules ->
        if (rules) {
            Column(modifier.fillMaxSize()) {
                FullPage(appText(R.string.flux_ecran_flux_rss_regles), {
                    manage = false
                    askedDone()
                }) { RssScreen(vm) }
            }
        } else {
            Column(modifier.fillMaxSize()) {
                PrimaryTabRow(tab) {
                    Tab(tab == 0, { tab = 0 }, text = { Text(if (unread > 0) appText(R.string.flux_ecran_tout, unread) else appText(R.string.flux_ecran_tout2)) })
                    val fresh = settings.alerts.sumOf { it.fresh.size }
                    Tab(tab == 1, { tab = 1 }, text = { Text(if (fresh > 0) appText(R.string.flux_ecran_alertes, fresh) else appText(R.string.flux_ecran_alertes2)) })
                    Tab(tab == 2, { tab = 2 }, text = { Text(appText(R.string.flux_rss_flux)) })
                    Tab(tab == 3, { tab = 3 }, text = { Text(appText(R.string.flux_rss_regles)) })
                }
                // « Créer une règle du Flux » from an item opens the editor in the Règles sub-tab
                val draft by model.ruleDraft.collectAsState()
                LaunchedEffect(draft) { if (draft != null) tab = 3 }
                when (tab) {
                    0 -> FeedList(vm, model) { tab = 2 }
                    1 -> FeedAlertsTab(vm, model) { tab = 0 }
                    2 -> FeedSourcesTab(vm, model, { manage = true }) { tab = 0 }
                    else -> FeedRulesTab(vm, model) { manage = true }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// « Tout »: search, filters, the list (FX-1 to FX-11)

@OptIn(ExperimentalFoundationApi::class, kotlinx.coroutines.FlowPreview::class)
@Composable
private fun FeedList(vm: MainViewModel, model: FeedModel, showSources: () -> Unit = {}) {
    val all by model.rows.collectAsState()
    // PF-E7: read so that a row waiting for its page shows it once it comes
    val loaded by model.loaded.collectAsState()
    val filter by model.filter.collectAsState()
    val settings by model.settings.collectAsState()
    val transfers by vm.transfers.collectAsState()
    var text by rememberSaveable { mutableStateOf(filter.text) }
    var open by remember { mutableStateOf<FeedItem?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    val state = rememberLazyListState()

    LaunchedEffect(filter.text) { if (filter.text != text) text = filter.text }
    // a new search, filter or sort starts at the top of its list
    val sort by model.sort.collectAsState()
    // (OA-93: not when the Flux comes back with the same ones, it stays where it was left)
    var placed by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(filter, sort) {
        val now = "$filter $sort"
        if (placed.isNotEmpty() && placed != now) state.scrollToItem(0)
        placed = now
    }
    // FX-2: the search follows the typing, without a request to any site
    LaunchedEffect(Unit) { snapshotFlow { text }.debounce(250).collect { if (it != model.filter.value.text) model.search(it) } }

    Column(Modifier.fillMaxSize()) {
        // PF-E7: the items chosen, read from the Flux (the list holds only their places)
        val chosen by produceState(emptySet<String>() to emptyList<FeedItem>(), selected) { value = selected to model.itemsOf(selected) }
        if (selected.isNotEmpty()) SelectionBar(vm, model, selected, chosen.second.takeIf { chosen.first == selected }) { selected = emptySet() }
        else OutlinedTextField(
            text, { text = it },
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            placeholder = { Text(appText(R.string.flux_ecran_chercher_tout_arrive)) },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                Row {
                    if (text.isNotBlank()) {
                        // FX-3: the search becomes an alert
                        IconButton({ model.addAlert(text.trim()); vm.copyMessage(appText(R.string.flux_ecran_alerte_creee_vous, text.trim())) }) {
                            Icon(Icons.Default.NotificationsActive, appText(R.string.flux_ecran_prevenir_quand_sort))
                        }
                        IconButton({ text = "" }) { Icon(Icons.Default.Clear, appText(R.string.flux_ecran_effacer)) }
                    }
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { model.search(text) }),
        )
        FilterBar(model)
        val list = all
        when {
            list == null -> Text(appText(R.string.flux_ecran_lecture_historique), Modifier.padding(16.dp))
            // DG-20: an empty Flux says why and offers the ready-made feeds in one touch
            list.size == 0 && filter.isEmpty -> EmptyFlux(vm, model, showSources)

            list.size == 0 -> Text(
                appText(R.string.flux_ecran_aucun_element_correspond),
                Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> {
                // PF-E7: the list read again keeps the pages around the rows on screen ready
                LaunchedEffect(list) { snapshotFlow { state.firstVisibleItemIndex }.collect { model.showing(it) } }
                // FX-6: an item the user saw on screen, then scrolled past the top, is read
                if (settings.readOnScroll && !filter.unreadOnly) LaunchedEffect(list) {
                    val seen = HashMap<Int, String>()
                    // [loaded] read too: a row on screen whose page comes later counts as seen then
                    snapshotFlow { Triple(state.firstVisibleItemIndex, state.layoutInfo.visibleItemsInfo.map { it.index }, loaded) }
                        .collect { (first, visible) ->
                            visible.forEach { i -> model.itemAt(list, i)?.let { if (!it.read) seen[i] = it.key } }
                            val past = seen.filterKeys { it < first }
                            if (past.isNotEmpty()) {
                                model.markRead(past.values.toList())
                                past.keys.forEach(seen::remove)
                            }
                        }
                }
                val downloaded = remember(transfers) { transfers.map { it.id.lowercase() }.toSet() }
                // the headers follow the order the list was read in (by feed or not)
                val bySource by model.rowsBySource.collectAsState()
                val grouping = if (bySource) "source" else settings.grouping.takeIf { it != "source" } ?: "day"
                // PF-C16: the day labels made once per list and day (each day formatted once), not for each row
                val days = remember(list, java.time.LocalDate.now()) { dayLabels() }
                val other = appText(R.string.flux_ecran_autre)
                LazyColumn(Modifier.fillMaxSize(), state) {
                    items(list.size, key = { list.key(it) }) { index ->
                        // PF-E7: the item of this row once its page is read ([loaded] says when); the
                        // header of its day or feed (FX-11) above the first row of each, as before
                        val item = if (loaded >= 0) model.itemAt(list, index) else null
                        val header = item?.let { groupOf(it, grouping, days, other) }
                        val above = if (index == 0) null else model.itemAt(list, index - 1)?.let { groupOf(it, grouping, days, other) }
                        val firstOfGroup = index == 0 || (above != null && above != header)
                        Column {
                            if (header != null && firstOfGroup) {
                                Text(
                                    header,
                                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp, vertical = 6.dp)
                                        .semantics { heading() },
                                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            if (item == null) {
                                Spacer(Modifier.fillMaxWidth().height(if (settings.compact) PLACE_COMPACT else PLACE_NORMAL))
                            } else {
                                ItemRow(
                                    item, settings.highlights, settings.compact, item.key in selected, selected.isNotEmpty(),
                                    item.infoHash != null && item.infoHash in downloaded,
                                    onClick = {
                                        if (selected.isNotEmpty()) selected = selected.toggle(item.key)
                                        else { open = item
                                            if (!item.read) model.markRead(listOf(item.key)) }
                                    },
                                    onLongClick = { selected = selected.toggle(item.key) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    open?.let { item -> ItemSheet(vm, model, item, item.infoHash != null && transfers.any { it.id.equals(item.infoHash, true) }) { open = null } }
}

/**
 * DG-20: what an empty Flux shows. With no feed: why it is empty and the ready-made feeds in one
 * touch; with feeds not read yet: that their first reading is coming.
 */
@Composable
private fun EmptyFlux(vm: MainViewModel, model: FeedModel, showSources: () -> Unit) {
    val every by model.sources.collectAsState()
    val sources = remember(every) { every.filter { it.parent == null } }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (sources.isEmpty()) {
            Text(appText(R.string.flux_ecran_ton_flux_vide), style = MaterialTheme.typography.titleSmall)
            Text(
                appText(R.string.flux_ecran_flux_montre_tout),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ busy = true; model.addRecommended(emptyList()) { busy = false; vm.copyMessage(it) } }, enabled = !busy) {
                    Icon(Icons.Default.Add, null); Text(if (busy) appText(R.string.flux_ecran_ajout_cours) else appText(R.string.flux_ecran_ajouter_flux_recommandes))
                }
                OutlinedButton(showSources) { Text(appText(R.string.flux_ecran_choisir_flux)) }
            }
        } else {
            Text(
                appText(R.string.flux_ecran_rien_encore_arrive, sources.size),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(showSources) { Text(appText(R.string.flux_ecran_voir_mes_flux)) }
        }
    }
}

private fun Set<String>.toggle(k: String) = if (k in this) this - k else this + k

/**
 * The header of the day or of the feed an item is under (FX-11), null without headers. By feed,
 * the list itself has each feed's items together, in the chosen order within it (PF-E7: sorted so
 * by the Flux, [FeedModel] asks it).
 */
private fun groupOf(i: FeedItem, grouping: String, days: DayLabels, other: String): String? = when (grouping) {
    "none" -> null
    "source" -> i.firstSource.ifEmpty { other }
    else -> days.of(i.published)
}

/** FX-11: « Aujourd'hui », « Hier », then the full date of the day. */
private fun dayLabels(): DayLabels {
    val full = DateFormat.getDateInstance(DateFormat.FULL)
    return DayLabels(System.currentTimeMillis(), appText(R.string.flux_ecran_aujourd_hui), appText(R.string.flux_ecran_hier)) {
        full.format(Date(it)).replaceFirstChar { c -> c.uppercase() }
    }
}

private fun timeLabel(t: Long) = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(t))

/** The title with the user's words coloured (FX-8). */
@Composable
private fun highlighted(title: String, words: List<String>): AnnotatedString {
    val ranges = remember(title, words) { FeedSearch.highlights(title, words) }
    val color = MaterialTheme.colorScheme.tertiary
    return buildAnnotatedString {
        append(title)
        ranges.forEach { addStyle(SpanStyle(color = color, fontWeight = FontWeight.Bold), it.first, it.last + 1) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemRow(
    item: FeedItem,
    highlights: List<String>,
    compact: Boolean,
    selected: Boolean,
    selecting: Boolean,
    downloaded: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val info = remember(item.title) { ReleaseInfo.parse(item.title) }
    Surface(color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface) {
        // AC-3: TalkBack says what a tap and a long press do, and offers the selection in its actions menu
        val select = appText(if (selected) R.string.ac_deselectionner else R.string.ac_selectionner)
        Column(
            Modifier.fillMaxWidth().combinedClickable(onClickLabel = if (selecting) select else appText(R.string.ac_ouvrir), onLongClickLabel = select, onClick = onClick, onLongClick = onLongClick)
                .rowActions(appText(if (selected) R.string.ac_action_deselectionner else R.string.ac_action_selectionner) to onLongClick).padding(horizontal = 16.dp, vertical = if (compact) 4.dp else 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!item.read) Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small))
                if (!item.read) Spacer(Modifier.width(6.dp))
                Text(
                    highlighted(item.title, highlights), Modifier.weight(1f),
                    maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (item.read) FontWeight.Normal else FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (item.favorite) Icon(Icons.Default.Star, appText(R.string.flux_ecran_favori), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                if (item.later) Icon(Icons.Default.WatchLater, appText(R.string.flux_ecran_voir_plus_tard), Modifier.size(16.dp))
            }
            val meta = listOfNotNull(
                item.size.takeIf { it > 0 }?.let { Format.size(it) },
                item.seeders.takeIf { it >= 0 }?.let { appText(R.string.flux_rss_sources, it) },
                // RS-43: the other clients of the swarm and the files, once counted or read
                item.peers.takeIf { it > 0 }?.let { appText(R.string.flux_enrichi_clients, it) },
                item.files.takeIf { it > 0 }?.let { androidx.compose.ui.res.pluralStringResource(R.plurals.flux_enrichi_fichiers, it, it) },
                // RS-147: the servers are named in the item's sheet only
                item.seen.filter { fr.lillite.partage.core.feed.LiveFeedConnector.parentOf(it.sourceId) == null }.joinToString(", ") { it.sourceName }.takeIf { it.isNotEmpty() },
                timeLabel(item.published),
                if (downloaded) appText(R.string.flux_ecran_deja_vos_telechargements) else null,
            ).joinToString(" · ")
            Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!compact) {
                val tags = info.tags()
                if (tags.isNotEmpty()) Text(tags.joinToString("  "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary, maxLines = 1)
            }
        }
    }
}

/** The actions on several items chosen by a long press (FX-10). */
@Composable
private fun SelectionBar(vm: MainViewModel, model: FeedModel, selected: Set<String>, chosen: List<FeedItem>?, done: () -> Unit) {
    // PF-E7: the keys at once; the items themselves (for their links) once read from the Flux
    val keys = selected.toList()
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(done) { Icon(Icons.Default.Close, appText(R.string.flux_ecran_fin_selection)) }
        Text(appText(R.string.flux_ecran_choisi, selected.size), style = MaterialTheme.typography.titleSmall)
        TextButton(enabled = chosen != null, onClick = {
            chosen.orEmpty().forEach { i -> linkOf(i)?.let { vm.openAddLink(it, i.title, fr.lillite.partage.bittorrent.TorrentOrigin.RSS, i.firstSource) } }
            done()
        }) { Icon(Icons.Default.Download, null); Text(appText(R.string.flux_ecran_telecharger)) }
        TextButton({ model.markRead(keys); done() }) { Text(appText(R.string.flux_ecran_lu)) }
        TextButton({ model.markRead(keys, false); done() }) { Text(appText(R.string.flux_ecran_non_lu)) }
        TextButton({ model.setFavorite(keys, true); done() }) { Text(appText(R.string.flux_ecran_favori)) }
        TextButton({ model.setLater(keys, true); done() }) { Text(appText(R.string.flux_ecran_plus_tard)) }
        TextButton({ model.setHidden(keys, true); done() }) { Text(appText(R.string.flux_ecran_masquer)) }
    }
}

private fun linkOf(i: FeedItem): String? = i.magnet ?: i.torrentUrl ?: i.infoHash?.let { "magnet:?xt=urn:btih:$it" } ?: i.nzbUrl ?: i.ed2k ?: i.links.firstOrNull()

/** The filters (FX-4), the sort (FX-5), the views and the list's menu. */
@Composable
private fun FilterBar(model: FeedModel) {
    val f by model.filter.collectAsState()
    val sort by model.sort.collectAsState()
    val settings by model.settings.collectAsState()
    val sources by model.sources.collectAsState()
    val categories by model.categories.collectAsState()
    var dialog by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(f.unreadOnly, { model.setFilter(f.copy(unreadOnly = !f.unreadOnly)) }, { Text(appText(R.string.flux_ecran_non_lus)) })
        FilterChip(f.favoritesOnly, { model.setFilter(f.copy(favoritesOnly = !f.favoritesOnly)) }, { Text(appText(R.string.flux_ecran_favoris)) })
        FilterChip(f.laterOnly, { model.setFilter(f.copy(laterOnly = !f.laterOnly)) }, { Text(appText(R.string.flux_ecran_plus_tard)) })
        val networks = sources.map { it.network }.distinct()
        if (networks.size > 1) networks.forEach { n ->
            FilterChip(n in f.networks, { model.setFilter(f.copy(networks = if (n in f.networks) f.networks - n else f.networks + n)) }, { Text(n.label) })
        }
        FilterChip(f.sources.isNotEmpty(), { dialog = "sources" }, { Text(if (f.sources.isEmpty()) appText(R.string.flux_rss_flux) else appText(R.string.flux_ecran_flux, f.sources.size)) })
        if (categories.isNotEmpty()) FilterChip(f.categories.isNotEmpty(), { dialog = "categories" }, { Text(if (f.categories.isEmpty()) appText(R.string.flux_rss_categorie) else appText(R.string.flux_ecran_categorie, f.categories.size)) })
        FilterChip(f.minSize > 0 || f.maxSize > 0, { dialog = "size" }, { Text(appText(R.string.flux_ecran_taille)) })
        FilterChip(f.since > 0, { dialog = "date" }, { Text(appText(R.string.flux_ecran_date)) })
        AssistChip({ dialog = "sort" }, { Text(appText(R.string.flux_ecran_tri) + sort.label) })
        AssistChip({ dialog = "views" }, { Text(if (settings.views.isEmpty()) appText(R.string.flux_ecran_vues) else appText(R.string.flux_ecran_vues2, settings.views.size)) })
        if (!f.copy(text = "").isEmpty) TextButton({ model.setFilter(FeedFilter(text = f.text)) }) { Text(appText(R.string.flux_ecran_tout_effacer)) }
        Box {
            IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, appText(R.string.flux_ecran_plus_actions)) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(appText(R.string.flux_ecran_tout_marquer)) }, { menu = false; model.markAllRead() }, leadingIcon = { Icon(Icons.Default.DoneAll, null) })
                DropdownMenuItem({ Text(appText(R.string.flux_ecran_marquer_plus_jours)) }, { menu = false; model.markAllRead(7) })
                DropdownMenuItem({ Text(appText(R.string.flux_ecran_actualiser_flux)) }, { menu = false; model.refresh() }, leadingIcon = { Icon(Icons.Default.Refresh, null) })
                DropdownMenuItem({ Text(if (settings.compact) appText(R.string.flux_ecran_affichage_detaille) else appText(R.string.flux_ecran_affichage_compact)) }, { menu = false; model.updateSettings { it.copy(compact = !it.compact) } })
                DropdownMenuItem({ Text(appText(R.string.flux_ecran_regrouper) + groupingLabel(settings.grouping)) }, { menu = false; dialog = "grouping" })
                DropdownMenuItem({ Text(appText(R.string.flux_ecran_mots_surlignes, settings.highlights.size)) }, { menu = false; dialog = "highlights" })
                DropdownMenuItem(
                    { Text(if (settings.readOnScroll) appText(R.string.flux_ecran_ne_plus_marquer_defilant) else appText(R.string.flux_ecran_marquer_defilant)) },
                    { menu = false; model.updateSettings { it.copy(readOnScroll = !it.readOnScroll) } },
                )
                DropdownMenuItem(
                    { Text(appText(R.string.flux_ecran_afficher_elements_masques) + if (f.withHidden) appText(R.string.flux_ecran_oui) else appText(R.string.flux_ecran_non)) },
                    { menu = false; model.setFilter(f.copy(withHidden = !f.withHidden)) },
                )
            }
        }
    }
    when (dialog) {
        // RS-148: a server chosen before stays offered, to be unticked, even when no file of it is left
        "sources" -> MultiChoice(
            appText(R.string.flux_ecran_flux_affiches),
            sources.map { it.id to it.name } + (f.sources - sources.map { it.id }.toSet()).map { it to it },
            f.sources,
            { model.setFilter(f.copy(sources = it)) },
        ) { dialog = null }
        "categories" -> MultiChoice(appText(R.string.flux_regles_categories), categories.map { it to it }, f.categories, { model.setFilter(f.copy(categories = it)) }) { dialog = null }
        "size" -> SizeDialog(f.minSize, f.maxSize, { a, b -> model.setFilter(f.copy(minSize = a, maxSize = b)) }) { dialog = null }
        "date" -> ChoiceDialog(
            appText(R.string.flux_ecran_arrives_depuis),
            listOf(
                0 to appText(R.string.flux_ecran_toujours),
                1 to appText(R.string.flux_ecran_24_heures),
                7 to appText(R.string.flux_ecran_7_jours),
                30 to appText(R.string.flux_ecran_30_jours),
                365 to appText(R.string.flux_ecran_un_an),
            ),
            { d -> model.setFilter(f.copy(since = if (d == 0) 0 else System.currentTimeMillis() - d * 86_400_000L)) },
        ) { dialog = null }
        "sort" -> ChoiceDialog(appText(R.string.flux_ecran_trier), FeedSort.entries.map { it to it.label }, { model.setSort(it) }) { dialog = null }
        "grouping" -> ChoiceDialog(appText(R.string.flux_ecran_regrouper2), listOf("day", "source", "none").map { it to groupingLabel(it) }, { g -> model.updateSettings { it.copy(grouping = g) } }) { dialog = null }
        "highlights" -> HighlightsDialog(settings.highlights, { l -> model.updateSettings { it.copy(highlights = l) } }) { dialog = null }
        "views" -> ViewsDialog(model) { dialog = null }
    }
}

private fun groupingLabel(g: String) = when (g) { "source" -> appText(R.string.flux_ecran_flux2); "none" -> appText(R.string.flux_ecran_sans); else -> appText(R.string.flux_ecran_jour) }

@Composable
private fun MultiChoice(title: String, options: List<Pair<String, String>>, chosen: Set<String>, save: (Set<String>) -> Unit, close: () -> Unit) {
    var set by remember { mutableStateOf(chosen) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (options.isEmpty()) Text(appText(R.string.flux_ecran_aucun_instant))
                options.forEach { (id, label) ->
                    Row(Modifier.fillMaxWidth().checkRow(id in set) { set = if (it) set + id else set - id }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(id in set, null, RowControl)
                        Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton({ save(set); close() }) { Text(appText(R.string.flux_ecran_appliquer)) } },
        dismissButton = { TextButton({ save(emptySet()); close() }) { Text(appText(R.string.flux_ecran_tous)) } },
    )
}

@Composable
private fun <T> ChoiceDialog(title: String, options: List<Pair<T, String>>, pick: (T) -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Column { options.forEach { (v, label) -> TextButton({ pick(v); close() }, Modifier.fillMaxWidth()) { Text(label, Modifier.fillMaxWidth()) } } } },
        confirmButton = {},
        dismissButton = { TextButton(close) { Text(appText(R.string.flux_ecran_fermer)) } },
    )
}

@Composable
private fun SizeDialog(min: Long, max: Long, save: (Long, Long) -> Unit, close: () -> Unit) {
    val mb = 1_048_576L
    var a by remember { mutableStateOf(if (min > 0) (min / mb).toString() else "") }
    var b by remember { mutableStateOf(if (max > 0) (max / mb).toString() else "") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.flux_ecran_taille)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    a,
                    { a = it.filter(Char::isDigit) },
                    label = { Text(appText(R.string.flux_ecran_au_moins_mo)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                )
                OutlinedTextField(
                    b,
                    { b = it.filter(Char::isDigit) },
                    label = { Text(appText(R.string.flux_ecran_au_plus_mo)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                )
            }
        },
        confirmButton = { TextButton({ save((a.toLongOrNull() ?: 0) * mb, (b.toLongOrNull() ?: 0) * mb); close() }) { Text(appText(R.string.flux_ecran_appliquer)) } },
        dismissButton = { TextButton({ save(0, 0); close() }) { Text(appText(R.string.flux_ecran_sans_limite)) } },
    )
}

@Composable
private fun HighlightsDialog(words: List<String>, save: (List<String>) -> Unit, close: () -> Unit) {
    var list by remember { mutableStateOf(words) }
    var word by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.flux_ecran_mots_surlignes2)) },
        text = {
            Column {
                Text(appText(R.string.flux_ecran_ces_mots_sont), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(word, { word = it }, Modifier.weight(1f), singleLine = true, label = { Text(appText(R.string.flux_ecran_mot)) })
                    TextButton({ if (word.isNotBlank()) { list = (list + word.trim()).distinct(); word = "" } }) { Text(appText(R.string.flux_rss_ajouter)) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    list.forEach { w -> AssistChip({ list = list - w }, { Text(w) }, trailingIcon = { Icon(Icons.Default.Close, appText(R.string.flux_ecran_retirer), Modifier.size(16.dp)) }) }
                }
            }
        },
        confirmButton = { TextButton({ save(list); close() }) { Text(appText(R.string.flux_rss_enregistrer)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.flux_rss_annuler)) } },
    )
}

@Composable
private fun ViewsDialog(model: FeedModel, close: () -> Unit) {
    val settings by model.settings.collectAsState()
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.flux_ecran_vues_enregistrees)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                settings.views.forEach { v ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ model.openView(v); close() }, Modifier.weight(1f)) { Text(v.name, Modifier.fillMaxWidth()) }
                        IconButton({ model.removeView(v.name) }) { Icon(Icons.Default.Delete, appText(R.string.flux_rss_supprimer)) }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text(appText(R.string.flux_ecran_enregistrer_recherche_filtres), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(appText(R.string.flux_ecran_nom_vue)) })
            }
        },
        confirmButton = { TextButton({ if (name.isNotBlank()) { model.saveView(name.trim()); close() } }, enabled = name.isNotBlank()) { Text(appText(R.string.flux_rss_enregistrer)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.flux_ecran_fermer)) } },
    )
}

/** The item's sheet (FX-9) and its actions (FX-10). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ItemSheet(vm: MainViewModel, model: FeedModel, item: FeedItem, downloaded: Boolean, close: () -> Unit) {
    val ctx = LocalContext.current
    val info = remember(item.title) { ReleaseInfo.parse(item.title) }
    val link = linkOf(item)
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium)
            val tags = info.tags() + listOfNotNull(info.group?.let { appText(R.string.flux_ecran_groupe, it) }, info.year?.toString())
            if (tags.isNotEmpty()) Text(tags.joinToString("  ·  "), color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.labelMedium)
            val facts = listOfNotNull(
                item.size.takeIf { it > 0 }?.let { appText(R.string.flux_ecran_taille2) + Format.size(it) },
                item.seeders.takeIf { it >= 0 }?.let { appText(R.string.flux_ecran_sources, it) + (item.peers.takeIf { p -> p >= 0 }?.let { p -> appText(R.string.flux_ecran_clients, p) } ?: "") },
                item.files.takeIf { it > 0 }?.let { androidx.compose.ui.res.pluralStringResource(R.plurals.flux_enrichi_fichiers, it, it) },
                item.countedAt.takeIf { it > 0 }?.let { appText(R.string.flux_enrichi_compte_le, DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))) },
                appText(R.string.flux_ecran_publie) + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.published)),
                item.category.takeIf { it.isNotBlank() }?.let { appText(R.string.flux_ecran_categorie2, it) },
                item.network.label.let { appText(R.string.flux_ecran_reseau, it) },
                if (downloaded) appText(R.string.flux_ecran_deja_vos_telechargements2) else null,
            )
            facts.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text(appText(R.string.flux_ecran_vu_sur) + item.seen.joinToString(", ") { it.sourceName + " (" + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it.at)) + ")" }, style = MaterialTheme.typography.bodySmall)
            item.attrs.filterKeys { it != "group" }.takeIf { it.isNotEmpty() }?.let { a ->
                Text(a.entries.joinToString(" · ") { appText(R.string.flux_ecran_attribut, it.key, it.value) }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (item.description.isNotBlank()) Text(item.description.take(4_000), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (link != null) OutlinedButton({ vm.openAddLink(link, item.title, fr.lillite.partage.bittorrent.TorrentOrigin.RSS, item.firstSource); close() }) {
                    Icon(Icons.Default.Download, null); Text(appText(R.string.flux_ecran_telecharger))
                }
                if (link != null) OutlinedButton({
                    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(appText(R.string.flux_ecran_lien), link))
                    vm.copyMessage(appText(R.string.flux_ecran_lien_copie))
                }) { Text(appText(R.string.flux_ecran_copier_lien)) }
                item.page?.let { p ->
                    OutlinedButton({ vm.confirmWebLink(p, runCatching { java.net.URI(p).host }.getOrNull() ?: p) }) { Text(appText(R.string.flux_ecran_ouvrir_page)) }
                }
                OutlinedButton({
                    vm.search(FeedModel.baseTitle(item.title).ifBlank { item.title }, Category.ALL)
                    vm.goTo(Tabs.SEARCH); close()
                }) { Text(appText(R.string.flux_ecran_chercher_ailleurs)) }
                OutlinedButton({ val n = model.ruleFrom(item); vm.copyMessage(appText(R.string.flux_ecran_regle_creee_flux, n)) }) { Text(appText(R.string.flux_ecran_creer_regle)) }
                // lot 3: a rule of the Flux, with the conditions, the profiles and the preview
                OutlinedButton({ model.editRule(model.draftFrom(item)); close() }) { Text(appText(R.string.flux_ecran_regle_flux_avancee)) }
                OutlinedButton({ model.setFavorite(listOf(item.key), !item.favorite); close() }) {
                    Icon(if (item.favorite) Icons.Default.Star else Icons.Default.StarBorder, null); Text(if (item.favorite) appText(R.string.flux_ecran_retirer_favoris) else appText(R.string.flux_ecran_favori2))
                }
                OutlinedButton({ model.setLater(listOf(item.key), !item.later); close() }) { Text(if (item.later) appText(R.string.flux_ecran_plus_a_voir_plus_tard) else appText(R.string.flux_ecran_voir_plus_tard)) }
                OutlinedButton({ model.markRead(listOf(item.key), !item.read); close() }) { Text(if (item.read) appText(R.string.flux_ecran_marquer_non) else appText(R.string.flux_ecran_marquer)) }
                OutlinedButton({ model.setHidden(listOf(item.key), !item.hidden); close() }) {
                    Icon(Icons.Default.VisibilityOff, null); Text(if (item.hidden) appText(R.string.flux_ecran_ne_plus_masquer) else appText(R.string.flux_ecran_masquer2))
                }
            }
            // FX-10: save or share the .torrent, copy the magnet, send to the seedbox (shared with the other screens)
            if (link != null && isTorrentLink(link)) TorrentLinkChips(link, item.title)
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// « Alertes » (FX-3, FX-17)

@Composable
private fun FeedAlertsTab(vm: MainViewModel, model: FeedModel, showList: () -> Unit) {
    val settings by model.settings.collectAsState()
    val saved by vm.savedSearches.collectAsState()
    var adding by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text(
                appText(R.string.flux_ecran_alerte_vous_previent),
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton({ adding = true }, Modifier.padding(horizontal = 16.dp)) { Icon(Icons.Default.NotificationsActive, null); Text(appText(R.string.flux_ecran_nouvelle_alerte)) }
            Text(appText(R.string.flux_ecran_alertes_flux), Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall)
            if (settings.alerts.isEmpty()) Text(appText(R.string.flux_ecran_aucune_cherchez_tout), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
        items(settings.alerts, key = { "a" + it.id }) { a ->
            Row(Modifier.fillMaxWidth().combinedClickableCompat { model.openAlert(a.id); showList() }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BadgedBox(badge = { if (a.fresh.isNotEmpty()) Badge { Text(a.fresh.size.toString()) } }) { Icon(Icons.Default.NotificationsActive, null) }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(a.name, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "« ${a.text} »" + if (a.lastHit > 0) appText(R.string.flux_ecran_derniere_sortie) + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(a.lastHit)) else "",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Switch(a.enabled, { model.setAlert(a.id, it) }, Modifier.named(a.name))
                IconButton({ model.removeAlert(a.id) }) { Icon(Icons.Default.Delete, appText(R.string.flux_rss_supprimer)) }
            }
        }
        item {
            HorizontalDivider(Modifier.padding(top = 8.dp))
            Text(appText(R.string.flux_ecran_recherches_enregistrees_tous), Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall)
            if (saved.isEmpty()) Text(appText(R.string.flux_ecran_aucune_recherche_enregistrer), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
        items(saved, key = { "s" + it.id }) { s ->
            Row(Modifier.fillMaxWidth().combinedClickableCompat { vm.openSaved(s.id); vm.goTo(Tabs.SEARCH) }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BadgedBox(badge = { if (s.fresh.isNotEmpty()) Badge { Text(s.fresh.size.toString()) } }) { Icon(Icons.Default.Search, null) }
                Text(s.text, Modifier.weight(1f).padding(start = 12.dp))
                Switch(s.alert, { vm.setSavedAlert(s.id, it) }, Modifier.named(s.text))
                IconButton({ vm.removeSavedSearch(s.id) }) { Icon(Icons.Default.Delete, appText(R.string.flux_rss_supprimer)) }
            }
        }
    }
    if (adding) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(appText(R.string.flux_ecran_prevenir_quand_sort)) },
            text = {
                Column {
                    Text(appText(R.string.flux_ecran_mots_attendre_exemple), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(text, { text = it }, singleLine = true, label = { Text(appText(R.string.flux_ecran_recherche)) })
                }
            },
            confirmButton = { TextButton({ model.addAlert(text.trim()); adding = false }, enabled = text.isNotBlank()) { Text(appText(R.string.flux_ecran_creer_alerte)) } },
            dismissButton = { TextButton({ adding = false }) { Text(appText(R.string.flux_rss_annuler)) } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit) = this.combinedClickable(onClick = onClick)

// ---------------------------------------------------------------------------------------------
// « Flux »: sources, folders, OPML, history (FX-12 to FX-16)

@Composable
private fun FeedSourcesTab(vm: MainViewModel, model: FeedModel, manage: () -> Unit, showList: () -> Unit) {
    val every by model.sources.collectAsState()
    // RS-148: the eD2k servers are parts of the eD2k origin, offered in the filters only
    val sources = remember(every) { every.filter { it.parent == null } }
    val unreadBy by model.unreadBySource.collectAsState()
    val settings by model.settings.collectAsState()
    val stats by model.stats.collectAsState()
    var dialog by remember { mutableStateOf<String?>(null) }
    var folderFor by remember { mutableStateOf<String?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { model.importOpml(it, vm::copyMessage) } }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri -> uri?.let { model.exportOpml(it, vm::copyMessage) } }

    fun open(id: String) { model.setFilter(FeedFilter(sources = setOf(id))); showList() }

    // RS-24: the BEP 46 links followed in BitTorrent (their page there) or read in the Flux only
    val followedMutables by model.followedMutables.collectAsState()

    @Composable
    fun SourceRow(id: String) {
        val s = sources.firstOrNull { it.id == id } ?: return
        val muted = s.id in settings.mutedSources
        val mutableKey = if (FeedMutable.isSource(s.id)) s.id.removePrefix(FeedMutable.sourceId("")) else null
        val followed = mutableKey != null && mutableKey in followedMutables
        val fluxOnly = mutableKey != null && !followed && settings.mutableLinks.any { it.key == mutableKey }
        Row(Modifier.fillMaxWidth().combinedClickableCompat { open(s.id) }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            // FX-32: the count under the network's name: on its corner, it hid the name and ran over the next lines
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(s.network.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                unreadBy[s.id]?.takeIf { it > 0 }?.let { Badge { Text(if (it > 999) "999+" else it.toString()) } }
            }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                Text(
                    listOfNotNull(
                        if (!s.enabled) appText(R.string.flux_ecran_pause) else null,
                        if (muted) appText(R.string.flux_ecran_masque_liste) else null,
                        if (s.account) appText(R.string.flux_ecran_compte_lecture_seule) else null,
                        if (followed) appText(R.string.flux_mutable_suivi_bittorrent) else if (fluxOnly) appText(R.string.flux_mutable_lecture_seule) else null,
                        appText(R.string.flux_ecran_element_dernier_releve, s.itemCount),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                )
                // FX-15: the health of the feed
                val now = System.currentTimeMillis()
                Text(
                    listOfNotNull(
                        if (s.lastRead > 0) appText(R.string.flux_ecran_lu_quand, ago(s.lastRead, now)) else if (!s.id.startsWith("direct:")) appText(R.string.flux_ecran_jamais) else null,
                        s.lastMillis.takeIf { it > 0 }?.let { appText(R.string.flux_ecran_en_duree, if (it < 1_000) "$it ms" else "${it / 1_000} s") },
                        if (s.enabled && s.nextRead > now + 60_000) appText(R.string.flux_ecran_prochain_releve, durationLabel(s.nextRead - now)) else if (s.enabled && s.nextRead > 0) appText(R.string.flux_ecran_releve_prochain_passage) else null,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (s.pausedUntil > now) Text(
                    appText(R.string.flux_ecran_site_demande_ralentir, durationLabel(s.pausedUntil - now)),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary,
                )
                // RS-24: a BEP 46 link's reason, in words
                val error = s.error?.let { if (mutableKey != null) mutableProblem(it) else it }
                error?.let {
                    Text(
                        appText(R.string.flux_ecran_derniere_erreur, it),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                FeedVerifyButton(vm, s)
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, appText(R.string.flux_ecran_actions_flux)) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(appText(R.string.flux_ecran_voir_ses_elements)) }, { menu = false; open(s.id) })
                    DropdownMenuItem({ Text(appText(R.string.flux_ecran_tout_marquer)) }, { menu = false; model.setFilter(FeedFilter(sources = setOf(s.id))); model.markAllRead() })
                    DropdownMenuItem({ Text(if (muted) appText(R.string.flux_ecran_afficher_liste) else appText(R.string.flux_ecran_masquer_liste)) }, { menu = false; model.mute(s.id, !muted) })
                    DropdownMenuItem({ Text(appText(R.string.flux_ecran_ranger_dossier)) }, { menu = false; folderFor = s.id })
                    if (mutableKey == null) DropdownMenuItem({ Text(appText(R.string.flux_ecran_mettre_pause_modifier)) }, { menu = false; manage() })
                    if (followed) DropdownMenuItem({ Text(appText(R.string.flux_mutable_ouvrir_page)) }, { menu = false; vm.openSettings("bt-mutable") })
                    if (fluxOnly) {
                        DropdownMenuItem({ Text(appText(R.string.flux_mutable_telecharger_aussi)) }, { menu = false; model.followMutable(s.id, vm::copyMessage) })
                        DropdownMenuItem({ Text(appText(R.string.flux_mutable_ne_plus_lire)) }, { menu = false; model.removeMutable(s.id) })
                    }
                }
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            FlowRow(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ dialog = "add" }) { Icon(Icons.Default.Add, null); Text(appText(R.string.flux_ecran_ajouter_flux)) }
                OutlinedButton(manage) { Text(appText(R.string.flux_ecran_gerer_flux_regles)) }
                OutlinedButton({ model.refresh() }) { Icon(Icons.Default.Refresh, null); Text(appText(R.string.flux_ecran_actualiser)) }
                OutlinedButton({ importer.launch(arrayOf("text/x-opml", "text/xml", "application/xml", "*/*")) }) { Text(appText(R.string.flux_ecran_importer_opml)) }
                OutlinedButton({ exporter.launch("flux-partage-p2p.opml") }) { Text(appText(R.string.flux_ecran_exporter_opml)) }
                OutlinedButton({ dialog = "folder" }) { Text(appText(R.string.flux_ecran_nouveau_dossier)) }
            }
            if (sources.isEmpty()) {
                Text(
                    appText(R.string.flux_ecran_aucun_flux_instant),
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item(key = "verifications") { FeedVerifyAll(vm, sources) }
        // DG-21: the ready-made feeds, theme by theme
        item(key = "recommandes") { RecommendedFeeds(vm, model, sources.map { it.id }.toSet()) }
        val folderKeys = uniqueKeys(settings.folders) { it.name }
        settings.folders.forEachIndexed { i, folder ->
            item(key = "f:" + folderKeys[i]) {
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    val unread = folder.sources.sumOf { unreadBy[it] ?: 0 }
                    Text(folder.name + if (unread > 0) " ($unread)" else "", Modifier.weight(1f).combinedClickableCompat {
                        model.setFilter(FeedFilter(sources = folder.sources.toSet())); showList()
                    }, style = MaterialTheme.typography.titleSmall)
                    IconButton({ model.moveFolder(folder.name, -1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, appText(R.string.flux_regles_monter)) }
                    IconButton({ model.moveFolder(folder.name, 1) }, enabled = i < settings.folders.size - 1) { Icon(Icons.Default.KeyboardArrowDown, appText(R.string.flux_regles_descendre)) }
                    IconButton({ model.removeFolder(folder.name) }) { Icon(Icons.Default.Delete, appText(R.string.flux_ecran_supprimer_dossier_flux)) }
                }
            }
            itemsByKey(folder.sources.filter { id -> sources.any { it.id == id } }, key = { "fs:" + folderKeys[i] + "\u0000" + it }) { SourceRow(it) }
        }
        val loose = sources.filter { s -> settings.folders.none { s.id in it.sources } }
        if (settings.folders.isNotEmpty() && loose.isNotEmpty()) item {
            Text(appText(R.string.flux_ecran_hors_dossier), Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp, 10.dp), style = MaterialTheme.typography.titleSmall)
        }
        itemsByKey(loose, key = { "s:" + it.id }) { SourceRow(it.id) }
        item {
            // FX-26: the live feed of the search, origin by origin, in the Flux
            HorizontalDivider(Modifier.padding(top = 8.dp))
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(appText(R.string.flux_ecran_direct_flux), style = MaterialTheme.typography.titleSmall)
                Text(
                    appText(R.string.flux_ecran_nouveautes_telephone_voit),
                    style = MaterialTheme.typography.bodySmall,
                )
                // DG-33: what each origin brought, and why it may be empty
                val app by vm.settings.collectAsState()
                val live by vm.engines.feed.items.collectAsState()
                val crawl by vm.engines.torrent.crawl.collectAsState()
                val received = remember(live) { fr.lillite.partage.core.FeedOrigin.entries.associateWith { vm.engines.feed.received(it) } }
                // RS-81: the network's state (link, charger, Kad, a refusal) changes without new files: read again every 10 s
                val tick by androidx.compose.runtime.produceState(0) {
                    while (true) {
                        kotlinx.coroutines.delay(10_000)
                        value++
                    }
                }
                fr.lillite.partage.core.FeedOrigin.entries.forEach { o ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(o.label)
                            Text(o.detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            // RS-77, RS-81: Kad and the servers also say their hourly count and what holds them
                            val net = remember(live, app, tick) { vm.engines.feedNetworkView(o) }
                            if (o.name in settings.liveOrigins) Text(
                                fr.lillite.partage.core.feed.FeedBackground.status(o, received[o] ?: 0L, app.fluxLiveMode, app.fluxLiveMinutes, crawl.running, crawl.sampled, crawl.indexed, net),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                            )
                            if (o.name in settings.liveOrigins && net?.low == fr.lillite.partage.core.feed.FeedBackground.Low.FIREWALLED) {
                                TextButton({ vm.openSettings("emule") }) {
                                    Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.flux_kad_pare_feu))
                                }
                            }
                        }
                        Switch(o.name in settings.liveOrigins, { model.setLive(o.name, it) }, Modifier.named(o.label))
                    }
                }
                // DG-31: how the sites are read (a setting: continuous by default)
                Text(appText(R.string.flux_ecran_lecture_sites), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                val modes = listOf(
                    fr.lillite.partage.core.feed.FeedBackground.CONTINUOUS to appText(R.string.flux_ecran_continu_meme_ecran),
                    fr.lillite.partage.core.feed.FeedBackground.SCREEN to appText(R.string.flux_ecran_seulement_ecran_direct),
                    fr.lillite.partage.core.feed.FeedBackground.OFF to appText(R.string.flux_ecran_coupee_flux_ecran),
                )
                modes.forEach { (value, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.RadioButton(fr.lillite.partage.core.feed.FeedBackground.mode(app.fluxLiveMode) == value, { vm.update { it.copy(fluxLiveMode = value) } })
                        Text(label)
                    }
                }
                if (fr.lillite.partage.core.feed.FeedBackground.mode(app.fluxLiveMode) == fr.lillite.partage.core.feed.FeedBackground.CONTINUOUS) {
                    TextButton({ dialog = "rythme" }) { Text(appText(R.string.flux_ecran_rythme_toutes_min, app.fluxLiveMinutes)) }
                    Text(
                        appText(R.string.flux_ecran_pause_hors_ligne),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            HorizontalDivider(Modifier.padding(top = 8.dp))
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(appText(R.string.flux_ecran_historique), style = MaterialTheme.typography.titleSmall)
                Text(appText(R.string.flux_ecran_element_garde_telephone, stats.first, Format.size(stats.second)), style = MaterialTheme.typography.bodySmall)
                // RS-178: the Flux stopped growing for the room an import leaves, and the part of each source
                val full by model.full.collectAsState()
                if (full) Text(appText(R.string.flux_place_arretee), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                val parts by produceState(emptyList<Pair<String, Int>>(), settings.perSource) { value = model.sourceParts() }
                if (parts.isNotEmpty()) Text(
                    appText(R.string.flux_place_par_source) + parts.take(SOURCE_PARTS_SHOWN).joinToString(" · ") { (n, c) -> "$n $c" },
                    style = MaterialTheme.typography.bodySmall,
                )
                // RS-43: the share of complete entries (sources, size and files known), and the switch
                val c by model.completeness.collectAsState()
                if (c.total > 0) {
                    Text(
                        appText(R.string.flux_enrichi_part, c.percent(c.complete), c.percent(c.withSources), c.percent(c.withSize), c.percent(c.withFiles), c.total),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                val appSettings by vm.settings.collectAsState()
                Row(Modifier.switchRow(appSettings.fluxEnrich) { v -> vm.update { it.copy(fluxEnrich = v) } }, verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.flux_enrichi_reglage), Modifier.weight(1f))
                    Switch(appSettings.fluxEnrich, null, RowControl)
                }
                Text(appText(R.string.flux_enrichi_reglage_aide), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton({ dialog = "perSource" }) {
                    Text(appText(R.string.flux_place_part) + if (settings.perSource == 0) appText(R.string.flux_place_sans_limite) else " ${settings.perSource}")
                }
                TextButton({ dialog = "retention" }) {
                    Text(appText(R.string.flux_ecran_conserver) + if (settings.retentionDays == 0) appText(R.string.flux_ecran_pour_toujours) else appText(R.string.flux_ecran_n_jours, settings.retentionDays))
                }
                Row(Modifier.switchRow(settings.badge) { v -> model.updateSettings { it.copy(badge = v) } }, verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.flux_ecran_pastille_non_lus), Modifier.weight(1f))
                    Switch(settings.badge, null, RowControl)
                }
                TextButton({ dialog = "clear" }) { Text(appText(R.string.flux_ecran_effacer_historique_flux), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    when (dialog) {
        "add" -> AddFeedDialog(model, settings.folders.map { it.name }, vm::copyMessage) { dialog = null }
        "folder" -> {
            var name by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(appText(R.string.flux_ecran_nouveau_dossier)) },
                text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(appText(R.string.flux_rss_nom)) }) },
                confirmButton = { TextButton({ model.addFolder(name); dialog = null }, enabled = name.isNotBlank()) { Text(appText(R.string.flux_ecran_creer)) } },
                dismissButton = { TextButton({ dialog = null }) { Text(appText(R.string.flux_rss_annuler)) } },
            )
        }
        "retention" -> ChoiceDialog(
            appText(R.string.flux_ecran_conserver_historique),
            listOf(0 to appText(R.string.flux_ecran_toujours_recommande), 7 to appText(R.string.flux_ecran_7_jours), 30 to appText(R.string.flux_ecran_30_jours), 90 to appText(R.string.flux_ecran_90_jours), 365 to appText(R.string.flux_ecran_un_an)),
            { d -> model.updateSettings { it.copy(retentionDays = d) } },
        ) { dialog = null }
        // RS-177: the part of each source; the oldest items of a source leave first, favourites and « plus tard » stay
        "perSource" -> ChoiceDialog(
            appText(R.string.flux_place_part_titre),
            listOf(0 to appText(R.string.flux_place_sans_limite_recommande)) + PER_SOURCE_CHOICES.map { it to "$it" },
            { n -> model.updateSettings { it.copy(perSource = n) } },
        ) { dialog = null }
        "rythme" -> ChoiceDialog(
            appText(R.string.flux_ecran_lire_chaque_site),
            fr.lillite.partage.core.feed.FeedBackground.MINUTES.map { m -> m to (if (m < 60) appText(R.string.flux_ecran_min, m) else "${m / 60} h") + if (m == 15) appText(R.string.flux_ecran_recommande) else "" },
            { m -> vm.update { it.copy(fluxLiveMinutes = m) } },
        ) { dialog = null }
        "clear" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(appText(R.string.flux_ecran_effacer_historique_flux2)) },
            text = { Text(appText(R.string.flux_ecran_tous_elements_recus)) },
            confirmButton = { TextButton({ model.clearHistory(); dialog = null }) { Text(appText(R.string.flux_ecran_effacer), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ dialog = null }) { Text(appText(R.string.flux_rss_annuler)) } },
        )
    }
    folderFor?.let { id ->
        ChoiceDialog(
            appText(R.string.flux_ecran_ranger),
            listOf<String?>(null).plus(settings.folders.map { it.name }).map { it to (it ?: appText(R.string.flux_ecran_aucun_dossier)) },
            { f -> model.setFolder(id, f) },
        ) { folderFor = null }
    }
}

/** « il y a 5 min », « il y a 2 h », « hier »… */
private fun ago(t: Long, now: Long): String {
    val d = (now - t).coerceAtLeast(0)
    return when {
        d < 60_000 -> appText(R.string.flux_ecran_instant)
        else -> appText(R.string.flux_ecran_il_y_a, durationLabel(d))
    }
}

/** 90 000 ms → « 2 min », 5 400 000 → « 1 h 30 », in days past 48 h. */
private fun durationLabel(ms: Long): String {
    val min = (ms + 59_999) / 60_000
    return when {
        min < 60 -> appText(R.string.flux_ecran_min, min)
        min < 48 * 60 -> "${min / 60} h" + if (min % 60 > 0) " ${(min % 60).toString().padStart(2, '0')}" else ""
        else -> appText(R.string.flux_ecran_jours_court, min / (24 * 60))
    }
}

/** RS-24: why a BEP 46 link's last reading failed, in words. */
private fun mutableProblem(problem: String): String = when (problem) {
    fr.lillite.partage.core.feed.FeedMutableLink.NOTHING -> appText(R.string.flux_mutable_rien_dht)
    fr.lillite.partage.bittorrent.mutable.MutableTorrents.REMOVED -> appText(R.string.flux_mutable_retire_liste)
    else -> problem
}

/**
 * FX-13: adds a feed. The address is read once to show its type (RSS, Atom, Torznab, Newznab) and
 * its first 10 items before anything is saved. An address with a personal key is sealed by the
 * Keystore, read with care (30 min at least, one request at a time) and never downloads by itself.
 */
@Composable
private fun AddFeedDialog(model: FeedModel, folders: List<String>, message: (String) -> Unit, close: () -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var account by rememberSaveable { mutableStateOf(false) }
    var folder by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<fr.lillite.partage.search.RssAutomation.Preview?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    // RS-24: a BEP 46 link (magnet with xs=urn:btpk:) is read in the Flux only, nothing downloaded
    val mutable = fr.lillite.partage.bittorrent.mutable.MutableLink.isMutable(url.trim())
    val valid = mutable || url.trim().let { it.startsWith("https://") || it.startsWith("http://") }
    val keyed = !mutable && valid && fr.lillite.partage.search.RssAutomation.looksPrivate(url.trim())
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.flux_rss_ajouter_flux)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    appText(R.string.flux_ecran_colle_adresse_flux),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    url, { url = it; preview = null; error = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.flux_rss_adresse_flux)) },
                    trailingIcon = { TextButton({ clipboard.getText()?.text?.let { url = it.trim(); preview = null; error = null } }) { Text(appText(R.string.flux_ecran_coller)) } },
                )
                if (mutable) Text(
                    appText(R.string.flux_mutable_explication),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                )
                if (!mutable && (keyed || account)) Text(
                    appText(R.string.flux_ecran_cette_adresse_contient),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                )
                if (!mutable) Row(Modifier.checkRow(account || keyed, enabled = !keyed) { account = it }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(account || keyed, null, RowControl, enabled = !keyed)
                    Text(appText(R.string.flux_ecran_site_compte_tracker), style = MaterialTheme.typography.bodyMedium)
                }
                if (!mutable) OutlinedButton({
                    busy = true; error = null
                    model.preview(url.trim(), account) { r ->
                        busy = false
                        r.onSuccess { p -> preview = p; if (name.isBlank()) name = p.title.orEmpty() }.onFailure { error = it.message ?: appText(R.string.flux_ecran_lecture_impossible) }
                    }
                }, enabled = valid && !busy && preview == null) { Text(if (busy) appText(R.string.flux_ecran_lecture) else appText(R.string.flux_ecran_apercu)) }
                error?.let { Text(appText(R.string.flux_ecran_lecture_impossible2, it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                preview?.let { p ->
                    Text(appText(R.string.flux_ecran_type, p.kind.label) + (p.ttlMinutes?.let { appText(R.string.flux_ecran_site_demande_lecture, it) } ?: ""), style = MaterialTheme.typography.labelMedium)
                    if (p.kind == fr.lillite.partage.search.FeedProbe.Kind.NOT_A_FEED) Text(
                        appText(R.string.flux_ecran_cette_adresse_donne),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    )
                    if (p.kind == fr.lillite.partage.search.FeedProbe.Kind.NEWZNAB) Text(
                        appText(R.string.flux_ecran_flux_usenet_ses),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    p.items.forEach { i ->
                        Text("• " + i.title + if (i.size > 0) " (${Format.size(i.size)})" else "", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (p.items.isEmpty()) Text(appText(R.string.flux_ecran_aucun_element_instant), style = MaterialTheme.typography.bodySmall)
                }
                if (!mutable) OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.flux_rss_nom)) })
                if (folders.isNotEmpty() && !mutable) {
                    Text(appText(R.string.flux_rss_dossier), style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(folder == null, { folder = null }, { Text(appText(R.string.flux_regles_aucun)) })
                        folders.forEach { f -> FilterChip(folder == f, { folder = f }, { Text(f) }) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                if (mutable) model.addMutable(url.trim(), message) else model.addFeed(url.trim(), name.trim(), account, folder, message)
                close()
            }, enabled = valid) { Text(appText(R.string.flux_rss_ajouter)) }
        },
        dismissButton = { TextButton(close) { Text(appText(R.string.flux_rss_annuler)) } },
    )
}


/**
 * DG-21: the catalogue of ready-made feeds in the « Flux » sub-tab, by theme: each site public
 * search already asks, « Ajouter » or « Ajouté », and « Tout ajouter » per theme.
 */
@Composable
private fun RecommendedFeeds(vm: MainViewModel, model: FeedModel, followed: Set<String>) {
    val catalog by model.recommended.collectAsState()
    // relecture : relu à chaque changement des flux suivis (un site activé entre-temps apparaît)
    LaunchedEffect(followed) { model.loadRecommended() }
    var open by rememberSaveable { mutableStateOf(followed.isEmpty()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().combinedClickableCompat { open = !open }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(appText(R.string.flux_ecran_flux_prets_emploi), style = MaterialTheme.typography.titleSmall)
                Text(
                    appText(R.string.flux_ecran_dernieres_mises_ligne),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, if (open) appText(R.string.flux_ecran_replier) else appText(R.string.flux_ecran_deplier))
        }
        if (!open) return@Column
        if (catalog.isEmpty()) Text(appText(R.string.flux_ecran_aucun_site_public), style = MaterialTheme.typography.bodySmall)
        catalog.groupBy { it.theme }.forEach { (theme, entries) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(theme.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                val missing = entries.filter { it.url !in followed }
                if (missing.size > 1) TextButton({ model.addRecommended(missing, vm::copyMessage) }) { Text(appText(R.string.flux_ecran_tout_ajouter, missing.size)) }
            }
            entries.forEach { e ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(e.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (e.url in followed) Text(appText(R.string.flux_ecran_ajoute), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else TextButton({ model.addRecommended(listOf(e), vm::copyMessage) }) { Text(appText(R.string.flux_rss_ajouter)) }
                }
            }
        }
    }
}

/** PF-E7: the height of a row waiting for its page (about that of a row, so that the list does not jump). */
private val PLACE_NORMAL = 72.dp
private val PLACE_COMPACT = 48.dp

/** RS-178: the sources named under the size of the Flux, the largest first. */
private const val SOURCE_PARTS_SHOWN = 6

/** RS-177: the parts offered per source (0, no limit, stays the default). */
private val PER_SOURCE_CHOICES = listOf(1_000, 5_000, 20_000, 100_000)
