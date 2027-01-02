package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import fr.lillite.partage.Display
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.ed2k.Ed2kOptions
import fr.lillite.partage.ed2k.ServerList
import fr.lillite.partage.ed2k.ServerPolicy
import fr.lillite.partage.i18n.appText
import kotlin.math.roundToInt

/** eMule › Réglages (OA-20, Réglages › eMule before): connection, servers, sharing, upload, security, VPN, ports and identity. */
@Composable
fun EmuleSettingsScreen(vm: MainViewModel) {
    val prefs by vm.settings.collectAsState()
    val e = prefs.emule
    var editing by remember { mutableStateOf<String?>(null) }
    var serverList by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { vm.addShareFolder(it) } }
    val geoImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importGeoIp(it) } }
    val ipImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importIpFilter(it) } }
    val idExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri -> uri?.let { vm.exportIdentity(it) } }
    val idImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importIdentity(it) } }
    val finishedPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { vm.setFinishedFolder(it) } }
    val settingsExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> uri?.let { vm.exportEmuleSettings(it) } }
    val settingsImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importEmuleSettings(it) } }
    val backupExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let { vm.exportBackup(it) } }
    val backupImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importBackup(it) } }
    val configImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> vm.importEmuleConfig(uris) }

    if (serverList) ServerListDialog(vm) { serverList = false }

    // EM-34, EM-35: long press on a line shows its help and recommended value; marks in expert mode
    val recommended = remember(e) { vm.emuleRecommended() }
    // OA-42, OA-43: the simple mode unfolds on the spot (without changing the eMule switch), and a
    // setting found by « Rechercher partout » opens the page unfolded
    var unfolded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val target by FindMark.target.collectAsState()
    val asked = target?.let { it.page == "emule" && FindMark.fresh(it) } == true
    LaunchedEffect(asked) { if (asked) unfolded = true }
    val full = e.expert || unfolded
    // the marks of the settings that differ from the recommended value go with the whole list (EM-35)
    val helpContext = remember(e, recommended, full) { EmuleHelp(e, recommended, full) }
    CompositionLocalProvider(LocalEmuleHelp provides helpContext) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // EM-15, EM-23: « État d'eMule » and the eMule assistant are in eMule › Outils (OA-62)
        // OA-60: in expert mode the families start here; in simple mode the page keeps its look (no family titles)
        if (full) {
            FamilyTitle(appText(R.string.emr_profil))
        } else {
            // CX-43: in simple mode, first of the lines
            AdvancedConnectionEntry(vm)
            Heading(appText(R.string.emr_profil))
        }
        val profile = fr.lillite.partage.EmuleProfile.of(e.profile)
        // EM-1, EM-5: the automatic profile says which profile it chose and why
        val auto = if (e.profileAuto) remember(e.profile) { vm.emuleAutoChoice() } else null
        Clickable(
            when {
                auto != null -> appText(R.string.emr_profil_automatique, profile.shownLabel)
                fr.lillite.partage.EmuleAuto.matchesProfile(e) -> appText(R.string.emr_profil2, profile.shownLabel)
                else -> appText(R.string.emr_profil_personnalise, profile.shownLabel)
            },
            (auto?.shownReason ?: profile.shownHelp) + appText(R.string.emr_appuie_changer_regle),
        ) { editing = "profile" }
        // EM-30: the technical values back to the recommended ones, personal ones kept
        Clickable(
            appText(R.string.emr_reglages_recommandes),
            appText(R.string.emr_remet_reglages_techniques),
        ) { editing = "recommended" }
        Text(
            appText(R.string.emr_appui_long_reglage) + if (full) appText(R.string.emr_point_marque_reglages) else "",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ settingsExport.launch("reglages-emule.json") }) { Text(appText(R.string.emr_exporter_reglages)) }
            TextButton({ settingsImport.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }) { Text(appText(R.string.emr_importer)) }
        }
        Text(
            appText(R.string.emr_sauvegarde_complete_reglages),
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ backupExport.launch("sauvegarde-emule.zip") }) { Text(appText(R.string.emr_tout_sauvegarder)) }
            TextButton({ backupImport.launch(arrayOf("application/zip", "application/octet-stream")) }) { Text(appText(R.string.emr_restaurer)) }
        }
        Clickable(
            appText(R.string.emr_importer_depuis_emule),
            appText(R.string.emr_choisis_fichiers_son),
        ) { configImport.launch(arrayOf("*/*")) }
        Switch2(appText(R.string.emr_mode_expert), appText(R.string.emr_montre_tous_reglages), e.expert) { v -> vm.updateEmule { it.copy(expert = v) } }
        if (!e.expert && unfolded) FoldLine(0, unfolded = true, tag = "niveaux-replier-haut") { unfolded = false }
        if (!full) {
            SimpleEmuleSettings(vm, e, prefs, open = { if (it == "serverList") serverList = true else editing = it }, addFolder = { picker.launch(null) }, finishedFolder = { finishedPicker.launch(null) })
            // OA-42: the advanced settings changed from the recommended value stay in sight
            ChangedAdvanced(vm, e, recommended)
            FoldLine(fr.lillite.partage.nav.SettingLevels.emuleFolded(), unfolded = false) { unfolded = true }
        } else {
        // OA-60: the sections by family (Connexion, Débits, Sécurité, Automatisation, Avancé), in the order of EMULE_FAMILIES;
        // the states several sections read are taken here, before the first one
        val rates by vm.rateStatus.collectAsState()
        val info = remember(e.ipFilter, e.ipFilterLastUpdate, editing) { vm.ipFilterInfo() }
        val aich = remember(editing) { vm.aichStats() }
        val banCount = remember(editing) { vm.bans().size }
        val fwd = fr.lillite.partage.ed2k.VpnForwardMode.entries.getOrElse(e.vpnForward) { fr.lillite.partage.ed2k.VpnForwardMode.NONE }
        val ports = vm.ed2kState.collectAsState().value
        val testing by vm.portTesting.collectAsState()
        val result by vm.portTest.collectAsState()
        val used = remember(editing) { vm.mobileUsed() }

        FamilyTitle(appText(R.string.emr_connexion))
        // OA-63, CX-43: the ports of eMule in real time, their test and « Remettre au maximum »
        AdvancedConnectionEntry(vm)
        Heading(appText(R.string.emr_connexion))
        Switch2(
            appText(R.string.emr_emule_donnees_mobiles),
            appText(R.string.emr_actif_defaut_operateur),
            e.onMobile,
        ) { v -> vm.updateEmule { it.copy(onMobile = v) } }
        Clickable(appText(R.string.emr_reseau_utilise), networkModeLabel(e.networkMode) + appText(R.string.emr_appuie_changer)) { vm.updateEmule { it.copy(networkMode = (it.networkMode + 1) % 3) } }
        Clickable(appText(R.string.emr_port_tcp), appText(R.string.emr_recu_autres_clients, e.tcpPort)) { editing = "tcpPort" }
        Clickable(appText(R.string.emr_port_udp), (if (e.udpPort == 0) appText(R.string.emr_tcp, e.tcpPort + 10) else e.udpPort.toString()) + appText(R.string.emr_kad_sources_udp)) { editing = "udpPort" }
        Switch2(appText(R.string.emr_ouvrir_ports_box), appText(R.string.emr_upnp_nat_pmp), e.portMapping) { v -> vm.updateEmule { it.copy(portMapping = v) } }
        if (e.portMapping) {
            Clickable(appText(R.string.emr_methodes_ouverture), mapMethodsLabel(e) + appText(R.string.emr_appuie_changer)) { vm.updateEmule { nextMapMethods(it) } }
            Clickable(appText(R.string.emr_duree_bail_ports), leaseLabel(e.portLeaseMinutes) + appText(R.string.emr_renouvele_parcours_appuie)) {
                vm.updateEmule { it.copy(portLeaseMinutes = LEASE_CHOICES.firstOrNull { m -> m > it.portLeaseMinutes } ?: LEASE_CHOICES.first()) }
            }
            Switch2(appText(R.string.emr_verifier_ports_toutes), appText(R.string.emr_rouvre_ports_box), e.portCheck) { v -> vm.updateEmule { it.copy(portCheck = v) } }
            Switch2(appText(R.string.emr_changer_port_cas), appText(R.string.emr_port_deja_pris), e.portConflictMove) { v -> vm.updateEmule { it.copy(portConflictMove = v) } }
        }
        Switch2(appText(R.string.emr_changer_port_pris), appText(R.string.emr_autre_appli_ecoute), e.portBusyNext) { v -> vm.updateEmule { it.copy(portBusyNext = v) } }
        Switch2(appText(R.string.emr_maintien_vie_lien), appText(R.string.emr_garde_lien_actif), e.serverKeepAlive) { v -> vm.updateEmule { it.copy(serverKeepAlive = v) } }
        Clickable(appText(R.string.emr_tampons_connexions), bufferLabel(e.socketBufferKb) + appText(R.string.emr_appuie_changer)) {
            vm.updateEmule { it.copy(socketBufferKb = BUFFER_CHOICES_KB.firstOrNull { k -> k > it.socketBufferKb } ?: BUFFER_CHOICES_KB.first()) }
        }
        Clickable(appText(R.string.emr_connexions_max), appText(R.string.emr_ouvertes_tout, e.maxConnections)) { editing = "maxConn" }
        Clickable(appText(R.string.emr_nouvelles_connexions), appText(R.string.emr_emule_montee_charge, e.newConnectionsPer5s)) { editing = "newConn" }
        Clickable(appText(R.string.emr_connexions_semi_ouvertes), appText(R.string.emr_cours_ouverture_fois, e.halfOpen)) { editing = "halfOpen" }
        Clickable(appText(R.string.emr_delais), appText(R.string.emr_ouverture_connexion_client, e.connectTimeout, e.idleTimeout)) { editing = "timeouts" }

        Heading(appText(R.string.emr_serveurs))
        Clickable(appText(R.string.emr_liste_serveurs), SERVER_LIST_HELP) { serverList = true }
        Switch2(appText(R.string.emr_connexion_serveurs), appText(R.string.emr_desactive_kad_seul), e.servers) { v -> vm.updateEmule { it.copy(servers = v) } }
        Switch2(appText(R.string.emr_connexion_automatique), appText(R.string.emr_demarrage_apres_coupure), e.autoConnect) { v -> vm.updateEmule { it.copy(autoConnect = v) } }
        Switch2(appText(R.string.emr_serveurs_favoris_seulement), appText(R.string.emr_connexions_tcp_utilisent), e.favoritesOnly) { v -> vm.updateEmule { it.copy(favoritesOnly = v) } }
        Count(appText(R.string.emr_serveurs_secondaires), appText(R.string.emr_connexions_plus_serveur), e.secondaryWifi, max = SERVERS_MAX, all = ServerPolicy.ALL_SERVERS) { v -> vm.updateEmule { it.copy(secondaryWifi = v) } }
        Count(appText(R.string.emr_serveurs_secondaires_donnees), appText(R.string.emr_conseille_chaque_connexion), e.secondaryMobile, max = SERVERS_MAX, all = ServerPolicy.ALL_SERVERS) { v -> vm.updateEmule { it.copy(secondaryMobile = v) } }
        Switch2(appText(R.string.emr_recherche_globale_udp), appText(R.string.emr_chaque_recherche_interroge), e.globalSearch) { v -> vm.updateEmule { it.copy(globalSearch = v) } }
        Switch2(appText(R.string.emr_sources_udp_tous), appText(R.string.emr_demande_sources_chaque), e.udpSources) { v -> vm.updateEmule { it.copy(udpSources = v) } }
        Switch2(appText(R.string.emr_mise_jour_liste), appText(R.string.emr_depuis_annuaires_dessous), e.updateListOnStart) { v -> vm.updateEmule { it.copy(updateListOnStart = v) } }
        Clickable(appText(R.string.emr_annuaires_serveurs_server), e.listUrls.joinToString("\n").ifEmpty { appText(R.string.emr_aucun) }) { editing = "urls" }
        Switch2(appText(R.string.emr_ajouter_serveurs_annonces), appText(R.string.emr_serveurs_connectes_donnent), e.addAnnouncedServers) { v -> vm.updateEmule { it.copy(addAnnouncedServers = v) } }
        Switch2(appText(R.string.emr_ajouter_serveurs_clients), appText(R.string.emr_serveurs_clients_aide), e.addClientServers) { v -> vm.updateEmule { it.copy(addClientServers = v) } }
        Count(
            appText(R.string.emr_retirer_serveur_mort),
            appText(R.string.emr_echecs_suite_jamais),
            e.maxServerFails, max = 20, unit = appText(R.string.emr_echecs),
        ) { v -> vm.updateEmule { it.copy(maxServerFails = v) } }
        Clickable(appText(R.string.emr_serveurs_bloques), e.blockedServers.joinToString(", ").ifEmpty { appText(R.string.emr_aucun_nom_adresse) }) { editing = "blocked" }
        Switch2(appText(R.string.emr_afficher_messages_serveurs), appText(R.string.emr_message_bienvenue_avertissements), e.showServerMessages) { v -> vm.updateEmule { it.copy(showServerMessages = v) } }
        // SV-15, SV-16, SV-18, SV-24: the less safe servers and the table.
        Switch2(appText(R.string.emr_afficher_serveurs_tableau), appText(R.string.emr_toutes_colonnes_utilisateurs), e.serversTable) { v -> vm.updateEmule { it.copy(serversTable = v) } }
        Switch2(appText(R.string.emr_montrer_serveurs_moins), appText(R.string.emr_usurpateurs_adresses_saisies), e.showRiskyServers) { v -> vm.updateEmule { it.copy(showRiskyServers = v) } }
        Switch2(
            appText(R.string.emr_publier_mes_fichiers),
            appText(R.string.emr_meme_connecte_eux),
            e.protectSharesOnRisky,
        ) { v -> vm.updateEmule { it.copy(protectSharesOnRisky = v) } }
        Switch2(appText(R.string.emr_interroger_aussi_serveurs), appText(R.string.emr_leur_demande_leur), e.statusOfRiskyServers) { v -> vm.updateEmule { it.copy(statusOfRiskyServers = v) } }

        Heading(appText(R.string.emr_kad))
        Switch2(appText(R.string.emr_publier_mes_fichiers2), appText(R.string.emr_mots_cles_sources), e.kadPublish) { v -> vm.updateEmule { it.copy(kadPublish = v) } }
        Switch2(appText(R.string.emr_servir_buddy_basses), appText(R.string.emr_quand_ton_port), e.kadServeBuddy) { v -> vm.updateEmule { it.copy(kadServeBuddy = v) } }
        Clickable(appText(R.string.emr_reponses_max_recherche), if (e.kadMaxResults <= 0) appText(R.string.emr_toutes_emule_arrete) else appText(R.string.emr_toutes, e.kadMaxResults)) { editing = "kadResults" }
        Count(appText(R.string.emr_recherches_kad_simultanees), appText(R.string.emr_pris_compte_prochain), e.kadParallel, max = 10) { v -> vm.updateEmule { it.copy(kadParallel = v.coerceAtLeast(1)) } }
        Count(
            appText(R.string.emr_contacts_max_sous),
            appText(R.string.emr_tranche_table_routage),
            e.kadPerSubnet, max = 10,
        ) { v -> vm.updateEmule { it.copy(kadPerSubnet = v.coerceAtLeast(1)) } }
        Clickable(appText(R.string.emr_amorcage_nodes_dat), e.kadNodesUrls.joinToString("\n").ifEmpty { appText(R.string.emr_aucune_adresse) }) { editing = "kadNodes" }
        // RS-74, RS-76: the harvest of the live feed
        HarvestSwitches(e) { f -> vm.updateEmule(f) }
        HarvestServersRow(vm, e)
        Switch2(appText(R.string.emr_index_kad_local), appText(R.string.emr_garde_reponses_recherches), e.localIndex) { v -> vm.updateEmule { it.copy(localIndex = v) } }
        if (e.localIndex) {
            var indexGen by remember { androidx.compose.runtime.mutableIntStateOf(0) }
            val indexed by produceState<Int?>(null, indexGen) { value = vm.localIndexSize() }
            Clickable(appText(R.string.emr_contenu_index), (indexed?.let { appText(R.string.emr_fichier, it) } ?: appText(R.string.emr_lecture)) + appText(R.string.emr_appuie_vider)) { vm.clearLocalIndex(); indexGen++ }
        }
        // RS-105: collections and lists of ed2k links, searched offline
        Ed2kCatalogSection(vm)

        Heading(appText(R.string.emr_ports))
        Text(
            appText(R.string.emr_tcp_udp, ports.ports.tcp, ports.ports.udp) + (ports.ports.kad?.let { appText(R.string.emr_kad2, it) } ?: "") +
                (ports.portMapping?.let { "\n$it" } ?: ""),
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        TextButton({ vm.testPorts() }, Modifier.padding(horizontal = 8.dp), enabled = !testing) {
            Text(if (testing) appText(R.string.emr_test_cours) else appText(R.string.emr_tester_ports))
        }
        result?.let { r ->
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(
                    appText(R.string.emr_tcp2) + when (r.tcpOpen) { true -> appText(R.string.emr_ouvert); false -> appText(R.string.emr_ferme, r.tcpDetail); null -> r.tcpDetail } +
                        (r.publicIp?.let { appText(R.string.emr_adresse_publique, it) } ?: "") +
                        (r.highId?.let { if (it) appText(R.string.emr_haute) else appText(R.string.emr_basse) } ?: "") +
                        (r.kadOpen?.let { if (it) appText(R.string.emr_kad_ouvert) else appText(R.string.emr_kad_derriere_pare) } ?: ""),
                    style = MaterialTheme.typography.titleSmall,
                )
                r.advice.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }

        Heading(appText(R.string.emr_entre_applis_partage))
        Text(
            appText(R.string.emr_deux_telephones_basse),
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        Switch2(appText(R.string.emr_ipv), appText(R.string.emr_connecter_ipv_quand), e.linkIpv6) { v -> vm.updateEmule { it.copy(linkIpv6 = v) } }
        Switch2(appText(R.string.emr_traversee_nat_udp), appText(R.string.emr_deux_applis_percent), e.linkNatTraversal) { v -> vm.updateEmule { it.copy(linkNatTraversal = v) } }
        if (e.linkNatTraversal) {
            Clickable(appText(R.string.emr_port_udp_traversee), if (e.linkNatPort == 0) appText(R.string.emr_automatique_port_tcp) else e.linkNatPort.toString()) { editing = "natPort" }
            Clickable(appText(R.string.emr_serveurs_stun), if (e.stunServers.isEmpty()) appText(R.string.emr_integres) + fr.lillite.partage.ed2k.NatTraversal.DEFAULT_STUN.joinToString(", ") else e.stunServers.joinToString(", ")) { editing = "stun" }
        }
        if (e.vpnOnly && (e.linkIpv6 || e.linkNatTraversal)) {
            Text(appText(R.string.emr_coupe_tant_emule), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        } else if (e.linkIpv6 || e.linkNatTraversal) {
            val ls = remember(editing, e.linkIpv6, e.linkNatTraversal) { vm.linksState() }
            Text(
                listOfNotNull(
                    if (e.linkIpv6) appText(R.string.emr_ipv2) + (ls.ipv6Address ?: appText(R.string.emr_aucune_adresse_ipv)) else null,
                    if (e.linkNatTraversal) appText(R.string.emr_adresse_udp_publique) + (ls.natAddress ?: appText(R.string.emr_attente_stun)) else null,
                    appText(R.string.emr_liens_ouverts_passages, ls.links.size, ls.punched, ls.punchFailed, ls.ipv6In, ls.ipv6Out),
                ).joinToString("\n"),
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
            )
        }

        Heading(appText(R.string.emr_reseau_mobile_batterie))
        Clickable(
            appText(R.string.emr_quota_donnees_mobiles),
            (if (e.mobileQuotaMb == 0) appText(R.string.emr_aucun) else appText(R.string.emr_mois_emule_met, e.mobileQuotaMb)) +
                appText(R.string.emr_utilise_mois, fr.lillite.partage.core.Format.size(used)),
        ) { editing = "quota" }
        TextButton({ vm.resetMobileUsage() }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.emr_remettre_compteur_zero)) }
        Switch2(appText(R.string.emr_pause_telephone_chauffe), appText(R.string.emr_selon_etat_thermique), e.heatPause) { v -> vm.updateEmule { it.copy(heatPause = v) } }
        Clickable(appText(R.string.emr_limites_itinerance), appText(R.string.emr_envoi_reception, rateLabel(e.uploadLimitRoaming), rateLabel(e.downloadLimitRoaming))) { editing = "roaming" }

        FamilyTitle(appText(R.string.emr_debits))
        Heading(appText(R.string.emr_debits))
        Text(
            buildString {
                append(appText(R.string.emr_maintenant_envoi)).append(if (rates.paused) appText(R.string.emr_pause) else rateLabel((rates.upLimit / 1024).toInt()))
                append(appText(R.string.emr_reception)).append(if (rates.paused) appText(R.string.emr_pause) else rateLabel((rates.downLimit / 1024).toInt()))
                rates.crossRatio?.let { append(appText(R.string.emr_regle_emule_envoi, it)) }
                rates.rule?.let { append(appText(R.string.emr_planificateur)).append(it) }
                rates.latencyMs?.let { l -> append(appText(R.string.emr_latence_calme, l, rates.baselineMs ?: "?")) }
                if (rates.otherAppsUp > 0) append(appText(R.string.emr_autres_applis_envoi, fr.lillite.partage.core.Format.size(rates.otherAppsUp)))
            },
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        Clickable(appText(R.string.emr_capacite_ligne), lineLabel(vm, e) + appText(R.string.emr_appuie_donner_toi)) { editing = "lineDown" }
        Clickable(
            appText(R.string.emr_mesurer_ligne_maintenant),
            appText(R.string.emr_test_debit_cloudflare),
        ) { vm.measureLine() }
        Clickable(appText(R.string.emr_limite_reception), rateLabel(e.downloadLimitWifi)) { editing = "downWifi" }
        Switch2(
            appText(R.string.emr_debits_alternatifs),
            appText(R.string.emr_limites_meilleur_debit, e.altPercent),
            e.altRates,
        ) { v -> vm.updateEmule { it.copy(altRates = v) } }
        Clickable(appText(R.string.emr_part_debits_alternatifs), "${e.altPercent} %") { editing = "altPct" }
        Clickable(appText(R.string.emr_limite_reception_donnees), rateLabel(e.downloadLimitMobile)) { editing = "downMobile" }
        Switch2(
            appText(R.string.emr_limites_croisees),
            appText(R.string.emr_regle_emule_envoi2),
            e.crossLimits,
        ) { v -> vm.updateEmule { it.copy(crossLimits = v) } }
        Clickable(
            appText(R.string.emr_envoi_adaptatif),
            fr.lillite.partage.ed2k.SpeedSenseMode.entries.getOrElse(e.speedSense) { fr.lillite.partage.ed2k.SpeedSenseMode.OFF }.label + appText(R.string.emr_appuie_changer),
        ) { vm.updateEmule { it.copy(speedSense = (it.speedSense + 1) % fr.lillite.partage.ed2k.SpeedSenseMode.entries.size) } }
        if (e.speedSense == 1) {
            Clickable(appText(R.string.emr_tolerance_latence), appText(R.string.emr_plus_latence_calme, e.pingTolerance, e.pingHost)) { editing = "pingTol" }
        }
        Clickable(
            appText(R.string.emr_planificateur2),
            if (e.schedule.isEmpty()) appText(R.string.emr_aucune_regle_debits)
            else e.schedule.mapNotNull { fr.lillite.partage.ed2k.Schedule.decode(it) }.joinToString("\n") { (if (it.enabled) "" else appText(R.string.emr_desactivee)) + it.name.ifBlank { it.describe() } },
        ) { editing = "schedule" }

        Heading(appText(R.string.emr_envoi))
        Switch2(appText(R.string.emr_envoi_active), appText(R.string.emr_desactive_personne_peut), e.uploadEnabled) { v -> vm.updateEmule { it.copy(uploadEnabled = v) } }
        Switch2(appText(R.string.emr_envoi_donnees_mobiles), appText(R.string.emr_actif_defaut_envoyer), e.uploadOnMobile) { v -> vm.updateEmule { it.copy(uploadOnMobile = v) } }
        Switch2(
            appText(R.string.emr_limite_envoi_automatique),
            upAutoLabel(vm),
            e.uploadLimitWifi == fr.lillite.partage.AUTO_LIMIT,
        ) { v -> vm.updateEmule { it.copy(uploadLimitWifi = if (v) fr.lillite.partage.AUTO_LIMIT else 0) } }
        if (e.uploadLimitWifi != fr.lillite.partage.AUTO_LIMIT) Clickable(appText(R.string.emr_limite_envoi), rateLabel(e.uploadLimitWifi)) { editing = "limitWifi" }
        Clickable(appText(R.string.emr_limite_envoi_donnees), rateLabel(e.uploadLimitMobile)) { editing = "limitMobile" }
        Count(
            appText(R.string.emr_slots_envoi),
            if (e.uploadSlots == 0) appText(R.string.emr_automatique_slot_plus) else appText(R.string.emr_nombre_fixe_clients),
            e.uploadSlots, max = 20,
        ) { v -> vm.updateEmule { it.copy(uploadSlots = v) } }
        Clickable(appText(R.string.emr_taille_file_attente), appText(R.string.emr_clients_plus, e.maxQueue)) { editing = "queue" }
        Switch2(appText(R.string.emr_compression), appText(R.string.emr_envoie_compresse_zlib), e.uploadCompression) { v -> vm.updateEmule { it.copy(uploadCompression = v) } }
        if (e.uploadCompression) Count(
            appText(R.string.emr_niveau_compression),
            appText(R.string.emr_rapide_moins_batterie),
            e.compressionLevel, max = 9,
        ) { v -> vm.updateEmule { it.copy(compressionLevel = v.coerceIn(1, 9)) } }
        Switch2(appText(R.string.emr_credits), appText(R.string.emr_clients_ont_envoye), e.credits) { v -> vm.updateEmule { it.copy(credits = v) } }

        Heading(appText(R.string.emr_envoi_fonctions_mods))
        Count(
            appText(R.string.emr_slots_powershare),
            appText(R.string.emr_fichier_powershare_choisir, e.powerShare.size) +
                if (e.powerShareSlots == 0) appText(R.string.emr_aucune_limite_file) else appText(R.string.emr_ils_passent_devant, e.powerShareSlots),
            e.powerShareSlots, max = 10,
        ) { v -> vm.updateEmule { it.copy(powerShareSlots = v) } }
        Switch2(appText(R.string.emr_share_only_need), appText(R.string.emr_montre_chacun_seulement), e.sotn) { v -> vm.updateEmule { it.copy(sotn = v) } }
        Count(
            appText(R.string.emr_cacher_parties_trop),
            if (e.hideOvershares == 0) appText(R.string.emr_desactive_hide_overshares) else appText(R.string.emr_partie_deja_envoyee, e.hideOvershares),
            e.hideOvershares, max = 20,
        ) { v -> vm.updateEmule { it.copy(hideOvershares = v) } }
        Switch2(appText(R.string.emr_pousser_petits_fichiers), appText(R.string.emr_clients_veulent_fichier), e.pushSmallFiles) { v -> vm.updateEmule { it.copy(pushSmallFiles = v) } }
        Switch2(appText(R.string.emr_pousser_fichiers_rares), appText(R.string.emr_clients_fichier_peu), e.pushRareFiles) { v -> vm.updateEmule { it.copy(pushRareFiles = v) } }
        Count(
            appText(R.string.emr_arreter_powershare_apres),
            if (e.powerShareMaxCopies == 0) appText(R.string.emr_jamais_powershare_dure) else appText(R.string.emr_copie_complete_envoyee, e.powerShareMaxCopies),
            e.powerShareMaxCopies, max = 20,
        ) { v -> vm.updateEmule { it.copy(powerShareMaxCopies = v) } }
        Text(appText(R.string.emr_bonus_sortie_fichier, e.releaseFiles.size), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        Switch2(appText(R.string.emr_slot_nouveaux_venus), appText(R.string.emr_toutes_min_slot), e.spreadCredits) { v -> vm.updateEmule { it.copy(spreadCredits = v) } }
        Switch2(appText(R.string.emr_rembourser_abord_paybackfirst), appText(R.string.emr_ceux_ont_envoye), e.payBackFirst) { v -> vm.updateEmule { it.copy(payBackFirst = v) } }
        Switch2(appText(R.string.emr_fair_play), appText(R.string.emr_meme_fichier_prend), e.fairPlay) { v -> vm.updateEmule { it.copy(fairPlay = v) } }
        Switch2(appText(R.string.emr_recycler_slots_lents), appText(R.string.emr_client_recoit_moins), e.recycleSlowSlots) { v -> vm.updateEmule { it.copy(recycleSlowSlots = v) } }
        Count(
            appText(R.string.emr_imposer_ratio_enforce),
            if (e.enforceRatio == 0) appText(R.string.emr_desactive_conseille_reception) else appText(R.string.emr_reception_limitee_fois, e.enforceRatio),
            e.enforceRatio, max = 10,
        ) { v -> vm.updateEmule { it.copy(enforceRatio = v) } }

        Heading(appText(R.string.emr_telechargements))
        Count(appText(R.string.emr_telechargements_simultanes), if (e.maxActiveDownloads == 0) appText(R.string.emr_tous_meme_temps) else appText(R.string.emr_autres_attendent_leur), e.maxActiveDownloads, max = 20) { v ->
            vm.updateEmule { it.copy(maxActiveDownloads = v) }
        }
        Switch2(appText(R.string.emr_ajouter_pause), appText(R.string.emr_nouveaux_telechargements_attendent), e.addPaused) { v -> vm.updateEmule { it.copy(addPaused = v) } }
        Switch2(appText(R.string.emr_suivant_meme_categorie), appText(R.string.emr_quand_telechargement_finit), e.startNextInCategory) { v -> vm.updateEmule { it.copy(startNextInCategory = v) } }
        Switch2(appText(R.string.emr_priorite_automatique), appText(R.string.emr_haute_quand_fichier), e.autoPriority) { v -> vm.updateEmule { it.copy(autoPriority = v) } }
        Switch2(appText(R.string.emr_premiere_derniere_parties), appText(R.string.emr_apercu_videos_archives), e.firstLastFirst) { v -> vm.updateEmule { it.copy(firstLastFirst = v) } }
        Switch2(
            appText(R.string.emr_selection_intelligente_parties),
            appText(R.string.emr_comme_emuleai_finit),
            e.ics,
        ) { v -> vm.updateEmule { it.copy(ics = v) } }
        Clickable(appText(R.string.emr_sources_partagees_entre), fr.lillite.partage.ed2k.A4afMode.entries.getOrElse(e.a4afMode) { fr.lillite.partage.ed2k.A4afMode.AUTO }.label) { editing = "a4af" }
        Clickable(
            appText(R.string.emr_copier_aussi_fichiers),
            if (e.finishedFolder.isEmpty()) appText(R.string.emr_non_ils_restent) else android.net.Uri.parse(e.finishedFolder).lastPathSegment.orEmpty() + appText(R.string.emr_appuie_changer),
        ) { finishedPicker.launch(null) }
        if (e.finishedFolder.isNotEmpty()) TextButton({ vm.setFinishedFolder(null) }, Modifier.padding(start = 8.dp)) { Text(appText(R.string.emr_aucun_dossier_copie)) }

        Heading(appText(R.string.emr_sources))
        Clickable(appText(R.string.emr_sources_max_fichier), if (e.maxSourcesPerFile <= 0) appText(R.string.emr_illimite_aucune_source) else appText(R.string.emr_illimite, e.maxSourcesPerFile)) { editing = "srcFile" }
        Clickable(appText(R.string.emr_sources_max_tout), if (e.maxSourcesTotal <= 0) appText(R.string.emr_illimite2) else appText(R.string.emr_tous_telechargements_ensemble, e.maxSourcesTotal)) { editing = "srcTotal" }
        Switch2(appText(R.string.emr_limite_automatique), appText(R.string.emr_total_limite_seulement), e.autoHardLimit) { v -> vm.updateEmule { it.copy(autoHardLimit = v) } }
        Switch2(appText(R.string.emr_echange_sources), appText(R.string.emr_demande_autres_clients), e.sourceExchange) { v -> vm.updateEmule { it.copy(sourceExchange = v) } }
        Switch2(appText(R.string.emr_sources_reseau_local), appText(R.string.emr_accepte_adresses_privees), e.lanSources) { v -> vm.updateEmule { it.copy(lanSources = v) } }
        Clickable(
            appText(R.string.emr_abandon_sources_inutiles),
            (if (e.dropNoNeededMinutes == 0) appText(R.string.emr_sans_partie_utile) else appText(R.string.emr_sans_partie_utile2, e.dropNoNeededMinutes)) +
                (if (e.dropFullQueue) appText(R.string.emr_file_pleine) else "") + (if (e.dropRankAbove > 0) appText(R.string.emr_rang_dela, e.dropRankAbove) else ""),
        ) { editing = "drop" }
        Switch2(appText(R.string.emr_abandonner_leur_file), appText(R.string.emr_libere_place_mais), e.dropFullQueue) { v -> vm.updateEmule { it.copy(dropFullQueue = v) } }
        Switch2(appText(R.string.emr_garder_sources_entre), appText(R.string.emr_plus_recentes_fichier, e.savedSourcesPerFile), e.saveSources) { v -> vm.updateEmule { it.copy(saveSources = v) } }

        Heading(appText(R.string.emr_partage_section))
        Text(
            appText(R.string.emr_tes_telechargements_emule),
            Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        e.shareFolders.forEach { f ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(vm.shareFolderLabel(f), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton({ vm.removeShareFolder(f) }) { Text(appText(R.string.emr_retirer)) }
            }
            SharePrivacyLine(vm, f)
        }
        TextButton({ picker.launch(null) }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.emr_ajouter_dossier_partage)) }
        Switch2(appText(R.string.emr_sous_dossiers), appText(R.string.emr_partager_aussi_contenu), e.shareSubfolders, vm.shareQuestions::setSubfolders)
        Clickable(
            appText(R.string.emr_fichiers_exclus),
            (listOf(appText(R.string.emr_integres_part_tmp)) + e.shareExclude).joinToString(", "),
        ) { editing = "exclude" }
        Switch2(
            appText(R.string.emr_partager_fichiers_cours),
            appText(R.string.emr_parties_deja_verifiees),
            e.shareIncomplete,
        ) { v -> vm.updateEmule { it.copy(shareIncomplete = v) } }
        Switch2(
            appText(R.string.emr_hacher_seulement_chargeur),
            appText(R.string.emr_calcul_empreintes_aich),
            e.hashOnlyCharging,
        ) { v -> vm.updateEmule { it.copy(hashOnlyCharging = v) } }
        Count(
            appText(R.string.emr_reverifier_partages),
            appText(if (e.recheckSharedDays == 0) R.string.emr_reverifier_partages_jamais else R.string.emr_reverifier_partages_aide),
            e.recheckSharedDays,
            max = 90,
            unit = appText(R.string.emr_unite_jours),
        ) { v -> vm.updateEmule { it.copy(recheckSharedDays = v) } }
        Clickable(appText(R.string.emr_fichiers_publies_serveur), appText(R.string.emr_plus_plus_demandes, e.maxOffered)) { editing = "offered" }

        Heading(appText(R.string.emr_fichiers_stockage))
        Switch2(appText(R.string.emr_reserver_espace_ajout), appText(R.string.emr_toute_taille_prise), e.reserveSpace) { v -> vm.updateEmule { it.copy(reserveSpace = v) } }
        Clickable(appText(R.string.emr_espace_libre_minimal), appText(R.string.emr_telechargements_mettent_pause, e.minFreeMb)) { editing = "minFree" }
        Clickable(appText(R.string.emr_sauvegarde_part_met), appText(R.string.emr_toutes_min_ecrite, e.partMetMinutes)) { editing = "partMet" }

        FamilyTitle(appText(R.string.emr_securite))
        Heading(appText(R.string.emr_securite))
        Switch2(appText(R.string.emr_filtre), appText(R.string.emr_bloque_adresses_listes), e.ipFilter) { v -> vm.updateEmule { it.copy(ipFilter = v) } }
        Clickable(
            appText(R.string.emr_etat_filtre),
            appText(R.string.emr_plages_connexions_bloquees, info.ranges, info.blocked) +
                (if (e.ipFilterLastUpdate > 0) appText(R.string.emr_mis_jour) + java.text.DateFormat.getDateInstance().format(java.util.Date(e.ipFilterLastUpdate)) else "") +
                appText(R.string.emr_appuie_voir_derniers),
        ) { editing = "hits" }
        Count(appText(R.string.emr_niveau_filtre), appText(R.string.emr_plages_niveau_inferieur), e.ipFilterLevel, max = 255) { v -> vm.updateEmule { it.copy(ipFilterLevel = v) } }
        Clickable(appText(R.string.emr_adresse_liste), e.ipFilterUrl) { editing = "ipUrl" }
        Switch2(appText(R.string.emr_mise_jour_chaque), appText(R.string.emr_telecharge_liste_nouveau), e.ipFilterAutoUpdate) { v -> vm.updateEmule { it.copy(ipFilterAutoUpdate = v) } }
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ vm.updateIpFilterNow() }) { Text(appText(R.string.emr_mettre_jour_maintenant)) }
            TextButton({ ipImport.launch(arrayOf("*/*")) }) { Text(appText(R.string.emr_importer_fichier)) }
        }
        Switch2(appText(R.string.emr_filtrer_aussi_serveurs), appText(R.string.emr_serveurs_dont_adresse), e.filterServers) { v -> vm.updateEmule { it.copy(filterServers = v) } }
        Switch2(
            appText(R.string.emr_identification_securisee),
            appText(R.string.emr_prouve_signature_rsa),
            e.secureIdent,
        ) { v -> vm.updateEmule { it.copy(secureIdent = v) } }
        Clickable(appText(R.string.emr_obfuscation_protocole), obfuscationLabel(e.obfuscation)) { editing = "obfuscation" }
        Switch2(
            appText(R.string.emr_aich_reparation_parties),
            appText(R.string.emr_seuls_blocs_abimes),
            e.aich,
        ) { v -> vm.updateEmule { it.copy(aich = v) } }
        if (aich.corruptParts > 0) Text(
            appText(R.string.emr_cette_session_partie, aich.corruptParts, aich.repairedParts, fr.lillite.partage.core.Format.size(aich.savedBytes), aich.bans),
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        Count(
            appText(R.string.emr_bannir_envoyeur_donnees),
            if (e.corruptBanHours == 0) appText(R.string.emr_jamais) else appText(R.string.emr_pendant_seulement_envoye, e.corruptBanHours),
            e.corruptBanHours, max = 48, unit = " h",
        ) { v -> vm.updateEmule { it.copy(corruptBanHours = v) } }

        Heading(appText(R.string.emr_anti_leecher))
        Switch2(
            appText(R.string.emr_detecter_leechers),
            appText(R.string.emr_refuse_envoi_mods),
            e.antiLeech,
        ) { v -> vm.updateEmule { it.copy(antiLeech = v) } }
        if (e.antiLeech) {
            Switch2(appText(R.string.emr_vol_credits), appText(R.string.emr_plus_envoi_client), e.antiLeechCreditThieves) { v -> vm.updateEmule { it.copy(antiLeechCreditThieves = v) } }
            Switch2(appText(R.string.emr_clients_agressifs), appText(R.string.emr_plus_envoi_redemande), e.antiLeechAggressive) { v -> vm.updateEmule { it.copy(antiLeechAggressive = v) } }
            Count(appText(R.string.emr_duree_refus_envoi), appText(R.string.emr_pendant, e.antiLeechHours), e.antiLeechHours, max = 48, unit = " h") { v -> vm.updateEmule { it.copy(antiLeechHours = v.coerceAtLeast(1)) } }
            Clickable(appText(R.string.emr_noms_mods_bannir), if (e.antiLeechNames.isEmpty()) appText(R.string.emr_aucun_liste_integree) else e.antiLeechNames.joinToString(", ")) { editing = "leechNames" }
            Switch2(appText(R.string.emr_voleurs_pseudo), appText(R.string.emr_plus_envoi_prend), e.antiLeechNickThief) { v -> vm.updateEmule { it.copy(antiLeechNickThief = v) } }
            Switch2(appText(R.string.emr_faux_mods), appText(R.string.emr_plus_envoi_clients), e.antiLeechFakeMods) { v -> vm.updateEmule { it.copy(antiLeechFakeMods = v) } }
            Switch2(appText(R.string.emr_abus_echange_sources), appText(R.string.emr_plus_envoi_demande), e.antiLeechSxAbuse) { v -> vm.updateEmule { it.copy(antiLeechSxAbuse = v) } }
            Switch2(appText(R.string.emr_listes_strictes_sdc), appText(R.string.emr_listes_anti_profiteurs), e.antiLeechSdc) { v -> vm.updateEmule { it.copy(antiLeechSdc = v) } }
            Clickable(
                appText(R.string.emr_liste_anti_leecher),
                (if (e.antiLeechListUrl.isBlank()) appText(R.string.emr_aucune_adresse) else e.antiLeechListUrl + appText(R.string.emr_nom, e.antiLeechOnline.size)) +
                    appText(R.string.emr_nom_mod_ligne),
            ) { editing = "leechUrl" }
            if (e.antiLeechListUrl.isNotBlank()) TextButton({ vm.updateAntiLeechList() }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.emr_mettre_jour_maintenant)) }
            Text(appText(R.string.emr_jamais_banni_tes), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
        Clickable(
            appText(R.string.emr_liste_blanche),
            if (e.ipWhitelist.isEmpty()) appText(R.string.emr_aucune_adresses_jamais) else e.ipWhitelist.joinToString(", "),
        ) { editing = "whitelist" }
        Clickable(
            appText(R.string.emr_filtre_fixe),
            if (e.ipStaticBlock.isEmpty()) appText(R.string.emr_aucun_plages_bloquees) else e.ipStaticBlock.joinToString(", "),
        ) { editing = "staticBlock" }
        Clickable(appText(R.string.emr_clients_bannis), if (banCount == 0) appText(R.string.emr_aucun) else appText(R.string.emr_client_appuie_voir, banCount)) { editing = "bans" }

        Heading("VPN")
        Clickable(
            appText(R.string.emr_vpn_guard),
            (if (e.vpnGuardCountries.isEmpty()) appText(R.string.emr_desactive) else appText(R.string.emr_emule_arrete_ton) + e.vpnGuardCountries.joinToString(", ")) +
                appText(R.string.emr_mets_ton_propre),
        ) { editing = "guard" }
        Switch2(
            appText(R.string.emr_port_hasard_chaque),
            appText(R.string.emr_nouveau_port_chaque),
            e.randomPort,
        ) { v -> vm.updateEmule { it.copy(randomPort = v) } }
        Switch2(
            appText(R.string.emr_lancast_meme),
            appText(R.string.emr_autres_telephones_partage),
            e.lanCast,
        ) { v -> vm.updateEmule { it.copy(lanCast = v) } }
        Clickable(
            appText(R.string.emr_proxy_socks),
            (e.proxy.ifBlank { appText(R.string.emr_aucun) }) + (if (e.proxyUser.isNotEmpty()) appText(R.string.emr_identifiant, e.proxyUser) else "") +
                appText(R.string.emr_connexions_sortantes_serveurs),
        ) { editing = "proxy" }
        if (e.proxy.isNotBlank()) {
            Clickable(appText(R.string.emr_identifiant_proxy), e.proxyUser.ifBlank { appText(R.string.emr_aucun) }) { editing = "proxyUser" }
            Clickable(appText(R.string.emr_mot_passe_proxy), if (e.proxyPassword.isEmpty()) appText(R.string.emr_aucun) else "••••••") { editing = "proxyPass" }
        }
        Switch2(
            appText(R.string.emr_lier_emule_vpn),
            appText(R.string.emr_toutes_connexions_emule),
            e.vpnOnly,
        ) { v -> vm.updateEmule { it.copy(vpnOnly = v) } }
        if (e.vpnOnly) Clickable(
            appText(R.string.emr_interface_vpn),
            (e.vpnInterface.ifBlank { appText(R.string.emr_automatique_vpn_actif) }) + appText(R.string.emr_adresse) + (vm.engines.vpnAddress()?.hostAddress ?: appText(R.string.emr_aucun_vpn_actif)),
        ) { editing = "vpnIface" }
        Clickable(appText(R.string.emr_redirection_port_vpn), fwd.label + "\n" + fwd.help + appText(R.string.emr_appuie_changer)) {
            vm.updateEmule { it.copy(vpnForward = (it.vpnForward + 1) % fr.lillite.partage.ed2k.VpnForwardMode.entries.size) }
        }
        if (fwd == fr.lillite.partage.ed2k.VpnForwardMode.NAT_PMP) {
            Clickable(appText(R.string.emr_passerelle_nat_pmp), e.vpnGateway.ifBlank { appText(R.string.emr_celle_vpn_actif) } + appText(R.string.emr_proton)) { editing = "vpnGw" }
        }
        if (fwd == fr.lillite.partage.ed2k.VpnForwardMode.FIXED) {
            Clickable(appText(R.string.emr_port_redirige_tcp), if (e.vpnFixedTcp == 0) appText(R.string.emr_indiquer) else e.vpnFixedTcp.toString()) { editing = "vpnTcp" }
            Clickable(appText(R.string.emr_port_redirige_udp), if (e.vpnFixedUdp == 0) appText(R.string.emr_meme_tcp) else e.vpnFixedUdp.toString()) { editing = "vpnUdp" }
        }
        if (fwd != fr.lillite.partage.ed2k.VpnForwardMode.NONE) {
            // CX-60: the VPN's single forwarded port goes to one network
            val target = fr.lillite.partage.ed2k.VpnPortFor.entries.getOrElse(e.vpnForwardFor) { fr.lillite.partage.ed2k.VpnPortFor.EMULE }
            val targetName = stringResource(
                when (target) {
                    fr.lillite.partage.ed2k.VpnPortFor.EMULE -> R.string.cx_vpn_for_emule
                    fr.lillite.partage.ed2k.VpnPortFor.BITTORRENT -> R.string.cx_vpn_for_bittorrent
                    fr.lillite.partage.ed2k.VpnPortFor.I2P -> R.string.cx_vpn_for_i2p
                },
            )
            Clickable(stringResource(R.string.cx_vpn_for_title), stringResource(R.string.cx_vpn_for_help, targetName)) {
                vm.updateEmule { it.copy(vpnForwardFor = (it.vpnForwardFor + 1) % fr.lillite.partage.ed2k.VpnPortFor.entries.size) }
            }
            val st = remember(editing, e.vpnForward) { vm.vpnForwardStatus() }
            val elsewhere = stringResource(R.string.cx_vpn_for_listening, st.message, targetName, st.tcp)
            Text(
                when {
                    !vm.vpnUp() -> appText(R.string.emr_aucun_vpn_actif2)
                    st.ok && target != fr.lillite.partage.ed2k.VpnPortFor.EMULE -> elsewhere
                    st.ok -> appText(R.string.emr_emule_ecoute_tcp, st.message, st.tcp, st.udp) + (st.publicAddress?.let { appText(R.string.emr_adresse_publique, it) } ?: "") +
                        appText(R.string.emr_lance_test_port)
                    st.message.isNotEmpty() -> st.message
                    else -> appText(R.string.emr_verification_prochain_passage)
                },
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
            )
        }

        Heading(appText(R.string.emr_identite))
        Text(
            appText(R.string.emr_ton_hash_utilisateur),
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ idExport.launch("identite-emule.txt") }) { Text(appText(R.string.emr_exporter)) }
            TextButton({ idImport.launch(arrayOf("text/*", "application/octet-stream")) }) { Text(appText(R.string.emr_importer)) }
        }

        Heading(appText(R.string.emr_pays))
        Switch2(appText(R.string.emr_drapeaux), appText(R.string.emr_drapeau_pays_devant), e.flags) { v ->
            vm.updateEmule { it.copy(flags = v) }
        }
        if (e.flags) {
            val geo = remember(editing, e.flags) { vm.geoIpInfo() }
            Clickable(appText(R.string.emr_base_pays), appText(R.string.emr_mise_jour_chaque2, geo, fr.lillite.partage.ed2k.GeoIp.CREDIT)) { vm.updateGeoIp() }
            Clickable(appText(R.string.emr_importer_base), appText(R.string.emr_fichier_csv_debut)) { geoImport.launch(arrayOf("*/*")) }
        }

        FamilyTitle(appText(R.string.emr_automatisation))
        Heading(appText(R.string.emr_notifications))
        Switch2(appText(R.string.emr_telechargement_termine), appText(R.string.emr_notification_chaque_fichier), e.notifyFinished) { v -> vm.updateEmule { it.copy(notifyFinished = v) } }
        Switch2(appText(R.string.emr_haute_perdue), appText(R.string.emr_previent_quand_serveur), e.notifyHighIdLost) { v -> vm.updateEmule { it.copy(notifyHighIdLost = v) } }
        Switch2(appText(R.string.emr_serveur_perdu), appText(R.string.emr_previent_quand_connexion), e.notifyServerLost) { v -> vm.updateEmule { it.copy(notifyServerLost = v) } }
        Switch2(appText(R.string.emr_espace_presque_plein), appText(R.string.emr_previent_sous_libres), e.notifyDiskLow) { v -> vm.updateEmule { it.copy(notifyDiskLow = v) } }

        Heading(appText(R.string.emr_communaute))
        Clickable(
            appText(R.string.emr_peut_voir_mes),
            listOf(appText(R.string.emr_personne), appText(R.string.emr_mes_amis_seulement), appText(R.string.emr_tout_monde))[e.showShared.coerceIn(0, 2)] + appText(R.string.emr_appuie_changer),
        ) { vm.updateEmule { it.copy(showShared = (it.showShared + 1) % 3) } }
        Switch2(appText(R.string.emr_messages), appText(R.string.emr_autres_clients_peuvent), e.messages) { v -> vm.updateEmule { it.copy(messages = v) } }
        if (e.messages) {
            Switch2(appText(R.string.emr_amis_seulement), appText(R.string.emr_ignore_messages_ceux), e.messagesFriendsOnly) { v -> vm.updateEmule { it.copy(messagesFriendsOnly = v) } }
            if (!e.messagesFriendsOnly) Switch2(appText(R.string.emr_captcha), appText(R.string.emr_inconnu_recopie_quelques), e.chatCaptcha) { v -> vm.updateEmule { it.copy(chatCaptcha = v) } }
            Switch2(appText(R.string.emr_filtre_anti_spam), appText(R.string.emr_inconnu_repondu_peut), e.spamFilter) { v -> vm.updateEmule { it.copy(spamFilter = v) } }
            if (e.spamFilter) Clickable(appText(R.string.emr_mots_spam_plus), if (e.spamWords.isEmpty()) appText(R.string.emr_aucun_liste_integree) else e.spamWords.joinToString(", ")) { editing = "spamWords" }
            Switch2(appText(R.string.emr_accuses_lecture), appText(R.string.emr_tes_correspondants_partage), e.readReceipts) { v -> vm.updateEmule { it.copy(readReceipts = v) } }
            Switch2(appText(R.string.emr_filtre_apprend), appText(R.string.emr_chaque_spam_spam), e.spamLearning) { v -> vm.updateEmule { it.copy(spamLearning = v) } }
            if (e.spamLearning) {
                val counts = remember(editing) { vm.learnedCounts() }
                Clickable(appText(R.string.emr_repartir_zero), appText(R.string.emr_appris_spams_messages, counts.first, counts.second)) { vm.resetLearning() }
            }
            Switch2(appText(R.string.emr_pieges_spammeurs), appText(R.string.emr_lettres_deguisees_caracteres), e.spamTraps) { v -> vm.updateEmule { it.copy(spamTraps = v) } }
            Count(appText(R.string.emr_garder_dossier_spam), appText(R.string.emr_messages_retenus_sont, e.spamDays), e.spamDays, max = 365, unit = appText(R.string.emr_unite_jours)) { v -> vm.updateEmule { it.copy(spamDays = v.coerceAtLeast(1)) } }
            Switch2(appText(R.string.emr_liste_spammeurs_partagee), appText(R.string.emr_spammeurs_signales_sont), e.sharedSpamList) { v -> vm.updateEmule { it.copy(sharedSpamList = v) } }
            Switch2(appText(R.string.emr_resume_dossier_spam), appText(R.string.emr_notification_jour_plus), e.spamDigest) { v -> vm.updateEmule { it.copy(spamDigest = v) } }
            Switch2(appText(R.string.emr_message_absence), appText(R.string.emr_reponse_automatique_fois), e.away) { v -> vm.updateEmule { it.copy(away = v) } }
            if (e.away) Clickable(appText(R.string.emr_texte_absence), e.awayText) { editing = "awayText" }
            Switch2(appText(R.string.emr_pieces_jointes_automatiques), appText(R.string.emr_fichiers_envoyes_ami), e.autoAttachments) { v -> vm.updateEmule { it.copy(autoAttachments = v) } }
            Switch2(appText(R.string.emr_savoir_quels_amis), appText(R.string.emr_contacte_discretement_tes), e.probeFriends) { v -> vm.updateEmule { it.copy(probeFriends = v) } }
            Clickable(appText(R.string.emr_reponses_rapides), e.quickReplies.joinToString(" · ").ifEmpty { appText(R.string.emr_aucune) }) { editing = "quickReplies" }
            Switch2(appText(R.string.emr_messages_caches_ecran), appText(R.string.emr_notification_montre_nouveau), prefs.privateLockScreen) { v -> vm.update { it.copy(privateLockScreen = v) } }
        }

        Heading(appText(R.string.emr_chat_irc))
        Switch2(
            appText(R.string.emr_chat_irc),
            appText(R.string.emr_onglet_irc_emule),
            e.ircEnabled,
        ) { v -> vm.updateEmule { it.copy(ircEnabled = v) } }
        if (e.ircEnabled) {
            Clickable(appText(R.string.emr_serveur_irc), "${e.ircServer}:${e.ircPort}" + if (e.ircTls) " (TLS)" else "") { editing = "ircServer" }
            Switch2(appText(R.string.emr_connexion_chiffree_tls), appText(R.string.emr_port_souvent_tls), e.ircTls) { v -> vm.updateEmule { it.copy(ircTls = v) } }
            Clickable(appText(R.string.emr_pseudo_irc), e.ircNick.ifBlank { appText(R.string.emr_meme_emule, e.nickname) }) { editing = "ircNick" }
            Clickable(appText(R.string.emr_salons_rejoints_connexion), e.ircChannels.joinToString(", ").ifEmpty { appText(R.string.emr_aucun) }) { editing = "ircChannels" }
            Switch2(appText(R.string.emr_arrivees_departs), appText(R.string.emr_affiche_entre_sort), e.ircShowJoins) { v -> vm.updateEmule { it.copy(ircShowJoins = v) } }
        }

        FamilyTitle(appText(R.string.emr_avance))
        Heading(appText(R.string.emr_avance))
        Clickable(appText(R.string.emr_tampon_ecriture_disque), appText(R.string.emr_moins_ecritures_plus, e.diskBufferMb)) { editing = "diskBuf" }
        Clickable(appText(R.string.emr_taille_max_paquets), appText(R.string.emr_octets_traversee_nat, e.udpPacketSize)) { editing = "udpPacket" }
        Clickable(appText(R.string.emr_demande_sources_serveurs), appText(R.string.emr_toutes_min_fichier, e.serverSourcesMinutes)) { editing = "srvSrc" }
        Clickable(appText(R.string.emr_echange_sources_client), appText(R.string.emr_toutes_min_jamais, e.clientSourcesMinutes)) { editing = "cliSrc" }
        Clickable(appText(R.string.emr_pseudo_affiche), e.nickname.ifBlank { "Partage P2P" }) { editing = "nick" }
        Clickable(appText(R.string.emr_mod_affiche_autres), fr.lillite.partage.ed2k.ModName.shown(e.modShown)) { editing = "modShown" }
        }
        Spacer(Modifier.height(24.dp))
    }
    }

    when (editing) {
        "urls" -> ListEditor(
            appText(R.string.emr_annuaires_serveurs),
            appText(R.string.emr_adresse_ligne_fichiers),
            e.listUrls,
            reset = ServerList.DEFAULT_URLS,
            close = { editing = null },
        ) { l -> vm.updateEmule { it.copy(listUrls = l.filter { u -> u.startsWith("http://") || u.startsWith("https://") }) } }
        "exclude" -> ListEditor(
            appText(R.string.emr_fichiers_exclus),
            appText(R.string.emr_motif_ligne_remplace),
            e.shareExclude,
            reset = emptyList(),
            close = { editing = null },
        ) { l -> vm.updateEmule { it.copy(shareExclude = l) }; vm.rescanShared() }
        "downWifi" -> NumberEditor(appText(R.string.emr_limite_reception), appText(R.string.emr_sans_limite), e.downloadLimitWifi, { editing = null }) { v -> vm.updateEmule { it.copy(downloadLimitWifi = v.coerceAtLeast(0)) } }
        "downMobile" -> NumberEditor(appText(R.string.emr_limite_reception_donnees), appText(R.string.emr_sans_limite), e.downloadLimitMobile, { editing = null }) { v -> vm.updateEmule { it.copy(downloadLimitMobile = v.coerceAtLeast(0)) } }
        "pingTol" -> NumberEditor(appText(R.string.emr_tolerance_latence), appText(R.string.emr_entre_plus_bas), e.pingTolerance, { editing = null }) { v -> vm.updateEmule { it.copy(pingTolerance = v.coerceIn(10, 2_000)) } }
        "schedule" -> ScheduleDialog(e.schedule, { editing = null }) { l -> vm.updateEmule { it.copy(schedule = l) } }
        "lineDown" -> NumberEditor(appText(R.string.emr_capacite_ligne_reception), appText(R.string.emr_mesuree_test_debit), e.lineDownKb, { editing = "lineUp" }) { v -> vm.updateEmule { it.copy(lineDownKb = v.coerceAtLeast(0)) } }
        "lineUp" -> NumberEditor(appText(R.string.emr_capacite_ligne_envoi), appText(R.string.emr_mesuree_test_debit), e.lineUpKb, { editing = null }) { v -> vm.updateEmule { it.copy(lineUpKb = v.coerceAtLeast(0)) } }
        "limitWifi" -> NumberEditor(appText(R.string.emr_limite_envoi), appText(R.string.emr_sans_limite), e.uploadLimitWifi, { editing = null }) { v -> vm.updateEmule { it.copy(uploadLimitWifi = v) } }
        "limitMobile" -> NumberEditor(appText(R.string.emr_limite_envoi_donnees), appText(R.string.emr_sans_limite), e.uploadLimitMobile, { editing = null }) { v -> vm.updateEmule { it.copy(uploadLimitMobile = v) } }
        "srcFile" -> NumberEditor(appText(R.string.emr_sources_max_fichier), appText(R.string.emr_illimite_conseille_source), e.maxSourcesPerFile, { editing = null }) { v ->
            vm.updateEmule { it.copy(maxSourcesPerFile = if (v <= 0) 0 else v.coerceAtLeast(10)) }
        }
        "srcTotal" -> NumberEditor(appText(R.string.emr_sources_max_tout), appText(R.string.emr_illimite_conseille_source2), e.maxSourcesTotal, { editing = null }) { v ->
            vm.updateEmule { it.copy(maxSourcesTotal = if (v <= 0) 0 else v.coerceAtLeast(100)) }
        }
        "drop" -> NumberEditor(
            appText(R.string.emr_sans_partie_utile3),
            appText(R.string.emr_jamais_abandonner_rang),
            e.dropNoNeededMinutes, { editing = "dropRank" },
        ) { v -> vm.updateEmule { it.copy(dropNoNeededMinutes = v.coerceIn(0, 1_440)) } }
        "dropRank" -> NumberEditor(appText(R.string.emr_abandonner_dela_rang), appText(R.string.emr_source_dela_rang), e.dropRankAbove, { editing = null }) { v -> vm.updateEmule { it.copy(dropRankAbove = v.coerceIn(0, 100_000)) } }
        "a4af" -> AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(appText(R.string.emr_sources_partagees)) },
            text = {
                Column {
                    Text(appText(R.string.emr_source_plusieurs_tes), style = MaterialTheme.typography.bodySmall)
                    fr.lillite.partage.ed2k.A4afMode.entries.forEach { m ->
                        Row(Modifier.fillMaxWidth().clickable { vm.updateEmule { it.copy(a4afMode = m.ordinal) }; editing = null }, verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.RadioButton(e.a4afMode == m.ordinal, { vm.updateEmule { it.copy(a4afMode = m.ordinal) }; editing = null })
                            Text(m.label)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ editing = null }) { Text(appText(R.string.emr_fermer)) } },
        )
        "kadResults" -> NumberEditor(appText(R.string.emr_reponses_max_recherche), appText(R.string.emr_toutes_conseille_sinon), e.kadMaxResults, { editing = null }) { v ->
            vm.updateEmule { it.copy(kadMaxResults = if (v <= 0) 0 else v.coerceAtLeast(10)) }
        }
        "kadNodes" -> ListEditor(
            appText(R.string.emr_adresses_nodes_dat),
            appText(R.string.emr_ligne_essayees_ordre),
            e.kadNodesUrls, fr.lillite.partage.ed2k.Ed2kEngine.DEFAULT_NODES_URLS,
            close = { editing = null },
        ) { l -> vm.updateEmule { it.copy(kadNodesUrls = l.filter { u -> u.startsWith("http://") || u.startsWith("https://") }) } }
        "queue" -> NumberEditor(appText(R.string.emr_taille_file_attente), appText(R.string.emr_nombre_clients_emule), e.maxQueue, { editing = null }) { v -> vm.updateEmule { it.copy(maxQueue = v.coerceIn(10, 20_000)) } }
        "awayText" -> TextEditor(appText(R.string.emr_texte_absence), appText(R.string.emr_envoye_fois_jour), e.awayText, { editing = null }) { v ->
            vm.updateEmule { it.copy(awayText = v.trim().take(fr.lillite.partage.ed2k.Community.MAX_MESSAGE)) }
        }
        "quickReplies" -> ListEditor(
            appText(R.string.emr_reponses_rapides), appText(R.string.emr_reponse_ligne_proposee), e.quickReplies, fr.lillite.partage.EmuleSettings().quickReplies, { editing = null },
        ) { v -> vm.updateEmule { it.copy(quickReplies = v.map { r -> r.trim() }.filter { r -> r.isNotEmpty() }.take(20)) } }
        "spamWords" -> ListEditor(
            appText(R.string.emr_mots_spam), appText(R.string.emr_mot_expression_ligne), e.spamWords, emptyList(), { editing = null },
        ) { v -> vm.updateEmule { it.copy(spamWords = v) } }
        "whitelist" -> ListEditor(
            appText(R.string.emr_liste_blanche), appText(R.string.emr_adresse_ligne_jamais),
            e.ipWhitelist, emptyList(), { editing = null },
        ) { v -> vm.updateEmule { it.copy(ipWhitelist = v.filter { l -> fr.lillite.partage.ed2k.IpRanges.parse(l) != null }) } }
        "staticBlock" -> ListEditor(
            appText(R.string.emr_filtre_fixe), appText(R.string.emr_adresse_ligne_toujours),
            e.ipStaticBlock, emptyList(), { editing = null },
        ) { v -> vm.updateEmule { it.copy(ipStaticBlock = v.filter { l -> fr.lillite.partage.ed2k.IpRanges.parse(l) != null }) } }
        "leechUrl" -> TextEditor(appText(R.string.emr_liste_anti_leecher), appText(R.string.emr_adresse_https_fichier), e.antiLeechListUrl, { editing = null }) { v ->
            if (v.isBlank() || v.startsWith("https://") || v.startsWith("http://")) vm.updateEmule { it.copy(antiLeechListUrl = v.trim(), antiLeechListUpdated = 0) }
        }
        "ircServer" -> TextEditor(appText(R.string.emr_serveur_irc), appText(R.string.emr_hote_port, fr.lillite.partage.ed2k.IrcConfig.DEFAULT_SERVER), "${e.ircServer}:${e.ircPort}", { editing = null }) { v ->
            val host = v.substringBeforeLast(':').trim()
            val port = v.substringAfterLast(':', "").trim().toIntOrNull()?.takeIf { it in 1..65_535 } ?: e.ircPort
            if (host.isNotEmpty()) vm.updateEmule { it.copy(ircServer = host, ircPort = port) }
        }
        "ircNick" -> TextEditor(appText(R.string.emr_pseudo_irc), appText(R.string.emr_pseudo_irc_aide), e.ircNick, { editing = null }) { v -> vm.updateEmule { it.copy(ircNick = fr.lillite.partage.ed2k.IrcClient.clean(v)) } }
        "ircChannels" -> TextEditor(appText(R.string.emr_salons_rejoindre), appText(R.string.emr_separes_virgules_emule), e.ircChannels.joinToString(", "), { editing = null }) { v ->
            vm.updateEmule { it.copy(ircChannels = v.split(',', ' ').map { c -> c.trim() }.filter { c -> c.length > 1 }.map { c -> if (c.startsWith("#") || c.startsWith("&")) c else "#$c" }.distinct().take(20)) }
        }
        "proxy" -> TextEditor(appText(R.string.emr_proxy_socks), appText(R.string.emr_hote_port_vide), e.proxy, { editing = null }) { v ->
            vm.updateEmule { it.copy(proxy = v.trim()) }
        }
        "proxyUser" -> TextEditor(appText(R.string.emr_identifiant_proxy), appText(R.string.emr_vide_proxy_demande), e.proxyUser, { editing = null }) { v -> vm.updateEmule { it.copy(proxyUser = v.trim()) } }
        "proxyPass" -> TextEditor(appText(R.string.emr_mot_passe_proxy), appText(R.string.emr_garde_telephone_seulement), e.proxyPassword, { editing = null }) { v -> vm.updateEmule { it.copy(proxyPassword = v) } }
        "guard" -> TextEditor(appText(R.string.emr_vpn_guard), appText(R.string.emr_codes_pays_deux), e.vpnGuardCountries.joinToString(", "), { editing = null }) { v ->
            vm.updateEmule { it.copy(vpnGuardCountries = v.split(',', ' ', ';').map { c -> c.trim().uppercase() }.filter { c -> c.length == 2 && c.all(Char::isLetter) }.toSet()) }
        }
        "leechNames" -> ListEditor(
            appText(R.string.emr_noms_mods_bannir2), appText(R.string.emr_mot_ligne_lettres),
            e.antiLeechNames, emptyList(), { editing = null },
        ) { v -> vm.updateEmule { it.copy(antiLeechNames = v) } }
        "offered" -> NumberEditor(appText(R.string.emr_fichiers_publies_serveur), appText(R.string.emr_emule_publie_jusqu), e.maxOffered, { editing = null }) { v -> vm.updateEmule { it.copy(maxOffered = v.coerceIn(0, 20_000)) } }
        "ipUrl" -> TextEditor(appText(R.string.emr_adresse_liste), appText(R.string.emr_fichier_ipfilter_dat), e.ipFilterUrl, { editing = null }) { v ->
            if (v.startsWith("http://") || v.startsWith("https://")) vm.updateEmule { it.copy(ipFilterUrl = v) }
        }
        "vpnGw" -> TextEditor(appText(R.string.emr_passerelle_nat_pmp2), appText(R.string.emr_adresse_ipv_passerelle), e.vpnGateway, { editing = null }) { v ->
            vm.updateEmule { it.copy(vpnGateway = v.trim()) }
        }
        "vpnTcp" -> NumberEditor(appText(R.string.emr_port_redirige_tcp), appText(R.string.emr_port_ton_vpn), e.vpnFixedTcp, { editing = null }) { v -> vm.updateEmule { it.copy(vpnFixedTcp = v.coerceIn(0, 65_535)) } }
        "recommended" -> RecommendedDialog(vm) { editing = null }
        "profile" -> androidx.compose.material3.AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(appText(R.string.emr_profil_emule)) },
            text = {
                Column {
                    Column(Modifier.fillMaxWidth().clickable { vm.applyEmuleAuto(); editing = null }.padding(vertical = 8.dp)) {
                        Text(appText(R.string.emr_automatique_conseille) + if (e.profileAuto) appText(R.string.emr_actuel) else "", style = MaterialTheme.typography.titleMedium)
                        Text(
                            appText(R.string.emr_appli_choisit_telephone) +
                                vm.emuleAutoChoice().let { "${it.profile.shownLabel}. ${it.shownReason}" },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    fr.lillite.partage.EmuleProfile.entries.forEach { p ->
                        Column(Modifier.fillMaxWidth().clickable { vm.applyEmuleProfile(p); editing = null }.padding(vertical = 8.dp)) {
                            Text(p.shownLabel + if (p.name == e.profile && !e.profileAuto) appText(R.string.emr_actuel) else "", style = MaterialTheme.typography.titleMedium)
                            Text(p.shownHelp, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text(appText(R.string.emr_tes_dossiers_listes), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton({ editing = null }) { Text(appText(R.string.emr_fermer)) } },
        )
        "tcpPort" -> NumberEditor(appText(R.string.emr_port_tcp), appText(R.string.emr_pense_rediriger_box), e.tcpPort, { editing = null }) { v -> if (v in 1024..65_535) vm.updateEmule { it.copy(tcpPort = v) } }
        "udpPort" -> NumberEditor(appText(R.string.emr_port_udp), appText(R.string.emr_tcp3), e.udpPort, { editing = null }) { v -> if (v == 0 || v in 1024..65_535) vm.updateEmule { it.copy(udpPort = v) } }
        "maxConn" -> NumberEditor(appText(R.string.emr_connexions_max), appText(R.string.emr_seul_vrai_garde), e.maxConnections, { editing = null }) { v -> vm.updateEmule { it.copy(maxConnections = v.coerceIn(20, 10_000)) } }
        "newConn" -> NumberEditor(appText(R.string.emr_nouvelles_connexions), appText(R.string.emr_trop_coup_sature), e.newConnectionsPer5s, { editing = null }) { v ->
            vm.updateEmule { it.copy(newConnectionsPer5s = v.coerceIn(5, Ed2kOptions.MAX_CONNECTIONS_PER_SECOND * 5)) }
        }
        "halfOpen" -> NumberEditor(appText(R.string.emr_connexions_semi_ouvertes), appText(R.string.emr_cinq_a_mille), e.halfOpen, { editing = null }) { v ->
            vm.updateEmule { it.copy(halfOpen = v.coerceIn(5, Ed2kOptions.MAX_HALF_OPEN)) }
        }
        "timeouts" -> NumberEditor(appText(R.string.emr_delai_ouverture_connexion), appText(R.string.emr_secondes_delai_inactivite), e.connectTimeout, { editing = null }) { v ->
            vm.updateEmule { it.copy(connectTimeout = v.coerceIn(5, 120), idleTimeout = (v + 10).coerceIn(10, 600)) }
        }
        "altPct" -> NumberEditor(appText(R.string.emr_part_debits_alternatifs), appText(R.string.emr_un_a_cent), e.altPercent, { editing = null }) { v -> vm.updateEmule { it.copy(altPercent = v.coerceIn(1, 100)) } }
        "roaming" -> NumberEditor(appText(R.string.emr_limite_reception_itinerance), appText(R.string.emr_sans_limite_envoi), e.downloadLimitRoaming, { editing = null }) { v ->
            vm.updateEmule { it.copy(downloadLimitRoaming = v.coerceAtLeast(0), uploadLimitRoaming = if (v <= 0) 0 else (v / 20).coerceAtLeast(1)) }
        }
        "quota" -> NumberEditor(appText(R.string.emr_quota_donnees_mobiles), appText(R.string.emr_mois_aucun_quota), e.mobileQuotaMb, { editing = null }) { v -> vm.updateEmule { it.copy(mobileQuotaMb = v.coerceAtLeast(0)) } }
        "minFree" -> NumberEditor(appText(R.string.emr_espace_libre_minimal), appText(R.string.emr_jamais_pause), e.minFreeMb, { editing = null }) { v -> vm.updateEmule { it.copy(minFreeMb = v.coerceAtLeast(0)) } }
        "partMet" -> NumberEditor(appText(R.string.emr_sauvegarde_part_met), appText(R.string.emr_minutes), e.partMetMinutes, { editing = null }) { v -> vm.updateEmule { it.copy(partMetMinutes = v.coerceIn(1, 60)) } }
        "diskBuf" -> NumberEditor(appText(R.string.emr_tampon_ecriture_disque), appText(R.string.emr_mo_quatre_a), e.diskBufferMb, { editing = null }) { v -> vm.updateEmule { it.copy(diskBufferMb = v.coerceIn(4, 256)) } }
        "udpPacket" -> NumberEditor(appText(R.string.emr_taille_max_paquets), appText(R.string.emr_octets), e.udpPacketSize, { editing = null }) { v -> vm.updateEmule { it.copy(udpPacketSize = v.coerceIn(576, 1_472)) } }
        "srvSrc" -> NumberEditor(appText(R.string.emr_demande_sources_serveurs), appText(R.string.emr_minutes_moins), e.serverSourcesMinutes, { editing = null }) { v -> vm.updateEmule { it.copy(serverSourcesMinutes = v.coerceAtLeast(14)) } }
        "cliSrc" -> NumberEditor(appText(R.string.emr_echange_sources_client), appText(R.string.emr_minutes_moins2), e.clientSourcesMinutes, { editing = null }) { v -> vm.updateEmule { it.copy(clientSourcesMinutes = v.coerceAtLeast(40)) } }
        "nick" -> TextEditor(appText(R.string.emr_pseudo_affiche), appText(R.string.emr_nom_voient_autres), e.nickname, { editing = null }) { v -> vm.updateEmule { it.copy(nickname = v.trim().take(50)) } }
        "modShown" -> TextEditor(
            appText(R.string.emr_mod_affiche),
            appText(R.string.emr_lettres_chiffres_espaces),
            fr.lillite.partage.ed2k.ModName.shown(e.modShown), { editing = null },
            problem = { v ->
                when {
                    v.isEmpty() -> null
                    v.length > 50 -> appText(R.string.emr_caracteres_plus)
                    v.contains("emule", ignoreCase = true) -> appText(R.string.emr_emule_interdit)
                    !fr.lillite.partage.ed2k.ModName.accepted(v) -> appText(R.string.emr_nom_refuse_anti)
                    else -> null
                }
            },
        ) { v -> vm.updateEmule { it.copy(modShown = v.ifEmpty { fr.lillite.partage.ed2k.ModName.DEFAULT }) } }
        "natPort" -> NumberEditor(appText(R.string.emr_port_udp_traversee), appText(R.string.emr_port_tcp2), e.linkNatPort, { editing = null }) { v -> vm.updateEmule { it.copy(linkNatPort = v.coerceIn(0, 65_535)) } }
        "stun" -> TextEditor(appText(R.string.emr_serveurs_stun), appText(R.string.emr_hote_port_separes), e.stunServers.joinToString(", "), { editing = null }) { v ->
            vm.updateEmule { it.copy(stunServers = v.split(',', ' ', '\n').map { s -> s.trim() }.filter { s -> s.contains(':') }.take(8)) }
        }
        "vpnUdp" -> NumberEditor(appText(R.string.emr_port_redirige_udp), appText(R.string.emr_meme_tcp2), e.vpnFixedUdp, { editing = null }) { v -> vm.updateEmule { it.copy(vpnFixedUdp = v.coerceIn(0, 65_535)) } }
        "vpnIface" -> TextEditor(appText(R.string.emr_interface_vpn), appText(R.string.emr_nom_interface_tun), e.vpnInterface, { editing = null }) { v ->
            vm.updateEmule { it.copy(vpnInterface = v) }
        }
        "obfuscation" -> AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(appText(R.string.emr_obfuscation_protocole)) },
            text = {
                Column {
                    Text(appText(R.string.emr_chiffre_echanges_emule), style = MaterialTheme.typography.bodySmall)
                    (0..3).forEach { m ->
                        Row(Modifier.fillMaxWidth().clickable { vm.updateEmule { it.copy(obfuscation = m) }; editing = null }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.RadioButton(e.obfuscation == m, { vm.updateEmule { it.copy(obfuscation = m) }; editing = null })
                            Text(obfuscationLabel(m), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ editing = null }) { Text(appText(R.string.emr_fermer)) } },
        )
        "hits" -> AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(appText(R.string.emr_derniers_blocages)) },
            text = {
                val hits = vm.ipFilterHits()
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (hits.isEmpty()) Text(appText(R.string.emr_aucun_blocage_instant))
                    hits.take(100).forEach { h ->
                        Text("${java.text.DateFormat.getTimeInstance().format(java.util.Date(h.at))} · ${h.address} · ${h.reason}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton({ editing = null }) { Text(appText(R.string.emr_fermer)) } },
        )
        "bans" -> {
            var list by remember { mutableStateOf(vm.bans()) }
            AlertDialog(
                onDismissRequest = { editing = null },
                title = { Text(appText(R.string.emr_clients_bannis)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        if (list.isEmpty()) Text(appText(R.string.emr_aucun_client_banni))
                        list.forEach { b ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(b.name, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        listOfNotNull(
                                            b.address,
                                            b.reason,
                                            if (b.uploadOnly) appText(R.string.emr_envoi_refuse_telechargement) else null,
                                            if (b.until == 0L) appText(R.string.emr_definitif) else appText(R.string.emr_jusqu) +
                                                java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(b.until)),
                                        ).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                TextButton({ vm.unban(b.key); list = list - b }) { Text(appText(R.string.emr_lever)) }
                            }
                        }
                    }
                },
                confirmButton = { TextButton({ editing = null }) { Text(appText(R.string.emr_fermer)) } },
                dismissButton = { if (list.isNotEmpty()) TextButton({ vm.clearBans(); list = emptyList() }) { Text(appText(R.string.emr_tout_lever)) } },
            )
        }
        "blocked" -> ListEditor(
            appText(R.string.emr_serveurs_bloques),
            appText(R.string.emr_nom_adresse_ligne),
            e.blockedServers,
            reset = emptyList(),
            close = { editing = null },
        ) { l -> vm.updateEmule { it.copy(blockedServers = l) } }
    }
}

private fun networkModeLabel(m: Int) = when (m) {
    1 -> appText(R.string.emr_seulement)
    2 -> appText(R.string.emr_donnees_mobiles_seulement)
    else -> appText(R.string.emr_donnees_mobiles_autorisees)
}

/**
 * OA-42: under the simple mode, the advanced technical settings that differ from the recommended
 * value, each with its value, the « modifié » mark and « Revenir au défaut ».
 */
@Composable
private fun ChangedAdvanced(vm: MainViewModel, e: fr.lillite.partage.EmuleSettings, recommended: fr.lillite.partage.EmuleSettings) {
    val changed = remember(e, recommended) { fr.lillite.partage.nav.SettingLevels.emuleChanged(e, recommended) }
    if (changed.isEmpty()) return
    val values = remember(e) { fr.lillite.partage.EmuleSettingsCatalog.values(e) }
    val base = remember(recommended) { fr.lillite.partage.EmuleSettingsCatalog.values(recommended) }
    HorizontalDivider()
    Text(
        androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_niveaux_avances_modifies),
        Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall,
    )
    changed.forEach { c ->
        Row(Modifier.fillMaxWidth().findMark(c.screen).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(c.shownLabel, style = MaterialTheme.typography.bodyLarge)
                Text(
                    androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_niveaux_modifie_valeur, values(c.key), base(c.key)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                )
            }
            TextButton({ vm.updateEmule { now -> fr.lillite.partage.EmuleSettingsCatalog.revert(c.key, now, recommended) } }) {
                Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_niveaux_revenir))
            }
        }
    }
}

/** Simple mode: only the lines the specification marks "(simple)". */
@Composable
private fun SimpleEmuleSettings(
    vm: MainViewModel,
    e: fr.lillite.partage.EmuleSettings,
    prefs: fr.lillite.partage.UserSettings,
    open: (String) -> Unit,
    addFolder: () -> Unit,
    finishedFolder: () -> Unit,
) {
    Heading(appText(R.string.emr_connexion))
    Switch2(appText(R.string.emr_emule_donnees_mobiles), appText(R.string.emr_actif_defaut_basse), e.onMobile) { v -> vm.updateEmule { it.copy(onMobile = v) } }
    Clickable(appText(R.string.emr_reseau_utilise), networkModeLabel(e.networkMode) + appText(R.string.emr_appuie_changer)) { vm.updateEmule { it.copy(networkMode = (it.networkMode + 1) % 3) } }
    Clickable(appText(R.string.emr_ports), appText(R.string.emr_tcp_udp2, e.tcpPort) + (if (e.udpPort == 0) e.tcpPort + 10 else e.udpPort)) { open("tcpPort") }
    Switch2(appText(R.string.emr_ouvrir_ports_box), appText(R.string.emr_upnp_nat_pmp2), e.portMapping) { v -> vm.updateEmule { it.copy(portMapping = v) } }
    Clickable(appText(R.string.emr_chiffrement_protocole), obfuscationLabel(e.obfuscation)) { open("obfuscation") }
    val testing by vm.portTesting.collectAsState()
    val result by vm.portTest.collectAsState()
    TextButton({ vm.testPorts() }, Modifier.padding(horizontal = 8.dp), enabled = !testing) { Text(if (testing) appText(R.string.emr_test_cours) else appText(R.string.emr_tester_ports)) }
    result?.let { r ->
        Text(
            appText(R.string.emr_tcp2) + when (r.tcpOpen) { true -> appText(R.string.emr_ouvert); false -> appText(R.string.emr_ferme2); null -> r.tcpDetail } +
                (r.highId?.let { if (it) appText(R.string.emr_haute) else appText(R.string.emr_basse) } ?: ""),
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
    }
    Heading(appText(R.string.emr_serveurs_kad))
    Clickable(appText(R.string.emr_liste_serveurs), SERVER_LIST_HELP) { open("serverList") }
    Switch2(appText(R.string.emr_connexion_serveurs), appText(R.string.emr_desactive_kad_seul), e.servers) { v -> vm.updateEmule { it.copy(servers = v) } }
    Switch2(appText(R.string.emr_mise_jour_liste), appText(R.string.emr_depuis_annuaires_serveurs), e.updateListOnStart) { v -> vm.updateEmule { it.copy(updateListOnStart = v) } }
    Switch2(appText(R.string.emr_kad), appText(R.string.emr_reseau_sans_serveur), prefs.kad) { v -> vm.update { it.copy(kad = v) } }
    Heading(appText(R.string.emr_debits))
    Clickable(appText(R.string.emr_limite_reception), rateLabel(e.downloadLimitWifi)) { open("downWifi") }
    Switch2(
        appText(R.string.emr_limite_envoi_automatique),
        upAutoLabel(vm),
        e.uploadLimitWifi == fr.lillite.partage.AUTO_LIMIT,
    ) { v -> vm.updateEmule { it.copy(uploadLimitWifi = if (v) fr.lillite.partage.AUTO_LIMIT else 0) } }
    if (e.uploadLimitWifi != fr.lillite.partage.AUTO_LIMIT) Clickable(appText(R.string.emr_limite_envoi), rateLabel(e.uploadLimitWifi)) { open("limitWifi") }
    Clickable(appText(R.string.emr_limite_envoi_donnees), rateLabel(e.uploadLimitMobile)) { open("limitMobile") }
    Heading(appText(R.string.emr_telechargements_partage))
    Clickable(appText(R.string.emr_sources_max_fichier), if (e.maxSourcesPerFile <= 0) appText(R.string.emr_illimite2) else "${e.maxSourcesPerFile}") { open("srcFile") }
    Switch2(appText(R.string.emr_premiere_derniere_parties), appText(R.string.emr_apercu_videos_archives), e.firstLastFirst) { v -> vm.updateEmule { it.copy(firstLastFirst = v) } }
    Clickable(appText(R.string.emr_dossiers_partages), (listOf(appText(R.string.emr_telechargements_emule)) + e.shareFolders.map { vm.shareFolderLabel(it) }).joinToString(", ") + appText(R.string.emr_appuie_ajouter)) { addFolder() }
    Clickable(
        appText(R.string.emr_dossier_fichiers_termines),
        if (e.finishedFolder.isEmpty()) appText(R.string.emr_telechargements_emule_appli) else android.net.Uri.parse(e.finishedFolder).lastPathSegment.orEmpty(),
    ) { finishedFolder() }
    Heading(appText(R.string.emr_securite))
    Switch2(appText(R.string.emr_filtre), appText(R.string.emr_bloque_adresses_listes2), e.ipFilter) { v -> vm.updateEmule { it.copy(ipFilter = v) } }
    Text(appText(R.string.emr_mode_expert_montre), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
}

/**
 * OA-60: the families of eMule › Réglages in expert mode, in the order of [fr.lillite.partage.nav.PageRegistry.FAMILIES]
 * (Profil first, at the top), each with its sections; a section keeps its name and its lines.
 */
internal val EMULE_FAMILIES = listOf(
    "Connexion" to listOf("Connexion", "Serveurs", "Kad", "Ports", "Entre applis Partage P2P", "Réseau mobile et batterie"),
    "Débits" to listOf("Débits", "Envoi", "Envoi : fonctions des mods", "Téléchargements", "Sources", "Partage", "Fichiers et stockage"),
    "Sécurité" to listOf("Sécurité", "Anti-leecher", "VPN", "Identité", "Pays"),
    "Automatisation" to listOf("Notifications", "Communauté", "Chat IRC"),
    "Avancé" to listOf("Avancé"),
)

/** OA-63: the page « Connexion avancée » of eMule (lot 6f CX). */
@Composable
private fun AdvancedConnectionEntry(vm: MainViewModel) {
    Clickable(shownPageTitle("emule-connexion-avancee"), androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.cx_advanced_entry)) {
        vm.openSettings("emule-connexion-avancee")
    }
}

/** OA-60: a family of eMule › Réglages, above its sections. */
@Composable
private fun FamilyTitle(text: String) {
    HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.primary)
    Text(text, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Heading(text: String) {
    HorizontalDivider()
    Text(text, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Switch2(title: String, summary: String, value: Boolean, onChange: (Boolean) -> Unit) {
    val help = settingHelp(title)
    Row(
        // AC-4: one TalkBack stop with the switch's role and state; the long press (help) stays
        Modifier.fillMaxWidth().findMark(title).combinedClickable(role = Role.Switch, onLongClickLabel = appText(R.string.ac_aide), onClick = { onChange(!value) }, onLongClick = help.open)
            .semantics(mergeDescendants = true) { toggleableState = ToggleableState(value) }.rowPadding(16.dp, 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            TitleWithMark(title, help.marked)
            // AF-10: « Masquer les descriptions » (the help button keeps the whole text)
            Display.summary(LocalDisplay.current, summary)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        HelpButton("$title $summary")
        Switch(value, null)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Clickable(title: String, summary: String, onClick: () -> Unit) {
    val help = settingHelp(title)
    Row(Modifier.fillMaxWidth().findMark(title).combinedClickable(onClick = onClick, onLongClick = help.open).rowPadding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            TitleWithMark(title, help.marked)
            Display.summary(LocalDisplay.current, summary)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        HelpButton("$title $summary")
    }
}

/** SV-35: the most secondary servers a number can ask for; the next stop of the slider is « all ». */
private const val SERVERS_MAX = 30

/** [all]: one more stop after [max], « all », kept as that value. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Count(title: String, summary: String, value: Int, max: Int = 10, unit: String = "", all: Int? = null, onChange: (Int) -> Unit) {
    val last = if (all == null) max else max + 1
    var v by remember(value) { mutableFloatStateOf(value.coerceAtMost(last).toFloat()) }
    val isAll = all != null && v.roundToInt() == last
    val help = settingHelp(title)
    Column(Modifier.fillMaxWidth().findMark(title).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.combinedClickable(onClick = {}, onLongClick = help.open), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { TitleWithMark(title, help.marked) }
            HelpButton("$title $summary")
            Text(if (isAll) appText(R.string.emr_tous_serveurs) else "${v.roundToInt()}$unit", style = MaterialTheme.typography.titleMedium)
        }
        Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val spoken = if (isAll) appText(R.string.emr_tous_serveurs) else "${v.roundToInt()}$unit"
        Slider(v, { v = it }, Modifier.semantics { stateDescription = spoken }, valueRange = 0f..last.toFloat(), steps = last - 1, onValueChangeFinished = { onChange(if (isAll) all ?: last else v.roundToInt()) })
    }
}

@Composable
private fun ListEditor(title: String, help: String, current: List<String>, reset: List<String>, close: () -> Unit, save: (List<String>) -> Unit) {
    var text by remember { mutableStateOf(current.joinToString("\n")) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column {
                Text(help, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 8.dp), minLines = 3)
                TextButton({ text = reset.joinToString("\n") }) { Text(appText(R.string.emr_valeurs_origine)) }
            }
        },
        confirmButton = {
            TextButton({ save(text.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()); close() }) { Text(appText(R.string.emr_enregistrer)) }
        },
        dismissButton = { TextButton(close) { Text(appText(R.string.emr_annuler)) } },
    )
}

private fun obfuscationLabel(m: Int) = when (m) {
    0 -> appText(R.string.emr_desactivee2)
    1 -> appText(R.string.emr_acceptee_chiffre_autre)
    2 -> appText(R.string.emr_demandee_chiffre_autre)
    else -> appText(R.string.emr_exigee_refuse_tout)
}

@Composable
private fun TextEditor(
    title: String, help: String, current: String, close: () -> Unit,
    problem: (String) -> String? = { null }, save: (String) -> Unit,
) {
    var text by remember { mutableStateOf(current) }
    val wrong = problem(text.trim())
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column {
                Text(help, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    text, { text = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
                    isError = wrong != null, supportingText = if (wrong != null) { { Text(wrong) } } else null,
                )
            }
        },
        confirmButton = { TextButton({ save(text.trim()); close() }, enabled = wrong == null) { Text(appText(R.string.emr_enregistrer)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.emr_annuler)) } },
    )
}

private fun rateLabel(kib: Int) = if (kib <= 0) appText(R.string.emr_sans_limite2) else appText(R.string.emr_debit_kio, kib)

private fun lineLabel(vm: MainViewModel, e: fr.lillite.partage.EmuleSettings): String {
    val down = vm.lineCapacity(false); val up = vm.lineCapacity(true)
    if (down <= 0 && up <= 0) return appText(R.string.emr_encore_mesuree_premiere)
    val who = when {
        e.lineDownKb > 0 && e.lineUpKb > 0 -> appText(R.string.emr_donnee_toi)
        else -> vm.lineMeasuredAt().takeIf { it > 0 }?.let { appText(R.string.emr_mesuree) + android.text.format.DateUtils.getRelativeTimeSpanString(it) } ?: appText(R.string.emr_donnee_toi)
    }
    return appText(R.string.emr_sert_graphiques_envoi, fr.lillite.partage.core.Format.rate(down), fr.lillite.partage.core.Format.rate(up), who)
}

private fun upAutoLabel(vm: MainViewModel): String {
    val up = vm.lineCapacity(true)
    return if (up > 0) appText(R.string.emr_capacite_envoi_ligne, fr.lillite.partage.core.Format.rate(up * 80 / 100))
    else appText(R.string.emr_capacite_envoi_ligne2)
}

@Composable
private fun NumberEditor(title: String, help: String, current: Int, close: () -> Unit, save: (Int) -> Unit) {
    var text by remember { mutableStateOf(current.toString()) }
    val value = text.trim().toIntOrNull()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column {
                Text(help, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    text, { text = it.filter(Char::isDigit).take(6) },
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                )
            }
        },
        confirmButton = { TextButton({ value?.let(save); close() }, enabled = value != null) { Text(appText(R.string.emr_enregistrer)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.emr_annuler)) } },
    )
}

private val SERVER_LIST_HELP: String get() =
    appText(R.string.emr_tous_serveurs_connus)

/** Réglages › eMule › Liste des serveurs: the eMule tab's server window, full screen. */
@Composable
private fun ServerListDialog(vm: MainViewModel, close: () -> Unit) {
    val state by vm.ed2kState.collectAsState()
    androidx.compose.ui.window.Dialog(
        onDismissRequest = close,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.emr_serveurs_emule), Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
                    TextButton(close) { Text(appText(R.string.emr_fermer)) }
                }
                androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { EmuleServersTab(vm, state) }
            }
        }
    }
}

/** CX-31: lease choices, minutes. */
internal val LEASE_CHOICES = listOf(30, 60, 120, 240, 720, 1440)

internal fun leaseLabel(min: Int): String = if (min < 60) appText(R.string.emr_min, min) else "${min / 60} h"

/** CX-41: buffer sizes of the connection button, KiB (0 = the system's, the default). */
internal val BUFFER_CHOICES_KB = listOf(0, 256, 512, 1024, 2048, 4096)

internal fun bufferLabel(kb: Int): String = when {
    kb <= 0 -> appText(R.string.emr_systeme_regle_android)
    kb < 1024 -> appText(R.string.emr_kio, kb)
    else -> appText(R.string.emr_mio, kb / 1024)
}

/** CX-31: the methods on, in plain words. */
internal fun mapMethodsLabel(e: fr.lillite.partage.EmuleSettings): String {
    val on = listOfNotNull("PCP".takeIf { e.mapPcp }, "NAT-PMP".takeIf { e.mapNatPmp }, appText(R.string.emr_upnp).takeIf { e.mapUpnp })
    return if (on.isEmpty()) appText(R.string.emr_aucune_rien_demande) else on.joinToString(" · ")
}

/**
 * CX-31: one touch goes to the next set: all three, then each one alone (to test a box), then
 * two by two, then all again. Never « none » by this button (the main switch does that).
 */
internal fun nextMapMethods(e: fr.lillite.partage.EmuleSettings): fr.lillite.partage.EmuleSettings {
    val sets = listOf(
        Triple(true, true, true), Triple(false, false, true), Triple(false, true, false), Triple(true, false, false),
        Triple(false, true, true), Triple(true, false, true), Triple(true, true, false),
    )
    val i = sets.indexOf(Triple(e.mapPcp, e.mapNatPmp, e.mapUpnp))
    val n = sets[(i + 1) % sets.size]
    return e.copy(mapPcp = n.first, mapNatPmp = n.second, mapUpnp = n.third)
}

/** RS-74, RS-76: the three switches of the eMule harvest of the live feed (texts in strings.xml). */
@Composable
private fun HarvestSwitches(e: fr.lillite.partage.EmuleSettings, update: ((fr.lillite.partage.EmuleSettings) -> fr.lillite.partage.EmuleSettings) -> Unit) {
    Switch2(stringResource(R.string.moisson_kad), stringResource(R.string.moisson_kad_aide), e.kadHarvest) { v -> update { it.copy(kadHarvest = v) } }
    Switch2(stringResource(R.string.moisson_serveurs), stringResource(R.string.moisson_serveurs_aide), e.serverHarvest) { v ->
        update { it.copy(serverHarvest = v) }
    }
    Switch2(stringResource(R.string.moisson_mobile), stringResource(R.string.moisson_mobile_aide), e.harvestMobile) { v ->
        update { it.copy(harvestMobile = v) }
    }
    // RS-139, RS-140
    Switch2(stringResource(R.string.moisson_mots_varies), stringResource(R.string.moisson_mots_varies_aide), e.harvestVariedWords) { v ->
        update { it.copy(harvestVariedWords = v) }
    }
    Switch2(stringResource(R.string.moisson_un_mot_par_serveur), stringResource(R.string.moisson_un_mot_par_serveur_aide), e.harvestServerRound) { v ->
        update { it.copy(harvestServerRound = v) }
    }
    Switch2(stringResource(R.string.moisson_pages_suivantes), stringResource(R.string.moisson_pages_suivantes_aide), e.harvestServerMore) { v ->
        update { it.copy(harvestServerMore = v) }
    }
    // RS-168, RS-169
    Switch2(stringResource(R.string.moisson_langues), stringResource(R.string.moisson_langues_aide), e.harvestLanguageTour) { v ->
        update { it.copy(harvestLanguageTour = v) }
    }
    Switch2(stringResource(R.string.moisson_frein_langue), stringResource(R.string.moisson_frein_langue_aide), e.harvestLanguageBrake) { v ->
        update { it.copy(harvestLanguageBrake = v) }
    }
}

/** RS-149: the servers the harvest asks: all by default, or those ticked in the list. */
@Composable
private fun HarvestServersRow(vm: MainViewModel, e: fr.lillite.partage.EmuleSettings) {
    val servers by vm.ed2kServers.collectAsState()
    var open by remember { mutableStateOf(false) }
    val ids = servers.map { it.id }
    val ticked = e.harvestServers.count { it in ids }
    // none of the chosen servers left in the list: the harvest asks them all again (RS-149)
    val summary = if (ticked == 0) stringResource(R.string.moisson_serveurs_tous) else stringResource(R.string.moisson_serveurs_nombre, ticked, ids.size)
    Clickable(stringResource(R.string.moisson_serveurs_choisis), summary) { open = true }
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.moisson_serveurs_choisis)) },
        text = {
            // a list of several hundred servers: only the rows on screen are drawn
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item { Text(stringResource(if (servers.isEmpty()) R.string.moisson_serveurs_aucun else R.string.moisson_serveurs_dialogue_aide)) }
                items(servers.size) { n ->
                    val srv = servers[n]
                    val on = ticked == 0 || srv.id in e.harvestServers
                    val toggle: (Boolean) -> Unit = { _ -> vm.updateEmule { it.copy(harvestServers = harvestServersToggle(it.harvestServers, srv.id, ids)) } }
                    Row(
                        Modifier.fillMaxWidth().checkRow(on, onChange = toggle).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.Checkbox(on, null, RowControl)
                        Text(srv.name.ifBlank { srv.id } + " (" + srv.id + ")")
                    }
                }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text(stringResource(R.string.moisson_serveurs_fermer)) } },
        dismissButton = { TextButton({ vm.updateEmule { it.copy(harvestServers = emptyList()) } }) { Text(stringResource(R.string.moisson_serveurs_tout_cocher)) } },
    )
}

/**
 * RS-149: [id] ticked or unticked in [chosen] (empty = every server of [all]). Every server ticked
 * gives the empty list again; the last ticked server cannot be unticked (the harvest switch stops it).
 */
internal fun harvestServersToggle(chosen: List<String>, id: String, all: List<String>): List<String> {
    // none chosen, or none of the chosen still in the list: every server is ticked
    val now = chosen.filter { it in all }.ifEmpty { all }
    val next = if (id in now) now - id else now + id
    return when {
        next.isEmpty() -> chosen
        all.all { it in next } -> emptyList()
        else -> next
    }
}
