package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.Display
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.ed2k.ServerList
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
            FamilyTitle("Profil")
        } else {
            // CX-43: in simple mode, first of the lines
            AdvancedConnectionEntry(vm)
            Heading("Profil")
        }
        val profile = fr.lillite.partage.EmuleProfile.of(e.profile)
        // EM-1, EM-5: the automatic profile says which profile it chose and why
        val auto = if (e.profileAuto) remember(e.profile) { vm.emuleAutoChoice() } else null
        Clickable(
            when {
                auto != null -> "Profil : Automatique (${profile.label})"
                fr.lillite.partage.EmuleAuto.matchesProfile(e) -> "Profil : ${profile.label}"
                else -> "Profil : ${profile.label}, personnalisé"
            },
            (auto?.reason ?: profile.help) + "\nAppuie pour changer : règle d'un coup connexions, sources, serveurs et discrétion",
        ) { editing = "profile" }
        // EM-30: the technical values back to the recommended ones, personal ones kept
        Clickable(
            "Réglages recommandés",
            "Remet les réglages techniques d'eMule dans l'état conseillé pour ce téléphone et ce réseau. Garde tout ce qui est à toi : dossiers, ports, pseudo, amis, listes, filtres, VPN, forfait, messagerie",
        ) { editing = "recommended" }
        Text(
            "Appui long sur un réglage : à quoi il sert et sa valeur conseillée." + if (full) " Un point marque les réglages différents de la valeur conseillée." else "",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ settingsExport.launch("reglages-emule.json") }) { Text("Exporter les réglages") }
            TextButton({ settingsImport.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }) { Text("Importer") }
        }
        Text(
            "Sauvegarde complète : réglages, amis, crédits, fichiers connus, notes, bannis, catégories, historique, serveurs, statistiques et identité, dans un seul fichier .zip (à garder privé : il contient ta clé).",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ backupExport.launch("sauvegarde-emule.zip") }) { Text("Tout sauvegarder") }
            TextButton({ backupImport.launch(arrayOf("application/zip", "application/octet-stream")) }) { Text("Restaurer") }
        }
        Clickable(
            "Importer depuis eMule ou aMule",
            "Choisis les fichiers de son dossier de configuration (ou un .zip) : server.met, nodes.dat, clients.met, cryptkey.dat + preferences.dat (identité et crédits), known.met, ipfilter.dat, preferences.ini ou amule.conf",
        ) { configImport.launch(arrayOf("*/*")) }
        Switch2("Mode expert", "Montre tous les réglages ; sinon seulement l'essentiel", e.expert) { v -> vm.updateEmule { it.copy(expert = v) } }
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

        FamilyTitle("Connexion")
        // OA-63, CX-43: the ports of eMule in real time, their test and « Remettre au maximum »
        AdvancedConnectionEntry(vm)
        Heading("Connexion")
        Switch2(
            "eMule en données mobiles",
            "Actif par défaut. En 4G/5G l'opérateur donne presque toujours une ID basse (CGNAT), et eMule consomme du forfait en continu",
            e.onMobile,
        ) { v -> vm.updateEmule { it.copy(onMobile = v) } }
        Clickable("Réseau utilisé", networkModeLabel(e.networkMode) + "\nAppuie pour changer") { vm.updateEmule { it.copy(networkMode = (it.networkMode + 1) % 3) } }
        Clickable("Port TCP", "${e.tcpPort} (reçu par les autres clients et les serveurs)") { editing = "tcpPort" }
        Clickable("Port UDP", (if (e.udpPort == 0) "${e.tcpPort + 10} (TCP + 10)" else e.udpPort.toString()) + " : Kad, sources UDP, recherche globale") { editing = "udpPort" }
        Switch2("Ouvrir les ports sur la box", "UPnP, NAT-PMP et PCP : la box laisse entrer les autres clients (ID haute)", e.portMapping) { v -> vm.updateEmule { it.copy(portMapping = v) } }
        if (e.portMapping) {
            Clickable("Méthodes d'ouverture", mapMethodsLabel(e) + "\nAppuie pour changer") { vm.updateEmule { nextMapMethods(it) } }
            Clickable("Durée du bail des ports", leaseLabel(e.portLeaseMinutes) + ", renouvelé à mi-parcours\nAppuie pour changer") {
                vm.updateEmule { it.copy(portLeaseMinutes = LEASE_CHOICES.firstOrNull { m -> m > it.portLeaseMinutes } ?: LEASE_CHOICES.first()) }
            }
            Switch2("Vérifier les ports toutes les 10 min", "Rouvre les ports que la box a oubliés (redémarrage, nettoyage)", e.portCheck) { v -> vm.updateEmule { it.copy(portCheck = v) } }
            Switch2("Changer de port en cas de conflit", "Port déjà pris sur la box par un autre appareil : le suivant est pris et annoncé", e.portConflictMove) { v -> vm.updateEmule { it.copy(portConflictMove = v) } }
        }
        Switch2("Changer de port s'il est pris sur le téléphone", "Une autre appli écoute déjà sur ce port : le suivant libre est pris et gardé", e.portBusyNext) { v -> vm.updateEmule { it.copy(portBusyNext = v) } }
        Switch2("Maintien en vie du lien serveur", "Garde le lien actif auprès de la box ; un lien coupé est vu en 90 s par le contrôle du serveur", e.serverKeepAlive) { v -> vm.updateEmule { it.copy(serverKeepAlive = v) } }
        Clickable("Tampons des connexions", bufferLabel(e.socketBufferKb) + "\nAppuie pour changer") {
            vm.updateEmule { it.copy(socketBufferKb = BUFFER_CHOICES_KB.firstOrNull { k -> k > it.socketBufferKb } ?: BUFFER_CHOICES_KB.first()) }
        }
        Clickable("Connexions max.", "${e.maxConnections} ouvertes en tout") { editing = "maxConn" }
        Clickable("Nouvelles connexions par 5 s", "${e.newConnectionsPer5s} (eMule : 20) : montée en charge") { editing = "newConn" }
        Clickable("Connexions semi-ouvertes max.", "${e.halfOpen} en cours d'ouverture à la fois") { editing = "halfOpen" }
        Clickable("Délais", "Ouverture d'une connexion : ${e.connectTimeout} s · client inactif : ${e.idleTimeout} s") { editing = "timeouts" }

        Heading("Serveurs")
        Clickable("Liste des serveurs", SERVER_LIST_HELP) { serverList = true }
        Switch2("Connexion aux serveurs", "Désactivé : Kad seul", e.servers) { v -> vm.updateEmule { it.copy(servers = v) } }
        Switch2("Connexion automatique", "Au démarrage et après une coupure", e.autoConnect) { v -> vm.updateEmule { it.copy(autoConnect = v) } }
        Switch2("Serveurs favoris seulement", "Les connexions TCP n'utilisent que les serveurs statiques", e.favoritesOnly) { v -> vm.updateEmule { it.copy(favoritesOnly = v) } }
        Count("Serveurs secondaires en Wi-Fi", "Connexions en plus du serveur principal : sources et rappels de chacun", e.secondaryWifi) { v -> vm.updateEmule { it.copy(secondaryWifi = v) } }
        Count("Serveurs secondaires en données mobiles", "0 conseillé : chaque connexion garde la radio éveillée", e.secondaryMobile) { v -> vm.updateEmule { it.copy(secondaryMobile = v) } }
        Switch2("Recherche globale UDP", "Chaque recherche interroge tous les serveurs de la liste, pas seulement le serveur connecté", e.globalSearch) { v -> vm.updateEmule { it.copy(globalSearch = v) } }
        Switch2("Sources UDP sur tous les serveurs", "Demande les sources à chaque serveur toutes les 20 min et vérifie l'état de chacun", e.udpSources) { v -> vm.updateEmule { it.copy(udpSources = v) } }
        Switch2("Mise à jour de la liste au démarrage", "Depuis les annuaires ci-dessous, au plus toutes les 6 h", e.updateListOnStart) { v -> vm.updateEmule { it.copy(updateListOnStart = v) } }
        Clickable("Annuaires de serveurs (server.met)", e.listUrls.joinToString("\n").ifEmpty { "Aucun" }) { editing = "urls" }
        Switch2("Ajouter les serveurs annoncés", "Les serveurs connectés donnent la liste de leurs voisins", e.addAnnouncedServers) { v -> vm.updateEmule { it.copy(addAnnouncedServers = v) } }
        Count(
            "Retirer un serveur mort après",
            "Échecs de suite (0 = jamais) ; les serveurs statiques et ceux ajoutés par toi ne sont jamais retirés",
            e.maxServerFails, max = 20, unit = " échecs",
        ) { v -> vm.updateEmule { it.copy(maxServerFails = v) } }
        Clickable("Serveurs bloqués", e.blockedServers.joinToString(", ").ifEmpty { "Aucun (nom ou adresse, * pour n'importe quoi)" }) { editing = "blocked" }
        Switch2("Afficher les messages des serveurs", "Message de bienvenue et avertissements, dans l'onglet Serveurs", e.showServerMessages) { v -> vm.updateEmule { it.copy(showServerMessages = v) } }
        // SV-15, SV-16, SV-18, SV-24: the less safe servers and the table.
        Switch2("Afficher les serveurs en tableau", "Toutes les colonnes (utilisateurs, fichiers, ping, version…), triables ; désactivé : liste de fiches", e.serversTable) { v -> vm.updateEmule { it.copy(serversTable = v) } }
        Switch2("Montrer les serveurs moins sûrs", "Usurpateurs, adresses saisies ou mortes, faux serveurs du filtre IP : visibles, jamais utilisés seuls", e.showRiskyServers) { v -> vm.updateEmule { it.copy(showRiskyServers = v) } }
        Switch2(
            "Ne pas publier mes fichiers sur un serveur moins sûr",
            "Même connecté à l'un d'eux, la liste de tes fichiers partagés ne lui est jamais envoyée (sauf à ceux que tu as ajoutés)",
            e.protectSharesOnRisky,
        ) { v -> vm.updateEmule { it.copy(protectSharesOnRisky = v) } }
        Switch2("Interroger aussi les serveurs moins sûrs", "Leur demande leur nombre d'utilisateurs et de fichiers ; chaque demande leur donne ton adresse IP", e.statusOfRiskyServers) { v -> vm.updateEmule { it.copy(statusOfRiskyServers = v) } }

        Heading("Kad")
        Switch2("Publier mes fichiers dans Kad", "Mots-clés, sources, notes et commentaires, republiés comme eMule (24 h, 5 h, 24 h)", e.kadPublish) { v -> vm.updateEmule { it.copy(kadPublish = v) } }
        Switch2("Servir de buddy aux ID basses", "Quand ton port est ouvert, un client derrière un pare-feu peut passer par toi pour être rappelé", e.kadServeBuddy) { v -> vm.updateEmule { it.copy(kadServeBuddy = v) } }
        Clickable("Réponses max. par recherche Kad", if (e.kadMaxResults <= 0) "Toutes (eMule s'arrête à 300)" else "${e.kadMaxResults} (0 = toutes)") { editing = "kadResults" }
        Count("Recherches Kad simultanées", "Pris en compte au prochain démarrage d'eMule", e.kadParallel, max = 10) { v -> vm.updateEmule { it.copy(kadParallel = v.coerceAtLeast(1)) } }
        Count(
            "Contacts max. par sous-réseau /24",
            "Par tranche de la table de routage (eMule : 2) ; au plus 10 dans toute la table. Protège contre l'empoisonnement",
            e.kadPerSubnet, max = 10,
        ) { v -> vm.updateEmule { it.copy(kadPerSubnet = v.coerceAtLeast(1)) } }
        Clickable("Amorçage : nodes.dat", e.kadNodesUrls.joinToString("\n").ifEmpty { "Aucune adresse" }) { editing = "kadNodes" }
        // RS-74, RS-76: the harvest of the live feed
        HarvestSwitches(e) { f -> vm.updateEmule(f) }
        Switch2("Index Kad local", "Garde les réponses des recherches eMule sur le téléphone : une recherche les retrouve ensuite, même hors ligne", e.localIndex) { v -> vm.updateEmule { it.copy(localIndex = v) } }
        if (e.localIndex) {
            var indexGen by remember { androidx.compose.runtime.mutableIntStateOf(0) }
            val indexed by produceState<Int?>(null, indexGen) { value = vm.localIndexSize() }
            Clickable("Contenu de l'index", (indexed?.let { "$it fichier(s)" } ?: "Lecture…") + " · appuie pour le vider") { vm.clearLocalIndex(); indexGen++ }
        }

        Heading("Ports")
        Text(
            "TCP ${ports.ports.tcp} · UDP ${ports.ports.udp}" + (ports.ports.kad?.let { " · Kad $it" } ?: "") +
                (ports.portMapping?.let { "\n$it" } ?: ""),
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        TextButton({ vm.testPorts() }, Modifier.padding(horizontal = 8.dp), enabled = !testing) {
            Text(if (testing) "Test en cours…" else "Tester les ports")
        }
        result?.let { r ->
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(
                    "TCP : " + when (r.tcpOpen) { true -> "ouvert"; false -> "fermé (${r.tcpDetail})"; null -> r.tcpDetail } +
                        (r.publicIp?.let { " · adresse publique $it" } ?: "") +
                        (r.highId?.let { if (it) " · ID haute" else " · ID basse" } ?: "") +
                        (r.kadOpen?.let { if (it) " · Kad ouvert" else " · Kad derrière un pare-feu" } ?: ""),
                    style = MaterialTheme.typography.titleSmall,
                )
                r.advice.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }

        Heading("Entre applis Partage P2P")
        Text(
            "Deux téléphones en ID basse (box, 4G/5G, CGNAT) ne peuvent pas se joindre dans eMule. Entre utilisateurs de Partage P2P, l'appli contourne ce blocage ; les autres clients eMule ne voient aucune différence.",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        Switch2("Par IPv6", "Se connecter en IPv6 quand les deux en ont une : les opérateurs y filtrent rarement les connexions entrantes", e.linkIpv6) { v -> vm.updateEmule { it.copy(linkIpv6 = v) } }
        Switch2("Traversée de NAT (UDP)", "Les deux applis percent leur NAT en même temps, avec l'aide du buddy Kad, puis échangent par un transport UDP fiable", e.linkNatTraversal) { v -> vm.updateEmule { it.copy(linkNatTraversal = v) } }
        if (e.linkNatTraversal) {
            Clickable("Port UDP de la traversée", if (e.linkNatPort == 0) "Automatique (port TCP + 3)" else e.linkNatPort.toString()) { editing = "natPort" }
            Clickable("Serveurs STUN", if (e.stunServers.isEmpty()) "Intégrés : " + fr.lillite.partage.ed2k.NatTraversal.DEFAULT_STUN.joinToString(", ") else e.stunServers.joinToString(", ")) { editing = "stun" }
        }
        if (e.vpnOnly && (e.linkIpv6 || e.linkNatTraversal)) {
            Text("Coupé tant qu'eMule est lié au VPN : rien ne doit sortir hors du tunnel.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        } else if (e.linkIpv6 || e.linkNatTraversal) {
            val ls = remember(editing, e.linkIpv6, e.linkNatTraversal) { vm.linksState() }
            Text(
                listOfNotNull(
                    if (e.linkIpv6) "IPv6 : " + (ls.ipv6Address ?: "aucune adresse IPv6 publique sur ce réseau") else null,
                    if (e.linkNatTraversal) "Adresse UDP publique : " + (ls.natAddress ?: "en attente du STUN") else null,
                    "Liens ouverts : ${ls.links.size} · passages réussis ${ls.punched}, échoués ${ls.punchFailed} · IPv6 entrants ${ls.ipv6In}, sortants ${ls.ipv6Out}",
                ).joinToString("\n"),
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
            )
        }

        Heading("Réseau mobile et batterie")
        Clickable(
            "Quota de données mobiles",
            (if (e.mobileQuotaMb == 0) "Aucun" else "${e.mobileQuotaMb} Mo par mois : eMule se met en pause au-delà") +
                " · utilisé ce mois-ci : ${fr.lillite.partage.core.Format.size(used)}",
        ) { editing = "quota" }
        TextButton({ vm.resetMobileUsage() }, Modifier.padding(horizontal = 8.dp)) { Text("Remettre le compteur à zéro") }
        Switch2("Pause si le téléphone chauffe", "Selon l'état thermique d'Android : eMule s'arrête quand il devient sévère, et repart une fois refroidi", e.heatPause) { v -> vm.updateEmule { it.copy(heatPause = v) } }
        Clickable("Limites en itinérance", "Envoi ${rateLabel(e.uploadLimitRoaming)} · réception ${rateLabel(e.downloadLimitRoaming)}") { editing = "roaming" }

        FamilyTitle("Débits")
        Heading("Débits")
        Text(
            buildString {
                append("Maintenant : envoi ").append(if (rates.paused) "en pause" else rateLabel((rates.upLimit / 1024).toInt()))
                append(", réception ").append(if (rates.paused) "en pause" else rateLabel((rates.downLimit / 1024).toInt()))
                rates.crossRatio?.let { append(" (règle eMule $it : l'envoi est sous 10 Ko/s)") }
                rates.rule?.let { append("\nPlanificateur : ").append(it) }
                rates.latencyMs?.let { l -> append("\nLatence $l ms (au calme : ${rates.baselineMs ?: "?"} ms)") }
                if (rates.otherAppsUp > 0) append("\nAutres applis : ${fr.lillite.partage.core.Format.size(rates.otherAppsUp)}/s en envoi")
            },
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        Clickable("Capacité de la ligne", lineLabel(vm, e) + "\nAppuie pour la donner toi-même") { editing = "lineDown" }
        Clickable(
            "Mesurer la ligne maintenant",
            "Test de débit (Cloudflare) en Wi-Fi : environ 12 s et quelques dizaines de Mo ; eMule fait une pause pendant la mesure. Fait tout seul la première fois puis chaque mois",
        ) { vm.measureLine() }
        Clickable("Limite de réception en Wi-Fi", rateLabel(e.downloadLimitWifi)) { editing = "downWifi" }
        Switch2(
            "Débits alternatifs",
            "${e.altPercent} % des limites (ou du meilleur débit vu, sans limite) ; bascule aussi d'un appui sur la notification",
            e.altRates,
        ) { v -> vm.updateEmule { it.copy(altRates = v) } }
        Clickable("Part des débits alternatifs", "${e.altPercent} %") { editing = "altPct" }
        Clickable("Limite de réception en données mobiles", rateLabel(e.downloadLimitMobile)) { editing = "downMobile" }
        Switch2(
            "Limites croisées (1:3, 1:4)",
            "Règle d'eMule : envoi limité sous 4 Ko/s, réception à 3 fois l'envoi au plus ; sous 10 Ko/s, à 4 fois. Les autres clients eMule appliquent la même",
            e.crossLimits,
        ) { v -> vm.updateEmule { it.copy(crossLimits = v) } }
        Clickable(
            "Envoi adaptatif",
            fr.lillite.partage.ed2k.SpeedSenseMode.entries.getOrElse(e.speedSense) { fr.lillite.partage.ed2k.SpeedSenseMode.OFF }.label + "\nAppuie pour changer",
        ) { vm.updateEmule { it.copy(speedSense = (it.speedSense + 1) % fr.lillite.partage.ed2k.SpeedSenseMode.entries.size) } }
        if (e.speedSense == 1) {
            Clickable("Tolérance de latence", "${e.pingTolerance} ms de plus que la latence au calme, mesurée vers ${e.pingHost}") { editing = "pingTol" }
        }
        Clickable(
            "Planificateur",
            if (e.schedule.isEmpty()) "Aucune règle : débits, slots et connexions selon l'heure et le jour"
            else e.schedule.mapNotNull { fr.lillite.partage.ed2k.Schedule.decode(it) }.joinToString("\n") { (if (it.enabled) "" else "(désactivée) ") + it.name.ifBlank { it.describe() } },
        ) { editing = "schedule" }

        Heading("Envoi")
        Switch2("Envoi activé", "Désactivé : personne ne peut télécharger chez toi, et ton rang chez les autres baisse (crédits)", e.uploadEnabled) { v -> vm.updateEmule { it.copy(uploadEnabled = v) } }
        Switch2("Envoi en données mobiles", "Actif par défaut : envoyer rapporte des crédits eMule, donc plus de vitesse ; consomme du forfait", e.uploadOnMobile) { v -> vm.updateEmule { it.copy(uploadOnMobile = v) } }
        Switch2(
            "Limite d'envoi automatique en Wi-Fi",
            upAutoLabel(vm),
            e.uploadLimitWifi == fr.lillite.partage.AUTO_LIMIT,
        ) { v -> vm.updateEmule { it.copy(uploadLimitWifi = if (v) fr.lillite.partage.AUTO_LIMIT else 0) } }
        if (e.uploadLimitWifi != fr.lillite.partage.AUTO_LIMIT) Clickable("Limite d'envoi en Wi-Fi", rateLabel(e.uploadLimitWifi)) { editing = "limitWifi" }
        Clickable("Limite d'envoi en données mobiles", rateLabel(e.uploadLimitMobile)) { editing = "limitMobile" }
        Count(
            "Slots d'envoi",
            if (e.uploadSlots == 0) "Automatique : un slot de plus tant que chacun dépasse 10 Ko/s, un de moins quand ils rampent" else "Nombre fixe de clients servis en même temps",
            e.uploadSlots, max = 20,
        ) { v -> vm.updateEmule { it.copy(uploadSlots = v) } }
        Clickable("Taille de la file d'attente", "${e.maxQueue} clients au plus") { editing = "queue" }
        Switch2("Compression", "Envoie compressé (zlib) quand le fichier s'y prête : texte, documents… pas les vidéos ni les archives", e.uploadCompression) { v -> vm.updateEmule { it.copy(uploadCompression = v) } }
        if (e.uploadCompression) Count(
            "Niveau de compression",
            "1 : rapide, moins de batterie ; 9 : le plus petit (eMule). 6 est un bon compromis",
            e.compressionLevel, max = 9,
        ) { v -> vm.updateEmule { it.copy(compressionLevel = v.coerceIn(1, 9)) } }
        Switch2("Crédits", "Les clients qui t'ont envoyé des données passent devant dans ta file (système d'eMule)", e.credits) { v -> vm.updateEmule { it.copy(credits = v) } }

        Heading("Envoi : fonctions des mods")
        Count(
            "Slots PowerShare",
            "${e.powerShare.size} fichier(s) en PowerShare (à choisir dans Partagés). " +
                if (e.powerShareSlots == 0) "Aucune limite : la file ne bouge plus tant qu'ils sont demandés" else "Ils passent devant la file, sur ${e.powerShareSlots} slot(s) au plus",
            e.powerShareSlots, max = 10,
        ) { v -> vm.updateEmule { it.copy(powerShareSlots = v) } }
        Switch2("Share Only The Need (SOTN)", "Montre à chacun seulement les parties que les autres téléchargeurs ont le moins : le fichier se diffuse plus vite (dès 3 demandeurs)", e.sotn) { v -> vm.updateEmule { it.copy(sotn = v) } }
        Count(
            "Cacher les parties trop envoyées",
            if (e.hideOvershares == 0) "Désactivé (Hide Overshares)" else "Une partie déjà envoyée ${e.hideOvershares} fois en entier n'est plus proposée",
            e.hideOvershares, max = 20,
        ) { v -> vm.updateEmule { it.copy(hideOvershares = v) } }
        Switch2("Pousser les petits fichiers", "Les clients qui veulent un fichier de moins de 9,28 Mo passent devant (×2)", e.pushSmallFiles) { v -> vm.updateEmule { it.copy(pushSmallFiles = v) } }
        Switch2("Pousser les fichiers rares", "Les clients d'un fichier que peu d'autres attendent passent devant (×1,5 à ×3)", e.pushRareFiles) { v -> vm.updateEmule { it.copy(pushRareFiles = v) } }
        Count(
            "Arrêter le PowerShare après",
            if (e.powerShareMaxCopies == 0) "Jamais : le PowerShare dure tant que tu le laisses" else "${e.powerShareMaxCopies} copie(s) complète(s) envoyée(s) d'un fichier",
            e.powerShareMaxCopies, max = 20,
        ) { v -> vm.updateEmule { it.copy(powerShareMaxCopies = v) } }
        Text("Bonus de sortie : ${e.releaseFiles.size} fichier(s) (à choisir dans Partagés) ; leurs demandeurs comptent double temps d'attente.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        Switch2("Slot pour les nouveaux venus", "Toutes les 20 min, un slot va à quelqu'un qui n'a encore rien échangé avec toi : les crédits ne bloquent pas les débutants", e.spreadCredits) { v -> vm.updateEmule { it.copy(spreadCredits = v) } }
        Switch2("Rembourser d'abord (PayBackFirst)", "Ceux qui t'ont envoyé plus que tu ne leur as rendu passent avant les autres", e.payBackFirst) { v -> vm.updateEmule { it.copy(payBackFirst = v) } }
        Switch2("Fair Play", "Un même fichier ne prend pas plus de la moitié des slots : les autres fichiers avancent aussi", e.fairPlay) { v -> vm.updateEmule { it.copy(fairPlay = v) } }
        Switch2("Recycler les slots lents", "Un client qui reçoit moins de 1 Ko/s pendant une minute rend son slot à un plus rapide, en gardant sa place dans la file (eMule BB)", e.recycleSlowSlots) { v -> vm.updateEmule { it.copy(recycleSlowSlots = v) } }
        Count(
            "Imposer un ratio (Enforce Ratio)",
            if (e.enforceRatio == 0) "Désactivé (conseillé) : ta réception n'est jamais bridée par ton envoi" else "Réception limitée à ${e.enforceRatio} fois ce que tu envoies vraiment (10 Ko/s au moins)",
            e.enforceRatio, max = 10,
        ) { v -> vm.updateEmule { it.copy(enforceRatio = v) } }

        Heading("Téléchargements")
        Count("Téléchargements simultanés", if (e.maxActiveDownloads == 0) "Tous en même temps (eMule)" else "Les autres attendent leur tour dans la file", e.maxActiveDownloads, max = 20) { v -> vm.updateEmule { it.copy(maxActiveDownloads = v) } }
        Switch2("Ajouter en pause", "Les nouveaux téléchargements attendent que tu les lances", e.addPaused) { v -> vm.updateEmule { it.copy(addPaused = v) } }
        Switch2("Suivant de la même catégorie", "Quand un téléchargement finit, le prochain en file de sa catégorie démarre d'abord", e.startNextInCategory) { v -> vm.updateEmule { it.copy(startNextInCategory = v) } }
        Switch2("Priorité automatique", "Haute quand le fichier a peu de sources, basse quand il en a beaucoup (eMule)", e.autoPriority) { v -> vm.updateEmule { it.copy(autoPriority = v) } }
        Switch2("Première et dernière parties d'abord", "L'aperçu des vidéos et des archives marche plus tôt", e.firstLastFirst) { v -> vm.updateEmule { it.copy(firstLastFirst = v) } }
        Switch2(
            "Sélection intelligente des parties (ICS)",
            "Comme eMuleAI : finit les parties une à une, les plus rares d'abord, sans doubler les autres sources ; les parties commencées sont échangées avec les clients qui le gèrent",
            e.ics,
        ) { v -> vm.updateEmule { it.copy(ics = v) } }
        Clickable("Sources partagées entre fichiers (A4AF)", fr.lillite.partage.ed2k.A4afMode.entries.getOrElse(e.a4afMode) { fr.lillite.partage.ed2k.A4afMode.AUTO }.label) { editing = "a4af" }
        Clickable(
            "Copier aussi les fichiers terminés dans…",
            if (e.finishedFolder.isEmpty()) "Non : ils restent dans Téléchargements/eMule de l'appli" else android.net.Uri.parse(e.finishedFolder).lastPathSegment.orEmpty() + "\nAppuie pour changer",
        ) { finishedPicker.launch(null) }
        if (e.finishedFolder.isNotEmpty()) TextButton({ vm.setFinishedFolder(null) }, Modifier.padding(start = 8.dp)) { Text("Aucun dossier de copie") }

        Heading("Sources")
        Clickable("Sources max. par fichier", if (e.maxSourcesPerFile <= 0) "Illimité : aucune source n'est refusée (eMule : 400)" else "${e.maxSourcesPerFile} (0 = illimité)") { editing = "srcFile" }
        Clickable("Sources max. en tout", if (e.maxSourcesTotal <= 0) "Illimité" else "${e.maxSourcesTotal} pour tous les téléchargements ensemble (0 = illimité)") { editing = "srcTotal" }
        Switch2("Limite automatique", "Avec un total limité seulement : baisse la limite par fichier pour que chaque téléchargement ait sa part", e.autoHardLimit) { v -> vm.updateEmule { it.copy(autoHardLimit = v) } }
        Switch2("Échange de sources", "Demande aux autres clients les sources qu'ils connaissent, et répond aux leurs (SX)", e.sourceExchange) { v -> vm.updateEmule { it.copy(sourceExchange = v) } }
        Switch2("Sources du réseau local", "Accepte les adresses privées reçues par échange ; utile seulement avec d'autres clients chez toi", e.lanSources) { v -> vm.updateEmule { it.copy(lanSources = v) } }
        Clickable(
            "Abandon des sources inutiles",
            (if (e.dropNoNeededMinutes == 0) "Sans partie utile : gardées" else "Sans partie utile depuis ${e.dropNoNeededMinutes} min") +
                (if (e.dropFullQueue) " · file pleine" else "") + (if (e.dropRankAbove > 0) " · rang au-delà de ${e.dropRankAbove}" else ""),
        ) { editing = "drop" }
        Switch2("Abandonner si leur file est pleine", "Libère une place, mais une source rare peut rouvrir sa file plus tard : déconseillé", e.dropFullQueue) { v -> vm.updateEmule { it.copy(dropFullQueue = v) } }
        Switch2("Garder les sources entre deux lancements", "Les ${e.savedSourcesPerFile} plus récentes par fichier, 7 jours au plus : les fichiers rares repartent sans attendre", e.saveSources) { v -> vm.updateEmule { it.copy(saveSources = v) } }

        Heading("Partage")
        Text(
            "Tes téléchargements eMule terminés sont toujours partagés. Ajoute d'autres dossiers ici (lecture seule, l'appli n'y écrit rien).",
            Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        e.shareFolders.forEach { f ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(vm.shareFolderLabel(f), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton({ vm.removeShareFolder(f) }) { Text("Retirer") }
            }
        }
        TextButton({ picker.launch(null) }, Modifier.padding(horizontal = 8.dp)) { Text("Ajouter un dossier partagé") }
        Switch2("Sous-dossiers", "Partager aussi le contenu des sous-dossiers", e.shareSubfolders) { v -> vm.updateEmule { it.copy(shareSubfolders = v) } }
        Clickable(
            "Fichiers exclus",
            (listOf("intégrés : *.part, *.tmp, *.crdownload…") + e.shareExclude).joinToString(", "),
        ) { editing = "exclude" }
        Switch2(
            "Partager les fichiers en cours",
            "Les parties déjà vérifiées d'un téléchargement sont envoyées aux autres (comme eMule) : aide les fichiers rares",
            e.shareIncomplete,
        ) { v -> vm.updateEmule { it.copy(shareIncomplete = v) } }
        Switch2(
            "Hacher seulement sur chargeur",
            "Le calcul des empreintes MD4 et AICH lit chaque fichier en entier : le faire branché ménage la batterie",
            e.hashOnlyCharging,
        ) { v -> vm.updateEmule { it.copy(hashOnlyCharging = v) } }
        Clickable("Fichiers publiés par serveur", "${e.maxOffered} au plus (les plus demandés d'abord) ; les serveurs refusent les listes trop longues") { editing = "offered" }

        Heading("Fichiers et stockage")
        Switch2("Réserver l'espace à l'ajout", "Toute la taille est prise sur le disque dès l'ajout : pas de disque plein en cours de route", e.reserveSpace) { v -> vm.updateEmule { it.copy(reserveSpace = v) } }
        Clickable("Espace libre minimal", "${e.minFreeMb} Mo : les téléchargements se mettent en pause en dessous et repartent seuls") { editing = "minFree" }
        Clickable("Sauvegarde des .part.met", "Toutes les ${e.partMetMinutes} min, écrite à part puis échangée, avec une copie .bak") { editing = "partMet" }

        FamilyTitle("Sécurité")
        Heading("Sécurité")
        Switch2("Filtre IP", "Bloque les adresses des listes anti-espions (eMule Security) : clients et sources", e.ipFilter) { v -> vm.updateEmule { it.copy(ipFilter = v) } }
        Clickable(
            "État du filtre",
            "${info.ranges} plages · ${info.blocked} connexions bloquées" +
                (if (e.ipFilterLastUpdate > 0) " · mis à jour le " + java.text.DateFormat.getDateInstance().format(java.util.Date(e.ipFilterLastUpdate)) else "") +
                "\nAppuie pour voir les derniers blocages",
        ) { editing = "hits" }
        Count("Niveau du filtre", "Les plages de niveau inférieur sont bloquées (eMule : 127 ; 255 bloque aussi les plages douteuses)", e.ipFilterLevel, max = 255) { v -> vm.updateEmule { it.copy(ipFilterLevel = v) } }
        Clickable("Adresse de la liste", e.ipFilterUrl) { editing = "ipUrl" }
        Switch2("Mise à jour chaque semaine", "Télécharge la liste à nouveau tous les 7 jours", e.ipFilterAutoUpdate) { v -> vm.updateEmule { it.copy(ipFilterAutoUpdate = v) } }
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ vm.updateIpFilterNow() }) { Text("Mettre à jour maintenant") }
            TextButton({ ipImport.launch(arrayOf("*/*")) }) { Text("Importer un fichier") }
        }
        Switch2("Filtrer aussi les serveurs", "Les serveurs dont l'adresse est dans la liste ne sont jamais contactés", e.filterServers) { v -> vm.updateEmule { it.copy(filterServers = v) } }
        Switch2(
            "Identification sécurisée",
            "Prouve par signature RSA qui est qui : personne ne peut voler les crédits que les autres t'ont donnés",
            e.secureIdent,
        ) { v -> vm.updateEmule { it.copy(secureIdent = v) } }
        Clickable("Obfuscation du protocole", obfuscationLabel(e.obfuscation)) { editing = "obfuscation" }
        Switch2(
            "AICH (réparation des parties corrompues)",
            "Seuls les blocs de 180 Ko abîmés sont retéléchargés au lieu de la partie entière (9,28 Mo)",
            e.aich,
        ) { v -> vm.updateEmule { it.copy(aich = v) } }
        if (aich.corruptParts > 0) Text(
            "Cette session : ${aich.corruptParts} partie(s) corrompue(s), ${aich.repairedParts} réparée(s), " +
                "${fr.lillite.partage.core.Format.size(aich.savedBytes)} gardés, ${aich.bans} client(s) banni(s)",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        Count(
            "Bannir l'envoyeur de données corrompues",
            if (e.corruptBanHours == 0) "Jamais" else "Pendant ${e.corruptBanHours} h (seulement s'il a envoyé surtout du corrompu)",
            e.corruptBanHours, max = 48, unit = " h",
        ) { v -> vm.updateEmule { it.copy(corruptBanHours = v) } }

        Heading("Anti-leecher")
        Switch2(
            "Détecter les leechers",
            "Refuse l'envoi aux mods de leechers connus (DarkMule, LSD…), aux empreintes impossibles et aux faux clients eMule. Tu peux toujours télécharger chez eux ; les mods honnêtes (Xtreme, MorphXT, ScarAngel…) ne sont jamais visés",
            e.antiLeech,
        ) { v -> vm.updateEmule { it.copy(antiLeech = v) } }
        if (e.antiLeech) {
            Switch2("Vol de crédits", "Plus d'envoi au client dont la clé d'identité contredit celle qu'on connaît pour son empreinte", e.antiLeechCreditThieves) { v -> vm.updateEmule { it.copy(antiLeechCreditThieves = v) } }
            Switch2("Clients agressifs", "Plus d'envoi à qui redemande un slot plus de 5 fois en 10 minutes (eMule redemande toutes les 29 minutes)", e.antiLeechAggressive) { v -> vm.updateEmule { it.copy(antiLeechAggressive = v) } }
            Count("Durée du refus d'envoi", "Pendant ${e.antiLeechHours} h", e.antiLeechHours, max = 48, unit = " h") { v -> vm.updateEmule { it.copy(antiLeechHours = v.coerceAtLeast(1)) } }
            Clickable("Noms et mods à bannir en plus", if (e.antiLeechNames.isEmpty()) "Aucun : la liste intégrée seulement" else e.antiLeechNames.joinToString(", ")) { editing = "leechNames" }
            Switch2("Voleurs de pseudo", "Plus d'envoi à qui prend ton pseudo (seulement si tu en as choisi un à toi)", e.antiLeechNickThief) { v -> vm.updateEmule { it.copy(antiLeechNickThief = v) } }
            Switch2("Faux mods", "Plus d'envoi aux clients dont le nom contient des caractères de contrôle ou qui changent de mod à chaque connexion", e.antiLeechFakeMods) { v -> vm.updateEmule { it.copy(antiLeechFakeMods = v) } }
            Switch2("Abus de l'échange de sources", "Plus d'envoi à qui demande des sources 5 fois bien plus souvent qu'eMule (Anti-XS)", e.antiLeechSxAbuse) { v -> vm.updateEmule { it.copy(antiLeechSxAbuse = v) } }
            Switch2("Listes strictes SDC", "Listes anti-profiteurs des mods chinois (environ 500 noms). Plus strictes : elles visent aussi des mods jugés normaux ailleurs, d'où l'arrêt par défaut. Ne coupe que notre envoi, jamais votre téléchargement", e.antiLeechSdc) { v -> vm.updateEmule { it.copy(antiLeechSdc = v) } }
            Clickable(
                "Liste anti-leecher en ligne",
                (if (e.antiLeechListUrl.isBlank()) "Aucune adresse" else e.antiLeechListUrl + " · ${e.antiLeechOnline.size} nom(s)") +
                    "\nUn nom ou un mod par ligne, téléchargé chaque semaine. Appuie pour changer l'adresse",
            ) { editing = "leechUrl" }
            if (e.antiLeechListUrl.isNotBlank()) TextButton({ vm.updateAntiLeechList() }, Modifier.padding(horizontal = 8.dp)) { Text("Mettre à jour maintenant") }
            Text("Jamais banni : tes amis, et ceux qui t'ont envoyé au moins 1 Mo.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
        Clickable(
            "Liste blanche",
            if (e.ipWhitelist.isEmpty()) "Aucune : adresses jamais filtrées ni bannies" else e.ipWhitelist.joinToString(", "),
        ) { editing = "whitelist" }
        Clickable(
            "Filtre IP fixe",
            if (e.ipStaticBlock.isEmpty()) "Aucun : plages bloquées à la main, en plus du filtre IP" else e.ipStaticBlock.joinToString(", "),
        ) { editing = "staticBlock" }
        Clickable("Clients bannis", if (banCount == 0) "Aucun" else "$banCount client(s) : appuie pour voir ou lever") { editing = "bans" }

        Heading("VPN")
        Clickable(
            "VPN Guard",
            (if (e.vpnGuardCountries.isEmpty()) "Désactivé" else "eMule s'arrête si ton adresse publique est en " + e.vpnGuardCountries.joinToString(", ")) +
                "\nMets ton propre pays : si le VPN tombe et que ta vraie adresse apparaît, eMule se coupe. Vérifié toutes les 2 min (Cloudflare)",
        ) { editing = "guard" }
        Switch2(
            "Port au hasard à chaque démarrage",
            "Un nouveau port à chaque lancement de l'appli. Déconseillé si tu as ouvert un port sur ta box ou ton VPN : il ne servirait plus",
            e.randomPort,
        ) { v -> vm.updateEmule { it.copy(randomPort = v) } }
        Switch2(
            "LanCast (même Wi-Fi)",
            "Les autres téléphones avec Partage P2P sur ton Wi-Fi deviennent des sources de tes téléchargements, à la vitesse du réseau local. " +
                "Seulement en Wi-Fi. Coupé par défaut : ton réseau local saurait que tu as l'appli (pas ce que tu partages)",
            e.lanCast,
        ) { v -> vm.updateEmule { it.copy(lanCast = v) } }
        Clickable(
            "Proxy SOCKS5",
            (e.proxy.ifBlank { "Aucun" }) + (if (e.proxyUser.isNotEmpty()) " · identifiant ${e.proxyUser}" else "") +
                "\nPour les connexions sortantes (serveurs et clients). Kad, l'UDP et les connexions entrantes n'y passent pas : " +
                "ce n'est pas un outil d'anonymat, un VPN l'est. Si le proxy ne répond pas, rien ne sort (pas de repli direct)",
        ) { editing = "proxy" }
        if (e.proxy.isNotBlank()) {
            Clickable("Identifiant du proxy", e.proxyUser.ifBlank { "Aucun" }) { editing = "proxyUser" }
            Clickable("Mot de passe du proxy", if (e.proxyPassword.isEmpty()) "Aucun" else "••••••") { editing = "proxyPass" }
        }
        Switch2(
            "Lier eMule au VPN",
            "Toutes les connexions eMule passent par l'adresse du VPN ; si le VPN tombe, eMule s'arrête aussitôt (aucune fuite) et repart avec lui",
            e.vpnOnly,
        ) { v -> vm.updateEmule { it.copy(vpnOnly = v) } }
        if (e.vpnOnly) Clickable(
            "Interface du VPN",
            (e.vpnInterface.ifBlank { "Automatique (le VPN actif)" }) + " · adresse : " + (vm.engines.vpnAddress()?.hostAddress ?: "aucun VPN actif"),
        ) { editing = "vpnIface" }
        Clickable("Redirection de port du VPN", fwd.label + "\n" + fwd.help + "\nAppuie pour changer") {
            vm.updateEmule { it.copy(vpnForward = (it.vpnForward + 1) % fr.lillite.partage.ed2k.VpnForwardMode.entries.size) }
        }
        if (fwd == fr.lillite.partage.ed2k.VpnForwardMode.NAT_PMP) {
            Clickable("Passerelle NAT-PMP du VPN", e.vpnGateway.ifBlank { "Celle du VPN actif" } + " (Proton : 10.2.0.1)") { editing = "vpnGw" }
        }
        if (fwd == fr.lillite.partage.ed2k.VpnForwardMode.FIXED) {
            Clickable("Port redirigé (TCP)", if (e.vpnFixedTcp == 0) "À indiquer" else e.vpnFixedTcp.toString()) { editing = "vpnTcp" }
            Clickable("Port redirigé (UDP)", if (e.vpnFixedUdp == 0) "Le même que TCP" else e.vpnFixedUdp.toString()) { editing = "vpnUdp" }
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
                    !vm.vpnUp() -> "Aucun VPN actif : eMule garde ses ports habituels."
                    st.ok && target != fr.lillite.partage.ed2k.VpnPortFor.EMULE -> elsewhere
                    st.ok -> "${st.message} · eMule écoute sur TCP ${st.tcp} et UDP ${st.udp}" + (st.publicAddress?.let { " · adresse publique $it" } ?: "") +
                        ". Lance le test de port ci-dessous : il doit dire « ouvert »."
                    st.message.isNotEmpty() -> st.message
                    else -> "Vérification au prochain passage (toutes les 45 s)."
                },
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
            )
        }

        Heading("Identité")
        Text(
            "Ton hash utilisateur et ta clé RSA font ton identité : c'est à elle que les autres attachent tes crédits. Exporte-la pour la garder en changeant de téléphone.",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ idExport.launch("identite-emule.txt") }) { Text("Exporter") }
            TextButton({ idImport.launch(arrayOf("text/*", "application/octet-stream")) }) { Text("Importer") }
        }

        Heading("Pays")
        Switch2("Drapeaux", "Le drapeau du pays devant chaque client et serveur, d'après une base locale (rien n'est envoyé)", e.flags) { v ->
            vm.updateEmule { it.copy(flags = v) }
        }
        if (e.flags) {
            val geo = remember(editing, e.flags) { vm.geoIpInfo() }
            Clickable("Base des pays", "$geo\nMise à jour chaque mois en Wi-Fi. ${fr.lillite.partage.ed2k.GeoIp.CREDIT}") { vm.updateGeoIp() }
            Clickable("Importer une base", "Fichier CSV de DB-IP (début,fin,pays), compressé .gz ou non") { geoImport.launch(arrayOf("*/*")) }
        }

        FamilyTitle("Automatisation")
        Heading("Notifications")
        Switch2("Téléchargement terminé", "Une notification à chaque fichier eMule fini", e.notifyFinished) { v -> vm.updateEmule { it.copy(notifyFinished = v) } }
        Switch2("ID haute perdue", "Prévient quand le serveur te passe en ID basse (port fermé ou VPN changé)", e.notifyHighIdLost) { v -> vm.updateEmule { it.copy(notifyHighIdLost = v) } }
        Switch2("Serveur perdu", "Prévient quand la connexion au serveur tombe", e.notifyServerLost) { v -> vm.updateEmule { it.copy(notifyServerLost = v) } }
        Switch2("Espace presque plein", "Prévient sous 2 Go libres dans le dossier des téléchargements", e.notifyDiskLow) { v -> vm.updateEmule { it.copy(notifyDiskLow = v) } }

        Heading("Communauté")
        Clickable(
            "Qui peut voir mes fichiers partagés",
            listOf("Personne", "Mes amis seulement", "Tout le monde")[e.showShared.coerceIn(0, 2)] + "\nAppuie pour changer",
        ) { vm.updateEmule { it.copy(showShared = (it.showShared + 1) % 3) } }
        Switch2("Messages", "Les autres clients peuvent t'écrire (onglet Clients)", e.messages) { v -> vm.updateEmule { it.copy(messages = v) } }
        if (e.messages) {
            Switch2("Amis seulement", "Ignore les messages de ceux qui ne sont pas tes amis", e.messagesFriendsOnly) { v -> vm.updateEmule { it.copy(messagesFriendsOnly = v) } }
            if (!e.messagesFriendsOnly) Switch2("Captcha", "Un inconnu recopie quelques lettres avant que son premier message t'arrive (comme eMule ; les clients sans captcha reçoivent une explication)", e.chatCaptcha) { v -> vm.updateEmule { it.copy(chatCaptcha = v) } }
            Switch2("Filtre anti-spam", "Un inconnu à qui tu n'as pas répondu ne peut pas envoyer de lien, de mot de spam, ni plus de 3 messages par minute", e.spamFilter) { v -> vm.updateEmule { it.copy(spamFilter = v) } }
            if (e.spamFilter) Clickable("Mots de spam en plus", if (e.spamWords.isEmpty()) "Aucun : la liste intégrée seulement" else e.spamWords.joinToString(", ")) { editing = "spamWords" }
            Switch2("Accusés de lecture", "Tes correspondants Partage P2P voient « lu » quand tu ouvres leur message (« reçu » reste toujours envoyé). Les autres logiciels eMule ne voient que « envoyé »", e.readReceipts) { v -> vm.updateEmule { it.copy(readReceipts = v) } }
            Switch2("Filtre qui apprend", "Chaque « C'est un spam » et « Pas un spam » lui apprend tes goûts ; il agit après 5 exemples de chaque sorte. Rien ne quitte le téléphone", e.spamLearning) { v -> vm.updateEmule { it.copy(spamLearning = v) } }
            if (e.spamLearning) {
                val counts = remember(editing) { vm.learnedCounts() }
                Clickable("Repartir de zéro", "Appris : ${counts.first} spams, ${counts.second} messages normaux. Appuie pour tout oublier") { vm.resetLearning() }
            }
            Switch2("Pièges des spammeurs", "Lettres déguisées, caractères invisibles, liens raccourcis, adresses IP brutes, même texte envoyé par plusieurs inconnus, pseudo qui change sans cesse", e.spamTraps) { v -> vm.updateEmule { it.copy(spamTraps = v) } }
            Count("Garder le dossier Spam", "Les messages retenus sont effacés au bout de ${e.spamDays} jours", e.spamDays, max = 365, unit = " j") { v -> vm.updateEmule { it.copy(spamDays = v.coerceAtLeast(1)) } }
            Switch2("Liste de spammeurs partagée", "Les spammeurs que tu signales sont publiés dans l'annuaire Partage P2P ; un inconnu signalé par 3 membres au moins va au dossier Spam. Coupé par défaut : cela publie tes signalements", e.sharedSpamList) { v -> vm.updateEmule { it.copy(sharedSpamList = v) } }
            Switch2("Résumé du dossier Spam", "Une notification par jour au plus, s'il a reçu de nouveaux messages", e.spamDigest) { v -> vm.updateEmule { it.copy(spamDigest = v) } }
            Switch2("Message d'absence", "Une réponse automatique, une fois par correspondant et par jour. Coupé par défaut : cela écrit à ta place", e.away) { v -> vm.updateEmule { it.copy(away = v) } }
            if (e.away) Clickable("Texte d'absence", e.awayText) { editing = "awayText" }
            Switch2("Pièces jointes automatiques", "Les fichiers envoyés par un ami ou une personne de confiance se téléchargent seuls ; ceux des autres attendent ton accord", e.autoAttachments) { v -> vm.updateEmule { it.copy(autoAttachments = v) } }
            Switch2("Savoir quels amis sont en ligne", "Contacte discrètement tes amis toutes les 10 minutes pour afficher qui est connecté et envoyer les messages en attente", e.probeFriends) { v -> vm.updateEmule { it.copy(probeFriends = v) } }
            Clickable("Réponses rapides", e.quickReplies.joinToString(" · ").ifEmpty { "Aucune" }) { editing = "quickReplies" }
            Switch2("Messages cachés sur l'écran verrouillé", "La notification montre « Nouveau message » sans le texte tant que le téléphone est verrouillé", prefs.privateLockScreen) { v -> vm.update { it.copy(privateLockScreen = v) } }
        }

        Heading("Chat IRC")
        Switch2(
            "Chat IRC",
            "Un onglet IRC dans eMule, comme la fenêtre IRC d'eMule : salons publics et messages privés, liens ed2k cliquables. " +
                "Coupé par défaut ; les gens du salon voient ton pseudo et ton adresse IP (sauf masquage par le serveur)",
            e.ircEnabled,
        ) { v -> vm.updateEmule { it.copy(ircEnabled = v) } }
        if (e.ircEnabled) {
            Clickable("Serveur IRC", "${e.ircServer}:${e.ircPort}" + if (e.ircTls) " (TLS)" else "") { editing = "ircServer" }
            Switch2("Connexion chiffrée (TLS)", "Le port est souvent 6697 en TLS, 6667 sans", e.ircTls) { v -> vm.updateEmule { it.copy(ircTls = v) } }
            Clickable("Pseudo IRC", e.ircNick.ifBlank { "Le même que sur eMule (${e.nickname})" }) { editing = "ircNick" }
            Clickable("Salons rejoints à la connexion", e.ircChannels.joinToString(", ").ifEmpty { "Aucun" }) { editing = "ircChannels" }
            Switch2("Arrivées et départs", "Affiche qui entre et sort des salons", e.ircShowJoins) { v -> vm.updateEmule { it.copy(ircShowJoins = v) } }
        }

        FamilyTitle("Avancé")
        Heading("Avancé")
        Clickable("Tampon d'écriture disque", "${e.diskBufferMb} Mo : moins d'écritures, plus de mémoire (au prochain démarrage d'eMule)") { editing = "diskBuf" }
        Clickable("Taille max. des paquets UDP", "${e.udpPacketSize} octets (traversée de NAT) ; baisse-la si ta connexion a un petit MTU") { editing = "udpPacket" }
        Clickable("Demande de sources aux serveurs", "Toutes les ${e.serverSourcesMinutes} min par fichier (jamais moins de 14 : règle d'eMule)") { editing = "srvSrc" }
        Clickable("Échange de sources avec un client", "Toutes les ${e.clientSourcesMinutes} min (jamais moins de 40 : règle d'eMule)") { editing = "cliSrc" }
        Clickable("Pseudo affiché", e.nickname.ifBlank { "Partage P2P" }) { editing = "nick" }
        Clickable("Mod affiché aux autres clients", fr.lillite.partage.ed2k.ModName.shown(e.modShown)) { editing = "modShown" }
        }
        Spacer(Modifier.height(24.dp))
    }
    }

    when (editing) {
        "urls" -> ListEditor(
            "Annuaires de serveurs",
            "Une adresse par ligne (fichiers server.met). La plupart n'existent qu'en HTTP : chaque serveur reçu est vérifié par UDP avant d'être utilisé.",
            e.listUrls,
            reset = ServerList.DEFAULT_URLS,
            close = { editing = null },
        ) { l -> vm.updateEmule { it.copy(listUrls = l.filter { u -> u.startsWith("http://") || u.startsWith("https://") }) } }
        "exclude" -> ListEditor(
            "Fichiers exclus",
            "Un motif par ligne : * remplace n'importe quel texte, ? un caractère (ex. : *.nfo, brouillon*). Les exclusions intégrées s'appliquent toujours.",
            e.shareExclude,
            reset = emptyList(),
            close = { editing = null },
        ) { l -> vm.updateEmule { it.copy(shareExclude = l) }; vm.rescanShared() }
        "downWifi" -> NumberEditor("Limite de réception en Wi-Fi", "En Ko/s ; 0 = sans limite", e.downloadLimitWifi, { editing = null }) { v -> vm.updateEmule { it.copy(downloadLimitWifi = v.coerceAtLeast(0)) } }
        "downMobile" -> NumberEditor("Limite de réception en données mobiles", "En Ko/s ; 0 = sans limite", e.downloadLimitMobile, { editing = null }) { v -> vm.updateEmule { it.copy(downloadLimitMobile = v.coerceAtLeast(0)) } }
        "pingTol" -> NumberEditor("Tolérance de latence", "En ms, entre 10 et 2000. Plus bas : la ligne reste vive, l'envoi plus lent", e.pingTolerance, { editing = null }) { v -> vm.updateEmule { it.copy(pingTolerance = v.coerceIn(10, 2_000)) } }
        "schedule" -> ScheduleDialog(e.schedule, { editing = null }) { l -> vm.updateEmule { it.copy(schedule = l) } }
        "lineDown" -> NumberEditor("Capacité de la ligne en réception", "En Ko/s ; 0 = la mesurée (test de débit)", e.lineDownKb, { editing = "lineUp" }) { v -> vm.updateEmule { it.copy(lineDownKb = v.coerceAtLeast(0)) } }
        "lineUp" -> NumberEditor("Capacité de la ligne en envoi", "En Ko/s ; 0 = la mesurée (test de débit)", e.lineUpKb, { editing = null }) { v -> vm.updateEmule { it.copy(lineUpKb = v.coerceAtLeast(0)) } }
        "limitWifi" -> NumberEditor("Limite d'envoi en Wi-Fi", "En Ko/s ; 0 = sans limite", e.uploadLimitWifi, { editing = null }) { v -> vm.updateEmule { it.copy(uploadLimitWifi = v) } }
        "limitMobile" -> NumberEditor("Limite d'envoi en données mobiles", "En Ko/s ; 0 = sans limite", e.uploadLimitMobile, { editing = null }) { v -> vm.updateEmule { it.copy(uploadLimitMobile = v) } }
        "srcFile" -> NumberEditor("Sources max. par fichier", "0 = illimité (conseillé : une source refusée peut être la seule à avoir un fichier rare). Sinon 10 au moins", e.maxSourcesPerFile, { editing = null }) { v -> vm.updateEmule { it.copy(maxSourcesPerFile = if (v <= 0) 0 else v.coerceAtLeast(10)) } }
        "srcTotal" -> NumberEditor("Sources max. en tout", "0 = illimité (conseillé). Une source occupe environ 1 Ko de mémoire ; les connexions restent bornées par « Connexions max. »", e.maxSourcesTotal, { editing = null }) { v -> vm.updateEmule { it.copy(maxSourcesTotal = if (v <= 0) 0 else v.coerceAtLeast(100)) } }
        "drop" -> NumberEditor(
            "Sans partie utile depuis (minutes)",
            "0 : ne jamais abandonner. Le rang max. se règle ensuite (0 : pas de limite de rang)",
            e.dropNoNeededMinutes, { editing = "dropRank" },
        ) { v -> vm.updateEmule { it.copy(dropNoNeededMinutes = v.coerceIn(0, 1_440)) } }
        "dropRank" -> NumberEditor("Abandonner au-delà du rang", "Une source où tu es au-delà de ce rang dans la file est remplacée (0 : jamais)", e.dropRankAbove, { editing = null }) { v -> vm.updateEmule { it.copy(dropRankAbove = v.coerceIn(0, 100_000)) } }
        "a4af" -> AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Sources partagées (A4AF)") },
            text = {
                Column {
                    Text("Une source qui a plusieurs de tes fichiers n'en envoie qu'un à la fois : lequel lui demander ?", style = MaterialTheme.typography.bodySmall)
                    fr.lillite.partage.ed2k.A4afMode.entries.forEach { m ->
                        Row(Modifier.fillMaxWidth().clickable { vm.updateEmule { it.copy(a4afMode = m.ordinal) }; editing = null }, verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.RadioButton(e.a4afMode == m.ordinal, { vm.updateEmule { it.copy(a4afMode = m.ordinal) }; editing = null })
                            Text(m.label)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ editing = null }) { Text("Fermer") } },
        )
        "kadResults" -> NumberEditor("Réponses max. par recherche Kad", "0 = toutes (conseillé). Sinon 10 au moins. Pour les recherches enregistrées ; dans l'onglet Recherche, la suite se charge page après page", e.kadMaxResults, { editing = null }) { v -> vm.updateEmule { it.copy(kadMaxResults = if (v <= 0) 0 else v.coerceAtLeast(10)) } }
        "kadNodes" -> ListEditor(
            "Adresses de nodes.dat",
            "Une par ligne, essayées dans l'ordre quand Kad n'a plus de contact (http ou https)",
            e.kadNodesUrls, fr.lillite.partage.ed2k.Ed2kEngine.DEFAULT_NODES_URLS,
            close = { editing = null },
        ) { l -> vm.updateEmule { it.copy(kadNodesUrls = l.filter { u -> u.startsWith("http://") || u.startsWith("https://") }) } }
        "queue" -> NumberEditor("Taille de la file d'attente", "Nombre de clients (eMule : 5000)", e.maxQueue, { editing = null }) { v -> vm.updateEmule { it.copy(maxQueue = v.coerceIn(10, 20_000)) } }
        "awayText" -> TextEditor("Texte d'absence", "Envoyé une fois par jour à chaque correspondant tant que l'absence est active", e.awayText, { editing = null }) { v ->
            vm.updateEmule { it.copy(awayText = v.trim().take(fr.lillite.partage.ed2k.Community.MAX_MESSAGE)) }
        }
        "quickReplies" -> ListEditor(
            "Réponses rapides", "Une réponse par ligne, proposée sous la zone de saisie", e.quickReplies, fr.lillite.partage.EmuleSettings().quickReplies, { editing = null },
        ) { v -> vm.updateEmule { it.copy(quickReplies = v.map { r -> r.trim() }.filter { r -> r.isNotEmpty() }.take(20)) } }
        "spamWords" -> ListEditor(
            "Mots de spam", "Un mot ou une expression par ligne (3 lettres au moins)", e.spamWords, emptyList(), { editing = null },
        ) { v -> vm.updateEmule { it.copy(spamWords = v) } }
        "whitelist" -> ListEditor(
            "Liste blanche", "Une adresse par ligne : 1.2.3.4, 1.2.3.0/24 ou 1.2.3.4-1.2.3.200 ; jamais filtrées ni bannies par adresse",
            e.ipWhitelist, emptyList(), { editing = null },
        ) { v -> vm.updateEmule { it.copy(ipWhitelist = v.filter { l -> fr.lillite.partage.ed2k.IpRanges.parse(l) != null }) } }
        "staticBlock" -> ListEditor(
            "Filtre IP fixe", "Une adresse par ligne : 1.2.3.4, 1.2.3.0/24 ou 1.2.3.4-1.2.3.200 ; toujours bloquées",
            e.ipStaticBlock, emptyList(), { editing = null },
        ) { v -> vm.updateEmule { it.copy(ipStaticBlock = v.filter { l -> fr.lillite.partage.ed2k.IpRanges.parse(l) != null }) } }
        "leechUrl" -> TextEditor("Liste anti-leecher en ligne", "Adresse https d'un fichier texte (un nom par ligne) ; vide = aucune", e.antiLeechListUrl, { editing = null }) { v ->
            if (v.isBlank() || v.startsWith("https://") || v.startsWith("http://")) vm.updateEmule { it.copy(antiLeechListUrl = v.trim(), antiLeechListUpdated = 0) }
        }
        "ircServer" -> TextEditor("Serveur IRC", "hôte:port (ex. ${fr.lillite.partage.ed2k.IrcConfig.DEFAULT_SERVER}:6667)", "${e.ircServer}:${e.ircPort}", { editing = null }) { v ->
            val host = v.substringBeforeLast(':').trim()
            val port = v.substringAfterLast(':', "").trim().toIntOrNull()?.takeIf { it in 1..65_535 } ?: e.ircPort
            if (host.isNotEmpty()) vm.updateEmule { it.copy(ircServer = host, ircPort = port) }
        }
        "ircNick" -> TextEditor("Pseudo IRC", "Lettres, chiffres et _-[]{}|^` ; vide = ton pseudo eMule", e.ircNick, { editing = null }) { v -> vm.updateEmule { it.copy(ircNick = fr.lillite.partage.ed2k.IrcClient.clean(v)) } }
        "ircChannels" -> TextEditor("Salons à rejoindre", "Séparés par des virgules (ex. #emule, #partage)", e.ircChannels.joinToString(", "), { editing = null }) { v ->
            vm.updateEmule { it.copy(ircChannels = v.split(',', ' ').map { c -> c.trim() }.filter { c -> c.length > 1 }.map { c -> if (c.startsWith("#") || c.startsWith("&")) c else "#$c" }.distinct().take(20)) }
        }
        "proxy" -> TextEditor("Proxy SOCKS5", "hôte:port (ex. 127.0.0.1:1080) ; vide = aucun", e.proxy, { editing = null }) { v ->
            vm.updateEmule { it.copy(proxy = v.trim()) }
        }
        "proxyUser" -> TextEditor("Identifiant du proxy", "Vide si le proxy n'en demande pas", e.proxyUser, { editing = null }) { v -> vm.updateEmule { it.copy(proxyUser = v.trim()) } }
        "proxyPass" -> TextEditor("Mot de passe du proxy", "Gardé sur le téléphone seulement", e.proxyPassword, { editing = null }) { v -> vm.updateEmule { it.copy(proxyPassword = v) } }
        "guard" -> TextEditor("VPN Guard", "Codes pays à deux lettres séparés par des virgules (ex. FR) ; vide = désactivé", e.vpnGuardCountries.joinToString(", "), { editing = null }) { v ->
            vm.updateEmule { it.copy(vpnGuardCountries = v.split(',', ' ', ';').map { c -> c.trim().uppercase() }.filter { c -> c.length == 2 && c.all(Char::isLetter) }.toSet()) }
        }
        "leechNames" -> ListEditor(
            "Noms et mods à bannir", "Un mot par ligne (4 lettres au moins pour un pseudo) : tout pseudo ou mod qui le contient est banni",
            e.antiLeechNames, emptyList(), { editing = null },
        ) { v -> vm.updateEmule { it.copy(antiLeechNames = v) } }
        "offered" -> NumberEditor("Fichiers publiés par serveur", "eMule en publie jusqu'à la limite annoncée par chaque serveur ; 2000 convient presque partout", e.maxOffered, { editing = null }) { v -> vm.updateEmule { it.copy(maxOffered = v.coerceIn(0, 20_000)) } }
        "ipUrl" -> TextEditor("Adresse de la liste", "Fichier ipfilter.dat, liste P2P, ou les mêmes en .zip / .gz", e.ipFilterUrl, { editing = null }) { v ->
            if (v.startsWith("http://") || v.startsWith("https://")) vm.updateEmule { it.copy(ipFilterUrl = v) }
        }
        "vpnGw" -> TextEditor("Passerelle NAT-PMP", "Adresse IPv4 de la passerelle dans le VPN (Proton : 10.2.0.1) ; vide = celle du VPN actif", e.vpnGateway, { editing = null }) { v ->
            vm.updateEmule { it.copy(vpnGateway = v.trim()) }
        }
        "vpnTcp" -> NumberEditor("Port redirigé (TCP)", "Le port que ton VPN redirige vers ce téléphone (1 à 65535)", e.vpnFixedTcp, { editing = null }) { v -> vm.updateEmule { it.copy(vpnFixedTcp = v.coerceIn(0, 65_535)) } }
        "recommended" -> RecommendedDialog(vm) { editing = null }
        "profile" -> androidx.compose.material3.AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Profil eMule") },
            text = {
                Column {
                    Column(Modifier.fillMaxWidth().clickable { vm.applyEmuleAuto(); editing = null }.padding(vertical = 8.dp)) {
                        Text("Automatique (conseillé)" + if (e.profileAuto) " (actuel)" else "", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "L'appli choisit pour ce téléphone et ce réseau, toujours au maximum de ce qu'il supporte. Aujourd'hui : " +
                                vm.emuleAutoChoice().let { "${it.profile.label}. ${it.reason}" },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    fr.lillite.partage.EmuleProfile.entries.forEach { p ->
                        Column(Modifier.fillMaxWidth().clickable { vm.applyEmuleProfile(p); editing = null }.padding(vertical = 8.dp)) {
                            Text(p.label + if (p.name == e.profile && !e.profileAuto) " (actuel)" else "", style = MaterialTheme.typography.titleMedium)
                            Text(p.help, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("Tes dossiers, listes, amis et réglages VPN sont gardés.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton({ editing = null }) { Text("Fermer") } },
        )
        "tcpPort" -> NumberEditor("Port TCP", "1024 à 65535 ; pense à le rediriger sur la box si l'ouverture automatique échoue", e.tcpPort, { editing = null }) { v -> if (v in 1024..65_535) vm.updateEmule { it.copy(tcpPort = v) } }
        "udpPort" -> NumberEditor("Port UDP", "0 = TCP + 10", e.udpPort, { editing = null }) { v -> if (v == 0 || v in 1024..65_535) vm.updateEmule { it.copy(udpPort = v) } }
        "maxConn" -> NumberEditor("Connexions max.", "20 à 10000. Seul vrai garde-fou : Android et le routeur de l'opérateur (4G/5G) supportent mal des milliers de connexions ouvertes à la fois. Aucune source n'est perdue : au-delà, elles attendent leur tour", e.maxConnections, { editing = null }) { v -> vm.updateEmule { it.copy(maxConnections = v.coerceIn(20, 10_000)) } }
        "newConn" -> NumberEditor("Nouvelles connexions par 5 s", "5 à 1000 ; trop d'un coup sature certaines box", e.newConnectionsPer5s, { editing = null }) { v -> vm.updateEmule { it.copy(newConnectionsPer5s = v.coerceIn(5, 1_000)) } }
        "halfOpen" -> NumberEditor("Connexions semi-ouvertes max.", "5 à 1000", e.halfOpen, { editing = null }) { v -> vm.updateEmule { it.copy(halfOpen = v.coerceIn(5, 1_000)) } }
        "timeouts" -> NumberEditor("Délai d'ouverture d'une connexion", "Secondes, 5 à 120 (le délai d'inactivité suit : + 10 s)", e.connectTimeout, { editing = null }) { v ->
            vm.updateEmule { it.copy(connectTimeout = v.coerceIn(5, 120), idleTimeout = (v + 10).coerceIn(10, 600)) }
        }
        "altPct" -> NumberEditor("Part des débits alternatifs", "1 à 100 %", e.altPercent, { editing = null }) { v -> vm.updateEmule { it.copy(altPercent = v.coerceIn(1, 100)) } }
        "roaming" -> NumberEditor("Limite de réception en itinérance", "Ko/s ; 0 = sans limite. L'envoi en itinérance suit à 1/20", e.downloadLimitRoaming, { editing = null }) { v ->
            vm.updateEmule { it.copy(downloadLimitRoaming = v.coerceAtLeast(0), uploadLimitRoaming = if (v <= 0) 0 else (v / 20).coerceAtLeast(1)) }
        }
        "quota" -> NumberEditor("Quota de données mobiles", "Mo par mois ; 0 = aucun quota (5 Go = 5120)", e.mobileQuotaMb, { editing = null }) { v -> vm.updateEmule { it.copy(mobileQuotaMb = v.coerceAtLeast(0)) } }
        "minFree" -> NumberEditor("Espace libre minimal", "Mo ; 0 = jamais de pause", e.minFreeMb, { editing = null }) { v -> vm.updateEmule { it.copy(minFreeMb = v.coerceAtLeast(0)) } }
        "partMet" -> NumberEditor("Sauvegarde des .part.met", "Minutes, 1 à 60", e.partMetMinutes, { editing = null }) { v -> vm.updateEmule { it.copy(partMetMinutes = v.coerceIn(1, 60)) } }
        "diskBuf" -> NumberEditor("Tampon d'écriture disque", "Mo, 4 à 256", e.diskBufferMb, { editing = null }) { v -> vm.updateEmule { it.copy(diskBufferMb = v.coerceIn(4, 256)) } }
        "udpPacket" -> NumberEditor("Taille max. des paquets UDP", "Octets, 576 à 1472", e.udpPacketSize, { editing = null }) { v -> vm.updateEmule { it.copy(udpPacketSize = v.coerceIn(576, 1_472)) } }
        "srvSrc" -> NumberEditor("Demande de sources aux serveurs", "Minutes, 14 au moins", e.serverSourcesMinutes, { editing = null }) { v -> vm.updateEmule { it.copy(serverSourcesMinutes = v.coerceAtLeast(14)) } }
        "cliSrc" -> NumberEditor("Échange de sources avec un client", "Minutes, 40 au moins", e.clientSourcesMinutes, { editing = null }) { v -> vm.updateEmule { it.copy(clientSourcesMinutes = v.coerceAtLeast(40)) } }
        "nick" -> TextEditor("Pseudo affiché", "Le nom que voient les autres clients (50 caractères au plus)", e.nickname, { editing = null }) { v -> vm.updateEmule { it.copy(nickname = v.trim().take(50)) } }
        "modShown" -> TextEditor(
            "Mod affiché",
            "Lettres, chiffres, espaces, points et tirets, par exemple « Partage v1.2 ». Les anti-leechers d'eMuleAI et de nombreux mods " +
                "bloquent les envois vers un mod au nom suspect (ponctuation, lettre collée après un chiffre comme dans « P2P »). Jamais « eMule » : Partage P2P reste honnête sur ce qu'il est. " +
                "Le nom commence toujours par « Partage » (« Partage MonMod ») : c'est ainsi que deux Partage P2P se reconnaissent",
            fr.lillite.partage.ed2k.ModName.shown(e.modShown), { editing = null },
            problem = { v ->
                when {
                    v.isEmpty() -> null
                    v.length > 50 -> "50 caractères au plus"
                    v.contains("emule", ignoreCase = true) -> "« eMule » est interdit"
                    !fr.lillite.partage.ed2k.ModName.accepted(v) -> "Nom refusé par les anti-leechers : retire la ponctuation, ou sépare un chiffre de la lettre qui le suit"
                    else -> null
                }
            },
        ) { v -> vm.updateEmule { it.copy(modShown = v.ifEmpty { fr.lillite.partage.ed2k.ModName.DEFAULT }) } }
        "natPort" -> NumberEditor("Port UDP de la traversée", "0 = port TCP + 3", e.linkNatPort, { editing = null }) { v -> vm.updateEmule { it.copy(linkNatPort = v.coerceIn(0, 65_535)) } }
        "stun" -> TextEditor("Serveurs STUN", "hôte:port séparés par des virgules ; vide = les serveurs intégrés", e.stunServers.joinToString(", "), { editing = null }) { v ->
            vm.updateEmule { it.copy(stunServers = v.split(',', ' ', '\n').map { s -> s.trim() }.filter { s -> s.contains(':') }.take(8)) }
        }
        "vpnUdp" -> NumberEditor("Port redirigé (UDP)", "0 = le même que TCP", e.vpnFixedUdp, { editing = null }) { v -> vm.updateEmule { it.copy(vpnFixedUdp = v.coerceIn(0, 65_535)) } }
        "vpnIface" -> TextEditor("Interface du VPN", "Nom de l'interface (tun0, wg0…) ; vide = le VPN actif, quel que soit son nom", e.vpnInterface, { editing = null }) { v ->
            vm.updateEmule { it.copy(vpnInterface = v) }
        }
        "obfuscation" -> AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Obfuscation du protocole") },
            text = {
                Column {
                    Text("Chiffre les échanges (RC4 d'eMule) pour que les fournisseurs d'accès ne puissent pas reconnaître ni brider eMule. Ce n'est pas un anonymat.", style = MaterialTheme.typography.bodySmall)
                    (0..3).forEach { m ->
                        Row(Modifier.fillMaxWidth().clickable { vm.updateEmule { it.copy(obfuscation = m) }; editing = null }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.RadioButton(e.obfuscation == m, { vm.updateEmule { it.copy(obfuscation = m) }; editing = null })
                            Text(obfuscationLabel(m), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ editing = null }) { Text("Fermer") } },
        )
        "hits" -> AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Derniers blocages") },
            text = {
                val hits = vm.ipFilterHits()
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (hits.isEmpty()) Text("Aucun blocage pour l'instant")
                    hits.take(100).forEach { h ->
                        Text("${java.text.DateFormat.getTimeInstance().format(java.util.Date(h.at))} · ${h.address} · ${h.reason}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton({ editing = null }) { Text("Fermer") } },
        )
        "bans" -> {
            var list by remember { mutableStateOf(vm.bans()) }
            AlertDialog(
                onDismissRequest = { editing = null },
                title = { Text("Clients bannis") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        if (list.isEmpty()) Text("Aucun client banni")
                        list.forEach { b ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(b.name, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        listOfNotNull(b.address, b.reason, if (b.uploadOnly) "envoi refusé, téléchargement toujours possible" else null, if (b.until == 0L) "définitif" else "jusqu'à " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(b.until))).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                TextButton({ vm.unban(b.key); list = list - b }) { Text("Lever") }
                            }
                        }
                    }
                },
                confirmButton = { TextButton({ editing = null }) { Text("Fermer") } },
                dismissButton = { if (list.isNotEmpty()) TextButton({ vm.clearBans(); list = emptyList() }) { Text("Tout lever") } },
            )
        }
        "blocked" -> ListEditor(
            "Serveurs bloqués",
            "Un nom ou une adresse par ligne ; * remplace n'importe quel texte (ex. : *spam*, 1.2.3.*).",
            e.blockedServers,
            reset = emptyList(),
            close = { editing = null },
        ) { l -> vm.updateEmule { it.copy(blockedServers = l) } }
    }
}

private fun networkModeLabel(m: Int) = when (m) {
    1 -> "Wi-Fi seulement"
    2 -> "Données mobiles seulement"
    else -> "Wi-Fi, et données mobiles si autorisées"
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
                Text(c.label, style = MaterialTheme.typography.bodyLarge)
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
    Heading("Connexion")
    Switch2("eMule en données mobiles", "Actif par défaut ; ID basse presque sûre (CGNAT) et forfait consommé", e.onMobile) { v -> vm.updateEmule { it.copy(onMobile = v) } }
    Clickable("Réseau utilisé", networkModeLabel(e.networkMode) + "\nAppuie pour changer") { vm.updateEmule { it.copy(networkMode = (it.networkMode + 1) % 3) } }
    Clickable("Ports", "TCP ${e.tcpPort} · UDP " + (if (e.udpPort == 0) e.tcpPort + 10 else e.udpPort)) { open("tcpPort") }
    Switch2("Ouvrir les ports sur la box", "UPnP, NAT-PMP et PCP", e.portMapping) { v -> vm.updateEmule { it.copy(portMapping = v) } }
    Clickable("Chiffrement du protocole", obfuscationLabel(e.obfuscation)) { open("obfuscation") }
    val testing by vm.portTesting.collectAsState()
    val result by vm.portTest.collectAsState()
    TextButton({ vm.testPorts() }, Modifier.padding(horizontal = 8.dp), enabled = !testing) { Text(if (testing) "Test en cours…" else "Tester les ports") }
    result?.let { r ->
        Text(
            "TCP : " + when (r.tcpOpen) { true -> "ouvert"; false -> "fermé"; null -> r.tcpDetail } + (r.highId?.let { if (it) " · ID haute" else " · ID basse" } ?: ""),
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
    }
    Heading("Serveurs et Kad")
    Clickable("Liste des serveurs", SERVER_LIST_HELP) { open("serverList") }
    Switch2("Connexion aux serveurs", "Désactivé : Kad seul", e.servers) { v -> vm.updateEmule { it.copy(servers = v) } }
    Switch2("Mise à jour de la liste au démarrage", "Depuis les annuaires de serveurs, au plus toutes les 6 h", e.updateListOnStart) { v -> vm.updateEmule { it.copy(updateListOnStart = v) } }
    Switch2("Kad", "Le réseau sans serveur : sources et recherche", prefs.kad) { v -> vm.update { it.copy(kad = v) } }
    Heading("Débits")
    Clickable("Limite de réception en Wi-Fi", rateLabel(e.downloadLimitWifi)) { open("downWifi") }
    Switch2(
        "Limite d'envoi automatique en Wi-Fi",
        upAutoLabel(vm),
        e.uploadLimitWifi == fr.lillite.partage.AUTO_LIMIT,
    ) { v -> vm.updateEmule { it.copy(uploadLimitWifi = if (v) fr.lillite.partage.AUTO_LIMIT else 0) } }
    if (e.uploadLimitWifi != fr.lillite.partage.AUTO_LIMIT) Clickable("Limite d'envoi en Wi-Fi", rateLabel(e.uploadLimitWifi)) { open("limitWifi") }
    Clickable("Limite d'envoi en données mobiles", rateLabel(e.uploadLimitMobile)) { open("limitMobile") }
    Heading("Téléchargements et partage")
    Clickable("Sources max. par fichier", if (e.maxSourcesPerFile <= 0) "Illimité" else "${e.maxSourcesPerFile}") { open("srcFile") }
    Switch2("Première et dernière parties d'abord", "L'aperçu des vidéos et des archives marche plus tôt", e.firstLastFirst) { v -> vm.updateEmule { it.copy(firstLastFirst = v) } }
    Clickable("Dossiers partagés", (listOf("Téléchargements eMule") + e.shareFolders.map { vm.shareFolderLabel(it) }).joinToString(", ") + "\nAppuie pour en ajouter") { addFolder() }
    Clickable(
        "Dossier des fichiers terminés",
        if (e.finishedFolder.isEmpty()) "Téléchargements/eMule de l'appli" else android.net.Uri.parse(e.finishedFolder).lastPathSegment.orEmpty(),
    ) { finishedFolder() }
    Heading("Sécurité")
    Switch2("Filtre IP", "Bloque les adresses des listes anti-espions, mis à jour chaque semaine", e.ipFilter) { v -> vm.updateEmule { it.copy(ipFilter = v) } }
    Text("Le mode expert montre tous les réglages : connexions, sources, envoi, mods, VPN, stockage…", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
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
    Clickable(pageTitle("emule-connexion-avancee"), androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.cx_advanced_entry)) {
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
    Text(text, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Switch2(title: String, summary: String, value: Boolean, onChange: (Boolean) -> Unit) {
    val help = settingHelp(title)
    Row(
        Modifier.fillMaxWidth().findMark(title).combinedClickable(onClick = { onChange(!value) }, onLongClick = help.open).rowPadding(16.dp, 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            TitleWithMark(title, help.marked)
            // AF-10: « Masquer les descriptions » (the help button keeps the whole text)
            Display.summary(LocalDisplay.current, summary)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        HelpButton("$title $summary")
        Switch(value, onChange)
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Count(title: String, summary: String, value: Int, max: Int = 10, unit: String = "", onChange: (Int) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val help = settingHelp(title)
    Column(Modifier.fillMaxWidth().findMark(title).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.combinedClickable(onClick = {}, onLongClick = help.open), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { TitleWithMark(title, help.marked) }
            HelpButton("$title $summary")
            Text("${v.roundToInt()}$unit", style = MaterialTheme.typography.titleMedium)
        }
        Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(v, { v = it }, valueRange = 0f..max.toFloat(), steps = max - 1, onValueChangeFinished = { onChange(v.roundToInt()) })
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
                TextButton({ text = reset.joinToString("\n") }) { Text("Valeurs d'origine") }
            }
        },
        confirmButton = {
            TextButton({ save(text.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()); close() }) { Text("Enregistrer") }
        },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

private fun obfuscationLabel(m: Int) = when (m) {
    0 -> "Désactivée"
    1 -> "Acceptée : chiffre si l'autre le demande"
    2 -> "Demandée : chiffre dès que l'autre sait le faire (conseillé, défaut d'eMule)"
    else -> "Exigée : refuse tout échange en clair (moins de sources)"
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
        confirmButton = { TextButton({ save(text.trim()); close() }, enabled = wrong == null) { Text("Enregistrer") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

private fun rateLabel(kib: Int) = if (kib <= 0) "Sans limite" else "$kib Ko/s"

private fun lineLabel(vm: MainViewModel, e: fr.lillite.partage.EmuleSettings): String {
    val down = vm.lineCapacity(false); val up = vm.lineCapacity(true)
    if (down <= 0 && up <= 0) return "Pas encore mesurée (première mesure en Wi-Fi, eMule lancé)"
    val who = when {
        e.lineDownKb > 0 && e.lineUpKb > 0 -> "donnée par toi"
        else -> vm.lineMeasuredAt().takeIf { it > 0 }?.let { "mesurée " + android.text.format.DateUtils.getRelativeTimeSpanString(it) } ?: "donnée par toi"
    }
    return "↓ ${fr.lillite.partage.core.Format.rate(down)} · ↑ ${fr.lillite.partage.core.Format.rate(up)} ($who). Sert aux graphiques, à l'envoi adaptatif et à la limite automatique"
}

private fun upAutoLabel(vm: MainViewModel): String {
    val up = vm.lineCapacity(true)
    return if (up > 0) "80 % de la capacité d'envoi de la ligne : ${fr.lillite.partage.core.Format.rate(up * 80 / 100)}"
    else "80 % de la capacité d'envoi de la ligne ; sans limite tant qu'elle n'est pas mesurée"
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
        confirmButton = { TextButton({ value?.let(save); close() }, enabled = value != null) { Text("Enregistrer") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

private const val SERVER_LIST_HELP =
    "Tous les serveurs connus, avec utilisateurs, fichiers et ping : connexion, favoris, priorité, ajout et import de server.met " +
        "(la même liste que l'onglet eMule › Serveurs)"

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
                    Text("Serveurs eMule", Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
                    TextButton(close) { Text("Fermer") }
                }
                androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { EmuleServersTab(vm, state) }
            }
        }
    }
}

/** CX-31: lease choices, minutes. */
internal val LEASE_CHOICES = listOf(30, 60, 120, 240, 720, 1440)

internal fun leaseLabel(min: Int): String = if (min < 60) "$min min" else "${min / 60} h"

/** CX-41: buffer sizes of the connection button, KiB (0 = the system's, the default). */
internal val BUFFER_CHOICES_KB = listOf(0, 256, 512, 1024, 2048, 4096)

internal fun bufferLabel(kb: Int): String = when {
    kb <= 0 -> "Système (réglé par Android)"
    kb < 1024 -> "$kb Kio"
    else -> "${kb / 1024} Mio"
}

/** CX-31: the methods on, in plain words. */
internal fun mapMethodsLabel(e: fr.lillite.partage.EmuleSettings): String {
    val on = listOfNotNull("PCP".takeIf { e.mapPcp }, "NAT-PMP".takeIf { e.mapNatPmp }, "UPnP".takeIf { e.mapUpnp })
    return if (on.isEmpty()) "Aucune : rien n'est demandé à la box" else on.joinToString(" · ")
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
}
