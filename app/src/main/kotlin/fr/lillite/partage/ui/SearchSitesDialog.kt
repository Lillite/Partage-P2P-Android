package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.SourceState
import fr.lillite.partage.i18n.appText

/** One line of the sites window: a site or a source built into the app, ticked or not. */
private data class SiteLine(
    val key: String,
    /** The name its results and its search state carry. */
    val name: String,
    val detail: String,
    val on: Boolean,
    /** A site of the catalog (Prowlarr, Jackett, ours, coded trackers); otherwise a source built into the app. */
    val catalogId: String?,
    val account: Boolean,
    val connected: Boolean,
    val link: String?,
)

private enum class SitesTab(@androidx.annotation.StringRes private val labelRes: Int) {
    PUBLIC(R.string.ui_searchsitesdialog_trackers_publics), PRIVATE(R.string.ui_searchsitesdialog_trackers_prives), OTHER(R.string.ui_searchsitesdialog_autres_sources);

    /** Lot L3: read in the app's language when shown. */
    val label: String get() = appText(labelRes)
}

/** What a source without an answer wants: a tap on its page, a check, a key; else « échec ». */
private fun failedText(st: SourceState.Failed): String = when {
    st.pageOnly -> appText(R.string.recherche_ouvrir_page_site)
    st.verifyUrl != null -> appText(R.string.ui_searchsitesdialog_verifier)
    st.settingsFor != null -> appText(R.string.ui_searchsitesdialog_cle_entrer)
    else -> appText(R.string.ui_searchsitesdialog_echec)
}

/** What the search's state of a source says, in a few words; null while nothing is known. */
private fun stateText(st: SourceState?): String? = when (st) {
    null -> null
    SourceState.Running -> appText(R.string.ui_searchsitesdialog_recherche)
    is SourceState.Fetching -> if (st.titles > 1) appText(R.string.ui_searchsitesdialog_resultats_titre, st.hits, st.title, st.titles) else appText(R.string.ui_searchsitesdialog_resultats_suite, st.hits)
    is SourceState.Done -> appText(R.string.ui_searchsitesdialog_resultats, st.hits) + when { st.more -> appText(R.string.ui_searchsitesdialog_plus); st.note != null -> " (${st.note})"; else -> "" }
    is SourceState.Failed -> failedText(st)
    SourceState.TimedOut -> appText(R.string.ui_searchsitesdialog_delai_depasse)
}

/**
 * The button in place of the row of chips: how many sites are ticked and how the search went.
 * It opens the window where every site is ticked or unticked.
 */
@Composable
fun SearchSitesButton(vm: MainViewModel, sources: Map<String, SourceState>?, open: Boolean, setOpen: (Boolean) -> Unit, onExtensions: (() -> Unit)? = null) {
    val settings by vm.settings.collectAsState()
    val catalogState by vm.siteCatalog.state.collectAsState()
    // PF-C15: never a file read from the screen; our own sites come in once read off the main thread
    val warmed by vm.siteCatalog.warmed.collectAsState()
    val ticked = remember(settings.disabledSources, catalogState, warmed) {
        val ids = vm.siteCatalog.sites(readMissing = false).map { it.id }.toSet()
        vm.engines.publicSources().count { it.name !in settings.disabledSources } + vm.siteCatalog.enabledIds(catalogState).count { it in ids }
    }
    val failed = sources?.values?.count { (it is SourceState.Failed && !it.pageOnly) || it == SourceState.TimedOut } ?: 0
    val toCheck = sources?.values?.count { it is SourceState.Failed && !it.pageOnly && (it.verifyUrl != null || it.settingsFor != null) } ?: 0
    val running = sources?.values?.count { it == SourceState.Running || it is SourceState.Fetching } ?: 0
    OutlinedButton({ setOpen(true) }, Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        Text(
            listOfNotNull(
                appText(R.string.ui_searchsitesdialog_sites_coches, ticked),
                if (running > 0) appText(R.string.ui_originsscreen_cours, running) else null,
                if (toCheck > 0) appText(R.string.ui_searchsitesdialog_verifier2, toCheck) else null,
                if (failed - toCheck > 0) appText(R.string.ui_searchsitesdialog_echec2, failed - toCheck) else null,
            ).joinToString(" · ") + " ›",
            style = MaterialTheme.typography.labelLarge,
        )
    }
    if (open) SearchSitesDialog(vm, sources.orEmpty(), onExtensions) { setOpen(false) }
}

/**
 * Every site and source of the file search, in one window: public trackers on one side, private ones
 * (an account on the site) on the other, each ticked or unticked, all at once if wanted. The choice is
 * kept. During a search each line also says how it went, and a tap does what the chips did: the
 * site's check page, its key, or why it failed.
 */
@Composable
fun SearchSitesDialog(vm: MainViewModel, sources: Map<String, SourceState>, onExtensions: (() -> Unit)? = null, close: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val catalog = vm.siteCatalog
    val catalogState by catalog.state.collectAsState()
    val accesses by vm.siteAccesses.collectAsState()
    val secrets by catalog.secrets.collectAsState()
    var tab by rememberSaveable { mutableStateOf(SitesTab.PUBLIC) }
    var filter by rememberSaveable { mutableStateOf("") }
    var onlyTicked by rememberSaveable { mutableStateOf(false) }
    var why by remember { mutableStateOf<Pair<String, String>?>(null) }

    val warmed by catalog.warmed.collectAsState()
    val lines = remember(settings.disabledSources, catalogState, accesses, secrets, warmed) {
        val enabled = catalog.enabledIds(catalogState)
        val builtIn = vm.engines.publicSources().map { src ->
            SiteLine("app:" + src.name, src.name, appText(R.string.ui_searchsitesdialog_integree_appli), src.name !in settings.disabledSources, null, false, false, null)
        }
        val sites = catalog.sites(readMissing = false).map { s ->
            SiteLine(s.id, s.name, listOf(s.description, s.language).filter { it.isNotBlank() }.joinToString(" · "), s.id in enabled, s.id,
                s.needsAccount, s.needsAccount && vm.siteConnected(s), s.links.firstOrNull())
        }
        (builtIn + sites)
    }
    val known = remember(lines) { lines.map { it.name }.toSet() }
    val others = remember(sources, known) { sources.filterKeys { it !in known }.toList() }
    val inTab = lines.filter { if (tab == SitesTab.PRIVATE) it.account else !it.account }
    val shown = remember(inTab, filter, onlyTicked) {
        inTab.filter { l ->
            (!onlyTicked || l.on) && (filter.isBlank() || l.name.contains(filter, true) || l.detail.contains(filter, true))
        }
    }

    fun setAll(list: List<SiteLine>, on: Boolean) {
        val ids = list.mapNotNull { it.catalogId }
        if (ids.isNotEmpty()) vm.setSitesEnabled(ids, on)
        val names = list.filter { it.catalogId == null }.map { it.name }
        if (names.isNotEmpty()) vm.setPublicSourcesEnabled(names, on)
    }
    fun setOne(l: SiteLine, on: Boolean) = if (l.catalogId != null) vm.setSiteEnabled(l.catalogId, on) else vm.setPublicSourcesEnabled(listOf(l.name), on)
    fun act(name: String, st: SourceState?) {
        if (st !is SourceState.Failed) return
        val url = st.verifyUrl
        val site = st.settingsFor
        when {
            url != null -> vm.openVerification(url)
            site != null -> vm.openSiteSettings(site)
            else -> why = name to st.message
        }
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.ui_searchsitesdialog_sites_recherche), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(close) { Text(appText(R.string.ui_searchextras_fermer)) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SitesTab.entries.forEach { t ->
                        val n = when (t) {
                            SitesTab.PUBLIC -> lines.filter { !it.account }.let { l -> "${l.count { it.on }}/${l.size}" }
                            SitesTab.PRIVATE -> lines.filter { it.account }.let { l -> "${l.count { it.on }}/${l.size}" }
                            SitesTab.OTHER -> others.size.toString()
                        }
                        FilterChip(tab == t, { tab = t }, label = { Text("${t.label} ($n)") })
                    }
                }
                // OA-23: Recherche › Sites › Extensions qBittorrent, the single place of the Python search extensions
                if (onExtensions != null && tab != SitesTab.OTHER) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.qbt_titre), style = MaterialTheme.typography.bodyMedium)
                            Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.qbt_resume), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onExtensions, Modifier.testTag("sites-extensions-qbt")) { Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_gerer)) }
                    }
                }
                if (tab != SitesTab.OTHER) {
                    OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), singleLine = true, label = { Text(appText(R.string.ui_searchsitesdialog_filtrer_nom_langue)) })
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        // On the lines shown: « Tout cocher » with a filter ticks only what the filter keeps.
                        TextButton({ setAll(shown, true) }, enabled = shown.any { !it.on }) {
                            Text(if (filter.isBlank() && !onlyTicked) appText(R.string.ui_searchsitesdialog_tout_cocher) else appText(R.string.ui_searchsitesdialog_cocher_ceux, shown.size))
                        }
                        TextButton({ setAll(shown, false) }, enabled = shown.any { it.on }) { Text(if (filter.isBlank() && !onlyTicked) appText(R.string.ui_searchsitesdialog_tout_decocher) else appText(R.string.ui_searchsitesdialog_decocher_ceux)) }
                        FilterChip(onlyTicked, { onlyTicked = !onlyTicked }, label = { Text(appText(R.string.ui_searchsitesdialog_coches_seulement)) })
                    }
                    if (tab == SitesTab.PRIVATE) Text(
                        appText(R.string.ui_searchsitesdialog_tracker_prive_coche),
                        Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                    )
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    if (tab == SitesTab.OTHER) {
                        item(key = "aide") {
                            Text(
                                appText(R.string.ui_searchsitesdialog_emule_serveurs_kad),
                                Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        items(others, key = { "o:" + it.first }) { (name, st) ->
                            Column(Modifier.fillMaxWidth().clickable { act(name, st) }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                Text(name, style = MaterialTheme.typography.bodyMedium)
                                stateText(st)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = stateColor(st)) }
                            }
                            HorizontalDivider()
                        }
                    } else {
                        if (shown.isEmpty()) item(key = "vide") { Text(appText(R.string.ui_searchsitesdialog_aucun_site_correspond), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall) }
                        itemsByKey(shown, key = { it.key }) { l ->
                            val st = sources[l.name]
                            Row(
                                Modifier.fillMaxWidth().toggleable(l.on, role = Role.Checkbox, onValueChange = { setOne(l, it) }).padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(l.on, null)
                                Column(Modifier.weight(1f)) {
                                    Text(l.name, style = MaterialTheme.typography.bodyMedium)
                                    val sub = listOfNotNull(
                                        if (l.account) (if (l.connected) appText(R.string.ui_searchsitesdialog_compte_connecte) else appText(R.string.ui_searchsitesdialog_connecte)) else null,
                                        l.detail.takeIf { it.isNotBlank() },
                                    ).joinToString(" · ")
                                    if (sub.isNotEmpty()) Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (l.on) stateText(st)?.let { t ->
                                        Text(t, Modifier.clickable(enabled = st is SourceState.Failed) { act(l.name, st) }, style = MaterialTheme.typography.labelSmall, color = stateColor(st))
                                    }
                                }
                                if (l.account && l.catalogId != null) {
                                    if (!l.connected && l.link != null) TextButton({ vm.openVerification(l.link) }) { Text(appText(R.string.ui_searchsitesdialog_connecter)) }
                                    TextButton({ vm.openSiteSettings(l.catalogId) }) { Text(appText(R.string.ui_searchsitesdialog_reglages)) }
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
    why?.let { (n, m) ->
        AlertDialog(onDismissRequest = { why = null }, title = { Text(n) }, text = { Text(m) }, confirmButton = { TextButton({ why = null }) { Text("OK") } })
    }
}

@Composable
private fun stateColor(st: SourceState?) = when (st) {
    is SourceState.Failed, SourceState.TimedOut -> MaterialTheme.colorScheme.error
    is SourceState.Done -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
