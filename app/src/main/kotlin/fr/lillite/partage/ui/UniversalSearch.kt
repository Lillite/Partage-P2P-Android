package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.Tabs
import fr.lillite.partage.bittorrent.BtSettingsCatalog
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.normalize

/** One line found by the universal search: its kind, what it says, and where a tap leads. */
private data class Found(val kind: String, val title: String, val detail: String, val go: () -> Unit)

/** A setting of the generated index (assets/reglages.tsv): page, section, title, summary. */
private data class IndexedSetting(val page: String, val section: String, val title: String, val summary: String)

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

/**
 * One field that finds anything (CF-58): a setting, a transfer, a friend, a shared file, a
 * conversation or a message, and a word of the glossary. Each result opens its place.
 */
@Composable
fun UniversalSearch(vm: MainViewModel, openTab: (String) -> Unit, close: () -> Unit) {
    val ctx = LocalContext.current
    var q by rememberSaveable { mutableStateOf("") }
    var term by remember { mutableStateOf<Glossary.Term?>(null) }
    val transfers by vm.transfers.collectAsState()
    val friends by vm.friends.collectAsState()
    val chats by vm.conversations.collectAsState()
    val shared by vm.sharedFiles.collectAsState()
    val lockedNow by fr.lillite.partage.security.LockState.locked.collectAsState()
    val settingsNow by vm.settings.collectAsState()
    val index = remember {
        runCatching {
            ctx.assets.open("reglages.tsv").bufferedReader().readLines().mapNotNull { l ->
                val c = l.split('\t'); if (c.size >= 3) IndexedSetting(c[0], c[1], c[2], c.getOrElse(3) { "" }) else null
            }
        }.getOrDefault(emptyList())
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    fun done(action: () -> Unit) { close(); action() }
    val s = normalize(q.trim())
    val results: List<Found> = if (s.length < 2) emptyList() else buildList {
        fun has(t: String) = normalize(t).contains(s)
        val registry = fr.lillite.partage.nav.PageRegistry
        // the same route found twice (by its title and by its words or its line of the index) is shown once;
        // the old routes of one page (journal, crashes, bug…) open different parts of it and all stay
        val shownPages = HashSet<String>()
        fun addPage(title: String, detail: String, route: String) {
            if (shownPages.add(route)) add(Found("Réglages", title, detail, { done { vm.openSettings(route) } }))
        }
        PAGES.filter { has(it.first) }.forEach { (t, p) -> addPage(t, "Page de réglages", p) }
        // OA-30: every page of the register, by its title or its words, opened where it lives
        registry.searchable().filter { registry.matches(it, s, ::normalize) }
            .forEach { pg ->
                // a page of a network says which one (« Connexion » alone could be BitTorrent's or eMule's)
                val network = pg.target.host.takeIf { it != fr.lillite.partage.nav.PageRegistry.Host.SETTINGS }?.let { " · " + it.label }.orEmpty()
                addPage(pg.title, "Page de réglages$network", pg.id)
            }
        // AF-1: « police », « taille », « compact »… lead to the Apparence page
        if (fr.lillite.partage.Display.matches(q)) {
            addPage("Apparence et affichage", "Taille du texte, échelle, mode compact, thème, couleur d'accent", "display")
        }
        // JD-3: « logs », « crash », « diagnostic », « bug », « santé »… lead to the single page
        if (diagnosticMatches(q)) addPage(DIAGNOSTIC_TITLE, diagnosticSummary(0), "diagnostic")
        index.filter { has(it.title) || has(it.summary) || has(it.section) }.take(40).forEach { i ->
            val where = (PAGES.firstOrNull { it.second == i.page }?.first ?: "Réglages") + if (i.section.isNotBlank()) " › " + i.section else ""
            // OA-90: a line of the settings list opens its own page, not the page that lists it
            // (only the lines of the main list, page « app »: a setting of another page may share a page's name)
            val own = PAGES.firstOrNull { it.first == i.title }?.second
                ?: registry.searchable().firstOrNull { it.title == i.title }?.id.takeIf { i.page == "app" }
            val page = own ?: i.page
            if (own != null) addPage(i.title, where + if (i.summary.isNotBlank()) " · " + i.summary else "", page)
            else add(Found("Réglages", i.title, where + if (i.summary.isNotBlank()) " · " + i.summary else "", { done { vm.openSettings(page) } }))
        }
        BtSettingsCatalog.search(q).take(30).forEach { item ->
            // OA-19: a BitTorrent setting is found in BitTorrent › Réglages, its search filled in
            add(Found("Réglages", item.label, "BitTorrent › Réglages › " + item.section.title, { done { vm.openNetworkPage(Tabs.TORRENTS, "Réglages", null, item.label) } }))
        }
        transfers.filter { has(it.name) }.take(30).forEach { t ->
            add(Found("Transferts", t.name, "${t.network.label} · ${(t.progress * 100).toInt()} % · ${Format.size(t.totalBytes)}", {
                done { openTab(if (t.network == NetworkId.BITTORRENT) Tabs.TORRENTS else Tabs.EMULE) }
            }))
        }
        friends.filter { has(it.name) || has(it.alias) || has(it.group) }.take(20).forEach { f ->
            val conv = chats.firstOrNull { it.key == f.key || (it.host == f.host && it.port == f.port) }
            add(Found("Amis", f.shown, if (f.group.isNotBlank()) f.group else "${f.host}:${f.port}", {
                done { if (conv != null) vm.openChat(conv.key) else openTab(Tabs.EMULE) }
            }))
        }
        // CF-78: while the messages are locked, their texts stay out of the search
        val messagesLocked = lockedNow &&
            fr.lillite.partage.core.security.AppLock.covers(fr.lillite.partage.core.security.LockMode.of(settingsNow.appLock), messagesScreen = true)
        chats.filter { has(it.name) }.take(20).forEach { c ->
            add(Found("Conversations", c.name, if (messagesLocked) "Messages verrouillés" else c.messages.lastOrNull()?.text.orEmpty(), { done { vm.openChat(c.key) } }))
        }
        if (!messagesLocked) runCatching { vm.searchMessages(q.trim()) }.getOrDefault(emptyList()).take(30).forEach { (c, m) ->
            add(Found("Messages", c.name, m.text, { done { vm.openChat(c.key) } }))
        }
        shared.filter { has(it.known.name) }.take(30).forEach { f ->
            add(Found("Fichiers partagés", f.known.name, Format.size(f.known.size), { done { openTab(Tabs.EMULE) } }))
        }
        Glossary.search(q).take(10).forEach { t -> add(Found("Glossaire", t.word, t.text, { term = t })) }
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") }
                    OutlinedTextField(
                        q, { q = it }, Modifier.weight(1f).padding(end = 8.dp).focusRequester(focus), singleLine = true,
                        placeholder = { Text("Réglage, transfert, ami, fichier, message…") },
                    )
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    if (s.length >= 2 && results.isEmpty()) item { Text("Rien trouvé.", Modifier.padding(16.dp)) }
                    if (s.length < 2) item {
                        Text(
                            "Tape au moins deux lettres. La recherche couvre les réglages, les transferts eMule et BitTorrent, les amis, " +
                                "les conversations et leurs messages, les fichiers partagés et le glossaire.",
                            Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    items(results.size) { i ->
                        val r = results[i]
                        if (i == 0 || results[i - 1].kind != r.kind) {
                            Text(r.kind, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                        }
                        Column(Modifier.fillMaxWidth().clickable(onClick = r.go).padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Text(r.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (r.detail.isNotBlank()) Text(r.detail, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
    term?.let { TermsDialog(listOf(it)) { term = null } }
}
