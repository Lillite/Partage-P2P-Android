package fr.lillite.partage.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText

/**
 * OA-19, OA-20, OA-61, OA-62: a sub-tab of a network tab (Réglages or Outils) that opens the
 * settings pages in place, one over the other, with « Retour ». [tab] and [sub] name the sub-tab:
 * a page asked by `MainViewModel.openSettings` or `openNetworkPage` for it opens here. A page
 * opened from another tab goes back to that tab when it is closed (OA-90).
 */
@Composable
internal fun NetworkPageHost(vm: MainViewModel, tab: String, sub: String, root: @Composable (query: String, open: (String) -> Unit) -> Unit) {
    // the pages open here, the last one shown; kept as one string (saveable as is)
    var stackText by rememberSaveable(tab, sub) { mutableStateOf("") }
    var query by rememberSaveable(tab, sub) { mutableStateOf("") }
    var origin by rememberSaveable(tab, sub) { mutableStateOf<String?>(null) }
    val stack = stackText.split('\n').filter { it.isNotEmpty() }
    fun open(p: String) { stackText = (stack + p).joinToString("\n") }
    fun back() {
        stackText = stack.dropLast(1).joinToString("\n")
        // the last page asked from another tab: back there, as the old Réglages page did
        if (stack.size == 1) origin?.let { vm.goBackTo(it) }
        if (stack.size <= 1) origin = null
    }
    val asked by vm.networkPage.collectAsState()
    LaunchedEffect(asked) {
        asked?.takeIf { it.tab == tab && it.sub == sub }?.let { r ->
            if (r.from == null && stack.isNotEmpty()) {
                // asked from a page of this same sub-tab (CX-43 « Tous les réglages »…): one more page, the way back kept
                r.route?.takeIf { it != stack.last() }?.let { open(it) }
            } else {
                stackText = r.route.orEmpty()
                origin = r.from
            }
            query = r.query
            vm.networkPageShown(r.serial)
        }
    }
    BackHandler(enabled = stack.isNotEmpty()) { back() }
    // OA-90: the sub-tab itself opened from another tab (Tous les réseaux › Réglages…) goes back there too
    BackHandler(enabled = stack.isEmpty() && origin != null) {
        origin?.let { vm.goBackTo(it) }
        origin = null
    }
    val page = stack.lastOrNull()
    Column(Modifier.fillMaxSize()) {
        if (page == null) {
            // OA-36: at the top of a network's Réglages, « Rechercher partout » limited to that network
            NETWORK_SCOPE[tab]?.takeIf { sub == "Réglages" }?.let { network ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { FindInNetwork(vm, network) }
                    // OA-70: the star of the sub-tab itself (bt-reglages, emule)
                    SUB_ROOT_ROUTES[tab]?.let { PinStar(vm, it) }
                }
                // OA-70: the pins of this network at the top of its Réglages
                PinsBlock(vm, network, recents = false)
            }
            // OA-31: the root of eMule's Réglages is its settings page (« emule »), BitTorrent's its catalogue (« bt »)
            androidx.compose.runtime.CompositionLocalProvider(LocalFindPage provides FIND_ROOTS["$tab/$sub"]) {
                root(query) {
                    vm.findReturnUsed()
                    open(it)
                }
            }
        } else {
            LaunchedEffect(page) {
                fr.lillite.partage.core.Journal.action("$sub $tab : $page")
                // OA-71: the page shown is the first of the recent ones
                vm.pageShown(page)
            }
            Row(Modifier.fillMaxWidth().padding(4.dp).testTag("page-$sub-$tab"), verticalAlignment = Alignment.CenterVertically) {
                IconButton({
                    vm.findReturnUsed()
                    back()
                }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_retour)) }
                Text(settingsTitle(page), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                // OA-70: the star pins the page at the top of Réglages, of this network's Réglages and of the search
                PinStar(vm, page)
            }
            val prefs by vm.settings.collectAsState()
            val bt = prefs.bt ?: vm.btSettings()
            KeptPages(page, forget = { true }) { _ ->
                androidx.compose.runtime.CompositionLocalProvider(LocalFindPage provides page) {
                    SettingsPage(vm, bt, page) { next ->
                        vm.findReturnUsed()
                        if (next == null) back() else open(next)
                    }
                }
            }
        }
    }
}

/** OA-70: the route of the Réglages sub-tab of each network, pinned by the star at its top. */
private val SUB_ROOT_ROUTES = mapOf(fr.lillite.partage.Tabs.TORRENTS to "bt-reglages", fr.lillite.partage.Tabs.EMULE to "emule")

/** The first part of the places of a network's lines in « Rechercher partout » (« BitTorrent › Réglages › … »). */
internal val NETWORK_SCOPE = mapOf(fr.lillite.partage.Tabs.TORRENTS to "BitTorrent", fr.lillite.partage.Tabs.EMULE to "eMule")

/** The page of the roots of the network sub-tabs, for the targets of « Rechercher partout » (OA-31). */
private val FIND_ROOTS = mapOf(
    fr.lillite.partage.Tabs.EMULE + "/Réglages" to "emule",
    fr.lillite.partage.Tabs.TORRENTS + "/Réglages" to "bt",
)

/** OA-36: opens « Rechercher partout » on [network]'s lines only (« Chercher dans toute l'appli » widens it). */
@Composable
private fun FindInNetwork(vm: MainViewModel, network: String) {
    androidx.compose.material3.OutlinedButton(
        { vm.openFind(scope = network) },
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("chercher-dans-reseau"),
    ) {
        Icon(Icons.Default.Search, null)
        Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.find_in_network, network), Modifier.padding(start = 8.dp))
    }
}

/** One line of an Outils sub-tab (OA-61): what the tool is, in one sentence. */
@Composable
internal fun ToolLine(title: String, summary: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * OA-62: eMule › Outils, the eMule tools that already exist (none invented here): its health page,
 * its step of the first-start assistant, and the way to its settings. Both tools left the top of
 * the eMule settings page for this single place; the banner still opens « État d'eMule ».
 */
@Composable
internal fun EmuleToolsTab(vm: MainViewModel) {
    var health by remember { mutableStateOf(false) }
    var wizard by remember { mutableStateOf(false) }
    var index by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 8.dp).testTag("outils-emule")) {
        // EM-15: « État d'eMule » first
        ToolLine(appText(R.string.outils_emule_etat), appText(R.string.outils_emule_etat_resume)) { health = true }
        // EM-23: the eMule step of the first-start assistant, alone
        ToolLine(appText(R.string.outils_emule_assistant), appText(R.string.outils_emule_assistant_resume)) { wizard = true }
        // RS-145, RS-150: the eMule index and what each server brings
        ToolLine(appText(R.string.outils_emule_index), appText(R.string.outils_emule_index_resume)) { index = true }
        ToolLine(fr.lillite.partage.nav.PageRegistry.resolve("emule")!!.title, androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_emule_reglages_resume)) {
            vm.openNetworkPage(fr.lillite.partage.Tabs.EMULE, "Réglages")
        }
    }
    if (health) EmuleHealthScreen(vm) { health = false }
    if (wizard) EmuleOnboardingDialog(vm) { wizard = false }
    if (index) Ed2kIndexScreen(vm) { index = false }
}
