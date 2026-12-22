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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import fr.lillite.partage.Tabs
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.feed.FeedFilter
import fr.lillite.partage.core.feed.FeedItem
import fr.lillite.partage.core.feed.FeedSearch
import fr.lillite.partage.core.feed.FeedSort
import fr.lillite.partage.core.feed.ReleaseInfo
import kotlinx.coroutines.flow.debounce
import java.text.DateFormat
import java.util.Calendar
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
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var manage by rememberSaveable { mutableStateOf(false) }
    val unread by model.unread.collectAsState()
    val settings by model.settings.collectAsState()
    // OA-23, OA-90: the RSS page asked by its old route (Réglages, the search) opens here, its
    // single place; closing it goes back to the tab it was asked from
    var askedFrom by rememberSaveable { mutableStateOf<String?>(null) }
    val asked by vm.networkPage.collectAsState()
    androidx.compose.runtime.LaunchedEffect(asked) {
        val r = asked?.takeIf { it.tab == fr.lillite.partage.Tabs.FEED } ?: return@LaunchedEffect
        askedFrom = r.from
        manage = true
        vm.networkPageShown(r.serial)
    }
    if (manage) {
        Column(modifier.fillMaxSize()) {
            FullPage("Flux RSS et règles", {
                manage = false
                askedFrom?.let { vm.goBackTo(it) }
                askedFrom = null
            }) { RssScreen(vm) }
        }
        return
    }
    Column(modifier.fillMaxSize()) {
        PrimaryTabRow(tab) {
            Tab(tab == 0, { tab = 0 }, text = { Text(if (unread > 0) "Tout ($unread)" else "Tout") })
            val fresh = settings.alerts.sumOf { it.fresh.size }
            Tab(tab == 1, { tab = 1 }, text = { Text(if (fresh > 0) "Alertes ($fresh)" else "Alertes") })
            Tab(tab == 2, { tab = 2 }, text = { Text("Flux") })
            Tab(tab == 3, { tab = 3 }, text = { Text("Règles") })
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

// ---------------------------------------------------------------------------------------------
// « Tout »: search, filters, the list (FX-1 to FX-11)

@OptIn(ExperimentalFoundationApi::class, kotlinx.coroutines.FlowPreview::class)
@Composable
private fun FeedList(vm: MainViewModel, model: FeedModel, showSources: () -> Unit = {}) {
    val all by model.items.collectAsState()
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
    LaunchedEffect(filter, sort) { state.scrollToItem(0) }
    // FX-2: the search follows the typing, without a request to any site
    LaunchedEffect(Unit) { snapshotFlow { text }.debounce(250).collect { if (it != model.filter.value.text) model.search(it) } }

    Column(Modifier.fillMaxSize()) {
        if (selected.isNotEmpty()) SelectionBar(vm, model, all.orEmpty().filter { it.key in selected }) { selected = emptySet() }
        else OutlinedTextField(
            text, { text = it },
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            placeholder = { Text("Chercher dans tout ce qui est arrivé") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                Row {
                    if (text.isNotBlank()) {
                        // FX-3: the search becomes an alert
                        IconButton({ model.addAlert(text.trim()); vm.copyMessage("Alerte créée : vous serez prévenu dès que « ${text.trim()} » sort") }) {
                            Icon(Icons.Default.NotificationsActive, "Me prévenir quand ça sort")
                        }
                        IconButton({ text = "" }) { Icon(Icons.Default.Clear, "Effacer") }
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
            list == null -> Text("Lecture de l'historique…", Modifier.padding(16.dp))
            // DG-20: an empty Flux says why and offers the ready-made feeds in one touch
            list.isEmpty() && filter.isEmpty -> EmptyFlux(vm, model, showSources)
            list.isEmpty() -> Text(
                "Aucun élément ne correspond. Touchez la cloche pour être prévenu dès que ça sort.",
                Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> {
                // FX-6: an item the user saw on screen, then scrolled past the top, is read
                if (settings.readOnScroll && !filter.unreadOnly) LaunchedEffect(list) {
                    val shown = rows(list, settings.grouping)
                    val seen = HashSet<Any>()
                    snapshotFlow { state.firstVisibleItemIndex to state.layoutInfo.visibleItemsInfo.map { it.key } }
                        .collect { (first, visible) ->
                            seen.addAll(visible)
                            val past = shown.take(first).mapNotNull { (it as? ListRow.Item)?.item }.filter { !it.read && ("i:" + it.key) in seen }.map { it.key }
                            if (past.isNotEmpty()) model.markRead(past)
                        }
                }
                val downloaded = transfers.map { it.id.lowercase() }.toSet()
                LazyColumn(Modifier.fillMaxSize(), state) {
                    items(rows(list, settings.grouping), key = { it.key }) { r ->
                        when (r) {
                            is ListRow.Header -> Text(
                                r.label, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                            )
                            is ListRow.Item -> ItemRow(
                                r.item, settings.highlights, settings.compact, r.item.key in selected,
                                r.item.infoHash != null && r.item.infoHash in downloaded,
                                onClick = {
                                    if (selected.isNotEmpty()) selected = selected.toggle(r.item.key)
                                    else { open = r.item; if (!r.item.read) model.markRead(listOf(r.item.key)) }
                                },
                                onLongClick = { selected = selected.toggle(r.item.key) },
                            )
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
    val sources by model.sources.collectAsState()
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (sources.isEmpty()) {
            Text("Ton Flux est vide : aucun flux n'est suivi pour l'instant.", style = MaterialTheme.typography.titleSmall)
            Text(
                "Le Flux montre tout seul les nouveautés des flux que tu suis. Ajoute d'un geste les flux de contenu libre " +
                    "(logiciels libres, données scientifiques, Internet Archive), ou choisis parmi les sites publics que la Recherche interroge déjà.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ busy = true; model.addRecommended(emptyList()) { busy = false; vm.copyMessage(it) } }, enabled = !busy) {
                    Icon(Icons.Default.Add, null); Text(if (busy) " Ajout en cours…" else " Ajouter les flux recommandés")
                }
                OutlinedButton(showSources) { Text("Choisir des flux") }
            }
        } else {
            Text(
                "Rien n'est encore arrivé. Tes ${sources.size} flux sont lus à leur rythme ; « Actualiser » dans le sous-onglet « Flux » les lit tout de suite.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(showSources) { Text("Voir mes flux") }
        }
    }
}

private fun Set<String>.toggle(k: String) = if (k in this) this - k else this + k

private sealed interface ListRow {
    val key: String
    data class Header(val label: String, val at: Int) : ListRow { override val key = "h:$at:$label" }
    data class Item(val item: FeedItem) : ListRow { override val key = "i:" + item.key }
}

/** The list with its day or source headers (FX-11). */
private fun rows(list: List<FeedItem>, grouping: String): List<ListRow> {
    if (grouping == "none") return list.map { ListRow.Item(it) }
    val out = ArrayList<ListRow>(list.size + 16)
    var last: String? = null
    // by feed: each feed's items together (in the chosen order within it), one header each
    val ordered = if (grouping == "source") list.sortedBy { it.firstSource.lowercase() } else list
    ordered.forEach { i ->
        val g = if (grouping == "source") i.firstSource.ifEmpty { "Autre" } else dayLabel(i.published)
        if (g != last) { out += ListRow.Header(g, out.size); last = g }
        out += ListRow.Item(i)
    }
    return out
}

private fun dayLabel(t: Long): String {
    val c = Calendar.getInstance()
    val today = c.apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    return when {
        t >= today -> "Aujourd'hui"
        t >= today - 86_400_000L -> "Hier"
        else -> DateFormat.getDateInstance(DateFormat.FULL).format(Date(t)).replaceFirstChar { it.uppercase() }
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
    downloaded: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val info = remember(item.title) { ReleaseInfo.parse(item.title) }
    Surface(color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 16.dp, vertical = if (compact) 4.dp else 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!item.read) Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small))
                if (!item.read) Spacer(Modifier.width(6.dp))
                Text(
                    highlighted(item.title, highlights), Modifier.weight(1f),
                    maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (item.read) FontWeight.Normal else FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (item.favorite) Icon(Icons.Default.Star, "Favori", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                if (item.later) Icon(Icons.Default.WatchLater, "À voir plus tard", Modifier.size(16.dp))
            }
            val meta = listOfNotNull(
                item.size.takeIf { it > 0 }?.let { Format.size(it) },
                item.seeders.takeIf { it >= 0 }?.let { "$it sources" },
                item.seen.joinToString(", ") { it.sourceName }.takeIf { it.isNotEmpty() },
                timeLabel(item.published),
                if (downloaded) "déjà dans vos téléchargements" else null,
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
private fun SelectionBar(vm: MainViewModel, model: FeedModel, chosen: List<FeedItem>, done: () -> Unit) {
    val keys = chosen.map { it.key }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(done) { Icon(Icons.Default.Close, "Fin de la sélection") }
        Text("${chosen.size} choisi(s)", style = MaterialTheme.typography.titleSmall)
        TextButton({
            chosen.forEach { i -> linkOf(i)?.let { vm.openAddLink(it, i.title, fr.lillite.partage.bittorrent.TorrentOrigin.RSS, i.firstSource) } }
            done()
        }) { Icon(Icons.Default.Download, null); Text(" Télécharger") }
        TextButton({ model.markRead(keys); done() }) { Text("Lu") }
        TextButton({ model.markRead(keys, false); done() }) { Text("Non lu") }
        TextButton({ model.setFavorite(keys, true); done() }) { Text("Favori") }
        TextButton({ model.setLater(keys, true); done() }) { Text("Plus tard") }
        TextButton({ model.setHidden(keys, true); done() }) { Text("Masquer") }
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
        FilterChip(f.unreadOnly, { model.setFilter(f.copy(unreadOnly = !f.unreadOnly)) }, { Text("Non lus") })
        FilterChip(f.favoritesOnly, { model.setFilter(f.copy(favoritesOnly = !f.favoritesOnly)) }, { Text("Favoris") })
        FilterChip(f.laterOnly, { model.setFilter(f.copy(laterOnly = !f.laterOnly)) }, { Text("Plus tard") })
        val networks = sources.map { it.network }.distinct()
        if (networks.size > 1) networks.forEach { n ->
            FilterChip(n in f.networks, { model.setFilter(f.copy(networks = if (n in f.networks) f.networks - n else f.networks + n)) }, { Text(n.label) })
        }
        FilterChip(f.sources.isNotEmpty(), { dialog = "sources" }, { Text(if (f.sources.isEmpty()) "Flux" else "Flux (${f.sources.size})") })
        if (categories.isNotEmpty()) FilterChip(f.categories.isNotEmpty(), { dialog = "categories" }, { Text(if (f.categories.isEmpty()) "Catégorie" else "Catégorie (${f.categories.size})") })
        FilterChip(f.minSize > 0 || f.maxSize > 0, { dialog = "size" }, { Text("Taille") })
        FilterChip(f.since > 0, { dialog = "date" }, { Text("Date") })
        AssistChip({ dialog = "sort" }, { Text("Tri : " + sort.label) })
        AssistChip({ dialog = "views" }, { Text(if (settings.views.isEmpty()) "Vues" else "Vues (${settings.views.size})") })
        if (!f.copy(text = "").isEmpty) TextButton({ model.setFilter(FeedFilter(text = f.text)) }) { Text("Tout effacer") }
        Box {
            IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Plus d'actions") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Tout marquer lu") }, { menu = false; model.markAllRead() }, leadingIcon = { Icon(Icons.Default.DoneAll, null) })
                DropdownMenuItem({ Text("Marquer lu ce qui a plus de 7 jours") }, { menu = false; model.markAllRead(7) })
                DropdownMenuItem({ Text("Actualiser les flux") }, { menu = false; model.refresh() }, leadingIcon = { Icon(Icons.Default.Refresh, null) })
                DropdownMenuItem({ Text(if (settings.compact) "Affichage détaillé" else "Affichage compact") }, { menu = false; model.updateSettings { it.copy(compact = !it.compact) } })
                DropdownMenuItem({ Text("Regrouper : " + groupingLabel(settings.grouping)) }, { menu = false; dialog = "grouping" })
                DropdownMenuItem({ Text("Mots surlignés (${settings.highlights.size})") }, { menu = false; dialog = "highlights" })
                DropdownMenuItem({ Text(if (settings.readOnScroll) "Ne plus marquer lu en défilant" else "Marquer lu en défilant") }, { menu = false; model.updateSettings { it.copy(readOnScroll = !it.readOnScroll) } })
                DropdownMenuItem({ Text("Afficher les éléments masqués : " + if (f.withHidden) "oui" else "non") }, { menu = false; model.setFilter(f.copy(withHidden = !f.withHidden)) })
            }
        }
    }
    when (dialog) {
        "sources" -> MultiChoice("Flux affichés", sources.map { it.id to it.name }, f.sources, { model.setFilter(f.copy(sources = it)) }) { dialog = null }
        "categories" -> MultiChoice("Catégories", categories.map { it to it }, f.categories, { model.setFilter(f.copy(categories = it)) }) { dialog = null }
        "size" -> SizeDialog(f.minSize, f.maxSize, { a, b -> model.setFilter(f.copy(minSize = a, maxSize = b)) }) { dialog = null }
        "date" -> ChoiceDialog(
            "Arrivés depuis", listOf(0 to "Toujours", 1 to "24 heures", 7 to "7 jours", 30 to "30 jours", 365 to "1 an"),
            { d -> model.setFilter(f.copy(since = if (d == 0) 0 else System.currentTimeMillis() - d * 86_400_000L)) },
        ) { dialog = null }
        "sort" -> ChoiceDialog("Trier par", FeedSort.entries.map { it to it.label }, { model.setSort(it) }) { dialog = null }
        "grouping" -> ChoiceDialog("Regrouper", listOf("day", "source", "none").map { it to groupingLabel(it) }, { g -> model.updateSettings { it.copy(grouping = g) } }) { dialog = null }
        "highlights" -> HighlightsDialog(settings.highlights, { l -> model.updateSettings { it.copy(highlights = l) } }) { dialog = null }
        "views" -> ViewsDialog(model) { dialog = null }
    }
}

private fun groupingLabel(g: String) = when (g) { "source" -> "par flux"; "none" -> "sans"; else -> "par jour" }

@Composable
private fun MultiChoice(title: String, options: List<Pair<String, String>>, chosen: Set<String>, save: (Set<String>) -> Unit, close: () -> Unit) {
    var set by remember { mutableStateOf(chosen) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (options.isEmpty()) Text("Aucun pour l'instant.")
                options.forEach { (id, label) ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(id in set, { set = if (it) set + id else set - id })
                        Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton({ save(set); close() }) { Text("Appliquer") } },
        dismissButton = { TextButton({ save(emptySet()); close() }) { Text("Tous") } },
    )
}

@Composable
private fun <T> ChoiceDialog(title: String, options: List<Pair<T, String>>, pick: (T) -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Column { options.forEach { (v, label) -> TextButton({ pick(v); close() }, Modifier.fillMaxWidth()) { Text(label, Modifier.fillMaxWidth()) } } } },
        confirmButton = {},
        dismissButton = { TextButton(close) { Text("Fermer") } },
    )
}

@Composable
private fun SizeDialog(min: Long, max: Long, save: (Long, Long) -> Unit, close: () -> Unit) {
    val mb = 1_048_576L
    var a by remember { mutableStateOf(if (min > 0) (min / mb).toString() else "") }
    var b by remember { mutableStateOf(if (max > 0) (max / mb).toString() else "") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Taille") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(a, { a = it.filter(Char::isDigit) }, label = { Text("Au moins (Mo)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
                OutlinedTextField(b, { b = it.filter(Char::isDigit) }, label = { Text("Au plus (Mo)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
            }
        },
        confirmButton = { TextButton({ save((a.toLongOrNull() ?: 0) * mb, (b.toLongOrNull() ?: 0) * mb); close() }) { Text("Appliquer") } },
        dismissButton = { TextButton({ save(0, 0); close() }) { Text("Sans limite") } },
    )
}

@Composable
private fun HighlightsDialog(words: List<String>, save: (List<String>) -> Unit, close: () -> Unit) {
    var list by remember { mutableStateOf(words) }
    var word by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Mots surlignés") },
        text = {
            Column {
                Text("Ces mots sont mis en couleur dans les titres (par exemple votre série, 2160p, FRENCH).", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(word, { word = it }, Modifier.weight(1f), singleLine = true, label = { Text("Mot") })
                    TextButton({ if (word.isNotBlank()) { list = (list + word.trim()).distinct(); word = "" } }) { Text("Ajouter") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    list.forEach { w -> AssistChip({ list = list - w }, { Text(w) }, trailingIcon = { Icon(Icons.Default.Close, "Retirer", Modifier.size(16.dp)) }) }
                }
            }
        },
        confirmButton = { TextButton({ save(list); close() }) { Text("Enregistrer") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

@Composable
private fun ViewsDialog(model: FeedModel, close: () -> Unit) {
    val settings by model.settings.collectAsState()
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Vues enregistrées") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                settings.views.forEach { v ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ model.openView(v); close() }, Modifier.weight(1f)) { Text(v.name, Modifier.fillMaxWidth()) }
                        IconButton({ model.removeView(v.name) }) { Icon(Icons.Default.Delete, "Supprimer") }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text("Enregistrer la recherche, les filtres et le tri actuels :", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Nom de la vue") })
            }
        },
        confirmButton = { TextButton({ if (name.isNotBlank()) { model.saveView(name.trim()); close() } }, enabled = name.isNotBlank()) { Text("Enregistrer") } },
        dismissButton = { TextButton(close) { Text("Fermer") } },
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
            val tags = info.tags() + listOfNotNull(info.group?.let { "groupe $it" }, info.year?.toString())
            if (tags.isNotEmpty()) Text(tags.joinToString("  ·  "), color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.labelMedium)
            val facts = listOfNotNull(
                item.size.takeIf { it > 0 }?.let { "Taille : " + Format.size(it) },
                item.seeders.takeIf { it >= 0 }?.let { "Sources : $it" + (item.peers.takeIf { p -> p >= 0 }?.let { p -> " · Clients : $p" } ?: "") },
                "Publié : " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.published)),
                item.category.takeIf { it.isNotBlank() }?.let { "Catégorie : $it" },
                item.network.label.let { "Réseau : $it" },
                if (downloaded) "Déjà dans vos téléchargements" else null,
            )
            facts.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text("Vu sur : " + item.seen.joinToString(", ") { it.sourceName + " (" + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it.at)) + ")" }, style = MaterialTheme.typography.bodySmall)
            item.attrs.filterKeys { it != "group" }.takeIf { it.isNotEmpty() }?.let { a ->
                Text(a.entries.joinToString(" · ") { "${it.key} : ${it.value}" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (item.description.isNotBlank()) Text(item.description.take(4_000), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (link != null) OutlinedButton({ vm.openAddLink(link, item.title, fr.lillite.partage.bittorrent.TorrentOrigin.RSS, item.firstSource); close() }) {
                    Icon(Icons.Default.Download, null); Text(" Télécharger")
                }
                if (link != null) OutlinedButton({
                    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("lien", link))
                    vm.copyMessage("Lien copié")
                }) { Text("Copier le lien") }
                item.page?.let { p ->
                    OutlinedButton({ vm.confirmWebLink(p, runCatching { java.net.URI(p).host }.getOrNull() ?: p) }) { Text("Ouvrir la page") }
                }
                OutlinedButton({
                    vm.search(FeedModel.baseTitle(item.title).ifBlank { item.title }, Category.ALL)
                    vm.goTo(Tabs.SEARCH); close()
                }) { Text("Chercher ailleurs") }
                OutlinedButton({ val n = model.ruleFrom(item); vm.copyMessage("Règle « $n » créée : Flux › Gérer les flux et les règles pour l'ajuster") }) { Text("Créer une règle") }
                // lot 3: a rule of the Flux, with the conditions, the profiles and the preview
                OutlinedButton({ model.editRule(model.draftFrom(item)); close() }) { Text("Règle du Flux avancée") }
                OutlinedButton({ model.setFavorite(listOf(item.key), !item.favorite); close() }) {
                    Icon(if (item.favorite) Icons.Default.Star else Icons.Default.StarBorder, null); Text(if (item.favorite) " Retirer des favoris" else " Favori")
                }
                OutlinedButton({ model.setLater(listOf(item.key), !item.later); close() }) { Text(if (item.later) "Plus « à voir plus tard »" else "À voir plus tard") }
                OutlinedButton({ model.markRead(listOf(item.key), !item.read); close() }) { Text(if (item.read) "Marquer non lu" else "Marquer lu") }
                OutlinedButton({ model.setHidden(listOf(item.key), !item.hidden); close() }) {
                    Icon(Icons.Default.VisibilityOff, null); Text(if (item.hidden) " Ne plus masquer" else " Masquer")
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
                "Une alerte vous prévient dès qu'un élément du Flux correspond, sans rien télécharger (jamais sur un tracker privé). " +
                    "Pour télécharger tout seul, créez une règle.",
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton({ adding = true }, Modifier.padding(horizontal = 16.dp)) { Icon(Icons.Default.NotificationsActive, null); Text(" Nouvelle alerte") }
            Text("Alertes du Flux", Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall)
            if (settings.alerts.isEmpty()) Text("Aucune. Cherchez dans « Tout » puis touchez la cloche.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
        items(settings.alerts, key = { "a" + it.id }) { a ->
            Row(Modifier.fillMaxWidth().combinedClickableCompat { model.openAlert(a.id); showList() }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BadgedBox(badge = { if (a.fresh.isNotEmpty()) Badge { Text(a.fresh.size.toString()) } }) { Icon(Icons.Default.NotificationsActive, null) }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(a.name, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "« ${a.text} »" + if (a.lastHit > 0) " · dernière sortie " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(a.lastHit)) else "",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Switch(a.enabled, { model.setAlert(a.id, it) })
                IconButton({ model.removeAlert(a.id) }) { Icon(Icons.Default.Delete, "Supprimer") }
            }
        }
        item {
            HorizontalDivider(Modifier.padding(top = 8.dp))
            Text("Recherches enregistrées (tous les réseaux)", Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall)
            if (saved.isEmpty()) Text("Aucune. Dans la Recherche, « Enregistrer » une recherche la fait apparaître ici.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
        items(saved, key = { "s" + it.id }) { s ->
            Row(Modifier.fillMaxWidth().combinedClickableCompat { vm.openSaved(s.id); vm.goTo(Tabs.SEARCH) }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BadgedBox(badge = { if (s.fresh.isNotEmpty()) Badge { Text(s.fresh.size.toString()) } }) { Icon(Icons.Default.Search, null) }
                Text(s.text, Modifier.weight(1f).padding(start = 12.dp))
                Switch(s.alert, { vm.setSavedAlert(s.id, it) })
                IconButton({ vm.removeSavedSearch(s.id) }) { Icon(Icons.Default.Delete, "Supprimer") }
            }
        }
    }
    if (adding) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Me prévenir quand ça sort") },
            text = {
                Column {
                    Text("Les mots à attendre, par exemple « dune 2160p -cam ». Guillemets pour une expression, signe moins pour exclure.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Recherche") })
                }
            },
            confirmButton = { TextButton({ model.addAlert(text.trim()); adding = false }, enabled = text.isNotBlank()) { Text("Créer l'alerte") } },
            dismissButton = { TextButton({ adding = false }) { Text("Annuler") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit) = this.combinedClickable(onClick = onClick)

// ---------------------------------------------------------------------------------------------
// « Flux »: sources, folders, OPML, history (FX-12 to FX-16)

@Composable
private fun FeedSourcesTab(vm: MainViewModel, model: FeedModel, manage: () -> Unit, showList: () -> Unit) {
    val sources by model.sources.collectAsState()
    val unreadBy by model.unreadBySource.collectAsState()
    val settings by model.settings.collectAsState()
    val stats by model.stats.collectAsState()
    var dialog by remember { mutableStateOf<String?>(null) }
    var folderFor by remember { mutableStateOf<String?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { model.importOpml(it, vm::copyMessage) } }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri -> uri?.let { model.exportOpml(it, vm::copyMessage) } }

    fun open(id: String) { model.setFilter(FeedFilter(sources = setOf(id))); showList() }

    @Composable
    fun SourceRow(id: String) {
        val s = sources.firstOrNull { it.id == id } ?: return
        val muted = s.id in settings.mutedSources
        Row(Modifier.fillMaxWidth().combinedClickableCompat { open(s.id) }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            BadgedBox(badge = { unreadBy[s.id]?.takeIf { it > 0 }?.let { Badge { Text(if (it > 999) "999+" else it.toString()) } } }) {
                Text(s.network.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                Text(
                    listOfNotNull(
                        if (!s.enabled) "en pause" else null,
                        if (muted) "masqué de la liste" else null,
                        if (s.account) "à compte, lecture seule" else null,
                        "${s.itemCount} élément(s) au dernier relevé",
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                )
                // FX-15: the health of the feed
                val now = System.currentTimeMillis()
                Text(
                    listOfNotNull(
                        if (s.lastRead > 0) "lu ${ago(s.lastRead, now)}" else if (!s.id.startsWith("direct:")) "jamais lu" else null,
                        s.lastMillis.takeIf { it > 0 }?.let { "en ${if (it < 1_000) "$it ms" else "${it / 1_000} s"}" },
                        if (s.enabled && s.nextRead > now + 60_000) "prochain relevé dans ${durationLabel(s.nextRead - now)}" else if (s.enabled && s.nextRead > 0) "relevé au prochain passage" else null,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (s.pausedUntil > now) Text(
                    "Le site a demandé de ralentir : pause encore ${durationLabel(s.pausedUntil - now)}, par prudence",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary,
                )
                s.error?.let { Text("Dernière erreur : $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Actions du flux") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Voir ses éléments") }, { menu = false; open(s.id) })
                    DropdownMenuItem({ Text("Tout marquer lu") }, { menu = false; model.setFilter(FeedFilter(sources = setOf(s.id))); model.markAllRead() })
                    DropdownMenuItem({ Text(if (muted) "Afficher dans la liste" else "Masquer de la liste") }, { menu = false; model.mute(s.id, !muted) })
                    DropdownMenuItem({ Text("Ranger dans un dossier") }, { menu = false; folderFor = s.id })
                    DropdownMenuItem({ Text("Mettre en pause, modifier ou supprimer") }, { menu = false; manage() })
                }
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            FlowRow(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ dialog = "add" }) { Icon(Icons.Default.Add, null); Text(" Ajouter un flux") }
                OutlinedButton(manage) { Text("Gérer les flux et les règles") }
                OutlinedButton({ model.refresh() }) { Icon(Icons.Default.Refresh, null); Text(" Actualiser") }
                OutlinedButton({ importer.launch(arrayOf("text/x-opml", "text/xml", "application/xml", "*/*")) }) { Text("Importer OPML") }
                OutlinedButton({ exporter.launch("flux-partage-p2p.opml") }) { Text("Exporter OPML") }
                OutlinedButton({ dialog = "folder" }) { Text("Nouveau dossier") }
            }
            if (sources.isEmpty()) {
                Text(
                    "Aucun flux pour l'instant. « Ajouter un flux » en ajoute un, « Importer OPML » en importe plusieurs, " +
                        "et les flux prêts à l'emploi ci-dessous s'ajoutent d'un geste.",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        // DG-21: the ready-made feeds, theme by theme
        item(key = "recommandes") { RecommendedFeeds(vm, model, sources.map { it.id }.toSet()) }
        settings.folders.forEachIndexed { i, folder ->
            item(key = "f:" + folder.name) {
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    val unread = folder.sources.sumOf { unreadBy[it] ?: 0 }
                    Text(folder.name + if (unread > 0) " ($unread)" else "", Modifier.weight(1f).combinedClickableCompat {
                        model.setFilter(FeedFilter(sources = folder.sources.toSet())); showList()
                    }, style = MaterialTheme.typography.titleSmall)
                    IconButton({ model.moveFolder(folder.name, -1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Monter") }
                    IconButton({ model.moveFolder(folder.name, 1) }, enabled = i < settings.folders.size - 1) { Icon(Icons.Default.KeyboardArrowDown, "Descendre") }
                    IconButton({ model.removeFolder(folder.name) }) { Icon(Icons.Default.Delete, "Supprimer le dossier (les flux restent)") }
                }
            }
            items(folder.sources.filter { id -> sources.any { it.id == id } }, key = { "fs:" + folder.name + it }) { SourceRow(it) }
        }
        val loose = sources.filter { s -> settings.folders.none { s.id in it.sources } }
        if (settings.folders.isNotEmpty() && loose.isNotEmpty()) item {
            Text("Hors dossier", Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp, 10.dp), style = MaterialTheme.typography.titleSmall)
        }
        items(loose, key = { "s:" + it.id }) { SourceRow(it.id) }
        item {
            // FX-26: the live feed of the search, origin by origin, in the Flux
            HorizontalDivider(Modifier.padding(top = 8.dp))
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("En direct dans le Flux", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Les nouveautés que le téléphone voit passer sur les réseaux, gardées avec le reste du Flux. " +
                        "Coupé par défaut : la DHT seule apporte des milliers de noms par heure. Les sites sont lus à un rythme poli " +
                        "(jamais plus d'une fois par quart d'heure par site, plus lentement en données mobiles, pause longue si un site demande de ralentir).",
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
                        Switch(o.name in settings.liveOrigins, { model.setLive(o.name, it) })
                    }
                }
                // DG-31: how the sites are read (a setting: continuous by default)
                Text("Lecture des sites", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                val modes = listOf(
                    fr.lillite.partage.core.feed.FeedBackground.CONTINUOUS to "En continu, même écran fermé",
                    fr.lillite.partage.core.feed.FeedBackground.SCREEN to "Seulement écran « En direct » ouvert",
                    fr.lillite.partage.core.feed.FeedBackground.OFF to "Coupée (Flux et écran « En direct »)",
                )
                modes.forEach { (value, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.RadioButton(fr.lillite.partage.core.feed.FeedBackground.mode(app.fluxLiveMode) == value, { vm.update { it.copy(fluxLiveMode = value) } })
                        Text(label)
                    }
                }
                if (fr.lillite.partage.core.feed.FeedBackground.mode(app.fluxLiveMode) == fr.lillite.partage.core.feed.FeedBackground.CONTINUOUS) {
                    TextButton({ dialog = "rythme" }) { Text("Rythme : toutes les ${app.fluxLiveMinutes} min par site au moins") }
                    Text(
                        "En pause hors ligne, quand les transferts sont en pause (Wi-Fi uniquement, chargeur, batterie) " +
                            "et pendant que l'écran « En direct » lit à sa place ; trois fois plus lent en données mobiles.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            HorizontalDivider(Modifier.padding(top = 8.dp))
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Historique", style = MaterialTheme.typography.titleSmall)
                Text("${stats.first} élément(s) gardé(s), ${Format.size(stats.second)} sur le téléphone.", style = MaterialTheme.typography.bodySmall)
                TextButton({ dialog = "retention" }) {
                    Text("Conserver : " + if (settings.retentionDays == 0) "pour toujours" else "${settings.retentionDays} jours")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Pastille des non-lus sur l'onglet Flux", Modifier.weight(1f))
                    Switch(settings.badge, { v -> model.updateSettings { it.copy(badge = v) } })
                }
                TextButton({ dialog = "clear" }) { Text("Effacer l'historique du Flux", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    when (dialog) {
        "add" -> AddFeedDialog(model, settings.folders.map { it.name }, vm::copyMessage) { dialog = null }
        "folder" -> {
            var name by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text("Nouveau dossier") },
                text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Nom") }) },
                confirmButton = { TextButton({ model.addFolder(name); dialog = null }, enabled = name.isNotBlank()) { Text("Créer") } },
                dismissButton = { TextButton({ dialog = null }) { Text("Annuler") } },
            )
        }
        "retention" -> ChoiceDialog(
            "Conserver l'historique",
            listOf(0 to "Pour toujours (recommandé)", 7 to "7 jours", 30 to "30 jours", 90 to "90 jours", 365 to "1 an"),
            { d -> model.updateSettings { it.copy(retentionDays = d) } },
        ) { dialog = null }
        "rythme" -> ChoiceDialog(
            "Lire chaque site toutes les",
            fr.lillite.partage.core.feed.FeedBackground.MINUTES.map { m -> m to (if (m < 60) "$m min" else "${m / 60} h") + if (m == 15) " (recommandé)" else "" },
            { m -> vm.update { it.copy(fluxLiveMinutes = m) } },
        ) { dialog = null }
        "clear" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Effacer l'historique du Flux ?") },
            text = { Text("Tous les éléments reçus sont oubliés, favoris compris. Les flux, les alertes et les règles restent.") },
            confirmButton = { TextButton({ model.clearHistory(); dialog = null }) { Text("Effacer", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ dialog = null }) { Text("Annuler") } },
        )
    }
    folderFor?.let { id ->
        ChoiceDialog(
            "Ranger dans",
            listOf<String?>(null).plus(settings.folders.map { it.name }).map { it to (it ?: "Aucun dossier") },
            { f -> model.setFolder(id, f) },
        ) { folderFor = null }
    }
}

/** « il y a 5 min », « il y a 2 h », « hier »… */
private fun ago(t: Long, now: Long): String {
    val d = (now - t).coerceAtLeast(0)
    return when {
        d < 60_000 -> "à l'instant"
        else -> "il y a " + durationLabel(d)
    }
}

/** 90 000 ms → « 2 min », 5 400 000 → « 1 h 30 », in days past 48 h. */
private fun durationLabel(ms: Long): String {
    val min = (ms + 59_999) / 60_000
    return when {
        min < 60 -> "$min min"
        min < 48 * 60 -> "${min / 60} h" + if (min % 60 > 0) " ${(min % 60).toString().padStart(2, '0')}" else ""
        else -> "${min / (24 * 60)} j"
    }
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
    val valid = url.trim().let { it.startsWith("https://") || it.startsWith("http://") }
    val keyed = valid && fr.lillite.partage.search.RssAutomation.looksPrivate(url.trim())
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Ajouter un flux") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Colle l'adresse du flux : sur le site, cherche « RSS » (souvent une icône orange ou une page « Flux RSS » de ton profil) et copie le lien. Les adresses Torznab de Jackett ou Prowlarr marchent aussi.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    url, { url = it; preview = null; error = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Adresse du flux") },
                    trailingIcon = { TextButton({ clipboard.getText()?.text?.let { url = it.trim(); preview = null; error = null } }) { Text("Coller") } },
                )
                if (keyed || account) Text(
                    "Cette adresse contient ta clé personnelle : elle sera chiffrée sur le téléphone, jamais exportée, lue au plus toutes les 30 minutes, et rien ne se téléchargera tout seul depuis ce flux (activable flux par flux).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(account || keyed, { account = it }, enabled = !keyed)
                    Text("Site à compte (tracker privé)", style = MaterialTheme.typography.bodyMedium)
                }
                OutlinedButton({
                    busy = true; error = null
                    model.preview(url.trim(), account) { r ->
                        busy = false
                        r.onSuccess { p -> preview = p; if (name.isBlank()) name = p.title.orEmpty() }.onFailure { error = it.message ?: "lecture impossible" }
                    }
                }, enabled = valid && !busy && preview == null) { Text(if (busy) "Lecture…" else "Aperçu") }
                error?.let { Text("Lecture impossible : $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                preview?.let { p ->
                    Text("Type : ${p.kind.label}" + (p.ttlMinutes?.let { " · le site demande une lecture toutes les $it min au plus" } ?: ""), style = MaterialTheme.typography.labelMedium)
                    if (p.kind == fr.lillite.partage.search.FeedProbe.Kind.NOT_A_FEED) Text(
                        "Cette adresse ne donne pas un flux (page de connexion ou page web ?). Vérifie le lien copié.",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    )
                    if (p.kind == fr.lillite.partage.search.FeedProbe.Kind.NEWZNAB) Text(
                        "Flux Usenet : ses éléments s'afficheront dans le Flux ; leur téléchargement arrivera avec le module Usenet.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    p.items.forEach { i ->
                        Text("• " + i.title + if (i.size > 0) " (${Format.size(i.size)})" else "", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (p.items.isEmpty()) Text("Aucun élément pour l'instant.", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Nom") })
                if (folders.isNotEmpty()) {
                    Text("Dossier", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(folder == null, { folder = null }, { Text("Aucun") })
                        folders.forEach { f -> FilterChip(folder == f, { folder = f }, { Text(f) }) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton({ model.addFeed(url.trim(), name.trim(), account, folder, message); close() }, enabled = valid) { Text("Ajouter") }
        },
        dismissButton = { TextButton(close) { Text("Annuler") } },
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
                Text("Flux prêts à l'emploi", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Les dernières mises en ligne des sites publics que la Recherche interroge déjà, lues toutes les 30 minutes. Aucun site à compte.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, if (open) "Replier" else "Déplier")
        }
        if (!open) return@Column
        if (catalog.isEmpty()) Text("Aucun site public activé dans la Recherche.", style = MaterialTheme.typography.bodySmall)
        catalog.groupBy { it.theme }.forEach { (theme, entries) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(theme.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                val missing = entries.filter { it.url !in followed }
                if (missing.size > 1) TextButton({ model.addRecommended(missing, vm::copyMessage) }) { Text("Tout ajouter (${missing.size})") }
            }
            entries.forEach { e ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(e.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (e.url in followed) Text("Ajouté", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else TextButton({ model.addRecommended(listOf(e), vm::copyMessage) }) { Text("Ajouter") }
                }
            }
        }
    }
}
