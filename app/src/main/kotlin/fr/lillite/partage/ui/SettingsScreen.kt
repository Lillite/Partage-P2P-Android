package fr.lillite.partage.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import fr.lillite.partage.Display
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.TextOut
import fr.lillite.partage.bittorrent.ActiveLimits
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.BtSettingsCatalog
import fr.lillite.partage.bittorrent.RawSettings
import fr.lillite.partage.bittorrent.SettingItem
import fr.lillite.partage.bittorrent.reset
import fr.lillite.partage.i18n.appText
import kotlinx.serialization.json.Json

private val json = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

/** Settings: profile, search, one screen per section, raw libtorrent editor, export and import. */
@Composable
fun SettingsScreen(vm: MainViewModel, modifier: Modifier) {
    // OA-93: the pages open, one over the other; « Retour » shows the one under, or the place it was opened from
    val pages = rememberOpenPages(vm, fr.lillite.partage.Tabs.SETTINGS)
    val page = pages.stack.shown.ifEmpty { null }
    var query by rememberSaveable { mutableStateOf("") }
    val prefs by vm.settings.collectAsState()
    val bt = prefs.bt ?: vm.btSettings()
    val trail by vm.nav.trail.collectAsState()
    val arrow = rememberBackPress()
    fun go(p: String?) {
        if (p == null) pages.back() else pages.open(p)
    }
    BackHandler(enabled = pages.stack.canBack(trail)) { pages.back() }
    androidx.compose.runtime.LaunchedEffect(page) {
        page?.let {
            fr.lillite.partage.core.Journal.action("réglages : $it")
            // OA-71: the page shown is the first of the recent ones
            vm.pageShown(it)
        }
    }
    val asked by vm.settingsPage.collectAsState()
    androidx.compose.runtime.LaunchedEffect(asked) {
        asked?.let { a ->
            pages.asked(a.page, a.from, a.keep)
            if (a.page.isEmpty() && a.query != null) query = a.query
            vm.settingsPageShown()
        }
    }

    Column(modifier.fillMaxSize()) {
        if (page != null) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(arrow) { Icon(Icons.AutoMirrored.Filled.ArrowBack, appText(R.string.zf_reg_retour)) }
                // LD-39: the new pages take their title from the strings (French and English)
                Text(settingsTitle(page!!), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                // OA-70: the star pins the page at the top of Réglages and of the search
                PinStar(vm, page!!)
            }
        }
        // the settings list and the pages under come back where they were left; a page opens at its top
        KeptStack(pages.stack) { _ ->
        // OA-31: the lines of this page only take a target of « Rechercher partout » for it; a page
        // opened by the user (not by a result) forgets the way back to the search
        androidx.compose.runtime.CompositionLocalProvider(LocalFindPage provides (page ?: "")) {
        when (val p = page) {
            // OA-19, OA-20: a page of a network found from here opens in its tab (one place)
            null -> Home(vm, bt, query, { query = it }) { r ->
                vm.findReturnUsed()
                if (fr.lillite.partage.nav.PageRegistry.networkPlace(r) != null) vm.openSettings(r) else go(r)
            }
            else -> SettingsPage(vm, bt, p) { vm.findReturnUsed(); go(it) }
        }
        }
        }
    }
}

/**
 * Every settings page by its route (OA-19, OA-20): shown in Réglages, and in the Réglages and
 * Outils sub-tabs of the network tabs (NetworkPageHost). [go] opens another page (null: back to the list).
 */
@Composable
internal fun SettingsPage(vm: MainViewModel, bt: BtSettings, p: String, go: (String?) -> Unit) {
    when (p) {
        // OA-23: « Réseaux et sources » is spread over its single places; its old route opens Tous les réseaux
        "allnetworks", "networks" -> AllNetworksScreen(vm)
        // OA-23: the search sources; openSettings opens them in Recherche › Réglages de la recherche, this is only the fallback of the router
        "search-sources" -> SearchSourcesPage(vm)
        // OA-63: the ports of every network, on « Tous les réseaux » (CX-55)
        "ports-tous-les-reseaux" -> AllNetworksScreen(vm, portsFirst = true)
        "bt-connexion-avancee" -> AdvancedConnectionScreen(vm, AdvancedNetwork.BITTORRENT)
        "emule-connexion-avancee" -> AdvancedConnectionScreen(vm, AdvancedNetwork.EMULE)
        "emule" -> EmuleSettingsScreen(vm)
        "emule-outils" -> EmuleToolsTab(vm)
        "app" -> AppSettings(vm) { go("display") }
        // OA-50: the Centre de santé; a page of a network opens in its tab
        "sante" -> HealthCenterScreen(vm) { r -> if (fr.lillite.partage.nav.PageRegistry.networkPlace(r) != null) vm.openSettings(r) else go(r) }
        "display" -> AppearanceScreen(vm)
        "create" -> CreateTorrentScreen(vm)
        "ipfilter" -> IpFilterScreen(vm)
        SettingsPages.PUBLIC_TRACKERS -> PublicTrackersScreen(vm)
        "schedule" -> SchedulerScreen(vm)
        "stats" -> StatsScreen(vm)
        "index" -> IndexScreen(vm)
        "where" -> WhereScreen(vm)
        "rss" -> RssScreen(vm)
        // JD-2: the four old pages are parts of one page, opened where the old one was
        "diagnostic", "crashes", "journal", "health", "bug" -> DiagnosticHubScreen(vm, p)
        // Private trackers: the sites list, those with an account first; closing it goes back.
        // own key: « trackers » is the public trackers page, which used to win both entries
        SettingsPages.PRIVATE_TRACKERS -> SitesDialog(vm, accountsFirst = true) { go(null) }
        "keepalive" -> KeepAliveScreen(vm)

        // OPT-19, OPT-20: the storage and the connection, measured on demand
        "mesures" -> SpeedMeasureScreen(vm)

        "update" -> UpdateScreen(vm)
        "news" -> NewsHistoryScreen(vm.newsFresh)
        "wishes" -> WishlistScreen(vm)
        "protection" -> ProtectionScreen(vm)
        "changes" -> ChangedSettingsScreen(vm)
        "fullbackup" -> FullBackupScreen(vm)
        "passage" -> HandoverScreen(vm)
        "netprofiles" -> NetworkProfilesScreen(vm)
        "rules" -> AutoRulesScreen(vm)
        "traffic" -> TrafficScreen(vm)

        "wifi-et-mobile" -> WifiAndMobileScreen(vm)

        "commands" -> ExternalCommandScreen(vm)
        "remote" -> RemoteDevicesScreen(vm)

        "webui" -> WebUiScreen(vm)

        "player-settings" -> fr.lillite.partage.player.PlayerSettingsScreen(vm)

        "remote-notify" -> RemoteNotifyScreen(vm)

        "files" -> FilesSettingsScreen(vm)
        "library" -> LibraryScreen(vm)
        "transfers" -> AllTransfersScreen(vm)
        "trash" -> TrashScreen(vm)
        "space" -> SpaceScreen(vm)
        "fingerprint" -> FingerprintScreen(vm)
        "raw" -> RawEditor(vm, bt)
        "organize" -> OrganizeScreen(vm, bt)
        BtAutomationPages.AUTOMATION -> BtAutomationScreen(vm, bt)
        BtAutomationPages.RATES -> BtRatesScreen(vm, bt)
        BtAutomationPages.SECURITY -> BtSecurityScreen(vm, bt)
        "backup" -> Backup(vm, bt)
        "help" -> GlossaryScreen()
        "plan" -> AppPlanScreen(vm)
        "origins" -> OriginsScreen()
        "seedbox" -> SeedboxSettings(androidx.lifecycle.viewmodel.compose.viewModel())

        "bt-mutable" -> MutableTorrentsScreen(vm)

        "bt-crossseed" -> CrossSeedScreen(vm)

        "bt-avis" -> ReviewsScreen(vm)

        "bt-annuaire-torrents" -> TorrentDirectoryScreen(vm)

        "bt-chat" -> BtChatRoomsScreen(vm)

        "bt-irc" -> IrcAnnouncesScreen(vm)

        "remotes" -> RemoteClientsScreen(androidx.lifecycle.viewmodel.compose.viewModel()) { go("seedbox") }
        "bt-import" -> BtImportScreen(vm)
        "bt-edit" -> BtEditScreen(vm)
        SettingsPages.QBT_PLUGINS -> QbtPluginsScreen(androidx.lifecycle.viewmodel.compose.viewModel(), androidx.lifecycle.viewmodel.compose.viewModel())
        // OA-19: the BitTorrent settings as a whole (the sub-tab opens them itself)
        "bt-reglages" -> BtSettingsHome(vm, bt) { go(it) }
        else -> SettingItem.Section.entries.firstOrNull { it.name == p }?.let { s ->
            // CX-43: the « Connexion avancée » page opens from the top of the Connexion section
            ItemList(vm, bt, BtSettingsCatalog.items.filter { it.section == s }, if (s == SettingItem.Section.CONNECTION) "bt-connexion-avancee" else null) { go(it) }
        }
    }
}

/** Keys of the settings pages that other screens open by name; each key leads to one page only. */
internal object SettingsPages {
    /** Kept as it was: a page opened by its old key still finds the public trackers. */
    const val PUBLIC_TRACKERS = "trackers"
    const val PRIVATE_TRACKERS = "privatetrackers"

    /** LD-39: the qBittorrent search plugins. */
    const val QBT_PLUGINS = "qbt-plugins"
}

/** The title shown above a settings page (LD-39: the newer pages take theirs from the strings). */
@Composable
internal fun settingsTitle(p: String): String =
    when (p) {
        SettingsPages.QBT_PLUGINS -> androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.qbt_titre)
        REMOTES_PAGE -> androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.distants_titre)
        else -> shownPageTitle(p)
    }

/** The pages of the Centre de santé, « Diagnostic » part. */
private val HEALTH_TITLES = mapOf("keepalive" to "Garder l'appli active", "mesures" to "Mesurer la vitesse")

internal fun pageTitle(p: String) = when (p) {
    "bt-reglages" -> "Réglages BitTorrent"
    "emule-outils" -> "Outils eMule"
    "allnetworks", "networks" -> "Tous les réseaux"
    "search-sources" -> "Sources de la recherche"
    "ports-tous-les-reseaux" -> "État des ports de chaque réseau"
    "bt-connexion-avancee" -> "Connexion avancée BitTorrent"
    "emule-connexion-avancee" -> "Connexion avancée eMule"
    "diagnostic", "journal", "health", "bug", "crashes" -> DIAGNOSTIC_TITLE
    SettingsPages.PRIVATE_TRACKERS -> "Trackers privés"
    in HEALTH_TITLES -> HEALTH_TITLES.getValue(p)
    "sante" -> "Centre de santé"
    "update" -> "Mises à jour"
    "news" -> "Nouveautés"
    "wishes" -> "Liste de souhaits et séries"
    "protection" -> "Protection"
    "changes" -> "Ce que j'ai changé"
    "fullbackup" -> "Sauvegarde complète"
    "passage" -> "Nouveau téléphone et synchronisation"
    "netprofiles" -> "Profils et règles réseau"
    "rules" -> "Règles automatiques"
    "traffic" -> "Trafic des deux réseaux"
    "wifi-et-mobile" -> "Wi-Fi et données mobiles ensemble"
    "commands" -> "Commande externe"
    "remote" -> "Piloter un autre Partage P2P"
    "webui" -> "Interface web"
    "player-settings" -> "Lecteur"
    REMOTE_NOTIFY_PAGE -> "Notifications à distance"
    "files" -> "Fichiers terminés"
    "library" -> "Mes fichiers"
    "transfers" -> "Tous les transferts"
    "trash" -> "Corbeille"
    "space" -> "Place occupée"
    "fingerprint" -> "Empreintes d'un fichier"
    "app" -> "Application, batterie et stockage"
    "display" -> "Apparence et affichage"
    "create" -> "Créer un torrent"
    "ipfilter" -> "Filtre IP et pairs bannis"
    SettingsPages.PUBLIC_TRACKERS -> "Trackers publics"
    "emule" -> "eMule"
    "schedule" -> "Vitesse réduite et planificateur"
    "stats" -> "Statistiques"
    "index" -> "Index des torrents"
    "where" -> "Où je cherche"
    "rss" -> "Flux RSS et téléchargement automatique"
    "raw" -> "Éditeur brut libtorrent"
    "organize" -> "Organisation des téléchargements"
    in BtAutomationPages.titles -> BtAutomationPages.titles.getValue(p)
    "backup" -> "Sauvegarde des réglages"
    "help" -> "Aide et glossaire"
    "plan" -> "Plan de l'appli"
    "origins" -> "Origines, projets et licences"
    "seedbox" -> "Seedbox"
    in BT_TOOL_TITLES, in BT_CHAT_TITLES -> BT_TOOL_TITLES[p] ?: BT_CHAT_TITLES.getValue(p)
    REMOTES_PAGE -> "Clients distants"
    BT_IMPORT_PAGE -> "Importer et exporter la liste"
    BT_EDIT_PAGE -> "Modifier un .torrent"
    SettingsPages.QBT_PLUGINS -> "Extensions de recherche qBittorrent"
    else -> SettingItem.Section.entries.firstOrNull { it.name == p }?.title ?: ""
}

/**
 * Lot L3: the titles of [pageTitle] in the app's language. [pageTitle] stays French: the page register, the plan
 * and the search compare it; the screens show [shownPageTitle].
 */
private val PAGE_TITLE_RES: Map<String, Int> = mapOf(
    "bt-reglages" to R.string.zf_reg_reglages_bittorrent,
    "diagnostic" to R.string.zf_reg_titre_diagnostic,
    BtAutomationPages.AUTOMATION to R.string.zf_reg_titre_bt_automatisation,
    BtAutomationPages.RATES to R.string.zf_reg_titre_bt_debits,
    BtAutomationPages.SECURITY to R.string.zf_reg_titre_bt_securite,
    "emule-outils" to R.string.zf_reg_outils_emule,
    "allnetworks" to R.string.zf_reg_tous_reseaux,
    "networks" to R.string.zf_reg_tous_reseaux,
    "search-sources" to R.string.zf_reg_sources_recherche,
    "ports-tous-les-reseaux" to R.string.zf_reg_etat_ports_chaque,
    "bt-connexion-avancee" to R.string.zf_reg_connexion_avancee_bittorrent,
    "emule-connexion-avancee" to R.string.zf_reg_connexion_avancee_emule,
    SettingsPages.PRIVATE_TRACKERS to R.string.zf_reg_trackers_prives,
    "keepalive" to R.string.zf_reg_garder_appli_active,
    "mesures" to R.string.mesure_titre,
    "sante" to R.string.zf_reg_centre_sante,
    "update" to R.string.zf_reg_mises_jour,
    "news" to R.string.zf_reg_nouveautes,
    "wishes" to R.string.zf_reg_liste_souhaits_series,
    "protection" to R.string.zf_reg_protection,
    "changes" to R.string.zf_reg_change,
    "fullbackup" to R.string.zf_reg_sauvegarde_complete,
    "passage" to R.string.zf_reg_nouveau_telephone_synchronisation,
    "netprofiles" to R.string.zf_reg_profils_regles_reseau,
    "rules" to R.string.zf_reg_regles_automatiques,
    "traffic" to R.string.zf_reg_trafic_deux_reseaux,
    "wifi-et-mobile" to R.string.mm_titre,
    "commands" to R.string.zf_reg_commande_externe,
    "remote" to R.string.zf_reg_piloter_autre_partage,
    "webui" to R.string.zf_reg_interface_web,
    "player-settings" to R.string.zf_reg_lecteur,
    REMOTE_NOTIFY_PAGE to R.string.zf_reg_notifications_distance,
    "files" to R.string.zf_reg_fichiers_termines,
    "library" to R.string.zf_reg_mes_fichiers,
    "transfers" to R.string.zf_reg_tous_transferts,
    "trash" to R.string.zf_reg_corbeille,
    "space" to R.string.zf_reg_place_occupee,
    "fingerprint" to R.string.zf_reg_empreintes_fichier,
    "app" to R.string.zf_reg_application_batterie_stockage,
    "display" to R.string.zf_reg_apparence_affichage,
    "create" to R.string.zf_reg_creer_torrent,
    "ipfilter" to R.string.zf_reg_filtre_pairs_bannis,
    SettingsPages.PUBLIC_TRACKERS to R.string.zf_reg_trackers_publics,
    "schedule" to R.string.zf_reg_vitesse_reduite_planificateur,
    "stats" to R.string.zf_reg_statistiques,
    "index" to R.string.zf_reg_index_torrents,
    "where" to R.string.zf_reg_cherche,
    "rss" to R.string.zf_reg_flux_rss_telechargement,
    "raw" to R.string.zf_reg_editeur_brut_libtorrent,
    "organize" to R.string.zf_reg_organisation_telechargements,
    "backup" to R.string.zf_reg_sauvegarde_reglages,
    "help" to R.string.zf_reg_aide_glossaire,
    "plan" to R.string.zf_reg_plan_appli,
    "origins" to R.string.zf_reg_origines_projets_licences,
    "seedbox" to R.string.zf_reg_seedbox,
    REMOTES_PAGE to R.string.zf_reg_clients_distants,
    BT_IMPORT_PAGE to R.string.zf_reg_importer_exporter_liste,
    BT_EDIT_PAGE to R.string.zf_reg_modifier_torrent,
    SettingsPages.QBT_PLUGINS to R.string.zf_reg_extensions_recherche_qbittorrent,
    "bt-mutable" to R.string.zf_reg_torrents_mutables,
    "bt-crossseed" to R.string.zf_reg_cross_seed,
    "bt-avis" to R.string.zf_reg_notes_avis,
    "bt-annuaire-torrents" to R.string.zf_reg_annuaire_torrents,
    "bt-chat" to R.string.zf_reg_salons_discussion_biglybt,
    "bt-irc" to R.string.zf_reg_annonces_irc,
)

/** The title of page [p] as the screens show it, in the app's language (French for a page with no translation). */
internal fun shownPageTitle(p: String): String = PAGE_TITLE_RES[p]?.let { appText(it) } ?: pageTitle(p)

/** Titles of the BitTorrent tool pages (lot 5), kept apart so [pageTitle] stays short. */
internal val BT_TOOL_TITLES = mapOf(
    "bt-mutable" to "Torrents mutables",
    "bt-crossseed" to "Cross-seed",
    "bt-avis" to "Notes et avis",
    "bt-annuaire-torrents" to "Annuaire des torrents",
)

/** Titles of the BitTorrent chat and announce pages (lot 5c), kept apart so [pageTitle] stays short. */
internal val BT_CHAT_TITLES = mapOf(
    "bt-chat" to "Salons de discussion BiglyBT",
    "bt-irc" to "Annonces IRC",
)

private val ALL_NETWORKS_TITLE: String get() = appText(R.string.zf_reg_tous_reseaux)
private val ALL_NETWORKS_SUMMARY: String get() = appText(R.string.zf_reg_chaque_reseau_sous)

@Composable
private fun Home(vm: MainViewModel, bt: BtSettings, query: String, onQuery: (String) -> Unit, open: (String) -> Unit) {
    val pageIndex = rememberPageIndex()
    val pagesFound = remember(pageIndex, query) { pageIndex?.let { fr.lillite.partage.find.PageFind.search(it, query) }.orEmpty() }
    LazyColumn(Modifier.fillMaxSize().testTag("accueil-reglages")) {
        // OA-36: « Rechercher partout » at the top of the Réglages, with what is typed below
        item {
            androidx.compose.material3.OutlinedButton(
                { vm.openFind(query) },
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp).testTag("reglages-partout"),
            ) {
                Icon(Icons.Default.Search, null)
                Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.find_shortcut_long), Modifier.padding(start = 8.dp))
            }
        }
        // OA-70, OA-71: the pinned pages and settings, then those opened last
        if (query.isBlank()) item(key = "epingles") { PinsBlock(vm, null, recents = true) }
        // a key: the field keeps its focus when the pins above it leave at the first letter typed
        item(key = "champ") {
            OutlinedTextField(
                query, onQuery, Modifier.fillMaxWidth().padding(12.dp), singleLine = true,
                placeholder = { Text(appText(R.string.zf_reg_rechercher_reglage)) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton({ onQuery("") }) { Icon(Icons.Default.Close, appText(R.string.zf_reg_effacer)) } },
            )
        }
        if (query.isNotBlank()) {
            val found = BtSettingsCatalog.search(query)
            // AF-1: « police », « taille », « compact »… find the Apparence page
            val display = Display.matches(query)
            if (display) item { Entry(appText(R.string.zf_reg_apparence_affichage), appText(R.string.zf_reg_taille_texte_echelle)) { open("display") } }
            // LD-35: the three BitTorrent automation pages are found by their words too
            val autoPages = BtAutomationPages.matches(query)
            items(autoPages, key = { "p:$it" }) { Entry(shownPageTitle(it), appText(R.string.zf_reg_page_outils_bittorrent)) { open(it) } }
            // JD-3: journal, logs, plantage, bug, santé… find the single page
            val diagnostic = diagnosticMatches(query)
            if (diagnostic) item { Entry(shownPageTitle("diagnostic"), diagnosticSummary(0)) { open("diagnostic") } }
            // RX-1: « i2p », « dht », « réseaux »… find the page of every network
            val networks = fr.lillite.partage.networks.NetworkCatalog.pageMatches(query)
            if (networks) item { Entry(ALL_NETWORKS_TITLE, ALL_NETWORKS_SUMMARY) { open("allnetworks") } }
            // SI-64: « discord », « communauté »… find the Community link
            val communaute = Communaute.correspond(query)
            if (communaute) item { CommunauteEntry() }
            // every other page of the app by its words too, at its single place (« journal », « plantage », « corbeille »…)
            val shortcutPages = setOfNotNull("display".takeIf { display }, "diagnostic".takeIf { diagnostic }, "allnetworks".takeIf { networks }) + autoPages
            val otherPages = pagesFound.filter { it !in shortcutPages }
            items(otherPages, key = { "g:$it" }) { id -> Entry(shownPageTitle(id), fr.lillite.partage.find.AppFind.placeOf(id).joinToString(" › ")) { openPageAtItsPlace(vm, id, open) } }
            val shortcut = display || diagnostic || networks || communaute || autoPages.isNotEmpty() || otherPages.isNotEmpty()
            if (found.isEmpty() && !shortcut) item { Text(appText(R.string.zf_reg_aucun_reglage_trouve), Modifier.padding(16.dp)) }
            items(found, key = { "s:" + it.key }) { ItemRow(vm, bt, it, showSection = true) }
            return@LazyColumn
        }
        // OA-50: the Centre de santé, at the top of Réglages, its single place
        item {
            val health by vm.health.collectAsState()
            Entry(shownPageTitle("sante"), health?.summary ?: appText(R.string.zf_reg_etat_chaque_reseau)) { open("sante") }
        }
        item { Entry(ALL_NETWORKS_TITLE, ALL_NETWORKS_SUMMARY) { open("allnetworks") } }
        // OA-23, lot 3: the private trackers (Recherche › Sites › Comptes) and the qBittorrent extensions
        // (Recherche › Sites › Extensions qBittorrent), the RSS feeds (Flux), the
        // wish list (Recherche), the statistics (BitTorrent) and « Réseaux et sources » (Tous les
        // réseaux, Recherche) are at their single place; their routes and the search still open them
        item {
            Text(appText(R.string.zf_reg_outils), Modifier.padding(start = 16.dp, top = 12.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Entry(appText(R.string.zf_reg_protection), appText(R.string.zf_reg_verrou_empreinte_code)) { open("protection") }
            Entry(appText(R.string.zf_reg_trafic_deux_reseaux), appText(R.string.zf_reg_recu_envoye_jour)) { open("traffic") }
            Entry(appText(R.string.mm_titre), appText(R.string.mm_resume)) { open("wifi-et-mobile") }
            Entry(appText(R.string.zf_reg_change), appText(R.string.zf_reg_reglages_sont_plus)) { open("changes") }
            Entry(appText(R.string.zf_reg_sauvegarde_complete), appText(R.string.zf_reg_tout_fichier_chiffre)) { open("fullbackup") }
            Entry(appText(R.string.zf_reg_nouveau_telephone_synchronisation), appText(R.string.zf_reg_tout_passer_nouveau)) { open("passage") }
            Entry(appText(R.string.zf_reg_profils_regles_reseau), appText(R.string.zf_reg_profil_connu_publics)) { open("netprofiles") }
            Entry(appText(R.string.zf_reg_regles_automatiques), appText(R.string.zf_reg_alors_chargeur_batterie)) { open("rules") }
            Entry(appText(R.string.zf_reg_commande_externe), appText(R.string.zf_reg_tasker_automate_pause)) { open("commands") }
            Entry(appText(R.string.zf_reg_piloter_autre_partage), appText(R.string.zf_reg_tablette_second_telephone)) { open("remote") }
            Entry(stringResource(R.string.webui_titre), stringResource(R.string.webui_resume)) { open("webui") }
            Entry(stringResource(R.string.rn_titre), stringResource(R.string.rn_resume)) { open(REMOTE_NOTIFY_PAGE) }
            HorizontalDivider()
            // OA-26: the files settings, settings of the app; Mes fichiers and Tous les transferts are on the Accueil
            Text(appText(R.string.zf_reg_fichiers), Modifier.padding(start = 16.dp, top = 12.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Entry(appText(R.string.zf_reg_fichiers_termines), appText(R.string.zf_reg_noms_nettoyes_rangement)) { open("files") }
            Entry(appText(R.string.zf_reg_empreintes_fichier), appText(R.string.zf_reg_sha_sha_bittorrent)) { open("fingerprint") }
            Entry(appText(R.string.zf_reg_place_occupee), appText(R.string.zf_reg_prend_place_restes)) { open("space") }
            Entry(appText(R.string.zf_reg_corbeille), appText(R.string.zf_reg_fichiers_supprimes_gardes)) { open("trash") }
            HorizontalDivider()
            Text(appText(R.string.zf_reg_application), Modifier.padding(start = 16.dp, top = 12.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Entry(appText(R.string.zf_reg_apparence_affichage), appText(R.string.zf_reg_taille_texte_echelle2)) { open("display") }
            Entry(appText(R.string.zf_reg_application_batterie_stockage), appText(R.string.zf_reg_theme_pause_batterie)) { open("app") }
            // LG-10: the built-in player, shared by BitTorrent, eMule and « Mes fichiers »
            Entry(stringResource(R.string.lecteur_reglages_titre), stringResource(R.string.lecteur_reglages_resume)) { open("player-settings") }
            // OA-52: the log, the crash reports, the app's health and « Garder l'appli active » are in the Centre de santé
            Entry(appText(R.string.zf_reg_mises_jour), appText(R.string.zf_reg_chercher_nouvelle_version)) { open("update") }
            Entry(appText(R.string.zf_reg_nouveautes), appText(R.string.zf_reg_tout_change_version)) { open("news") }
            Entry(appText(R.string.zf_reg_sauvegarde), appText(R.string.zf_reg_exporter_importer_tous)) { open("backup") }
            Entry(appText(R.string.zf_reg_aide_glossaire), appText(R.string.zf_reg_basse_ratio_dht)) { open("help") }
            Entry(appText(R.string.zf_reg_plan_appli), appText(R.string.zf_reg_toutes_pages_appli)) { open("plan") }
            // OA-76: the guided tour of the reorganisation, again
            Entry(
                androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_visite_revoir),
                androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_visite_revoir_texte),
            ) { vm.tourAgain() }
            Entry(appText(R.string.zf_reg_origines_projets_licences), appText(R.string.zf_reg_vient_chaque_fonction)) { open("origins") }
            // SI-64 : page Communauté du site du projet, dans le navigateur
            CommunauteEntry()
            Entry(appText(R.string.zf_reg_revoir_assistant_demarrage), appText(R.string.zf_reg_reseaux_dossier_autorisations)) { vm.update { it.copy(onboardingDone = false) } }
        }
    }
}

/** The BitTorrent profile (connections, queue, memory at once); the user's other choices are kept. */
@Composable
private fun BtProfileDialog(vm: MainViewModel, bt: BtSettings, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = { close() },
        title = { Text(appText(R.string.zf_reg_profil)) },
        text = {
            Column {
                BtProfile.entries.forEach { p ->
                    Row(
                        Modifier.fillMaxWidth().selectable(p == bt.profile) { vm.updateBt { it.withProfile(p) }; close() }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(p == bt.profile, null)
                        Column {
                            Text(p.label)
                            val d = BtSettings.preset(p)
                            Text(appText(R.string.zf_reg_connexions_telechargements_actifs, d.connectionsLimit, d.activeDownloads, d.maxQueuedDiskMiB), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ close() }) { Text(appText(R.string.zf_reg_fermer)) } },
    )
}

/** OA-19: the summary line of each page of BitTorrent › Réglages that is not a section of the catalogue. */
private val BT_PAGE_SUMMARIES: Map<String, Int> = mapOf(
    "organize" to R.string.zf_reg_dossier_incomplets_dossiers,
    BtAutomationPages.AUTOMATION to R.string.zf_reg_grille_semaine_suppression,
    BtAutomationPages.RATES to R.string.zf_reg_priorites_groupes_latence,
    BtAutomationPages.SECURITY to R.string.zf_reg_sangsues_clients_bannis,
    "ipfilter" to R.string.zf_reg_listes_emule_peerguardian,
    "schedule" to R.string.zf_reg_mode_tortue_main,
    "raw" to R.string.zf_reg_tous_reglages_moteur,
)

/**
 * OA-19, OA-60: BitTorrent › Réglages. The profile first, then every page of the BitTorrent
 * settings by family (Connexion, Débits, Sécurité, Automatisation, Avancé), and a search limited to
 * BitTorrent. The pages are the same as before in Réglages; only their place changed.
 */
@Composable
internal fun BtSettingsHome(vm: MainViewModel, bt: BtSettings, query: String = "", open: (String) -> Unit) {
    var profileDialog by remember { mutableStateOf(false) }
    var typed by rememberSaveable(query) { mutableStateOf(query) }
    val pageIndex = rememberPageIndex()
    val pagesFound = remember(pageIndex, typed) { pageIndex?.let { fr.lillite.partage.find.PageFind.search(it, typed) }.orEmpty() }
    LazyColumn(Modifier.fillMaxSize().testTag("reglages-bittorrent")) {
        item {
            OutlinedTextField(
                typed, { typed = it }, Modifier.fillMaxWidth().padding(12.dp), singleLine = true,
                placeholder = { Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_bt_recherche)) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (typed.isNotEmpty()) IconButton({ typed = "" }) { Icon(Icons.Default.Close, appText(R.string.zf_reg_effacer)) } },
            )
        }
        if (typed.isNotBlank()) {
            val found = BtSettingsCatalog.search(typed)
            // every BitTorrent page by its title and words (filtre, tortue, brut, organisation…), not only the three automation pages
            val q = fr.lillite.partage.core.normalize(typed.trim())
            val btPages = fr.lillite.partage.nav.PageRegistry.families(fr.lillite.partage.nav.PageRegistry.Host.BITTORRENT).flatMap { it.second }
                .filter { fr.lillite.partage.nav.PageRegistry.matches(it, q) { t -> fr.lillite.partage.core.normalize(t) } }.map { it.id }
            val pages = (BtAutomationPages.matches(typed) + btPages).distinct()
            items(pages, key = { "p:$it" }) { Entry(shownPageTitle(it), BT_PAGE_SUMMARIES[it]?.let { appText(it) } ?: appText(R.string.zf_reg_page_reglages_bittorrent)) { open(it) } }
            // the other pages of BitTorrent (its Outils: journal, statistiques, créer un torrent…), opened at their place
            val toolPages = pagesFound
                .filter { it !in pages && fr.lillite.partage.nav.PageRegistry.resolve(it)?.target?.host == fr.lillite.partage.nav.PageRegistry.Host.BITTORRENT }
            items(toolPages, key = { "o:$it" }) { id ->
                // a page of BitTorrent › Réglages opens here, like those above; an Outils page at its place
                val here = fr.lillite.partage.nav.PageRegistry.resolve(id)?.target?.path?.startsWith("Réglages") == true
                Entry(shownPageTitle(id), fr.lillite.partage.find.AppFind.placeOf(id).joinToString(" › ")) { if (here) open(id) else vm.openSettings(id) }
            }
            if (found.isEmpty() && pages.isEmpty() && toolPages.isEmpty()) item { Text(appText(R.string.zf_reg_aucun_reglage_trouve), Modifier.padding(16.dp)) }
            items(found, key = { "s:" + it.key }) { ItemRow(vm, bt, it, showSection = true) }
            return@LazyColumn
        }
        item {
            FamilyTitle(appText(R.string.zf_reg_profil))
            Entry(appText(R.string.zf_reg_profil2, bt.profile.label), appText(R.string.zf_reg_regle_coup_connexions)) { profileDialog = true }
        }
        fr.lillite.partage.nav.PageRegistry.families(fr.lillite.partage.nav.PageRegistry.Host.BITTORRENT).forEach { (family, pages) ->
            item(key = "f:$family") { FamilyTitle(family) }
            items(pages, key = { "r:" + it.id }) { page ->
                val section = SettingItem.Section.entries.firstOrNull { it.name == page.id }
                val summary = section?.summary ?: BT_PAGE_SUMMARIES[page.id]?.let { appText(it) }
                    ?: if (page.id == "bt-connexion-avancee") androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.cx_advanced_entry) else ""
                Entry(section?.title ?: shownPageTitle(page.id), summary) { open(page.id) }
            }
        }
    }
    if (profileDialog) BtProfileDialog(vm, bt) { profileDialog = false }
}

/** The index of the pages (PageFind), made once off the main thread; null while it is made. */
@Composable
private fun rememberPageIndex(): fr.lillite.partage.core.find.FindIndex? {
    val ctx = LocalContext.current.applicationContext
    return androidx.compose.runtime.produceState(fr.lillite.partage.find.PageFind.cached) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            fr.lillite.partage.find.PageFind.index {
                runCatching { ctx.assets.open(fr.lillite.partage.find.FindModel.SYNONYMS).bufferedReader().use { it.readText() } }.getOrDefault("")
            }
        }
    }.value
}

/** A page found from Réglages: a page of Réglages opens here, any other at its single place (OA-2). */
private fun openPageAtItsPlace(vm: MainViewModel, id: String, open: (String) -> Unit) {
    if (fr.lillite.partage.nav.PageRegistry.resolve(id)?.target?.host == fr.lillite.partage.nav.PageRegistry.Host.SETTINGS) open(id) else vm.openSettings(id)
}

@Composable
private fun FamilyTitle(t: String) {
    HorizontalDivider()
    Text(t, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

/** SI-64 : ouvre la page Communauté du site ; sans navigateur, le dit au lieu de ne rien faire. */
@Composable
private fun CommunauteEntry() {
    val liens = LocalUriHandler.current
    val context = LocalContext.current
    // in the app's language (lot L9); Communaute.TITRE and RESUME stay the French texts the tests read
    val echec = appText(R.string.ge_communaute_echec)
    Entry(appText(R.string.ge_communaute_titre), appText(R.string.ge_communaute_resume)) {
        runCatching { liens.openUri(Communaute.adresse()) }
            .onFailure { android.widget.Toast.makeText(context, echec, android.widget.Toast.LENGTH_LONG).show() }
    }
}

@Composable
private fun Entry(title: String, summary: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().findMark(title).clickable(onClick = onClick).rowPadding(16.dp, 12.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        // AF-10: « Masquer les descriptions » ; TalkBack still reads the description
        val shown = Display.summary(LocalDisplay.current, summary)
        if (shown != null) Text(shown, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else if (summary.isNotBlank()) Spacer(Modifier.semantics { contentDescription = summary })
    }
}

@Composable
private fun ItemList(vm: MainViewModel, bt: BtSettings, list: List<SettingItem>, advanced: String? = null, open: (String) -> Unit = {}) {
    // OA-41, OA-42: in « Essentiels » mode the advanced lines of the section are folded under one line
    val all by vm.settings.collectAsState()
    var unfolded by rememberSaveable { mutableStateOf(false) }
    val base = BtSettings.preset(bt.profile)
    val shown = fr.lillite.partage.nav.SettingLevels.section(list, bt, base, all.allSettings, unfolded)
    LazyColumn(Modifier.fillMaxSize().testTag("reglages-section")) {
        if (advanced != null) item(key = "advanced") {
            Entry(shownPageTitle(advanced), androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.cx_advanced_entry)) { open(advanced) }
            HorizontalDivider()
        }
        // once unfolded, folding again is also at the top: a long section need not be scrolled to its end
        if (!all.allSettings && unfolded) item(key = "levels-top") { FoldLine(0, unfolded = true, tag = "niveaux-replier-haut") { unfolded = false } }
        items(shown.items, key = { it.key }) { ItemRow(vm, bt, it, showSection = false) }
        if (!all.allSettings) item(key = "levels") { FoldLine(shown.folded, unfolded) { unfolded = !unfolded } }
    }
}

/** OA-42: « Afficher les N réglages avancés », or « Masquer les réglages avancés » once unfolded. */
@Composable
internal fun FoldLine(folded: Int, unfolded: Boolean, tag: String = "niveaux-deplier", toggle: () -> Unit) {
    if (folded == 0 && !unfolded) return
    TextButton(toggle, Modifier.padding(horizontal = 8.dp).testTag(tag)) {
        Text(
            if (unfolded) stringResource(R.string.oa_niveaux_replier)
            else pluralStringResource(R.plurals.oa_niveaux_deplier, folded, folded),
        )
    }
}

@Composable
private fun ItemRow(vm: MainViewModel, bt: BtSettings, item: SettingItem, showSection: Boolean) {
    var editing by remember { mutableStateOf(false) }
    val base = BtSettings.preset(bt.profile)
    val changed = !item.isDefault(bt, base)
    val levels by vm.settings.collectAsState()
    Row(
        Modifier.fillMaxWidth().findMark(item.label).then(
            if (item is SettingItem.Bool) Modifier.switchRow(item.get(bt)) { v -> vm.updateBt { item.set(it, v) } } else Modifier.clickable { editing = true },
        ).padding(start = 16.dp, end = 4.dp).rowPadding(0.dp, 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(item.label, fontWeight = if (changed) FontWeight.SemiBold else FontWeight.Normal)
            // OA-42: in « Essentiels », an advanced setting changed from the profile's value stays in sight, and says so
            if (!levels.allSettings && !showSection && fr.lillite.partage.nav.SettingLevels.changedAdvanced(item, bt, base)) {
                Text(stringResource(R.string.oa_niveaux_modifie), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
            }
            if (showSection) Text(item.section.title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            Display.summary(LocalDisplay.current, item.help)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (item !is SettingItem.Bool) Text(item.display(bt), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (item.key in ACTIVE_KEYS) ActiveHint(vm, bt, item.key)
        }
        HelpButton(item.label + " " + item.help)
        if (changed) IconButton({ vm.updateBt { item.reset(it, base) } }) { Icon(Icons.Default.Restore, appText(R.string.zf_reg_retablir, item.display(base))) }
        if (item is SettingItem.Bool) Switch(item.get(bt), null, RowControl)
    }
    HorizontalDivider()
    if (editing) EditDialog(vm, bt, item) { editing = false }
}

/** RS-92: the settings that decide how many torrents are active at once. */
private val ACTIVE_KEYS = setOf("queueing", "activeLimit", "activeDownloads", "activeSeeds")

/** RS-92d: this phone's safe value under the active limits, and a warning past it (nothing is refused). */
@Composable
private fun ActiveHint(vm: MainViewModel, bt: BtSettings, key: String) {
    val ram = remember { vm.phoneRam() }
    val fds = remember { ActiveLimits.fdLimit() }
    val safe = ActiveLimits.safe(ram, fds)
    val torrents by vm.bt.transfers.collectAsState()
    val warning = ActiveLimits.check(bt, ram, fds, torrents.size).firstOrNull { it.key == key }
    val small = MaterialTheme.typography.bodySmall
    if (key != "queueing") Text(stringResource(R.string.bt_actifs_valeur_sure, safe, ActiveLimits.CEILING), style = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (warning == null) return
    val cause = stringResource(
        when (warning.bound) {
            ActiveLimits.Bound.MEMORY -> R.string.bt_actifs_limite_memoire
            ActiveLimits.Bound.DESCRIPTORS -> R.string.bt_actifs_limite_descripteurs
            ActiveLimits.Bound.LOOP -> R.string.bt_actifs_limite_lecture
            ActiveLimits.Bound.CEILING -> R.string.bt_actifs_limite_plafond
        },
    )
    val text = if (key == "queueing") pluralStringResource(R.plurals.bt_actifs_sans_file, warning.value, warning.value, warning.safe, cause)
    else stringResource(R.string.bt_actifs_avertissement, warning.safe, cause)
    Text(text, style = small, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun EditDialog(vm: MainViewModel, bt: BtSettings, item: SettingItem, close: () -> Unit) {
    when (item) {
        is SettingItem.Bool -> close()
        is SettingItem.Choice -> AlertDialog(
            onDismissRequest = close,
            title = { Text(item.label) },
            text = {
                Column {
                    item.options.forEachIndexed { i, o ->
                        Row(Modifier.fillMaxWidth().selectable(item.get(bt) == i) { vm.updateBt { item.set(it, i) }; close() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(item.get(bt) == i, null)
                            Text(o)
                        }
                    }
                }
            },
            confirmButton = { TextButton(close) { Text(appText(R.string.zf_reg_fermer)) } },
        )
        is SettingItem.Number -> {
            var text by remember { mutableStateOf((item.get(bt) / item.scale).toString()) }
            val v = text.toLongOrNull()?.let(item::stored)
            val ok = v != null
            AlertDialog(
                onDismissRequest = close,
                title = { Text(item.label) },
                text = {
                    Column {
                        if (item.help.isNotBlank()) Text(item.help, style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(
                            text, { text = it.filter(Char::isDigit).take(9) }, singleLine = true,
                            label = { Text(item.unit.ifBlank { appText(R.string.zf_reg_valeur) }) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            supportingText = { Text(appText(R.string.zf_reg_entre, item.min / item.scale, item.max / item.scale)) },
                            isError = !ok,
                        )
                    }
                },
                confirmButton = { TextButton({ vm.updateBt { item.set(it, v!!) }; close() }, enabled = ok) { Text("OK") } },
                dismissButton = { TextButton(close) { Text(appText(R.string.zf_reg_annuler)) } },
            )
        }
        is SettingItem.Text -> {
            var text by remember { mutableStateOf(item.get(bt)) }
            AlertDialog(
                onDismissRequest = close,
                title = { Text(item.label) },
                text = {
                    Column {
                        if (item.help.isNotBlank()) Text(item.help, style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(text, { text = it }, visualTransformation = if (item.secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
                    }
                },
                confirmButton = { TextButton({ vm.updateBt { item.set(it, text) }; close() }) { Text("OK") } },
                dismissButton = { TextButton(close) { Text(appText(R.string.zf_reg_annuler)) } },
            )
        }
    }
}

@Composable
private fun RawEditor(vm: MainViewModel, bt: BtSettings) {
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<RawSettings.Entry?>(null) }
    val pack = remember(bt) { bt.toSettingsPack() }
    val all = RawSettings.all
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text(
                appText(R.string.zf_reg_chaque_ligne_reglage, bt.rawOverrides.size),
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp), singleLine = true, placeholder = { Text(appText(R.string.zf_reg_filtrer_dht_utp)) })
        }
        items(all.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }, key = { it.name }) { e ->
            val forced = bt.rawOverrides[e.name]
            Row(Modifier.fillMaxWidth().clickable { editing = e }.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(e.name, Modifier.weight(1f), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, fontWeight = if (forced != null) FontWeight.Bold else FontWeight.Normal)
                Text(forced ?: RawSettings.valueOf(pack, e), style = MaterialTheme.typography.bodySmall, color = if (forced != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    editing?.let { e ->
        var text by remember { mutableStateOf(bt.rawOverrides[e.name] ?: RawSettings.valueOf(pack, e)) }
        val valid = RawSettings.apply(fr.lillite.partage.bittorrent.BtSettings().toSettingsPack(), e.name, text)
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(e.name, fontFamily = FontFamily.Monospace) },
            text = {
                val kind = when (e.kind) {
                    RawSettings.Kind.BOOL -> appText(R.string.zf_reg_true_false)
                    RawSettings.Kind.INT -> appText(R.string.zf_reg_nombre_entier)
                    else -> appText(R.string.zf_reg_texte)
                }
                OutlinedTextField(text, { text = it }, label = { Text(kind) }, isError = !valid)
            },
            confirmButton = { TextButton({ vm.updateBt { it.copy(rawOverrides = it.rawOverrides + (e.name to text.trim())) }; editing = null }, enabled = valid) { Text(appText(R.string.zf_reg_forcer)) } },
            dismissButton = {
                Row {
                    if (bt.rawOverrides.containsKey(e.name)) TextButton({ vm.updateBt { it.copy(rawOverrides = it.rawOverrides - e.name) }; editing = null }) { Text(appText(R.string.zf_reg_plus_forcer)) }
                    TextButton({ editing = null }) { Text(appText(R.string.zf_reg_annuler)) }
                }
            },
        )
    }
}

@Composable
private fun Backup(vm: MainViewModel, bt: BtSettings) {
    val ctx = LocalContext.current
    var importing by remember { mutableStateOf(false) }
    var resetting by rememberSaveable { mutableStateOf(false) }
    if (resetting) ResetDialog(bt.profile, { vm.updateBt { it.reset() } }) { resetting = false }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(appText(R.string.zf_reg_reglages_bittorrent_sont), style = MaterialTheme.typography.bodyMedium)
        TextButton({
            val text = json.encodeToString(BtSettings.serializer(), bt.copy(proxyPassword = ""))
            TextOut.share(ctx, appText(R.string.zf_reg_exporter_reglages), text, type = "application/json")
        }) { Text(appText(R.string.zf_reg_exporter)) }
        TextButton({ importing = true }) { Text(appText(R.string.zf_reg_importer)) }
        TextButton({ resetting = true }) { Text(appText(R.string.zf_reg_tout_retablir_valeurs, bt.profile.label)) }
    }
    if (importing) {
        var text by remember { mutableStateOf("") }
        val parsed = runCatching { json.decodeFromString(BtSettings.serializer(), text) }.getOrNull()
        AlertDialog(
            onDismissRequest = { importing = false },
            title = { Text(appText(R.string.zf_reg_importer_reglages)) },
            text = { OutlinedTextField(text, { text = it }, label = { Text(appText(R.string.zf_reg_colle_ici_json)) }, minLines = 6, isError = text.isNotBlank() && parsed == null) },
            confirmButton = { TextButton({ parsed?.let { p -> vm.updateBt { p.copy(proxyPassword = it.proxyPassword) } }; importing = false }, enabled = parsed != null) { Text(appText(R.string.zf_reg_importer2)) } },
            dismissButton = { TextButton({ importing = false }) { Text(appText(R.string.zf_reg_annuler)) } },
        )
    }
}

@Composable
private fun ResetDialog(profile: BtProfile, reset: () -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.zf_reg_retablir_titre)) },
        text = { Text(appText(R.string.zf_reg_retablir_detail, profile.label), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton({ reset(); close() }) { Text(appText(R.string.zf_reg_retablir_oui)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.zf_reg_annuler)) } },
    )
}

@Composable
private fun AppSettings(vm: MainViewModel, openDisplay: () -> Unit = {}) {
    val s by vm.settings.collectAsState()
    val ctx = LocalContext.current
    var themeDialog by remember { mutableStateOf(false) }
    var batteryDialog by remember { mutableStateOf(false) }
    var startDialog by remember { mutableStateOf(false) }
    var orderDialog by remember { mutableStateOf(false) }
    var quietDialog by remember { mutableStateOf(false) }
    var cpuDialog by remember { mutableStateOf(false) }
    val cpuNow by vm.engines.cpu.state.collectAsState()
    if (cpuDialog) CpuLimitDialog(s.cpuLimit, cpuNow, { c -> vm.update { it.copy(cpuLimit = c) } }) { cpuDialog = false }
    if (quietDialog) QuietHoursDialog(s.quietHours, s.quietFrom, s.quietTo, { on, f, t -> vm.update { it.copy(quietHours = on, quietFrom = f, quietTo = t) } }) { quietDialog = false }
    val themes = listOf("system" to appText(R.string.zf_reg_comme_telephone), "light" to appText(R.string.zf_reg_clair), "dark" to appText(R.string.zf_reg_sombre))
    val levels = listOf(0, 10, 15, 20, 30, 50)
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Entry(appText(R.string.zf_reg_theme, themes.first { it.first == s.theme }.second), appText(R.string.zf_reg_clair_sombre_telephone)) { themeDialog = true }
            Toggle(appText(R.string.zf_reg_couleurs_fond_ecran), appText(R.string.zf_reg_material_you_android), s.dynamicColor) { v -> vm.update { it.copy(dynamicColor = v) } }
            Entry(appText(R.string.zf_reg_apparence_affichage), appText(R.string.zf_reg_taille_texte_echelle3)) { openDisplay() }
            Entry(appText(R.string.zf_reg_onglet_ouverture, shownTabLabel(s.startTab)), appText(R.string.zf_reg_onglet_affiche_quand)) { startDialog = true }
            Entry(
                appText(R.string.zf_reg_ordre_onglets_barre),
                fr.lillite.partage.Tabs.bar(s.tabOrder, s.barSize).joinToString(" · ") { shownTabLabel(it) } +
                    fr.lillite.partage.Tabs.more(s.tabOrder, s.barSize).takeIf { it.isNotEmpty() }?.joinToString(", ", appText(R.string.zf_reg_plus)) { shownTabLabel(it) }.orEmpty() +
                    // OA-25: the pages of the Accueil outside the bar are listed too, nothing hidden
                    fr.lillite.partage.Tabs.outside(s.tabOrder, s.barSize).filter { it in fr.lillite.partage.Tabs.ON_HOME }.takeIf { it.isNotEmpty() }
                        ?.joinToString(", ", appText(R.string.zf_reg_accueil)) { shownTabLabel(it) }.orEmpty(),
            ) { orderDialog = true }
            Toggle(appText(R.string.zf_reg_liens_copies), appText(R.string.zf_reg_lien_magnet_copie), s.clipboardLinks) { v -> vm.update { it.copy(clipboardLinks = v) } }
            HorizontalDivider()
            Toggle(appText(R.string.zf_reg_garder_telephone_eveille), appText(R.string.zf_reg_ecran_eteint_processeur), s.keepAwake) { v -> vm.update { it.copy(keepAwake = v) } }
            // PF-I1: the processor limit (default automatic: nothing while the phone is cool)
            Entry(stringResource(R.string.cpu_titre) + " : " + cpuModeLabel(s.cpuLimit), cpuLimitedText(cpuNow) ?: cpuModeHelp(s.cpuLimit.mode)) { cpuDialog = true }
            Toggle(appText(R.string.zf_reg_uniquement_chargeur), appText(R.string.zf_reg_tout_mis_pause), s.chargingOnly) { v -> vm.update { it.copy(chargingOnly = v) } }
            Entry(
                appText(R.string.zf_reg_pause_batterie_faible) + if (s.lowBatteryPercent == 0) appText(R.string.zf_reg_jamais) else appText(R.string.zf_reg_sous, s.lowBatteryPercent),
                appText(R.string.zf_reg_transferts_reprennent_quand),
            ) { batteryDialog = true }
            Toggle(appText(R.string.zf_reg_demarrer_telephone), appText(R.string.zf_reg_relance_transferts_apres), s.startOnBoot) { v -> vm.update { it.copy(startOnBoot = v) } }
            Toggle(appText(R.string.zf_reg_demarrer_reseaux_ouverture), appText(R.string.zf_reg_bittorrent_emule_connectent), s.startOnOpen) { v -> vm.update { it.copy(startOnOpen = v) } }
            Toggle(appText(R.string.zf_reg_demarrer_bittorrent_emule), appText(R.string.zf_reg_deux_reseaux_demarrent), s.parallelStart) { v -> vm.update { it.copy(parallelStart = v) } }
            Entry(appText(R.string.zf_reg_optimisation_batterie), appText(R.string.zf_reg_exclure_appli_android)) {
                runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
            Heading(appText(R.string.zf_reg_notifications))
            Toggle(appText(R.string.zf_reg_notification_telechargement), appText(R.string.zf_reg_progression_boutons_pause), s.transferNotifications) { v -> vm.update { it.copy(transferNotifications = v) } }
            Toggle(appText(R.string.zf_reg_progression_direct), appText(R.string.zf_reg_android_plus_progression), s.liveUpdates) { v -> vm.update { it.copy(liveUpdates = v) } }
            Toggle(appText(R.string.zf_reg_ecran_verrouille_discret), appText(R.string.zf_reg_noms_fichiers_textes), s.privateLockScreen) { v -> vm.update { it.copy(privateLockScreen = v) } }
            Entry(
                appText(R.string.zf_reg_heures_calmes) + if (s.quietHours) appText(R.string.zf_reg_de_a, hm(s.quietFrom), hm(s.quietTo)) else appText(R.string.zf_reg_desactivees),
                appText(R.string.zf_reg_notifications_sans_son),
            ) { quietDialog = true }
            HorizontalDivider()
            // LE-13: everything of the web interface is on its own page (passwords sealed, HTTPS, keys, networks)
            Entry(stringResource(R.string.webui_titre), stringResource(R.string.webui_resume)) { vm.openSettings("webui") }
            Entry(stringResource(R.string.rn_titre), stringResource(R.string.rn_resume)) { vm.openSettings(REMOTE_NOTIFY_PAGE) }
            HorizontalDivider()
            Entry(stringResource(R.string.lecteur_reglages_titre), stringResource(R.string.lecteur_reglages_resume)) { vm.openSettings("player-settings") }
            HorizontalDivider()
            Column(Modifier.padding(horizontal = 16.dp)) {
                FolderField(
                    vm, appText(R.string.zf_reg_telechargements_bittorrent), s.btFolder, { v -> vm.update { it.copy(btFolder = v) } },
                    emptyLabel = appText(R.string.zf_reg_telephone_download_defaut), defaultPath = Folders.downloads().absolutePath,
                )
                FolderField(
                    vm, appText(R.string.zf_reg_telechargements_emule), s.emuleFolder, { v -> vm.update { it.copy(emuleFolder = v) } },
                    emptyLabel = appText(R.string.zf_reg_telephone_download_emule), defaultPath = Folders.downloads().absolutePath,
                )
                Text(
                    appText(R.string.zf_reg_nouveaux_telechargements_vont),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(appText(R.string.zf_reg_partager_enregistrer_importe), style = MaterialTheme.typography.bodySmall)
                AllFilesAccessButton()
            }
        }
    }
    if (themeDialog) Choose(appText(R.string.zf_reg_theme2), themes, s.theme, { v -> vm.update { it.copy(theme = v) } }) { themeDialog = false }
    if (startDialog) Choose(
        appText(R.string.zf_reg_onglet_ouverture2), fr.lillite.partage.Tabs.order(s.tabOrder).map { it to shownTabLabel(it) }, s.startTab,
        { v -> vm.update { it.copy(startTab = v) } },
    ) { startDialog = false }
    if (orderDialog) {
        PageBarDialog(s.tabOrder, s.barSize, s.railAll, { l, n, r -> vm.update { it.copy(tabOrder = l, barSize = n, railAll = r) } }) { orderDialog = false }
    }
    if (batteryDialog) Choose(
        appText(R.string.zf_reg_pause_batterie_faible2),
        levels.map { it to if (it == 0) appText(R.string.zf_reg_jamais2) else appText(R.string.zf_reg_sous2, it) }, s.lowBatteryPercent,
        { v -> vm.update { it.copy(lowBatteryPercent = v) } },
    ) { batteryDialog = false }
}

@Composable
private fun Toggle(title: String, summary: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().findMark(title).switchRow(value, onChange = onChange).rowPadding(16.dp, 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Display.summary(LocalDisplay.current, summary)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        HelpButton("$title $summary")
        Switch(value, null, RowControl)
    }
}

@Composable
private fun <T> Choose(title: String, options: List<Pair<T, String>>, current: T, pick: (T) -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (v, label) ->
                    Row(
                        Modifier.fillMaxWidth().selectable(v == current) { pick(v); close() }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(v == current, null)
                        Text(label)
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.zf_reg_fermer)) } },
    )
}

@Composable
private fun Heading(text: String) {
    HorizontalDivider()
    Text(text, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

private fun hm(m: Int) = "%02d:%02d".format(m / 60, m % 60)

/** Quiet hours (CF-70): on or off, and from when to when, by half hours. */
@Composable
private fun QuietHoursDialog(on: Boolean, from: Int, to: Int, save: (Boolean, Int, Int) -> Unit, close: () -> Unit) {
    var enabled by remember { mutableStateOf(on) }
    var f by remember { androidx.compose.runtime.mutableIntStateOf(from) }
    var t by remember { androidx.compose.runtime.mutableIntStateOf(to) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.zf_reg_heures_calmes2)) },
        text = {
            Column {
                Toggle(appText(R.string.zf_reg_activer), appText(R.string.zf_reg_pendant_ces_heures), enabled) { enabled = it }
                TextAndButtons(buttons = {
                    TextButton({ f = (f + 1410) % 1440 }) { Text(appText(R.string.zf_reg_min)) }
                    TextButton({ f = (f + 30) % 1440 }) { Text(appText(R.string.zf_reg_min2)) }
                }) { Text(appText(R.string.zf_reg_debut, hm(f)), Modifier.weight(1f)) }
                TextAndButtons(buttons = {
                    TextButton({ t = (t + 1410) % 1440 }) { Text(appText(R.string.zf_reg_min)) }
                    TextButton({ t = (t + 30) % 1440 }) { Text(appText(R.string.zf_reg_min2)) }
                }) { Text(appText(R.string.zf_reg_fin, hm(t)), Modifier.weight(1f)) }
            }
        },
        confirmButton = { TextButton({ save(enabled, f, t); close() }) { Text(appText(R.string.zf_reg_enregistrer)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.zf_reg_annuler)) } },
    )
}

