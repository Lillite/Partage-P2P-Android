@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddLink
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.ContentKind
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.HitMark
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.asMerged
import fr.lillite.partage.core.search.ReleaseCriteria
import fr.lillite.partage.core.search.ResultSort
import fr.lillite.partage.i18n.appPlural
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.wishes.SavedFilter
import fr.lillite.partage.wishes.WishCriteria
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How far ahead the sources are asked for more, in results. */
private const val AHEAD = 20
/** The opening burst of a search is not lit as « nouveau ». */
internal const val OPENING_MS = 1_500L

/** How long a new result stays lit. */
internal const val NEW_MS = 6_000L

/** A row lit for a few seconds when it has just arrived. */
@Composable
private fun NewGlow(lit: Boolean, content: @Composable () -> Unit) {
    val color by androidx.compose.animation.animateColorAsState(
        if (lit) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else androidx.compose.ui.graphics.Color.Transparent,
        animationSpec = androidx.compose.animation.core.tween(if (lit) 250 else 1_200),
        label = "nouveau",
    )
    Box(Modifier.fillMaxWidth().background(color)) { content() }
}

/**
 * PF-C16: true for [NEW_MS] after [since] (0: never lit). Each row has its own timer and is drawn
 * again once, when it goes out; one clock for the whole list redrew every visible row each second.
 */
@Composable
internal fun litSince(since: Long): Boolean {
    // a row never lit (the opening burst, most of the list) starts no timer at all
    if (since <= 0L) return false
    val lit by androidx.compose.runtime.produceState(since > 0 && System.currentTimeMillis() - since < NEW_MS, since) {
        val left = since + NEW_MS - System.currentTimeMillis()
        if (since > 0 && left > 0) {
            value = true
            delay(left)
        }
        value = false
    }
    return lit
}

/**
 * PF-C16: notes when each result of [shown] first showed, from the thread the list is worked out
 * on: the results of the opening burst ([OPENING_MS] after the first) are noted 0 (never lit).
 */
internal fun noteFirstSeen(shown: List<MergedHit>, firstSeen: MutableMap<String, Long>, startedAt: java.util.concurrent.atomic.AtomicLong, now: Long) {
    if (shown.isNotEmpty()) startedAt.compareAndSet(0L, now)
    val opening = now - startedAt.get() < OPENING_MS
    for (h in shown) if (h.key !in firstSeen) firstSeen[h.key] = if (opening) 0L else now
}

/** PF-C16: [content] in a scope of its own: the states it reads compose it again alone, not the screen around it. */
@Composable
private fun Isolated(content: @Composable () -> Unit) = content()

/** PF-C16: the tabs of the searches, reading the results' counts in a scope of their own. */
@Composable
private fun SearchTabsOf(tabs: androidx.compose.runtime.State<List<MainViewModel.SearchTab>>, current: Long, vm: MainViewModel, onSelect: (MainViewModel.SearchTab) -> Unit) {
    val list = tabs.value
    if (list.isNotEmpty()) SearchTabs(list, current, vm, onSelect)
}

private val categories
    get() = listOf(
        Category.ALL to appText(R.string.rq_searchscreen_tout), Category.VIDEO to appText(R.string.rq_searchscreen_video), Category.AUDIO to appText(R.string.rq_searchscreen_audio),
        Category.DOCUMENT to appText(R.string.rq_searchscreen_documents), Category.ARCHIVE to appText(R.string.rq_searchscreen_archives),
        Category.PROGRAM to appText(R.string.rq_searchscreen_logiciels), Category.IMAGE to appText(R.string.rq_searchscreen_images),
    )

/** RS-32: the live feed is filtered this long after the last key typed. */
private const val FILTER_DEBOUNCE_MS = 200L

private val emuleModes
    get() = listOf(
        "all" to appText(R.string.rq_searchscreen_tous), "server" to appText(R.string.rq_searchscreen_serveur),
        "global" to appText(R.string.rq_searchscreen_global), "kad" to "Kad",
    )

/** Filters typed in the panel, as text (empty = no filter). Sizes in Mo, duration in minutes. */
private data class Filters(
    val minMb: String = "", val maxMb: String = "", val ext: String = "",
    val minSources: String = "", val minComplete: String = "",
    val codec: String = "", val minBitrate: String = "", val minMinutes: String = "",
    /** Read from the release names (classifier): kinds of content, lowest resolution, language. */
    val kinds: Set<ContentKind> = emptySet(), val minRes: Int = 0, val lang: String = "",
    /** OE-66: what the names must hold, words or a regular expression ([namesRegex]); on the screen only. */
    val names: String = "", val namesRegex: Boolean = false,
) {
    val active get() = listOf(minMb, maxMb, ext, minSources, minComplete, codec, minBitrate, minMinutes, names).count { it.isNotBlank() } +
        (if (kinds.isNotEmpty()) 1 else 0) + (if (minRes > 0) 1 else 0) + (if (lang.isNotEmpty()) 1 else 0)

    val releaseActive get() = kinds.isNotEmpty() || minRes > 0 || lang.isNotEmpty()

    /** What the names must say; the same rules as the saved filters and the wishlist. */
    val release get() = ReleaseCriteria(kinds, minRes, lang)

    /** Applied to the results on the screen, without searching again. */
    fun keeps(hit: MergedHit): Boolean = release.keeps(hit.title)

    /** Kept under a name (CF-40). */
    fun saved(name: String) = SavedFilter(name, minMb, maxMb, ext, minSources, minComplete, codec, minBitrate, minMinutes, kinds.map { it.name }.toSet(), minRes, lang)

    /** Starting point of a wish (CF-43): what of these filters a wish can keep. */
    fun wish() = WishCriteria(
        kinds = kinds.map { it.name }.toSet(), minRes = minRes, lang = lang,
        minSizeMb = minMb.toDoubleOrNull()?.toInt() ?: 0, maxSizeMb = maxMb.toDoubleOrNull()?.toInt() ?: 0,
        minSources = (minSources.toIntOrNull() ?: 1).coerceAtLeast(1),
    )

    companion object {
        fun of(f: SavedFilter) = Filters(
            f.minMb, f.maxMb, f.ext, f.minSources, f.minComplete, f.codec, f.minBitrate, f.minMinutes,
            f.kinds.mapNotNull { k -> ContentKind.entries.firstOrNull { it.name == k } }.toSet(), f.minRes, f.lang,
        )
    }

    fun query(text: String, category: Category) = SearchQuery(
        text.trim(), category,
        minSize = minMb.toDoubleOrNull()?.let { (it * 1024 * 1024).toLong() },
        maxSize = maxMb.toDoubleOrNull()?.let { (it * 1024 * 1024).toLong() },
        extension = ext.trim().trimStart('.').ifBlank { null },
        minSources = minSources.toIntOrNull() ?: 0,
        minComplete = minComplete.toIntOrNull() ?: 0,
        codec = codec.trim().ifBlank { null },
        minBitrate = minBitrate.toIntOrNull() ?: 0,
        minDuration = (minMinutes.toIntOrNull() ?: 0) * 60,
    )
}

@Composable
fun SearchScreen(vm: MainViewModel, modifier: Modifier) {
    var text by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf(Category.ALL) }
    var addLink by rememberSaveable { mutableStateOf(false) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var showSaved by rememberSaveable { mutableStateOf(false) }
    var showOptions by rememberSaveable { mutableStateOf(false) }
    var showFeed by rememberSaveable { mutableStateOf(false) }
    // « Œuvres »: the media databases (TMDB, AniList, AniDB…) instead of the files
    var worksMode by rememberSaveable { mutableStateOf(false) }
    var showMediaDbs by rememberSaveable { mutableStateOf(false) }
    // The open search stays live only while this screen is really in front.
    WhileVisible {
        vm.setSearchScreenOpen(true)
        try { kotlinx.coroutines.awaitCancellation() } finally { vm.setSearchScreenOpen(false) }
    }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    // CF-39: results chosen by a long press, downloaded together
    var picked by remember { mutableStateOf(setOf<String>()) }
    var wishing by rememberSaveable { mutableStateOf(false) }
    var workOfHit by remember { mutableStateOf(false) }
    var filters by remember { mutableStateOf(Filters()) }
    val settings by vm.settings.collectAsState()
    // PF-C16: the results change several times a second while a search runs. Only the tabs and the
    // list read them, each in a scope of its own: the field, the buttons and the chips above are not
    // composed again at every snapshot.
    val tabsState = vm.searchTabs.collectAsState()
    val currentId by vm.currentSearch.collectAsState()
    // the open search's id and query, without its results: changes only when another one is shown
    val shownQuery by remember { androidx.compose.runtime.derivedStateOf { tabsState.value.firstOrNull { it.id == currentId }?.let { it.id to it.query } } }
    fun openTab() = tabsState.value.firstOrNull { it.id == currentId }

    // Search history: suggestions under the field while it is being typed in, and the whole list.
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val history by vm.searchHistory.collectAsState()
    // Worked out off the main thread at each letter typed (PF-C13): the whole history is read.
    val suggestions by androidx.compose.runtime.produceState(emptyList<fr.lillite.partage.core.PastSearch>(), text, worksMode, history) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { vm.suggestSearches(text, worksMode) }
    }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current

    // OA-23, OA-90: a page of Recherche asked by its old route (Réglages, Tous les réseaux, the
    // universal search): the wish list, the accounts of the private trackers, the search sources.
    // Closing it goes back to the tab it was asked from.
    var showWishes by rememberSaveable { mutableStateOf(false) }
    var showAccounts by rememberSaveable { mutableStateOf(false) }
    // OA-23: Recherche › Sites › Extensions qBittorrent (Réglages › Outils before)
    var showQbt by rememberSaveable { mutableStateOf(false) }
    // the window of the sites (« Sites : N cochés »), where the extensions are opened from, and opened again when they close
    var showSearchSites by rememberSaveable { mutableStateOf(false) }
    var qbtFromSites by rememberSaveable { mutableStateOf(false) }
    val openQbt = {
        showSearchSites = false
        qbtFromSites = true
        showQbt = true
    }
    var sourcesFirst by rememberSaveable { mutableStateOf(false) }
    val windowShown = when {
        showQbt -> SettingsPages.QBT_PLUGINS
        showAccounts -> SettingsPages.PRIVATE_TRACKERS
        showOptions -> "search-sources"
        showWishes -> "wishes"
        else -> null
    }
    val askedDone = rememberAskedWindows(vm, fr.lillite.partage.Tabs.SEARCH, windowShown) { page ->
        showWishes = page == "wishes"
        showAccounts = page == SettingsPages.PRIVATE_TRACKERS
        showQbt = page == SettingsPages.QBT_PLUGINS
        if (showQbt) qbtFromSites = false
        showOptions = page == "search-sources"
        sourcesFirst = showOptions
    }

    fun run(newTab: Boolean = false) {
        if (text.isBlank()) return
        focus.clearFocus()
        picked = emptySet()
        if (worksMode) { vm.searchWorks(text); return }
        // OE-53: the « Exacte » chip, on or off at each search
        runCatching { filters.query(text, category).copy(exact = vm.currentExact()) }.onSuccess { vm.search(it, newTab) }
    }
    // CF-41: what is said is searched at once
    val voice = rememberVoiceSearch { said -> text = said; run() }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SearchTabsOf(tabsState, currentId, vm) { text = it.query.text
                category = it.query.category }
            Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.weight(1f).onFocusChanged { focused = it.isFocused },
                    singleLine = true,
                    label = { Text(if (worksMode) appText(R.string.rq_searchscreen_film_serie_anime) else appText(R.string.rq_searchscreen_mots_cles_empreinte), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        if (text.isNotEmpty()) IconButton({ text = "" }) { Icon(Icons.Default.Close, appText(R.string.rq_searchscreen_effacer)) }
                        else if (voice != null) IconButton(voice) { Icon(Icons.Default.Mic, appText(R.string.rq_searchscreen_recherche_vocale)) }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { run() }),
                )
                IconButton({ run(newTab = true) }, enabled = text.isNotBlank()) { Icon(Icons.Default.Add, appText(R.string.rq_searchscreen_chercher_nouvel_onglet)) }
                IconButton({ addLink = true }) { Icon(Icons.Default.AddLink, appText(R.string.rq_searchscreen_ajouter_lien)) }
                IconButton({ wishing = true }, enabled = text.isNotBlank() && !worksMode) { Icon(Icons.Default.StarBorder, appText(R.string.rq_searchscreen_ajouter_liste_souhaits)) }
            }
            val pastShown = suggestions.filterNot { it.text.equals(text.trim(), ignoreCase = true) && it.kind == (if (worksMode) fr.lillite.partage.core.SearchKind.WORKS else fr.lillite.partage.core.SearchKind.FILES) }
            if (focused && pastShown.isNotEmpty()) {
                androidx.compose.material3.Surface(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    shape = MaterialTheme.shapes.small, tonalElevation = 3.dp, shadowElevation = 2.dp,
                ) {
                    Column {
                        pastShown.forEach { p ->
                            PastSearchRow(p, onPick = {
                                text = p.text
                                worksMode = p.kind == fr.lillite.partage.core.SearchKind.WORKS
                                if (!worksMode) vm.setSearchNetworks(p.emule, p.bittorrent, p.mode)
                                if (!worksMode) vm.restoreExact(p.exact)
                                run()
                            }, onRemove = { vm.removePastSearch(p) })
                        }
                        TextButton({ focus.clearFocus(); showHistory = true }) { Text(appText(R.string.rq_searchscreen_tout_historique)) }
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(!worksMode, { worksMode = false }, label = { Text(appText(R.string.rq_searchscreen_fichiers)) })
                FilterChip(worksMode, { worksMode = true; if (text.isNotBlank()) vm.searchWorks(text) }, label = { Text(appText(R.string.rq_searchscreen_uvres)) })
                // OE-53: exact search, for the files and for the works' cards
                ExactChip(vm, forWorks = worksMode)
                androidx.compose.material3.VerticalDivider(Modifier.height(24.dp))
                // ED-18: which networks to ask, remembered
                val both = settings.searchEmule && settings.searchBittorrent && settings.searchI2p
                FilterChip(both, { vm.setSearchNetworks(true, true, settings.emuleSearchMode); vm.setSearchI2p(true) }, label = { Text(appText(R.string.rq_searchscreen_tout)) }, modifier = Modifier.testTag("puce-tout"))
                FilterChip(settings.searchEmule, {
                    // at least one network stays ticked
                    val e = !settings.searchEmule
                    vm.setSearchNetworks(e, if (!e) true else settings.searchBittorrent, settings.emuleSearchMode)
                }, label = { Text("eMule") })
                FilterChip(settings.searchBittorrent, {
                    val b = !settings.searchBittorrent
                    vm.setSearchNetworks(if (!b) true else settings.searchEmule, b, settings.emuleSearchMode)
                }, label = { Text("BitTorrent") })
                // LD-41: the search sites on I2P (« .i2p » addresses), through the I2P router only
                FilterChip(settings.searchI2p, { vm.setSearchI2p(!settings.searchI2p) }, modifier = Modifier.testTag("puce-i2p"), label = { Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.recherche_i2p)) })
                IconButton({ showFilters = !showFilters }) {
                    Icon(Icons.Default.FilterList, appText(R.string.rq_searchscreen_filtres), tint = if (filters.active > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton({ showFeed = true }) { Icon(Icons.Default.NewReleases, appText(R.string.rq_searchscreen_nouveautes_direct)) }
                IconButton({ showHistory = true }) { Icon(Icons.Default.History, appText(R.string.rq_searchscreen_historique_recherches)) }
                IconButton({ showSaved = true }) { Icon(Icons.Default.Bookmarks, appText(R.string.rq_searchscreen_recherches_enregistrees)) }
                // OA-23: the wish list's page, among the other lists (history, saved searches); not beside the field, whose row has no room left
                IconButton({ showWishes = true }, Modifier.testTag("ouvrir-souhaits")) {
                    Icon(Icons.AutoMirrored.Filled.List, androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_ouvrir_souhaits))
                }
                val open = shownQuery
                if (open != null) IconButton({ openTab()?.let { vm.saveSearch(it) } }) { Icon(Icons.Default.BookmarkAdd, appText(R.string.rq_searchscreen_enregistrer_cette_recherche)) }
                // FX-24: the same words followed in the Flux (alert on what the feeds bring)
                if (open != null) {
                    val flux: fr.lillite.partage.FeedModel = androidx.lifecycle.viewmodel.compose.viewModel()
                    IconButton({ flux.followSearch(open.second.text, vm::copyMessage) }) { Icon(Icons.Default.RssFeed, appText(R.string.rq_searchscreen_suivre_flux)) }
                }
                IconButton({ showOptions = true }) { Icon(Icons.Default.Settings, appText(R.string.rq_searchscreen_reglages_recherche)) }
            }
            if (settings.searchEmule) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.rq_searchscreen_emule2), style = MaterialTheme.typography.labelMedium)
                    emuleModes.forEach { (m, label) ->
                        FilterChip(settings.emuleSearchMode == m, { vm.setSearchNetworks(settings.searchEmule, settings.searchBittorrent, m) }, label = { Text(label) })
                    }
                }
            }
            I2pSearchNotice(vm, settings.searchI2p, listOf(settings.indexers, settings.disabledSources, settings.i2pHttpProxy, settings.bt, settings.bittorrent))
            val link by vm.link.collectAsState()
            if (settings.searchEmule && settings.ed2k && link == fr.lillite.partage.Link.MOBILE && !settings.emule.runsOnMobile()) {
                // Said up front, instead of three eMule sources failing in silence.
                androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), shape = MaterialTheme.shapes.small) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Text(appText(R.string.rq_searchscreen_emule_coupe_donnees), style = MaterialTheme.typography.bodySmall)
                        androidx.compose.material3.TextButton({ vm.allowEmuleOnMobile() }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                            Text(appText(R.string.rq_searchscreen_autoriser_emule_donnees))
                        }
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                categories.forEach { (c, label) ->
                    FilterChip(selected = category == c, onClick = { category = c; run() }, label = { Text(label) })
                }
            }
            if (showFilters) FiltersPanel(filters, { filters = it }, settings.savedFilters, vm) { run() }

            Isolated {
                val current = openTab()
                val s = current?.snapshot
                if (worksMode) {
                    WorksPane(vm, onSettings = { showMediaDbs = true }, onFiles = { worksMode = false })
                } else if (current != null && s != null) {
                    if (!s.finished) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    // OE-60: what the exact search leaves out, shown again on the spot
                    ExactHiddenLine(vm, current, s.hits)
                    // The sites: one button, opening the window where they are ticked (was a row of chips).
                    if (settings.searchBittorrent || s.sources.isNotEmpty()) SearchSitesButton(vm, s.sources, showSearchSites, { showSearchSites = it }, openQbt)
                    // One live list: new results go into their place as they arrive, without a touch. The list keeps
                    // the row being read where it is (LazyColumn anchors on its key), and a new row is lit for a few
                    // seconds. Pages would make rows hop from one page to the next as better results arrive.
                    // CF-37 order, CF-38 « Masquer ce que j'ai déjà ». Filters, order and names are worked out off the
                    // main thread (PF-C13): the same list in the same order, without a stall as results pour in.
                    val sort = ResultSort.of(settings.searchSort)
                    val releaseFilter = filters.takeIf { it.releaseActive }
                    // OE-51, OE-57, OE-60, OE-66: exact search, languages of the files, names filter, on the screen only
                    val names = remember(filters.names, filters.namesRegex) { fr.lillite.partage.core.search.NameFilter(filters.names, filters.namesRegex) }
                    val extra = tabKeeps(current, names)
                    val shownFilter = listOf(releaseFilter, current.query.exact, current.exactOff, current.fileLanguages, names.text, names.regex)
                    val keepsAll = both(releaseFilter?.let { f -> f::keeps }, extra)
                    // When each result first showed; the first burst (the opening second) is not lit. Noted with the
                    // list itself, off the main thread (PF-C16): thousands of results were looked up at every snapshot.
                    val firstSeen = remember(current.id, s.query) { java.util.concurrent.ConcurrentHashMap<String, Long>() }
                    val startedAt = remember(current.id, s.query) { java.util.concurrent.atomic.AtomicLong(0L) }
                    val hits = rememberShownHits(current.id to s.query, s.hits, shownFilter, keepsAll, sort, settings.hideOwned) { shown ->
                        noteFirstSeen(shown, firstSeen, startedAt, System.currentTimeMillis())
                    }
                    LaunchedEffect(current.id, s.query) { picked = emptySet() }
                    val listState = rememberLazyListState()
                    // another search starts at its top; the same one comes back where it was left (OA-93)
                    var placed by rememberSaveable { mutableStateOf("") }
                    LaunchedEffect(current.id, s.query) {
                        val now = "${current.id} ${s.query}"
                        if (placed.isNotEmpty() && placed != now) listState.scrollToItem(0)
                        placed = now
                    }
                    // read only by the count of new rows above (PF-C16): each row has its own timer (litSince)
                    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
                    WhileVisible(current.id, s.query) { while (true) { delay(1_000)
                        clock = System.currentTimeMillis() } }
                    fun isNew(key: String) = (firstSeen[key] ?: 0L).let { it > 0 && clock - it < NEW_MS }
                    // PF-C16: the I2P badge setting read once for the list, not by every row
                    val i2pBadge = btBadgeShown(settings)
                    // Always three screens ahead: the sources fetch their next page as the user scrolls on.
                    // The filtered-out count changes as results arrive: read its latest value, not the one at start.
                    val hidden by androidx.compose.runtime.rememberUpdatedState(s.hits.size - hits.size)
                    LaunchedEffect(current.id, s.query) {
                        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
                            vm.wantResults(current.id, hidden + last + 3 * AHEAD)
                        }
                    }
                    LaunchedEffect(current.id, hits.size) {
                        val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                        vm.wantResults(current.id, s.hits.size - hits.size + last + 3 * AHEAD)
                    }
                    // derived: recomposes when the count changes, not on every pixel of scrolling
                    val above by remember(hits) { androidx.compose.runtime.derivedStateOf {
                        // rows above the one being read (index 0 is the header line)
                        // counted in place (PF-C16): no copy of the rows above at each second
                        val end = minOf(hits.size, (listState.firstVisibleItemIndex - 1).coerceAtLeast(0))
                        var n = 0
                        for (i in 0 until end) if (isNew(hits[i].key)) n++
                        n
                    } }
                    val scope = rememberCoroutineScope()
                    Box(Modifier.fillMaxSize()) {
                        LazyColumn(Modifier.fillMaxSize(), state = listState) {
                            item(key = "entete") {
                                val empty = s.finished && s.hits.isEmpty() && s.sources.isEmpty()
                                Text(
                                    if (empty) appText(R.string.rq_searchscreen_aucune_source_cette)
                                    else appText(R.string.rq_searchscreen_resultats, hits.size, if (s.hasMore) "+" else "") + (if (hits.size != s.hits.size) appText(R.string.rq_searchscreen_text, s.hits.size) else "") +
                                        (if (!s.finished) appText(R.string.rq_searchscreen_liste_complete_direct) else if (settings.liveSearch) appText(R.string.rq_searchscreen_direct_nouveaux_fichiers) else ""),
                                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium,
                                )
                                // RS-183: in sight at once, whatever the length of the list
                                SearchFurtherBar(s, "haut", { vm.searchFurther(current.id) }, { vm.stopFurther(current.id) })
                                if (s.hits.isNotEmpty()) SortAndOwnedRow(vm)
                            }
                            items(hits, key = { it.key }) { hit ->
                                val isPicked = hit.key in picked
                                val lit = litSince(firstSeen[hit.key] ?: 0L)
                                NewGlow(lit) {
                                    HitRow(
                                        hit, fresh = lit, origins = settings.showOrigins, selected = isPicked, i2pBadge = i2pBadge,
                                        onLongClick = { picked = if (isPicked) picked - hit.key else picked + hit.key },
                                    ) { if (picked.isNotEmpty()) picked = if (isPicked) picked - hit.key else picked + hit.key else chosen = hit.key }
                                }
                                HorizontalDivider()
                            }
                            item(key = "suite") {
                                val text = when {
                                    s.capped -> appText(if (s.limit < fr.lillite.partage.core.UnifiedSearch.MAX_HITS_EVER) R.string.recherche_plus_limite else R.string.rq_searchscreen_limite_resultats_atteinte, s.limit)
                                    s.hasMore -> appText(R.string.rq_searchscreen_autres_resultats_existent)
                                    !s.finished -> appText(R.string.rq_searchscreen_recherche_cours)
                                    s.further?.pagesLeft == true -> appText(R.string.rq_searchscreen_autres_resultats_existent)
                                    s.hits.isNotEmpty() -> appText(R.string.rq_searchscreen_tous_resultats_sources)
                                    else -> null
                                }
                                if (text != null) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                                    Text(text, style = MaterialTheme.typography.bodySmall)
                                    val left = s.further?.pagesLeft == true && furtherOffered(s)
                                    if (s.hasMore || left) TextButton({ if (left) vm.searchFurther(current.id) else vm.wantResults(current.id, Int.MAX_VALUE) }) { Text(appText(R.string.rq_searchscreen_tout_charger)) }
                                }
                                SearchFurtherBar(s, "bas", { vm.searchFurther(current.id) }, { vm.stopFurther(current.id) })
                            }
                        }
                        // New results that went in above the row being read: said, not forced on screen.
                        if (above > 0) androidx.compose.material3.Surface(
                            onClick = { scope.launch { listState.animateScrollToItem(0) } },
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shadowElevation = 3.dp,
                        ) {
                            Text(
                                appText(if (above > 1) R.string.rq_searchscreen_nouveaux_plus_haut else R.string.rq_searchscreen_nouveau_plus_haut, above),
                                Modifier.padding(horizontal = 14.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        if (picked.isNotEmpty()) Box(Modifier.align(Alignment.BottomCenter)) {
                            SelectionBar(
                                picked.size,
                                onDownload = { vm.downloadAll(s.hits.filter { it.key in picked })
                                    picked = emptySet() },
                                // « Tout » never takes a known or suspected fake: those are chosen one by one, knowingly
                                onAll = { picked = hits.filter { h -> HitMark.FAKE !in h.check.marks && HitMark.SUSPECT !in h.check.marks }.map { it.key }.toSet() },
                                onClear = { picked = emptySet() },
                            )
                        }
                    }
                    s.hits.firstOrNull { it.key == chosen }?.let { hit -> HitDialog(hit, vm, onWork = { workOfHit = true }, onOpen = { chosen = it }) { chosen = null } }
                } else {
                    // Before any search: the sites can already be chosen.
                    if (settings.searchBittorrent) SearchSitesButton(vm, null, showSearchSites, { showSearchSites = it }, openQbt)
                    Text(
                        appText(R.string.rq_searchscreen_recherche_interroge_meme),
                        Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        // OA-23: the wish list lives here, drawn over the results (they keep their place and scroll)
        if (showWishes) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                FullPage(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_liste_souhaits), { showWishes = false; askedDone() }) { WishlistScreen(vm) }
            }
        }
        // OA-23: the qBittorrent search extensions, opened from the window of the sites
        if (showQbt) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                FullPage(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.qbt_titre), {
                    showQbt = false
                    if (qbtFromSites) {
                        qbtFromSites = false
                        showSearchSites = true
                    } else {
                        askedDone()
                    }
                }) {
                    QbtPluginsScreen(androidx.lifecycle.viewmodel.compose.viewModel(), androidx.lifecycle.viewmodel.compose.viewModel())
                }
            }
        }
    }

    if (showMediaDbs) MediaDbsDialog(vm) { showMediaDbs = false }
    if (wishing) WishDialog(vm, text.trim(), category, filters.wish().copy(exact = vm.currentExact()?.code.orEmpty())) { wishing = false }
    if (workOfHit) WorkOfHitDialog(vm) { workOfHit = false }

    if (addLink) {
        var link by rememberTypedAddress()
        AlertDialog(
            onDismissRequest = { addLink = false },
            title = { Text(appText(R.string.rq_searchscreen_ajouter_lien)) },
            text = { OutlinedTextField(link, { link = it }, label = { Text(appText(R.string.rq_searchscreen_champ_lien)) }) },
            confirmButton = { TextButton({ vm.openAddLink(link.trim()); addLink = false }, enabled = link.isNotBlank()) { Text(appText(R.string.rq_searchscreen_telecharger)) } },
            dismissButton = { TextButton({ addLink = false }) { Text(appText(R.string.rq_searchscreen_annuler)) } },
        )
    }
    if (showSaved) SavedDialog(vm) { showSaved = false }
    if (showOptions) SearchOptionsDialog(vm, sourcesFirst) { showOptions = false; sourcesFirst = false; askedDone() }
    // OA-23: Recherche › Sites › Comptes, the single place of the private trackers' accounts
    if (showAccounts) SitesDialog(vm, accountsFirst = true) { showAccounts = false; askedDone() }
    if (showFeed) LiveFeedDialog(vm) { showFeed = false }
    if (showHistory) SearchHistoryDialog(vm, onPick = { p ->
        showHistory = false
        text = p.text
        worksMode = p.kind == fr.lillite.partage.core.SearchKind.WORKS
        if (!worksMode) vm.setSearchNetworks(p.emule, p.bittorrent, p.mode)
        if (!worksMode) vm.restoreExact(p.exact)
        run()
    }) { showHistory = false }
}

@Composable
private fun SearchTabs(tabs: List<MainViewModel.SearchTab>, current: Long, vm: MainViewModel, onSelect: (MainViewModel.SearchTab) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        tabs.forEach { t ->
            val running = t.snapshot?.finished == false
            InputChip(
                selected = t.id == current,
                onClick = { vm.selectSearchTab(t.id); onSelect(t) },
                label = {
                    Text(
                        // OE-60: an exact search says so on its tab
                        (if (t.query.exact != null) appText(R.string.oe_exacte) + " · " else "") +
                            tabLabel(t.query.text) + (t.snapshot?.let { " (${it.hits.size}${if (running) "…" else if (it.hasMore) "+" else ""})" } ?: ""),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(120.dp),
                    )
                },
                trailingIcon = { Icon(Icons.Default.Close, appText(R.string.rq_searchscreen_fermer_onglet), Modifier.clickable { vm.closeSearchTab(t.id) }) },
            )
        }
    }
}

private fun tabLabel(text: String) = when {
    text.startsWith("related::", true) -> appText(R.string.rq_searchscreen_lies) + text.substringAfter("::").take(8)
    text.startsWith("ed2k://", true) -> appText(R.string.rq_searchscreen_lien)
    else -> text
}

@Composable
private fun FiltersPanel(f: Filters, onChange: (Filters) -> Unit, saved: List<SavedFilter>, vm: MainViewModel, onApply: () -> Unit) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        @Composable
        fun field(value: String, label: String, number: Boolean = true, set: (String) -> Unit) = OutlinedTextField(
            value, set, Modifier.width(150.dp).padding(end = 8.dp, bottom = 4.dp), singleLine = true,
            label = { Text(label, maxLines = 1) },
            keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onApply() }),
        )
        FlowRow {
            field(f.minMb, appText(R.string.rq_searchscreen_taille_min)) { onChange(f.copy(minMb = it)) }
            field(f.maxMb, appText(R.string.rq_searchscreen_taille_max)) { onChange(f.copy(maxMb = it)) }
            field(f.ext, appText(R.string.rq_searchscreen_extension), number = false) { onChange(f.copy(ext = it)) }
            field(f.minSources, appText(R.string.rq_searchscreen_sources_min)) { onChange(f.copy(minSources = it)) }
            field(f.minComplete, appText(R.string.rq_searchscreen_completes_min)) { onChange(f.copy(minComplete = it)) }
            field(f.codec, appText(R.string.rq_searchscreen_codec), number = false) { onChange(f.copy(codec = it)) }
            field(f.minBitrate, appText(R.string.rq_searchscreen_debit_min_kbit)) { onChange(f.copy(minBitrate = it)) }
            field(f.minMinutes, appText(R.string.rq_searchscreen_duree_min_min)) { onChange(f.copy(minMinutes = it)) }
        }
        // OE-66: as qBittorrent's results filter: words in any order, or a regular expression
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                f.names, { onChange(f.copy(names = it)) }, Modifier.weight(1f).padding(end = 8.dp).testTag("filtre-noms"), singleLine = true,
                label = { Text(appText(R.string.oe_noms_contiennent), maxLines = 1) },
                isError = f.namesRegex && fr.lillite.partage.core.search.NameFilter(f.names, true).error != null,
                supportingText = fr.lillite.partage.core.search.NameFilter(f.names, f.namesRegex).error?.let { e -> { Text(appText(R.string.oe_noms_regex_erreur, e.lineSequence().first())) } },
            )
            androidx.compose.material3.Checkbox(f.namesRegex, { onChange(f.copy(namesRegex = it)) }, Modifier.testTag("filtre-noms-regex").named(appText(R.string.oe_noms_regex)))
            Text(appText(R.string.oe_noms_regex), style = MaterialTheme.typography.bodySmall)
        }
        // Read from the names, applied at once to the results shown.
        Text(appText(R.string.rq_searchscreen_type), style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ContentKind.entries.filter { it != ContentKind.UNKNOWN }.forEach { k ->
                FilterChip(k in f.kinds, { onChange(f.copy(kinds = if (k in f.kinds) f.kinds - k else f.kinds + k)) }, label = { Text(k.label) })
            }
        }
        Text(appText(R.string.rq_searchscreen_qualite_langue), style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(720 to "720p+", 1080 to "1080p+", 2160 to "4K").forEach { (r, label) ->
                FilterChip(f.minRes == r, { onChange(f.copy(minRes = if (f.minRes == r) 0 else r)) }, label = { Text(label) })
            }
            listOf("fr" to appText(R.string.rq_searchscreen_francais), "multi" to "MULTI", "vostfr" to "VOSTFR", "en" to appText(R.string.rq_searchscreen_anglais), "ja" to appText(R.string.rq_searchscreen_japonais)).forEach { (l, label) ->
                FilterChip(f.lang == l, { onChange(f.copy(lang = if (f.lang == l) "" else l)) }, label = { Text(label) })
            }
        }
        Row {
            TextButton(onApply) { Text(appText(R.string.rq_searchscreen_appliquer)) }
            TextButton({ onChange(Filters()); onApply() }, enabled = f.active > 0) { Text(appText(R.string.rq_searchscreen_effacer_filtres)) }
        }
        // CF-40: these filters kept under a name, applied again with one touch
        SavedFiltersRow(
            saved, canSave = f.active > 0,
            onPick = {
                onChange(Filters.of(it).copy(names = f.names, namesRegex = f.namesRegex))
                onApply()
            },
            onSave = { name -> vm.saveFilter(f.saved(name)) },
            onDelete = { vm.deleteFilter(it) },
        )
        Text(
            appText(R.string.rq_searchscreen_serveurs_kad_appliquent),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** Colours of the marks (ED-21): fakes in red, files we have muted, the rest in the theme's accents. */
@Composable
private fun markColor(m: HitMark): Color = when (m) {
    HitMark.FAKE, HitMark.SUSPECT -> MaterialTheme.colorScheme.error
    HitMark.DOWNLOADED -> MaterialTheme.colorScheme.outline
    HitMark.DOWNLOADING -> MaterialTheme.colorScheme.tertiary
    HitMark.SHARED -> MaterialTheme.colorScheme.secondary
    HitMark.DELETED -> MaterialTheme.colorScheme.outline
    HitMark.DEAD -> MaterialTheme.colorScheme.outline
}

@Composable
private fun networkColor(n: NetworkId): Color = when (n) {
    NetworkId.BITTORRENT -> MaterialTheme.colorScheme.primary
    NetworkId.ED2K, NetworkId.KAD -> MaterialTheme.colorScheme.tertiary
}

@Composable
private fun Badge(text: String, color: Color) {
    Box(Modifier.padding(end = 4.dp).background(color.copy(alpha = 0.14f), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp)) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

@Composable
private fun HitRow(
    hit: MergedHit, fresh: Boolean = false, origins: Boolean = false,
    selected: Boolean = false, i2pBadge: Boolean? = null, onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val marks = hit.check.marks
    val bad = HitMark.FAKE in marks || HitMark.SUSPECT in marks
    val titleColor = when {
        bad -> MaterialTheme.colorScheme.error
        HitMark.DOWNLOADED in marks -> MaterialTheme.colorScheme.outline
        else -> MaterialTheme.colorScheme.onSurface
    }
    val touch = if (onLongClick != null) Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick) else Modifier.clickable(onClick = onClick)
    val back = if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier
    Column(Modifier.fillMaxWidth().then(back).then(touch).rowPadding(16.dp, 10.dp)) {
        Text(hit.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, color = titleColor)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Format.size(hit.size), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.width(12.dp))
            Text(
                appPlural(R.plurals.rq_pl_sources, hit.sources) + if (hit.completeSources > 0) appPlural(R.plurals.rq_pl_completes, hit.completeSources) else "",
                style = MaterialTheme.typography.bodySmall, color = sourceColor(hit.sources),
            )
            hit.published?.let {
                Spacer(Modifier.width(12.dp))
                Text(android.text.format.DateUtils.getRelativeTimeSpanString(it).toString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            hit.meta?.rating?.takeIf { it > 0 }?.let {
                Spacer(Modifier.width(12.dp))
                Text("★".repeat(it) + "☆".repeat(5 - it), style = MaterialTheme.typography.bodySmall, color = if (it == 1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val release = remember(hit.title) { Classifier.classify(hit.title) }
        FlowRow(Modifier.padding(top = 2.dp)) {
            hit.networks.sortedBy { it.ordinal }.forEach { Badge(it.label, networkColor(it)) }
            // LA-17: a result reachable on I2P says so; public results keep their usual look
            // PF-C16: given by the list when it has it (read once there), read here otherwise
            val badgeOn = i2pBadge ?: btBadgeShown((androidx.compose.ui.platform.LocalContext.current.applicationContext as fr.lillite.partage.PartageApp).prefs.settings.collectAsState().value)
            if (badgeOn) remember(hit.key) { btResultBadge(hit) }?.let { Badge(it.label, MaterialTheme.colorScheme.tertiary) }
            if (fresh) Badge(appText(R.string.sv_nouveau), MaterialTheme.colorScheme.primary)
            marks.forEach { Badge(it.label, markColor(it)) }
            // RS-16: same exact size and a close name on the other network, without proof
            hit.maybeAlso?.let { Badge(stringResource(R.string.recherche_peut_etre_aussi, swarmLabel(it.network)), MaterialTheme.colorScheme.secondary) }
            release.badges.forEach { Badge(it, MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (origins && hit.origins.isNotEmpty()) Text(
            appText(R.string.rq_searchscreen_trouve) + hit.origins.joinToString(", "),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HitDialog(hit: MergedHit, vm: MainViewModel, onWork: (() -> Unit)? = null, onOpen: ((String) -> Unit)? = null, close: () -> Unit) {
    val md4 = hit.links.firstNotNullOfOrNull { (it.id as? ContentId.Ed2kHash)?.hex }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(hit.title) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text(Format.size(hit.size) + " · " + appPlural(R.plurals.rq_pl_sources, hit.sources) + appPlural(R.plurals.rq_pl_completes, hit.completeSources))
                Text(appText(R.string.rq_searchscreen_reseaux) + hit.networks.joinToString { it.label })
                CrossNetwork(hit, vm, onOpen, close)
                Text(appText(R.string.rq_searchscreen_trouve2) + hit.origins.joinToString())
                // RS-147: the eD2k servers that gave this file
                val servers = remember(hit) { hit.links.flatMap { it.via }.distinct() }
                if (servers.isNotEmpty()) Text(
                    appText(R.string.rq_searchscreen_serveurs_ed2k) +
                        servers.joinToString { s -> vm.engines.ed2kServerName(s)?.takeIf { it.isNotBlank() }?.let { "$it ($s)" } ?: s },
                )
                hit.meta?.let { m ->
                    val parts = listOfNotNull(
                        m.codec?.takeIf { it.isNotBlank() }?.let { appText(R.string.rq_searchscreen_codec2, it) },
                        m.duration.takeIf { it > 0 }?.let { appText(R.string.rq_searchscreen_duree_min, it / 60, it % 60) },
                        m.bitrate.takeIf { it > 0 }?.let { appText(R.string.rq_searchscreen_kbit, it) },
                        m.rating.takeIf { it > 0 }?.let { appText(R.string.rq_searchscreen_note, it) },
                    )
                    if (parts.isNotEmpty()) Text(parts.joinToString(" · "))
                }
                hit.published?.let { Text(appText(R.string.rq_searchscreen_publie) + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it))) }
                if (hit.check.marks.isNotEmpty()) Text(hit.check.marks.joinToString { it.label }, color = MaterialTheme.colorScheme.secondary)
                // CF-42: which film, series, anime… this file is, from the media databases
                if (onWork != null) TextButton({ vm.lookUpWork(hit.title); onWork() }) { Text(appText(R.string.rq_searchscreen_fiche_uvre)) }
                hit.check.reasons.forEach { Text("⚠ $it", color = MaterialTheme.colorScheme.error) }
                // RS-62, RS-69: what the index knows besides (other versions, first seen), not a warning
                hit.check.dead?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
                hit.check.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (md4 != null) {
                    // RS-35: what Kad users say of this file (ratings, fakes), before downloading it
                    ResultNotes(vm, md4, hit.size, hit.title)
                    Text(appText(R.string.rq_searchscreen_empreinte, md4), style = MaterialTheme.typography.bodySmall)
                    // AniDB: which anime, episode and group, only when asked, one request kept for good
                    val anidb by vm.aniDbIds.collectAsState()
                    anidb[md4]?.let { Text(appText(R.string.rq_searchscreen_anidb, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
                    if (vm.hasAniDbAccount && anidb[md4] == null && fr.lillite.partage.core.UnifiedSearch.categoryOf(hit.title).let { it == null || it == fr.lillite.partage.core.Category.VIDEO })
                        TextButton({ vm.identifyOnAniDb(md4, hit.size) }) { Text(appText(R.string.rq_searchscreen_identifier_anidb)) }
                    Row {
                        TextButton({ vm.relatedSearch(md4); close() }) { Text(appText(R.string.rq_searchscreen_fichiers_lies)) }
                        if (HitMark.FAKE !in hit.check.marks) TextButton({ vm.markFake(hit); close() }) { Text(appText(R.string.rq_searchscreen_marquer_comme_faux)) }
                    }
                }
                // BitTorrent results: the .torrent can also be saved, shared or its magnet copied.
                hit.links.firstOrNull { it.network == NetworkId.BITTORRENT && isTorrentLink(it.link) }?.let { bt ->
                    TorrentLinkChips(bt.link, hit.title, Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = { TextButton({ vm.download(hit); close() }) { Text(appText(R.string.rq_searchscreen_telecharger)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.rq_searchscreen_fermer)) } },
    )
}

/** The name of a swarm: eD2k servers and Kad make the eMule one. */
private fun swarmLabel(n: NetworkId): String = if (n == NetworkId.BITTORRENT) "BitTorrent" else "eMule"

/**
 * RS-15, RS-36: a file proven on both networks shows the sources of each and can be downloaded
 * through either; RS-16: a file that may also be on the other network opens that result.
 */
@Composable
private fun CrossNetwork(hit: MergedHit, vm: MainViewModel, onOpen: ((String) -> Unit)?, close: () -> Unit) {
    val bt = hit.sourcesBySwarm[NetworkId.BITTORRENT]
    val emule = hit.sourcesBySwarm[NetworkId.ED2K]
    if (bt != null && emule != null) {
        Text(stringResource(R.string.recherche_sources_par_reseau, bt, emule), color = MaterialTheme.colorScheme.secondary)
        Row {
            listOf(NetworkId.BITTORRENT, NetworkId.ED2K).forEach { net ->
                TextButton({ vm.download(fr.lillite.partage.core.SearchProofs.onSwarm(hit, net)); close() }) { Text(stringResource(R.string.recherche_telecharger_par, swarmLabel(net))) }
            }
        }
    }
    val other = hit.maybeAlso ?: return
    Text(stringResource(R.string.recherche_peut_etre_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (onOpen != null) TextButton({ onOpen(other.key) }) { Text(stringResource(R.string.recherche_voir_autre, swarmLabel(other.network))) }
}

/** RS-35: the Kad notes of a search result, asked once when its card opens (kept 29 min). */
@Composable
private fun ResultNotes(vm: MainViewModel, md4: String, size: Long, title: String) {
    var notes by remember(md4) { mutableStateOf<List<fr.lillite.partage.ed2k.KadNote>?>(null) }
    LaunchedEffect(md4) { notes = vm.resultNotes(md4, size) }
    Text(stringResource(R.string.notes_kad_titre), Modifier.padding(top = 8.dp), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
    val list = notes
    when {
        list == null -> Text(stringResource(R.string.notes_kad_recherche), style = MaterialTheme.typography.bodySmall)

        list.isEmpty() -> Text(stringResource(R.string.notes_kad_aucune), style = MaterialTheme.typography.bodySmall)

        else -> {
            val rated = list.filter { it.rating > 0 }
            if (rated.isNotEmpty()) {
                val average = "%.1f".format(rated.map { it.rating }.average())
                Text(pluralStringResource(R.plurals.notes_kad_moyenne, rated.size, average, rated.size))
            }
            val fakes = list.count { it.rating == 1 }
            if (fakes > 0) Text(pluralStringResource(R.plurals.notes_kad_faux, fakes, fakes), color = MaterialTheme.colorScheme.error)
            list.forEach { n ->
                Text(
                    fr.lillite.partage.ed2k.KadNote.RATINGS.getOrElse(n.rating) { "?" } + if (n.comment.isNotBlank()) " : « ${n.comment} »" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (n.rating == 1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                if (n.fileName.isNotBlank() && n.fileName != title) {
                    Text(stringResource(R.string.notes_kad_nomme, n.fileName), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun SavedDialog(vm: MainViewModel, close: () -> Unit) {
    val saved by vm.savedSearches.collectAsState()
    val settings by vm.settings.collectAsState()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.rq_searchscreen_recherches_enregistrees)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                if (saved.isEmpty()) Text(appText(R.string.rq_searchscreen_aucune_lance_recherche))
                saved.forEach { s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable { vm.openSaved(s.id); close() }.padding(vertical = 6.dp)) {
                            Text(tabLabel(s.text), fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val nets = listOfNotNull("eMule".takeIf { s.emule }, "BitTorrent".takeIf { s.bittorrent }).joinToString(" + ")
                            Text(
                                nets + (if (s.fresh.isNotEmpty()) appText(R.string.rq_searchscreen_nouveau, s.fresh.size) else "") +
                                    (if (s.lastCheck > 0) appText(R.string.rq_searchscreen_verifiee) + android.text.format.DateUtils.getRelativeTimeSpanString(s.lastCheck) else ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (s.fresh.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(s.alert, { vm.setSavedAlert(s.id, it) }, Modifier.named(tabLabel(s.text)))
                        IconButton({ vm.removeSavedSearch(s.id) }) { Icon(Icons.Default.Close, appText(R.string.rq_searchscreen_supprimer)) }
                    }
                }
                if (saved.isNotEmpty()) Text(
                    appText(R.string.rq_searchscreen_recherches_alerte_activee, settings.savedSearchHours),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton({ vm.checkSavedNow(); close() }, enabled = saved.any { it.alert }) { Text(appText(R.string.rq_searchscreen_verifier_maintenant)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.rq_searchscreen_fermer)) } },
    )
}

@Composable
private fun SearchOptionsDialog(vm: MainViewModel, sourcesFirst: Boolean = false, close: () -> Unit) {
    val settings by vm.settings.collectAsState()
    var words by rememberSaveable { mutableStateOf(settings.blockedWords.joinToString(", ")) }
    var hours by rememberSaveable { mutableStateOf(settings.savedSearchHours.toString()) }
    var i2pProxy by rememberSaveable { mutableStateOf(settings.i2pHttpProxy) }
    var fakes by remember { mutableStateOf(vm.fakeList()) }
    var showFakes by rememberSaveable { mutableStateOf(false) }
    var showSites by rememberSaveable { mutableStateOf(false) }
    if (showSites) SitesDialog(vm) { showSites = false }
    var showAccounts by rememberSaveable { mutableStateOf(false) }
    if (showAccounts) SitesDialog(vm, accountsFirst = true) { showAccounts = false }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importFakes(it) } }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.rq_searchscreen_reglages_recherche)) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.rq_searchscreen_sites_recherche_prowlarr), Modifier.weight(1f))
                    TextButton({ showSites = true }) { Text(appText(R.string.rq_searchscreen_choisir)) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.rq_searchscreen_trackers_prives_tes), Modifier.weight(1f))
                    TextButton({ showAccounts = true }) { Text(appText(R.string.rq_searchscreen_ajouter)) }
                }
                // OA-23: the sources of « Réseaux et sources », one by one, and the indexers added by hand:
                // first when they were asked (Tous les réseaux, their old route), else at the end
                if (sourcesFirst) SearchSourcesSection(vm)
                OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.rq_searchscreen_mots_interdits_separes)) })
                Text(appText(R.string.rq_searchscreen_resultat_dont_nom), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.switchRow(settings.hideFakes) { vm.setHideFakes(it) }.padding(top = 8.dp)) {
                    Text(appText(R.string.rq_searchscreen_masquer_faux_suspects), Modifier.weight(1f))
                    Switch(settings.hideFakes, null, RowControl)
                }
                Text(appText(R.string.rq_searchscreen_sinon_ils_restent), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.switchRow(settings.showOrigins) { vm.setShowOrigins(it) }.padding(top = 8.dp)) {
                    Text(appText(R.string.rq_searchscreen_afficher_sites_origine), Modifier.weight(1f))
                    Switch(settings.showOrigins, null, RowControl)
                }
                Text(appText(R.string.rq_searchscreen_sous_chaque_resultat), style = MaterialTheme.typography.bodySmall)
                var forgot by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Text(appText(R.string.rq_searchscreen_fichiers_deja_telecharges), Modifier.weight(1f))
                    TextButton({ vm.clearDownloadLog(); forgot = true }, enabled = !forgot) { Text(if (forgot) appText(R.string.rq_searchscreen_oublies) else appText(R.string.rq_searchscreen_oublier)) }
                }
                Text(appText(R.string.rq_searchscreen_ils_portent_marque), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.switchRow(settings.countSearchSources) { vm.setCountSearchSources(it) }.padding(top = 8.dp)) {
                    Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.recherche_compter_sources), Modifier.weight(1f))
                    Switch(settings.countSearchSources, null, RowControl)
                }
                Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.recherche_compter_sources_aide), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.switchRow(settings.countSearchSourcesDht, enabled = settings.countSearchSources) { vm.setCountSearchSourcesDht(it) }.padding(top = 8.dp)) {
                    Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.recherche_compter_sources_dht), Modifier.weight(1f))
                    Switch(settings.countSearchSourcesDht, null, RowControl, enabled = settings.countSearchSources)
                }
                Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.recherche_compter_sources_dht_aide), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.switchRow(settings.liveSearch) { vm.setLiveSearch(it) }.padding(top = 8.dp)) {
                    Text(appText(R.string.rq_searchscreen_recherche_direct), Modifier.weight(1f))
                    Switch(settings.liveSearch, null, RowControl)
                }
                Text(
                    appText(R.string.rq_searchscreen_tant_ecran_recherche),
                    style = MaterialTheme.typography.bodySmall,
                )
                FurtherQueriesSetting(settings.furtherQueries, vm::setFurtherQueries)
                OutlinedTextField(
                    hours, { hours = it.filter { c -> c.isDigit() }.take(3) }, Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text(appText(R.string.rq_searchscreen_verifier_recherches_enregistrees)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                // LD-41: the sites on I2P, and the router that reaches them
                OutlinedTextField(
                    i2pProxy, { i2pProxy = it.trim().take(MAX_PROXY_TEXT) }, Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.recherche_i2p_proxy)) }, singleLine = true,
                    isError = i2pProxy.isNotEmpty() && !validProxy(i2pProxy),
                )
                Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.recherche_i2p_proxy_aide), style = MaterialTheme.typography.bodySmall)
                TextAndButtons(Modifier.padding(top = 8.dp), buttons = {
                    TextButton({ importer.launch(arrayOf("*/*")) }) { Text(appText(R.string.rq_searchscreen_importer)) }
                    TextButton({ showFakes = !showFakes; fakes = vm.fakeList() }, enabled = fakes.isNotEmpty()) { Text(if (showFakes) appText(R.string.rq_searchscreen_masquer) else appText(R.string.rq_searchscreen_voir)) }
                }) { Text(appText(R.string.rq_searchscreen_liste_faux_fichier, fakes.size), Modifier.weight(1f)) }
                Text(appText(R.string.rq_searchscreen_importe_fakes_txt), style = MaterialTheme.typography.bodySmall)
                if (showFakes) fakes.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(f.name.ifBlank { f.md4 }, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        IconButton({ vm.removeFake(f.md4); fakes = fakes.filterNot { it.md4 == f.md4 } }) { Icon(Icons.Default.Close, appText(R.string.rq_searchscreen_retirer)) }
                    }
                }
                if (!sourcesFirst) SearchSourcesSection(vm)
            }
        },
        confirmButton = {
            TextButton({
                vm.setBlockedWords(words.split(','))
                hours.toIntOrNull()?.let { vm.setSavedSearchHours(it) }
                if (i2pProxy.isEmpty() || validProxy(i2pProxy)) vm.setI2pHttpProxy(i2pProxy)
                close()
            }) { Text(appText(R.string.rq_searchscreen_enregistrer)) }
        },
        dismissButton = { TextButton(close) { Text(appText(R.string.rq_searchscreen_annuler)) } },
    )
}

@Composable
private fun sourceColor(n: Int) = when {
    n >= 20 -> MaterialTheme.colorScheme.primary
    n >= 3 -> MaterialTheme.colorScheme.onSurface
    else -> MaterialTheme.colorScheme.error
}


/**
 * Every new file seen on the networks the phone is on, as it comes: the DHT crawler's finds,
 * what eMule clients publish at our Kad node, the sites' latest uploads. Filters by origin.
 */
@Composable
private fun LiveFeedDialog(vm: MainViewModel, close: () -> Unit) {
    WhileVisible {
        vm.setFeedOpen(true)
        try { kotlinx.coroutines.awaitCancellation() } finally { vm.setFeedOpen(false) }
    }
    val items by vm.feedItems.collectAsState()
    var hidden by rememberSaveable { mutableStateOf(setOf<String>()) }
    var chosen by remember { mutableStateOf<MergedHit?>(null) }
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    WhileVisible { while (true) { delay(1_000); clock = System.currentTimeMillis() } }
    // PF-C16: the counts of up to 20 000 files, worked out off the main thread at each new second of the feed
    val counts = rememberOffMain(items) { liveCounts(items) }
    // One site only (the sites' and private trackers' latest uploads), or every one.
    var site by rememberSaveable { mutableStateOf<String?>(null) }
    var siteMenu by remember { mutableStateOf(false) }
    val siteCounts = rememberOffMain(items) { liveSiteCounts(items) }
    // PF-C16: the I2P badge setting read once for the list, not by every row
    val appSettings by vm.settings.collectAsState()
    val i2pBadge = btBadgeShown(appSettings)
    // RS-32: words and a category, read as the search reads them
    var words by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf(Category.ALL) }
    val filter = remember(words, category) { fr.lillite.partage.core.LiveFeedFilter(words, category) }
    // filtered away from the main thread, a moment after the last key; each name read once
    val names = remember { java.util.concurrent.ConcurrentHashMap<String, List<String>>() }
    val shown by androidx.compose.runtime.produceState(items, items, hidden, site, filter) {
        if (!filter.empty) delay(FILTER_DEBOUNCE_MS)
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            items.filter {
                it.origin.name !in hidden && (site == null || it.hit.origin == site) &&
                    (filter.empty || filter.matches(it.hit, names.getOrPut(it.hit.title) { fr.lillite.partage.core.LiveFeedFilter.wordsOf(it.hit.title) }))
            }
        }
        if (names.size > 2 * fr.lillite.partage.core.LIVE_FEED_MAX) names.clear()
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    androidx.compose.ui.window.Dialog(onDismissRequest = close, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.rq_searchscreen_nouveautes_direct), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(close) { Text(appText(R.string.rq_searchscreen_fermer)) }
                }
                Text(
                    appText(R.string.rq_searchscreen_fichiers_ton_telephone),
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                )
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    fr.lillite.partage.core.FeedOrigin.entries.forEach { o ->
                        FilterChip(o.name !in hidden, { hidden = if (o.name in hidden) hidden - o.name else hidden + o.name }, label = { Text("${o.label} (${counts[o] ?: 0})") })
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
                    TextButton({ hidden = emptySet(); site = null }) { Text(appText(R.string.rq_searchscreen_tout)) }
                    TextButton({ hidden = fr.lillite.partage.core.FeedOrigin.entries.map { it.name }.toSet() - fr.lillite.partage.core.FeedOrigin.DHT.name }) { Text(appText(R.string.rq_searchscreen_dht_seule)) }
                    TextButton({ hidden = fr.lillite.partage.core.FeedOrigin.entries.map { it.name }.toSet() - fr.lillite.partage.core.FeedOrigin.KAD.name }) { Text(appText(R.string.rq_searchscreen_kad_seul)) }
                    Box {
                        TextButton({ siteMenu = true }, enabled = siteCounts.isNotEmpty()) { Text(appText(R.string.rq_searchscreen_site) + (site ?: appText(R.string.rq_searchscreen_tous2)) + " ▾") }
                        androidx.compose.material3.DropdownMenu(siteMenu, { siteMenu = false }) {
                            androidx.compose.material3.DropdownMenuItem({ Text(appText(R.string.rq_searchscreen_tous_sites)) }, { site = null; siteMenu = false })
                            siteCounts.forEach { (name, n) ->
                                androidx.compose.material3.DropdownMenuItem({ Text("$name ($n)") }, { site = name; siteMenu = false })
                            }
                        }
                    }
                }
                OutlinedTextField(
                    words, { words = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    singleLine = true, label = { Text(stringResource(R.string.flux_direct_mots)) },
                    supportingText = { Text(stringResource(R.string.flux_direct_mots_aide)) },
                )
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    categories.forEach { (c, label) -> FilterChip(category == c, { category = c }, label = { Text(label) }) }
                }
                val above by remember(shown) { androidx.compose.runtime.derivedStateOf {
                    // counted in place (PF-C16): no copy of the rows above at each second
                    val end = minOf(shown.size, listState.firstVisibleItemIndex)
                    var n = 0
                    for (i in 0 until end) if (clock - shown[i].at < NEW_MS) n++
                    n
                } }
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(Modifier.fillMaxSize(), state = listState) {
                        if (shown.isEmpty()) item(key = "vide") {
                            Text(
                                appText(R.string.rq_searchscreen_rien_instant_torrents),
                                Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        items(shown, key = { it.origin.name + (it.hit.id?.key ?: it.hit.link) }) { item ->
                            val merged = remember(item) { item.hit.asMerged() }
                            // PF-C16: each row its own timer for its light, as in the search
                            val lit = litSince(item.at)
                            NewGlow(lit) {
                                Column {
                                    HitRow(merged, fresh = lit, i2pBadge = i2pBadge) { chosen = merged }
                                    Text(
                                        appText(R.string.rq_searchscreen_origine_il_y_a, item.origin.label, item.hit.origin, feedAgo(clock - item.at)),
                                        Modifier.padding(start = 16.dp, bottom = 6.dp), style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                    if (above > 0) androidx.compose.material3.Surface(
                        onClick = { scope.launch { listState.animateScrollToItem(0) } },
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shadowElevation = 3.dp,
                    ) {
                        Text(
                            appText(if (above > 1) R.string.rq_searchscreen_nouveaux_plus_haut else R.string.rq_searchscreen_nouveau_plus_haut, above),
                            Modifier.padding(horizontal = 14.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
    chosen?.let { HitDialog(it, vm) { chosen = null } }
}

/** PF-C16: files of the live feed per origin. */
internal fun liveCounts(items: List<fr.lillite.partage.core.FeedItem>): Map<fr.lillite.partage.core.FeedOrigin, Int> =
    items.groupingBy { it.origin }.eachCount()

/** PF-C16: files of the live feed per site (the sites' and private trackers' latest uploads), by name. */
internal fun liveSiteCounts(items: List<fr.lillite.partage.core.FeedItem>): List<Pair<String, Int>> =
    items.filter { it.origin == fr.lillite.partage.core.FeedOrigin.SITES || it.origin == fr.lillite.partage.core.FeedOrigin.ACCOUNTS }
        .groupingBy { it.hit.origin }.eachCount().toList().sortedBy { it.first.lowercase() }

/**
 * PF-C16: [compute] worked out once on the main thread when the window opens (nothing empty shows
 * first), then off it at each change of [key]; the last value stays on screen meanwhile.
 */
@Composable
private fun <T> rememberOffMain(key: Any?, compute: () -> T): T {
    val first = remember { compute() }
    val value by androidx.compose.runtime.produceState(first, key) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { compute() }
    }
    return value
}

private fun feedAgo(ms: Long): String = when {
    ms < 60_000 -> "${(ms / 1000).coerceAtLeast(0)} s"
    ms < 3_600_000 -> appText(R.string.rq_searchscreen_min, ms / 60_000)
    else -> "${ms / 3_600_000} h"
}

/** One past search: where it was made, a tap runs it again, the cross removes it from the history. */
@Composable
private fun PastSearchRow(p: fr.lillite.partage.core.PastSearch, onPick: () -> Unit, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onPick).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(p.text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(pastWhere(p), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onRemove) { Icon(Icons.Default.Close, appText(R.string.rq_searchscreen_retirer_historique)) }
    }
}

private fun pastWhere(p: fr.lillite.partage.core.PastSearch): String =
    if (p.kind == fr.lillite.partage.core.SearchKind.WORKS) appText(R.string.rq_searchscreen_uvres)
    else listOfNotNull(
        when { p.emule && p.bittorrent -> appText(R.string.rq_searchscreen_tout); p.emule -> "eMule"; else -> "BitTorrent" },
        if (p.emule) emuleModes.firstOrNull { it.first == p.mode }?.second else null,
    ).joinToString(" · ")

/** The whole history: search it, run a search again, remove one or all, or stop keeping it. */
@Composable
private fun SearchHistoryDialog(vm: MainViewModel, onPick: (fr.lillite.partage.core.PastSearch) -> Unit, close: () -> Unit) {
    val history by vm.searchHistory.collectAsState()
    val settings by vm.settings.collectAsState()
    var filter by rememberSaveable { mutableStateOf("") }
    var clearing by remember { mutableStateOf(false) }
    val shown = remember(history, filter) {
        val n = fr.lillite.partage.core.normalize(filter.trim())
        history.filter { n.isEmpty() || fr.lillite.partage.core.normalize(it.text).contains(n) }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = close, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TextAndButtons(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp), buttons = {
                    TextButton({ clearing = true }, enabled = history.isNotEmpty()) { Text(appText(R.string.rq_searchscreen_tout_effacer)) }
                    TextButton(close) { Text(appText(R.string.rq_searchscreen_fermer)) }
                }) { Text(appText(R.string.rq_searchscreen_historique_recherches2, history.size), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium) }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.rq_searchscreen_enregistrer_historique), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    androidx.compose.material3.Switch(settings.searchHistoryOff, { vm.setSearchHistoryOff(it) })
                }
                Text(
                    appText(R.string.rq_searchscreen_fichiers_emule_kad) +
                        if (settings.searchHistoryOff) appText(R.string.rq_searchscreen_nouvelles_recherches_sont) else "",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), singleLine = true, label = { Text(appText(R.string.rq_searchscreen_chercher_historique)) })
                LazyColumn(Modifier.fillMaxSize()) {
                    if (shown.isEmpty()) item(key = "vide") {
                        Text(if (history.isEmpty()) appText(R.string.rq_searchscreen_aucune_recherche_gardee) else appText(R.string.rq_searchscreen_rien_correspond), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    itemsByKey(shown, key = { it.key }) { p ->
                        PastSearchRow(p, onPick = { onPick(p) }, onRemove = { vm.removePastSearch(p) })
                        HorizontalDivider()
                    }
                }
            }
        }
    }
    if (clearing) androidx.compose.material3.AlertDialog(
        onDismissRequest = { clearing = false },
        title = { Text(appText(R.string.rq_searchscreen_effacer_tout_historique)) },
        text = { Text(appText(R.string.rq_searchscreen_recherches_gardees_sont, history.size)) },
        confirmButton = { TextButton({ vm.clearSearchHistory(); clearing = false }) { Text(appText(R.string.rq_searchscreen_effacer)) } },
        dismissButton = { TextButton({ clearing = false }) { Text(appText(R.string.rq_searchscreen_annuler)) } },
    )
}

/**
 * LD-41: said up front when search sites on I2P are ticked but no I2P router can reach them,
 * instead of each of them failing in silence.
 */
@Composable
private fun I2pSearchNotice(vm: MainViewModel, on: Boolean, keys: List<Any?>) {
    if (!on) return
    // Read again every 5 s: the router may start (or stop) while the screen is open.
    val state by androidx.compose.runtime.produceState<fr.lillite.partage.Engines.I2pSearchState?>(null, keys) {
        while (true) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { vm.i2pSearchState() }.getOrNull() }
            kotlinx.coroutines.delay(I2P_NOTICE_MS)
        }
    }
    val (reachable, count, progress) = state ?: return
    if (count == 0 || (reachable && progress == null)) return
    androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("i2p-recherche-etat"), shape = MaterialTheme.shapes.small) {
        Text(
            // a router that runs but is not ready yet: where it stands, so that slow sites are not taken for dead ones
            if (reachable && progress != null) androidx.compose.ui.res.pluralStringResource(fr.lillite.partage.R.plurals.recherche_i2p_routeur_pas_pret, count, count, progress)
            else androidx.compose.ui.res.pluralStringResource(fr.lillite.partage.R.plurals.recherche_i2p_sans_routeur, count, count),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

private const val MAX_PROXY_TEXT = 260

/** LD-41: how often the I2P notice of the search reads the router's state again. */
private const val I2P_NOTICE_MS = 5_000L

/** LD-41: « hôte:port » the I2P router's proxy can be (the « http://hôte:port » form of the guides too). */
internal fun validProxy(text: String): Boolean = fr.lillite.partage.search.I2pSites.parseProxy(text) != null
