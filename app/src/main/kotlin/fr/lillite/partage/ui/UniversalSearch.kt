package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.Tabs
import fr.lillite.partage.core.find.FindEntry
import fr.lillite.partage.core.find.FindGroup
import fr.lillite.partage.core.find.FindKind
import fr.lillite.partage.find.AppFind
import fr.lillite.partage.find.FindModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** Main settings pages, by their title in the list. */
internal val PAGES = listOf(
    "Sources de la recherche" to "search-sources", "Tous les réseaux" to "allnetworks", "eMule" to "emule", "Application, batterie et stockage" to "app",
    "Apparence et affichage" to "display",
    "Créer un torrent" to "create", "Filtre IP et pairs bannis" to "ipfilter", "Vitesse réduite et planificateur" to "schedule",
    "Trackers publics" to SettingsPages.PUBLIC_TRACKERS, "Trackers privés" to SettingsPages.PRIVATE_TRACKERS,
    "Statistiques" to "stats", "Index des torrents" to INDEX_PAGE, "Flux RSS et téléchargement automatique" to "rss", "Rapports de plantage" to "crashes",
    "Journal et diagnostic" to "journal", "Éditeur brut libtorrent" to "raw", "Sauvegarde" to "backup", "Aide et glossaire" to "help",
    // JD-3: the single page by its name and by the names of the four pages it gathers
    DIAGNOSTIC_TITLE to "diagnostic", "Santé de l'appli" to "health", "Signaler un bug" to "bug",
    "Origines, projets et licences" to "origins",
)

/** OA-33: the label of each group, as a title over its lines and as a quick filter. */
private val GROUP_LABELS = mapOf(
    FindGroup.PAGES to R.string.find_group_pages, FindGroup.SETTINGS to R.string.find_group_settings,
    FindGroup.TRANSFERS to R.string.find_group_transfers, FindGroup.FILES to R.string.find_group_files,
    FindGroup.MESSAGES to R.string.find_group_messages, FindGroup.FLUX to R.string.find_group_flux, FindGroup.HELP to R.string.find_group_help,
)

/** One line shown: what was found, its value or state now (OA-31), if any. */
private data class Shown(val entry: FindEntry, val now: String?)

/** Lines found by a search, beside the index (asked each time): the messages (unless locked) and the items of the Flux. */
private const val ASKED_MAX = 20

/**
 * One field that finds anything in the app (CF-58, OA-30 to OA-35): every page, every setting of
 * the app, of BitTorrent and of eMule with its value, every line of « Tous les réseaux » with its
 * state, the transfers and the history, Mes fichiers and the shared files, the friends,
 * conversations and messages, the Flux and its rules, the saved searches, the wish list, the
 * glossary and the Nouveautés. Accents, plurals, a letter wrong and synonyms are forgiven; the
 * lines are grouped, pages and settings first, with quick filters and the recent searches.
 * Everything stays on the phone.
 */
@Composable
fun UniversalSearch(
    vm: MainViewModel, openTab: (String) -> Unit, initial: String = "", scope: String? = null, initialFilters: List<String> = emptyList(),
    close: () -> Unit,
) {
    val model: FindModel = androidx.lifecycle.viewmodel.compose.viewModel()
    LaunchedEffect(Unit) { model.start(vm) }
    val index by model.index.collectAsState()
    val ready by model.ready.collectAsState()
    var q by rememberSaveable { mutableStateOf(initial) }
    // OA-36: opened from a network's Réglages, only that network's lines, until « Chercher dans toute l'appli »
    var limited by rememberSaveable { mutableStateOf(scope) }
    var filters by rememberSaveable { mutableStateOf(initialFilters) }
    var term by remember { mutableStateOf<Glossary.Term?>(null) }
    val lockedNow by fr.lillite.partage.security.LockState.locked.collectAsState()
    val settings by vm.settings.collectAsState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // CF-78, OA-34: while the messages are locked, their texts stay out of the search
    val messagesLocked = lockedNow &&
        fr.lillite.partage.core.security.AppLock.covers(fr.lillite.partage.core.security.LockMode.of(settings.appLock), messagesScreen = true)
    val groups = filters.mapNotNull { f -> FindGroup.entries.firstOrNull { it.name == f } }.toSet()
    val typed = q.trim()

    // OA-35: searched off the main thread, at each letter typed, the last search only
    val net by model.net.collectAsState()
    val recent by vm.findRecent.collectAsState()
    val pins by vm.pins.collectAsState()
    val enough = enough(typed)
    // « Rien trouvé » only once everything was searched: « Recherche… » until then
    var searching by remember { mutableStateOf(false) }
    // the lines found; their values (a setting, the state of a network) are added apart, so a setting saved or the
    // state of the networks read meanwhile shows at once without searching again (it restarted before each answer)
    var found by remember { mutableStateOf(emptyList<FindEntry>()) }
    // OA-36: limited to a network and nothing there, the lines of the rest of the app are offered below
    var foundElsewhere by remember { mutableStateOf(emptyList<FindEntry>()) }
    LaunchedEffect(typed, groups, index, messagesLocked, limited) {
        if (!enough) {
            found = emptyList()
            foundElsewhere = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        // a short pause: a letter typed meanwhile starts again without searching for nothing
        delay(SEARCH_PAUSE_MS)
        fun inScope(list: List<FindEntry>) = list.filter { limited == null || it.path.firstOrNull() == limited }
        // first the index and the pages of whole subjects, at once (pages and settings never wait for the Flux)
        val quick = withContext(Dispatchers.Default) { quickFind(index, typed, groups, if (limited == null) PER_GROUP else PER_GROUP_LIMITED) }
        found = inScope(quick)
        // then the messages and the items of the Flux (the Flux may hold years of items): a longer pause, so fast
        // typing reads them for the last letter only, and one reading at a time (a reading started cannot be stopped)
        delay(SLOW_PAUSE_MS)
        val slow = withContext(Dispatchers.IO) { SLOW_GATE.withLock { askedSlow(vm, typed, groups, messagesLocked) } }
        val all = merged(quick, slow)
        found = inScope(all)
        foundElsewhere = if (limited != null && found.isEmpty()) merged(quickFind(index, typed, groups, PER_GROUP), slow) else emptyList()
        searching = false
    }
    val shownNow by produceState(emptyList<Shown>(), found, settings, net, messagesLocked) {
        value = withContext(Dispatchers.Default) { withValues(vm, found, settings, net, messagesLocked) }
    }
    val elsewhereNow by produceState(emptyList<Shown>(), foundElsewhere, settings, net, messagesLocked) {
        value = withContext(Dispatchers.Default) { withValues(vm, foundElsewhere, settings, net, messagesLocked) }
    }

    // just locked: the lines already there lose their messages at once, before the new search ends
    fun withoutMessages(lines: List<Shown>) =
        lines.filterNot { it.entry.id.startsWith("msg:") }.map { if (it.entry.id.startsWith("conv:")) it.copy(now = null) else it }
    val shown = if (messagesLocked) withoutMessages(shownNow) else shownNow
    val elsewhere = if (messagesLocked) withoutMessages(elsewhereNow) else elsewhereNow

    fun go(e: FindEntry) {
        vm.addFindRecent(typed)
        if (e.id.startsWith("glo:")) {
            term = Glossary.terms.firstOrNull { "glo:" + it.word == e.id }
            return
        }
        close()
        // OA-31: « Retour » on the page opened comes back here, with the same input
        vm.findOpened(typed, limited, filters)
        // OA-71: a setting opened from here is a recent line (a page is one when it is shown)
        if (e.kind == FindKind.SETTING) vm.addRecentPage(e)
        openFound(vm, e, openTab)
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.find_back)) }
                    OutlinedTextField(
                        q, { q = it }, Modifier.weight(1f).padding(end = 8.dp).focusRequester(focus).testTag("partout-champ"), singleLine = true,
                        placeholder = { Text(stringResource(R.string.find_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = { if (q.isNotEmpty()) IconButton({ q = "" }) { Icon(Icons.Default.Close, stringResource(R.string.find_erase)) } },
                    )
                }
                limited?.let { network ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.find_scope_only, network), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton({ limited = null }, Modifier.testTag("partout-toute-appli")) { Text(stringResource(R.string.find_everywhere)) }
                    }
                }
                // OA-33: quick filters, by group
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FindGroup.entries.forEach { g ->
                        FilterChip(g in groups, { filters = if (g in groups) filters - g.name else filters + g.name }, label = { Text(stringResource(GROUP_LABELS.getValue(g))) },
                            modifier = Modifier.testTag("partout-filtre-" + g.name.lowercase()),
                        )
                    }
                }
                LazyColumn(Modifier.fillMaxSize().testTag("partout-resultats")) {
                    if (!enough) {
                        item { Text(stringResource(R.string.find_intro), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall) }
                        // OA-70, OA-71: the pinned lines and those opened last, at the top of the search
                        item { PinsBlock(vm, limited, recents = limited == null, open = ::go) }
                        item { RecentSearches(vm, recent, settings.findRecentOff) { q = it } }
                    } else if (found.isEmpty()) {
                        val said = when {
                            !ready -> R.string.find_reading
                            searching -> R.string.find_searching
                            limited != null && elsewhere.isNotEmpty() -> R.string.find_nothing_here
                            else -> R.string.find_nothing
                        }
                        item { Text(stringResource(said, limited.orEmpty()), Modifier.padding(16.dp).testTag("partout-etat")) }
                    }
                    // OA-36: nothing in this network, the same search in the rest of the app
                    val outside = enough && found.isEmpty() && limited != null
                    val lines = if (!enough) emptyList() else if (outside) elsewhere else shown
                    if (outside && lines.isNotEmpty()) {
                        item {
                            Text(
                                stringResource(R.string.find_elsewhere), Modifier.padding(start = 16.dp, top = 8.dp).testTag("partout-ailleurs"),
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                    }
                    items(lines.size) { i ->
                        val r = lines[i]
                        val g = r.entry.kind.group
                        if (i == 0 || lines[i - 1].entry.kind.group != g) {
                            Text(stringResource(GROUP_LABELS.getValue(g)), Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                        }
                        // OA-70: a long press pins a page or a setting (and unpins it); its star says it is pinned
                        val pinnable = r.entry.kind in fr.lillite.partage.core.find.FindPins.PINNABLE
                        val pinned = pinnable && pins.any { it.id == r.entry.id }
                        val pinLabel = stringResource(if (pinned) R.string.oa_desepingler_ligne else R.string.oa_epingler_ligne)
                        Column(
                            Modifier.fillMaxWidth()
                                .combinedClickable(onLongClick = if (pinnable) ({ vm.togglePin(r.entry) }) else null, onLongClickLabel = pinLabel.takeIf { pinnable }) { go(r.entry) }
                                .padding(horizontal = 16.dp, vertical = 8.dp).testTag(if (outside) "partout-ailleurs-ligne" else "partout-ligne"),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(r.entry.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (pinned) Icon(Icons.Default.Star, stringResource(R.string.oa_epingle_marque), Modifier.padding(start = 4.dp).testTag("partout-epinglee"))
                            }
                            // OA-31: its full place, and its value or state now
                            if (r.entry.path.isNotEmpty()) Text(r.entry.path.joinToString(" › "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            r.now?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            if (r.entry.detail.isNotBlank()) Text(r.entry.detail, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
    term?.let { TermsDialog(listOf(it)) { term = null } }
}

/** OA-33: the recent searches (a tap searches again), erased in one tap, or not kept at all. */
@Composable
private fun RecentSearches(vm: MainViewModel, recent: List<String>, off: Boolean, pick: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().testTag("partout-recentes")) {
        if (recent.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.find_recent), Modifier.weight(1f), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                TextButton(vm::clearFindRecent) { Text(stringResource(R.string.find_recent_clear)) }
            }
            recent.forEach { r -> Text(r, Modifier.fillMaxWidth().clickable { pick(r) }.padding(horizontal = 16.dp, vertical = 10.dp)) }
        }
        Row(Modifier.fillMaxWidth().switchRow(!off) { vm.setFindRecentOff(!it) }.padding(horizontal = 16.dp, vertical = 4.dp).testTag("partout-garder-recentes"), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.find_recent_keep), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            Switch(!off, null, RowControl)
        }
    }
}

/** The lines of the index for [typed], with the pages that answer whole subjects (Apparence, Journal…): no file read, at once. */
private fun quickFind(index: fr.lillite.partage.core.find.FindIndex, typed: String, groups: Set<FindGroup>, perGroup: Int): List<FindEntry> {
    // more lines per group: those of one network are kept when the search is limited to it (OA-36)
    val found = index.search(typed, groups, perGroup = perGroup).map { it.entry }
    return merged(found, subjectPages(typed, groups))
}

/** The lines of the index and those asked, the pages first, each line once, in the order of the groups. */
private fun merged(found: List<FindEntry>, extra: List<FindEntry>): List<FindEntry> =
    (extra.filter { it.kind == FindKind.PAGE } + found + extra.filter { it.kind != FindKind.PAGE }).distinctBy { it.id }
        .sortedBy { it.kind.group.ordinal }

/** Each line with its value or state now. */
private suspend fun withValues(
    vm: MainViewModel, all: List<FindEntry>, settings: fr.lillite.partage.UserSettings, net: fr.lillite.partage.networks.NetContext?, messagesLocked: Boolean,
): List<Shown> {
    yield()
    // read only: the search never writes a setting (settings.bt is null until BitTorrent's are saved once)
    val bt = settings.bt
    val emule = lazy { fr.lillite.partage.EmuleSettingsCatalog.values(settings.emule) }
    // the full state once read (never the quick guess, which leaves VPN, I2P, IRC and the web interface unknown)
    val nets = lazy { net?.let { runCatching { fr.lillite.partage.networks.NetworkStates.all(settings, it) }.getOrNull() }.orEmpty() }
    val transfers = lazy { vm.transfers.value.associateBy { it.id } }
    return all.map { en ->
        val now = when {
            en.id.startsWith("bt:") && bt != null -> AppFind.btValue(en.id.removePrefix("bt:"), bt)
            en.id.startsWith("set:emule:") -> AppFind.emuleValue(fr.lillite.partage.find.frenchTitleOf(en), emule.value)
            en.id.startsWith("net:") -> nets.value[en.id.removePrefix("net:")]?.text
            en.id.startsWith("tr:") -> transfers.value[en.id.substringAfter(':').substringAfter(':')]?.let { "${(it.progress * 100).toInt()} %" }
            en.id.startsWith("conv:") && messagesLocked -> null
            en.id.startsWith("conv:") -> vm.conversations.value.firstOrNull { "conv:" + it.key == en.id }?.messages?.lastOrNull()?.text
            else -> null
        }
        Shown(en, now)
    }
}

private fun wanted(groups: Set<FindGroup>, k: FindKind) = groups.isEmpty() || k.group in groups

/** AF-1: « police », « taille », « compact »… lead to the Apparence page; JD-3: « logs », « crash »… to the single page. */
private fun subjectPages(typed: String, groups: Set<FindGroup>): List<FindEntry> = buildList {
    if (fr.lillite.partage.Display.matches(typed)) add(FindEntry("route:display", FindKind.PAGE, "Apparence et affichage", AppFind.placeOf("display"), "Taille du texte, échelle, mode compact, thème, couleur d'accent"))
    if (diagnosticMatches(typed)) add(FindEntry("route:diagnostic", FindKind.PAGE, DIAGNOSTIC_TITLE, AppFind.placeOf("diagnostic"), diagnosticSummary(0)))
}.filter { wanted(groups, it.kind) }

/** What is asked at each search rather than kept in the index: messages (OA-34: not when locked), Flux items. */
private fun askedSlow(vm: MainViewModel, typed: String, groups: Set<FindGroup>, messagesLocked: Boolean): List<FindEntry> = buildList {
    if (wanted(groups, FindKind.MESSAGE) && !messagesLocked) {
        runCatching { vm.searchMessages(typed) }.getOrDefault(emptyList()).take(ASKED_MAX).forEach { (c, m) ->
            add(FindEntry("msg:" + c.key + ":" + m.hashCode(), FindKind.MESSAGE, c.name, listOf("eMule", "Messagerie"), m.text))
        }
    }
    if (wanted(groups, FindKind.FEED_ITEM)) {
        runCatching { vm.engines.flux.store.query(fr.lillite.partage.core.feed.FeedFilter(text = typed), limit = ASKED_MAX) }.getOrDefault(emptyList()).forEach { f ->
            add(FindEntry("feed:" + f.key, FindKind.FEED_ITEM, f.title, listOf("Flux"), fr.lillite.partage.core.Format.size(f.size.coerceAtLeast(0))))
        }
    }
}

/** At least two letters or digits once folded (the same rule for the intro and the search). */
private fun enough(typed: String) = fr.lillite.partage.core.find.FindText.tokens(typed).joinToString("").length >= 2

/** OA-35: the pause before searching, so fast typing searches only once. */
private const val SEARCH_PAUSE_MS = 60L

/** The longer pause before reading the messages and the Flux, which a new letter cannot stop once started. */
private const val SLOW_PAUSE_MS = 250L

/** One reading of the messages and the Flux at a time. */
private val SLOW_GATE = Mutex()

/** Lines kept per group of results; more when limited to a network, whose lines are then kept. */
private const val PER_GROUP = 40
private const val PER_GROUP_LIMITED = 200

/** The bottom-bar page of a line that opens a tab. */
private fun tabOf(kind: String, rest: String): String? = when (kind) {
    "tr" -> if (rest.startsWith("BITTORRENT")) Tabs.TORRENTS else Tabs.EMULE
    "hist" -> Tabs.TORRENTS
    "file" -> Tabs.FILES
    "shared" -> Tabs.EMULE
    "feed" -> Tabs.FEED
    "saved" -> Tabs.SEARCH
    else -> null
}

/** The page of Réglages of a line that opens one. */
private val SETTINGS_OF = mapOf("net" to "allnetworks", "rule" to "rss", "wish" to "wishes", "news" to "news")

/** Where a line leads (its single place, OA-31); the pins and recent lines (OA-70, OA-71) open the same way. */
internal fun openFound(vm: MainViewModel, e: FindEntry, openTab: (String) -> Unit) {
    val kind = e.id.substringBefore(':')
    val rest = e.id.substringAfter(':')
    val tab = tabOf(kind, rest)
    val page = SETTINGS_OF[kind]
    when {
        tab != null -> openTab(tab)

        page != null -> vm.openSettings(page)

        // OA-19: a BitTorrent setting is found in BitTorrent › Réglages, its search filled in
        kind == "bt" -> {
            FindMark.ask(e.title, "bt")
            vm.openNetworkPage(Tabs.TORRENTS, "Réglages", null, e.title)
        }

        // OA-31: the page scrolls to the line and highlights it
        kind == "set" -> {
            FindMark.ask(e.title, rest.substringBefore(':'))
            vm.openSettings(rest.substringBefore(':'))
        }

        kind == "friend" -> {
            val key = rest.substringBefore('|')
            val address = rest.substringAfter('|')
            val conv = vm.conversations.value.firstOrNull { it.key == key || it.host + ":" + it.port == address }
            if (conv != null) vm.openChat(conv.key) else openTab(Tabs.EMULE)
        }

        kind == "conv" -> vm.openChat(rest)

        kind == "msg" -> vm.openChat(rest.substringBeforeLast(':'))

        // "route" and any other: a page of the register
        else -> vm.openSettings(rest)
    }
}
