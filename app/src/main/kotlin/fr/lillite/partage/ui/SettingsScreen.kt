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
import fr.lillite.partage.bittorrent.ActiveLimits
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.BtSettingsCatalog
import fr.lillite.partage.bittorrent.RawSettings
import fr.lillite.partage.bittorrent.SettingItem
import kotlinx.serialization.json.Json

private val json = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

/** Settings: profile, search, one screen per section, raw libtorrent editor, export and import. */
@Composable
fun SettingsScreen(vm: MainViewModel, modifier: Modifier) {
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    // CX-43: « Connexion avancée » and the settings page it was opened from (or opens) go back to each other
    var from by rememberSaveable { mutableStateOf<String?>(null) }
    val prefs by vm.settings.collectAsState()
    val bt = prefs.bt ?: vm.btSettings()
    val linked = AdvancedNetwork.entries.map { it.route }.toSet()
    fun go(p: String?) {
        val between = page != null && p != null
        from = if (between && (p in linked || page in linked)) page else null
        page = p
    }
    fun back() {
        page = from
        from = null
    }
    BackHandler(enabled = page != null) { back() }
    androidx.compose.runtime.LaunchedEffect(page) {
        page?.let {
            fr.lillite.partage.core.Journal.action("réglages : $it")
            // OA-71: the page shown is the first of the recent ones
            vm.pageShown(it)
        }
    }
    val asked by vm.settingsPage.collectAsState()
    androidx.compose.runtime.LaunchedEffect(asked) {
        asked?.let { (p, q) -> go(p); query = q; vm.settingsPageShown() }
    }

    Column(modifier.fillMaxSize()) {
        if (page != null) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({
                    vm.findReturnUsed()
                    back()
                }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") }
                // LD-39: the new pages take their title from the strings (French and English)
                Text(settingsTitle(page!!), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                // OA-70: the star pins the page at the top of Réglages and of the search
                PinStar(vm, page!!)
            }
        }
        // the settings list comes back where it was left; a sub-page opens at its top (KeptPages)
        KeptPages(page ?: "", forget = { it.isNotEmpty() }) { _ ->
        // OA-31: the lines of this page only take a target of « Rechercher partout » for it; a page
        // opened by the user (not by a result) forgets the way back to the search
        androidx.compose.runtime.CompositionLocalProvider(LocalFindPage provides (page ?: "")) {
        when (val p = page) {
            // OA-19, OA-20: a page of a network found from here opens in its tab (one place)
            null -> Home(vm, bt, query, { query = it }) { r ->
                vm.findReturnUsed()
                if (fr.lillite.partage.nav.PageRegistry.networkPlace(r) != null) vm.openSettings(r) else page = r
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
        else -> pageTitle(p)
    }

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
    "keepalive" -> "Garder l'appli active"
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
    in BT_TOOL_TITLES -> BT_TOOL_TITLES.getValue(p)
    in BT_CHAT_TITLES -> BT_CHAT_TITLES.getValue(p)
    REMOTES_PAGE -> "Clients distants"
    BT_IMPORT_PAGE -> "Importer et exporter la liste"
    BT_EDIT_PAGE -> "Modifier un .torrent"
    SettingsPages.QBT_PLUGINS -> "Extensions de recherche qBittorrent"
    else -> SettingItem.Section.entries.firstOrNull { it.name == p }?.title ?: ""
}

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

private const val ALL_NETWORKS_TITLE = "Tous les réseaux"
private const val ALL_NETWORKS_SUMMARY = "Chaque réseau et sous-réseau (BitTorrent, I2P et i2pd, eMule, Kad, IRC…), activé ou non, avec un test pour chacun ; état des moteurs, Wi-Fi uniquement, connexion instable"

@Composable
private fun Home(vm: MainViewModel, bt: BtSettings, query: String, onQuery: (String) -> Unit, open: (String) -> Unit) {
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
                placeholder = { Text("Rechercher un réglage") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton({ onQuery("") }) { Icon(Icons.Default.Close, "Effacer") } },
            )
        }
        if (query.isNotBlank()) {
            val found = BtSettingsCatalog.search(query)
            // AF-1: « police », « taille », « compact »… find the Apparence page
            val display = Display.matches(query)
            if (display) item { Entry("Apparence et affichage", "Taille du texte, échelle, mode compact, thème, couleur d'accent") { open("display") } }
            // LD-35: the three BitTorrent automation pages are found by their words too
            val autoPages = BtAutomationPages.matches(query)
            items(autoPages, key = { "p:$it" }) { Entry(BtAutomationPages.titles.getValue(it), "Page d'outils BitTorrent") { open(it) } }
            // JD-3: journal, logs, plantage, bug, santé… find the single page
            val diagnostic = diagnosticMatches(query)
            if (diagnostic) item { Entry(DIAGNOSTIC_TITLE, diagnosticSummary(0)) { open("diagnostic") } }
            // RX-1: « i2p », « dht », « réseaux »… find the page of every network
            val networks = fr.lillite.partage.networks.NetworkCatalog.pageMatches(query)
            if (networks) item { Entry(ALL_NETWORKS_TITLE, ALL_NETWORKS_SUMMARY) { open("allnetworks") } }
            // SI-64: « discord », « communauté »… find the Community link
            val communaute = Communaute.correspond(query)
            if (communaute) item { CommunauteEntry() }
            val shortcut = display || diagnostic || networks || communaute || autoPages.isNotEmpty()
            if (found.isEmpty() && !shortcut) item { Text("Aucun réglage trouvé.", Modifier.padding(16.dp)) }
            items(found, key = { "s:" + it.key }) { ItemRow(vm, bt, it, showSection = true) }
            return@LazyColumn
        }
        // OA-50: the Centre de santé, at the top of Réglages, its single place
        item {
            val health by vm.health.collectAsState()
            Entry(HEALTH_TITLE, health?.summary ?: "État de chaque réseau, ports, VPN, espace, batterie, autorisations ; journal et plantages ; « Tout réparer »") { open("sante") }
        }
        item { Entry(ALL_NETWORKS_TITLE, ALL_NETWORKS_SUMMARY) { open("allnetworks") } }
        // OA-23, lot 3: the private trackers (Recherche › Sites › Comptes) and the qBittorrent extensions
        // (Recherche › Sites › Extensions qBittorrent), the RSS feeds (Flux), the
        // wish list (Recherche), the statistics (BitTorrent) and « Réseaux et sources » (Tous les
        // réseaux, Recherche) are at their single place; their routes and the search still open them
        item {
            Text("Outils", Modifier.padding(start = 16.dp, top = 12.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Entry("Protection", "Verrou par empreinte ou code, écran protégé, données chiffrées, effacer les traces, test de fuite, coupure si le VPN tombe, sécurité de l'interface web") { open("protection") }
            Entry("Trafic des deux réseaux", "Reçu et envoyé par jour, semaine, mois, année, en Wi-Fi et en données mobiles, avec graphiques et bilan du mois") { open("traffic") }
            Entry("Ce que j'ai changé", "Les réglages qui ne sont plus à leur valeur d'origine, et l'historique de chaque modification, avec retour en arrière") { open("changes") }
            Entry("Sauvegarde complète", "Tout en un fichier chiffré par mot de passe, à la main ou automatiquement chaque jour ou chaque semaine") { open("fullbackup") }
            Entry("Nouveau téléphone et synchronisation", "Tout passer à un nouveau téléphone par le Wi-Fi avec un code QR, ou synchroniser deux appareils") { open("passage") }
            Entry("Profils et règles réseau", "Un profil par Wi-Fi connu, un pour les Wi-Fi publics (VPN exigé), un pour les données mobiles") { open("netprofiles") }
            Entry("Règles automatiques", "Si… alors… (chargeur, batterie, téléchargement fini, heure…), et arrêter l'appli quand tout est fini") { open("rules") }
            Entry("Commande externe", "Tasker, Automate : pause, reprise, ajout d'un lien, profil, état des transferts") { open("commands") }
            Entry("Piloter un autre Partage P2P", "Une tablette ou un second téléphone, par son interface web") { open("remote") }
            Entry(stringResource(R.string.webui_titre), stringResource(R.string.webui_resume)) { open("webui") }
            Entry(stringResource(R.string.rn_titre), stringResource(R.string.rn_resume)) { open(REMOTE_NOTIFY_PAGE) }
            HorizontalDivider()
            // OA-26: the files settings, settings of the app; Mes fichiers and Tous les transferts are on the Accueil
            Text("Fichiers", Modifier.padding(start = 16.dp, top = 12.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Entry("Fichiers terminés", "Noms nettoyés, rangement automatique, extraction des archives, fichiers dangereux, VirusTotal") { open("files") }
            Entry("Empreintes d'un fichier", "ed2k, SHA-1, SHA-256, BitTorrent ; comparer et retrouver sur les réseaux") { open("fingerprint") }
            Entry("Place occupée", "Ce qui prend de la place, restes de téléchargements, corbeille") { open("space") }
            Entry("Corbeille", "Fichiers supprimés gardés quelques jours, à restaurer") { open("trash") }
            HorizontalDivider()
            Text("Application", Modifier.padding(start = 16.dp, top = 12.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Entry("Apparence et affichage", "Taille du texte, échelle, mode compact, boutons, thème noir, couleur d'accent, police, aperçu en direct") { open("display") }
            Entry("Application, batterie et stockage", "Thème, pause sur batterie faible, chargeur uniquement, démarrage avec le téléphone, dossier") { open("app") }
            // LG-10: the built-in player, shared by BitTorrent, eMule and « Mes fichiers »
            Entry(stringResource(R.string.lecteur_reglages_titre), stringResource(R.string.lecteur_reglages_resume)) { open("player-settings") }
            // OA-52: the log, the crash reports, the app's health and « Garder l'appli active » are in the Centre de santé
            Entry("Mises à jour", "Chercher une nouvelle version, la vérifier et l'installer sans passer par le navigateur") { open("update") }
            Entry("Nouveautés", "Tout ce qui a changé, version après version, des plus récentes aux plus anciennes") { open("news") }
            Entry("Sauvegarde", "Exporter ou importer tous les réglages en JSON") { open("backup") }
            Entry("Aide et glossaire", "ID basse, ratio, DHT, Kad, source… chaque mot expliqué simplement") { open("help") }
            Entry("Plan de l'appli", "Toutes les pages de l'appli, chacune à sa place, à déplier ; un appui ouvre la page") { open("plan") }
            // OA-76: the guided tour of the reorganisation, again
            Entry(
                androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_visite_revoir),
                androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_visite_revoir_texte),
            ) { vm.tourAgain() }
            Entry("Origines, projets et licences", "D'où vient chaque fonction, chaque projet utilisé avec son lien, sa version et sa licence") { open("origins") }
            // SI-64 : page Communauté du site du projet, dans le navigateur
            CommunauteEntry()
            Entry("Revoir l'assistant de démarrage", "Réseaux, dossier, autorisations et test du port") { vm.update { it.copy(onboardingDone = false) } }
        }
    }
}

/** The BitTorrent profile (connections, queue, memory at once); the user's other choices are kept. */
@Composable
private fun BtProfileDialog(vm: MainViewModel, bt: BtSettings, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = { close() },
        title = { Text("Profil") },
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
                            Text("${d.connectionsLimit} connexions · ${d.activeDownloads} téléchargements actifs · cache ${d.maxQueuedDiskMiB} Mio", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ close() }) { Text("Fermer") } },
    )
}

/** OA-19: the summary line of each page of BitTorrent › Réglages that is not a section of the catalogue. */
private val BT_PAGE_SUMMARIES = mapOf(
    "organize" to "Dossier des incomplets, dossiers surveillés et de catégorie, motifs d'exclusion, règles, préréglages, actions de fin",
    BtAutomationPages.AUTOMATION to "Grille de la semaine, suppression automatique, partage intelligent, torrents bloqués, trackers par site, remplacement de trackers",
    BtAutomationPages.RATES to "Priorités et groupes, µTP, latence, test de débit, données mobiles, quota, appels, chargeur",
    BtAutomationPages.SECURITY to "Sangsues, clients bannis, pays, listes de blocage, coupure VPN, port NAT-PMP, état d'I2P",
    "ipfilter" to "Listes eMule, PeerGuardian, CIDR, téléchargement automatique",
    "schedule" to "Mode tortue à la main ou par jours et heures",
    "raw" to "Tous les réglages du moteur, par leur nom, pour les experts",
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
    LazyColumn(Modifier.fillMaxSize().testTag("reglages-bittorrent")) {
        item {
            OutlinedTextField(
                typed, { typed = it }, Modifier.fillMaxWidth().padding(12.dp), singleLine = true,
                placeholder = { Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_bt_recherche)) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (typed.isNotEmpty()) IconButton({ typed = "" }) { Icon(Icons.Default.Close, "Effacer") } },
            )
        }
        if (typed.isNotBlank()) {
            val found = BtSettingsCatalog.search(typed)
            // every BitTorrent page by its title and words (filtre, tortue, brut, organisation…), not only the three automation pages
            val q = fr.lillite.partage.core.normalize(typed.trim())
            val btPages = fr.lillite.partage.nav.PageRegistry.families(fr.lillite.partage.nav.PageRegistry.Host.BITTORRENT).flatMap { it.second }
                .filter { fr.lillite.partage.nav.PageRegistry.matches(it, q) { t -> fr.lillite.partage.core.normalize(t) } }.map { it.id }
            val pages = (BtAutomationPages.matches(typed) + btPages).distinct()
            items(pages, key = { "p:$it" }) { Entry(pageTitle(it), BT_PAGE_SUMMARIES[it] ?: "Page de réglages BitTorrent") { open(it) } }
            if (found.isEmpty() && pages.isEmpty()) item { Text("Aucun réglage trouvé.", Modifier.padding(16.dp)) }
            items(found, key = { "s:" + it.key }) { ItemRow(vm, bt, it, showSection = true) }
            return@LazyColumn
        }
        item {
            FamilyTitle("Profil")
            Entry("Profil : ${bt.profile.label}", "Règle d'un coup les connexions, la file et la mémoire. Tes autres choix sont gardés.") { profileDialog = true }
        }
        fr.lillite.partage.nav.PageRegistry.families(fr.lillite.partage.nav.PageRegistry.Host.BITTORRENT).forEach { (family, pages) ->
            item(key = "f:$family") { FamilyTitle(family) }
            items(pages, key = { "r:" + it.id }) { page ->
                val section = SettingItem.Section.entries.firstOrNull { it.name == page.id }
                val summary = section?.summary ?: BT_PAGE_SUMMARIES[page.id]
                    ?: if (page.id == "bt-connexion-avancee") androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.cx_advanced_entry) else ""
                Entry(section?.title ?: pageTitle(page.id), summary) { open(page.id) }
            }
        }
    }
    if (profileDialog) BtProfileDialog(vm, bt) { profileDialog = false }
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
    Entry(Communaute.TITRE, Communaute.RESUME) {
        runCatching { liens.openUri(Communaute.adresse()) }
            .onFailure { android.widget.Toast.makeText(context, Communaute.ECHEC, android.widget.Toast.LENGTH_LONG).show() }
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
            Entry(pageTitle(advanced), androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.cx_advanced_entry)) { open(advanced) }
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
        Modifier.fillMaxWidth().findMark(item.label).clickable {
            if (item is SettingItem.Bool) vm.updateBt { item.set(it, !item.get(it)) } else editing = true
        }.padding(start = 16.dp, end = 4.dp).rowPadding(0.dp, 8.dp),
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
        if (changed) IconButton({ vm.updateBt { item.reset(it, base) } }) { Icon(Icons.Default.Restore, "Rétablir (${item.display(base)})") }
        if (item is SettingItem.Bool) Switch(item.get(bt), { v -> vm.updateBt { item.set(it, v) } })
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
            confirmButton = { TextButton(close) { Text("Fermer") } },
        )
        is SettingItem.Number -> {
            var text by remember { mutableStateOf((item.get(bt) / item.scale).toString()) }
            val v = text.toIntOrNull()
            val ok = v != null && v * item.scale in item.min..item.max
            AlertDialog(
                onDismissRequest = close,
                title = { Text(item.label) },
                text = {
                    Column {
                        if (item.help.isNotBlank()) Text(item.help, style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(
                            text, { text = it.filter(Char::isDigit).take(9) }, singleLine = true,
                            label = { Text(item.unit.ifBlank { "Valeur" }) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            supportingText = { Text("Entre ${item.min / item.scale} et ${item.max / item.scale}") },
                            isError = !ok,
                        )
                    }
                },
                confirmButton = { TextButton({ vm.updateBt { item.set(it, v!! * item.scale) }; close() }, enabled = ok) { Text("OK") } },
                dismissButton = { TextButton(close) { Text("Annuler") } },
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
                dismissButton = { TextButton(close) { Text("Annuler") } },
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
                "Chaque ligne est un réglage libtorrent. Une valeur saisie ici passe avant tous les autres écrans. " +
                    "${bt.rawOverrides.size} réglage(s) forcé(s).",
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp), singleLine = true, placeholder = { Text("Filtrer (ex. dht, utp, cache)") })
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
                OutlinedTextField(text, { text = it }, label = { Text(when (e.kind) { RawSettings.Kind.BOOL -> "true / false"; RawSettings.Kind.INT -> "nombre entier"; else -> "texte" }) }, isError = !valid)
            },
            confirmButton = { TextButton({ vm.updateBt { it.copy(rawOverrides = it.rawOverrides + (e.name to text.trim())) }; editing = null }, enabled = valid) { Text("Forcer") } },
            dismissButton = {
                Row {
                    if (bt.rawOverrides.containsKey(e.name)) TextButton({ vm.updateBt { it.copy(rawOverrides = it.rawOverrides - e.name) }; editing = null }) { Text("Ne plus forcer") }
                    TextButton({ editing = null }) { Text("Annuler") }
                }
            },
        )
    }
}

@Composable
private fun Backup(vm: MainViewModel, bt: BtSettings) {
    val ctx = LocalContext.current
    var importing by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Les réglages BitTorrent sont exportés en JSON (le mot de passe du proxy est exclu).", style = MaterialTheme.typography.bodyMedium)
        TextButton({
            val text = json.encodeToString(BtSettings.serializer(), bt.copy(proxyPassword = ""))
            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_TEXT, text), "Exporter les réglages"))
        }) { Text("Exporter…") }
        TextButton({ importing = true }) { Text("Importer…") }
        TextButton({ vm.updateBt { BtSettings.preset(it.profile) } }) { Text("Tout rétablir (valeurs du profil ${bt.profile.label})") }
    }
    if (importing) {
        var text by remember { mutableStateOf("") }
        val parsed = runCatching { json.decodeFromString(BtSettings.serializer(), text) }.getOrNull()
        AlertDialog(
            onDismissRequest = { importing = false },
            title = { Text("Importer des réglages") },
            text = { OutlinedTextField(text, { text = it }, label = { Text("Colle ici le JSON exporté") }, minLines = 6, isError = text.isNotBlank() && parsed == null) },
            confirmButton = { TextButton({ parsed?.let { p -> vm.updateBt { p.copy(proxyPassword = it.proxyPassword) } }; importing = false }, enabled = parsed != null) { Text("Importer") } },
            dismissButton = { TextButton({ importing = false }) { Text("Annuler") } },
        )
    }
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
    val themes = listOf("system" to "Comme le téléphone", "light" to "Clair", "dark" to "Sombre")
    val levels = listOf(0, 10, 15, 20, 30, 50)
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Entry("Thème : ${themes.first { it.first == s.theme }.second}", "Clair, sombre ou comme le téléphone") { themeDialog = true }
            Toggle("Couleurs du fond d'écran", "Material You (Android 12 et plus)", s.dynamicColor) { v -> vm.update { it.copy(dynamicColor = v) } }
            Entry("Apparence et affichage", "Taille du texte, échelle, mode compact, boutons, noir AMOLED, couleur d'accent, police") { openDisplay() }
            Entry("Onglet d'ouverture : ${fr.lillite.partage.Tabs.label(s.startTab)}", "L'onglet affiché quand l'appli s'ouvre ; le geste retour y ramène avant de quitter") { startDialog = true }
            Entry(
                "Ordre des onglets et barre du bas",
                fr.lillite.partage.Tabs.bar(s.tabOrder, s.barSize).joinToString(" · ") { fr.lillite.partage.Tabs.label(it) } +
                    fr.lillite.partage.Tabs.more(s.tabOrder, s.barSize).takeIf { it.isNotEmpty() }?.joinToString(", ", " · Plus : ") { fr.lillite.partage.Tabs.label(it) }.orEmpty() +
                    // OA-25: the pages of the Accueil outside the bar are listed too, nothing hidden
                    fr.lillite.partage.Tabs.outside(s.tabOrder, s.barSize).filter { it in fr.lillite.partage.Tabs.ON_HOME }.takeIf { it.isNotEmpty() }
                        ?.joinToString(", ", " · Accueil : ") { fr.lillite.partage.Tabs.label(it) }.orEmpty(),
            ) { orderDialog = true }
            Toggle("Liens copiés", "Un lien magnet ou ed2k copié dans une autre appli est proposé au retour ici", s.clipboardLinks) { v -> vm.update { it.copy(clipboardLinks = v) } }
            HorizontalDivider()
            Toggle("Garder le téléphone éveillé pendant les transferts", "Écran éteint, le processeur et le Wi-Fi restent actifs tant que quelque chose se télécharge ou s'envoie. Coupé : la batterie dure plus longtemps, mais Android peut endormir le téléphone et ralentir ou suspendre les transferts.", s.keepAwake) { v -> vm.update { it.copy(keepAwake = v) } }
            // PF-I1: the processor limit (default automatic: nothing while the phone is cool)
            Entry(stringResource(R.string.cpu_titre) + " : " + cpuModeLabel(s.cpuLimit), cpuLimitedText(cpuNow) ?: cpuModeHelp(s.cpuLimit.mode)) { cpuDialog = true }
            Toggle("Uniquement sur chargeur", "Tout est mis en pause quand le téléphone n'est pas branché", s.chargingOnly) { v -> vm.update { it.copy(chargingOnly = v) } }
            Entry(
                "Pause sur batterie faible : " + if (s.lowBatteryPercent == 0) "jamais" else "sous ${s.lowBatteryPercent} %",
                "Les transferts reprennent quand la batterie remonte ou que le téléphone est branché",
            ) { batteryDialog = true }
            Toggle("Démarrer avec le téléphone", "Relance les transferts après un redémarrage", s.startOnBoot) { v -> vm.update { it.copy(startOnBoot = v) } }
            Toggle("Démarrer les réseaux à l'ouverture", "BitTorrent et eMule se connectent dès que l'appli s'ouvre, sans attendre une recherche ou un téléchargement", s.startOnOpen) { v -> vm.update { it.copy(startOnOpen = v) } }
            Toggle("Démarrer BitTorrent et eMule en même temps", "Les deux réseaux démarrent ensemble au lieu de l'un après l'autre : l'appli est prête plus vite", s.parallelStart) { v -> vm.update { it.copy(parallelStart = v) } }
            Entry("Optimisation de la batterie", "Exclure l'appli pour qu'Android ne coupe pas les transferts écran éteint") {
                runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
            Heading("Notifications")
            Toggle("Une notification par téléchargement", "Progression, boutons Pause et Ouvrir pour chaque téléchargement en cours", s.transferNotifications) { v -> vm.update { it.copy(transferNotifications = v) } }
            Toggle("Progression en direct", "Android 16 et plus : la progression reste visible dans la barre d'état et sur l'écran verrouillé", s.liveUpdates) { v -> vm.update { it.copy(liveUpdates = v) } }
            Toggle("Écran verrouillé discret", "Ni noms de fichiers ni textes de messages tant que le téléphone est verrouillé", s.privateLockScreen) { v -> vm.update { it.copy(privateLockScreen = v) } }
            Entry(
                "Heures calmes : " + if (s.quietHours) "de ${hm(s.quietFrom)} à ${hm(s.quietTo)}" else "désactivées",
                "Notifications sans son ni vibration pendant ces heures, puis un résumé de ce qui est arrivé",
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
                    vm, "Téléchargements BitTorrent", s.btFolder, { v -> vm.update { it.copy(btFolder = v) } },
                    emptyLabel = "Téléphone › Download (par défaut)", defaultPath = Folders.downloads().absolutePath,
                )
                FolderField(
                    vm, "Téléchargements eMule", s.emuleFolder, { v -> vm.update { it.copy(emuleFolder = v) } },
                    emptyLabel = "Téléphone › Download › eMule (par défaut)", defaultPath = Folders.downloads().absolutePath,
                )
                Text(
                    "Les nouveaux téléchargements vont dans ces dossiers ; ceux déjà commencés restent où ils sont. " +
                        "eMule partage tout ce que contient son dossier : il a donc son propre sous-dossier, pour ne pas partager le reste de Download.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("Pour partager ou enregistrer n'importe où sur le téléphone :", style = MaterialTheme.typography.bodySmall)
                AllFilesAccessButton()
            }
        }
    }
    if (themeDialog) Choose("Thème", themes, s.theme, { v -> vm.update { it.copy(theme = v) } }) { themeDialog = false }
    if (startDialog) Choose(
        "Onglet d'ouverture", fr.lillite.partage.Tabs.order(s.tabOrder).map { it to fr.lillite.partage.Tabs.label(it) }, s.startTab,
        { v -> vm.update { it.copy(startTab = v) } },
    ) { startDialog = false }
    if (orderDialog) {
        PageBarDialog(s.tabOrder, s.barSize, s.railAll, { l, n, r -> vm.update { it.copy(tabOrder = l, barSize = n, railAll = r) } }) { orderDialog = false }
    }
    if (batteryDialog) Choose(
        "Pause sur batterie faible",
        levels.map { it to if (it == 0) "Jamais" else "Sous $it %" }, s.lowBatteryPercent,
        { v -> vm.update { it.copy(lowBatteryPercent = v) } },
    ) { batteryDialog = false }
}

@Composable
private fun Toggle(title: String, summary: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().findMark(title).clickable { onChange(!value) }.rowPadding(16.dp, 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Display.summary(LocalDisplay.current, summary)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        HelpButton("$title $summary")
        Switch(value, onChange)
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
        confirmButton = { TextButton(close) { Text("Fermer") } },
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
        title = { Text("Heures calmes") },
        text = {
            Column {
                Toggle("Activer", "Pendant ces heures, les notifications arrivent sans bruit", enabled) { enabled = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Début : ${hm(f)}", Modifier.weight(1f))
                    TextButton({ f = (f + 1410) % 1440 }) { Text("−30 min") }
                    TextButton({ f = (f + 30) % 1440 }) { Text("+30 min") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Fin : ${hm(t)}", Modifier.weight(1f))
                    TextButton({ t = (t + 1410) % 1440 }) { Text("−30 min") }
                    TextButton({ t = (t + 30) % 1440 }) { Text("+30 min") }
                }
            }
        },
        confirmButton = { TextButton({ save(enabled, f, t); close() }) { Text("Enregistrer") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

