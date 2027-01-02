package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.PartageApp
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtAutomationSettings
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.ClientBans
import fr.lillite.partage.bittorrent.CountryFilter
import fr.lillite.partage.bittorrent.NetworkLimits
import fr.lillite.partage.bittorrent.RateGroup
import fr.lillite.partage.bittorrent.SpeedAdvice
import fr.lillite.partage.bittorrent.TrackerRule
import fr.lillite.partage.bittorrent.VpnGuard
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL

private typealias SetA = ((BtAutomationSettings) -> BtAutomationSettings) -> Unit

private fun setA(vm: MainViewModel): SetA = { f -> vm.updateBt { it.copy(automation = f(it.automation)) } }

private fun kibOf(v: Int) = if (v <= 0) 0 else (v / 1024).coerceAtLeast(1)

/** LD-6: settings per tracker host. */
@Composable
internal fun TrackerRulesPart(vm: MainViewModel, a: BtAutomationSettings, set: ((BtAutomationSettings) -> BtAutomationSettings) -> Unit) {
    var editing by remember { mutableStateOf<Int?>(null) }
    OrgTitle(appText(R.string.bt_btautomationparts_reglages_tracker))
    OrgNote(appText(R.string.bt_btautomationparts_appliques_ajout_ecran))
    a.trackerRules.forEachIndexed { i, r ->
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ editing = i }, Modifier.weight(1f)) { Text(r.host + (if (r.category.isNotBlank()) " → ${r.category}" else "")) }
            TextButton({ set { it.copy(trackerRules = it.trackerRules.filterIndexed { j, _ -> j != i }) } }) { Text(appText(R.string.bt_btautomationparts_retirer)) }
        }
    }
    TextButton({ editing = -1 }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.bt_btautomationparts_ajouter_reglage_tracker)) }
    editing?.let { i ->
        val old = a.trackerRules.getOrNull(i) ?: TrackerRule("")
        var host by remember(i) { mutableStateOf(old.host) }
        var cat by remember(i) { mutableStateOf(old.category) }
        var ratio by remember(i) { mutableStateOf(old.ratio?.toString().orEmpty()) }
        var minutes by remember(i) { mutableStateOf(old.seedMinutes?.toString().orEmpty()) }
        var down by remember(i) { mutableStateOf(kibOf(old.downloadLimit).toString()) }
        var up by remember(i) { mutableStateOf(kibOf(old.uploadLimit).toString()) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(appText(R.string.bt_btautomationparts_reglage_tracker)) },
            text = {
                Column {
                    OutlinedTextField(host, { host = it.trim() }, singleLine = true, label = { Text(appText(R.string.bt_btautomationparts_hote_tracker_tracker)) })
                    OutlinedTextField(cat, { cat = it }, singleLine = true, label = { Text(appText(R.string.bt_addtorrentscreen_categorie)) })
                    OutlinedTextField(ratio, { ratio = it }, singleLine = true, label = { Text(appText(R.string.bt_btautomationparts_ratio_atteindre_vide)) })
                    OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit) }, singleLine = true, label = { Text(appText(R.string.bt_btautomationparts_minutes_partage_vide)) })
                    OutlinedTextField(down, { down = it.filter(Char::isDigit) }, singleLine = true, label = { Text(appText(R.string.bt_btautomationparts_reception_kio_aucune)) })
                    OutlinedTextField(up, { up = it.filter(Char::isDigit) }, singleLine = true, label = { Text(appText(R.string.bt_btautomationparts_envoi_kio_aucune)) })
                }
            },
            confirmButton = {
                TextButton({
                    val r = old.copy(
                        host = host, category = cat.trim(), ratio = ratio.replace(',', '.').toFloatOrNull(), seedMinutes = minutes.toIntOrNull(),
                        downloadLimit = BtSettings.rateBytes(down.toLongOrNull() ?: 0), uploadLimit = BtSettings.rateBytes(up.toLongOrNull() ?: 0),
                    )
                    set { s -> s.copy(trackerRules = if (i < 0) s.trackerRules + r else s.trackerRules.mapIndexed { j, x -> if (j == i) r else x }) }
                    editing = null
                }, enabled = host.contains('.')) { Text(appText(R.string.bt_btautomationparts_enregistrer)) }
            },
            dismissButton = { TextButton({ editing = null }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
        )
    }
}

/** Réglages › BitTorrent › Débits avancés (LD-35): priorities and groups, µTP, latency, networks, quota. */
@Composable
fun BtRatesScreen(vm: MainViewModel, bt: BtSettings) {
    val a = bt.automation
    val set = setA(vm)
    val n = a.network
    val netF: ((NetworkLimits) -> NetworkLimits) -> Unit = { f -> set { it.copy(network = f(it.network)) } }
    LazyColumn(Modifier.fillMaxSize().testTag("bt-debits")) {
        item { GroupsPart(a, set) }
        item {
            HorizontalDivider()
            OrgTitle(appText(R.string.bt_btautomationparts_reseau_local))
            OrgSwitch(appText(R.string.bt_btautomationparts_pairs_reseau_local), appText(R.string.bt_btautomationparts_appareils_maison_comptent), !bt.limitLanPeers) { v -> vm.updateBt { it.copy(limitLanPeers = !v) } }
            OrgNumber(appText(R.string.bt_btautomationparts_limite_connexions_reception), kibOf(a.utpDownloadLimit), 0..1_000_000) { v -> set { it.copy(utpDownloadLimit = v * 1024) } }
            OrgNumber(appText(R.string.bt_btautomationparts_limite_connexions_envoi), kibOf(a.utpUploadLimit), 0..1_000_000) { v -> set { it.copy(utpUploadLimit = v * 1024) } }
            OrgNote(appText(R.string.bt_btautomationparts_ces_limites_ajoutent))
        }
        item {
            HorizontalDivider()
            OrgTitle(appText(R.string.bt_btautomationparts_envoi_regle_selon))
            OrgNote(if (bt.autoUploadLimit) appText(R.string.bt_btautomationparts_actif_envoi_baisse) else appText(R.string.bt_btautomationparts_coupe_reglages_bittorrent))
            OrgNumber(appText(R.string.bt_btautomationparts_jamais_dessous_kio), a.autoUpload.floorKiB, 1..100_000) { v -> set { it.copy(autoUpload = it.autoUpload.copy(floorKiB = v)) } }
            OrgNumber(appText(R.string.bt_btautomationparts_jamais_dessus_kio), a.autoUpload.ceilingKiB, 0..1_000_000) { v -> set { it.copy(autoUpload = it.autoUpload.copy(ceilingKiB = v)) } }
            OrgNumber(appText(R.string.bt_btautomationparts_latence_plus_toleree), a.autoUpload.highDeltaMs, 20..2000) { v -> set { it.copy(autoUpload = it.autoUpload.copy(highDeltaMs = v)) } }
        }
        item { HorizontalDivider(); SpeedTestPart(vm) }
        item {
            HorizontalDivider()
            OrgTitle(appText(R.string.bt_btautomationparts_donnees_mobiles_chargeur))
            OrgNumber(appText(R.string.bt_btautomationparts_donnees_mobiles_reception), kibOf(n.mobileDownload), 0..1_000_000) { v -> netF { x -> x.copy(mobileDownload = v * 1024) } }
            OrgNumber(appText(R.string.bt_btautomationparts_donnees_mobiles_envoi), kibOf(n.mobileUpload), 0..1_000_000) { v -> netF { x -> x.copy(mobileUpload = v * 1024) } }
            OrgSwitch(appText(R.string.bt_btautomationparts_partager_seulement), appText(R.string.bt_btautomationparts_telechargement_continue_donnees), n.uploadOnlyOnWifi) { v -> netF { x -> x.copy(uploadOnlyOnWifi = v) } }
            OrgSwitch(appText(R.string.bt_btautomationparts_partager_seulement_chargeur), null, n.uploadOnlyCharging) { v -> netF { x -> x.copy(uploadOnlyCharging = v) } }
            OrgChoice(appText(R.string.bt_btautomationparts_itinerance), NetworkLimits.Roaming.entries, n.roaming, { it.label }) { v -> netF { x -> x.copy(roaming = v) } }
            OrgChoice(appText(R.string.bt_btautomationparts_pendant_appel), NetworkLimits.CallMode.entries, n.duringCall, { it.label }) { v -> netF { x -> x.copy(duringCall = v) } }
            OrgSwitch(appText(R.string.bt_btautomationparts_aussi_quand_autre), null, n.duringMedia) { v -> netF { x -> x.copy(duringMedia = v) } }
        }
        item { HorizontalDivider(); QuotaPart(vm, a, set) }
    }
}

/** LD-9, LD-10: groups that share a limit. */
@Composable
private fun GroupsPart(a: BtAutomationSettings, set: SetA) {
    var name by rememberSaveable { mutableStateOf("") }
    var cat by rememberSaveable { mutableStateOf("") }
    var tag by rememberSaveable { mutableStateOf("") }
    var down by rememberSaveable { mutableStateOf("") }
    var up by rememberSaveable { mutableStateOf("") }
    Column {
        OrgTitle(appText(R.string.bt_btautomationparts_priorites_groupes_debit))
        OrgNote(appText(R.string.bt_btautomationparts_priorite_chaque_torrent))
        a.rateGroups.forEach { g ->
            Row(Modifier.padding(horizontal = 8.dp)) {
                Text(
                    appText(R.string.bt_libelle, g.name) + listOfNotNull(
                        g.category.takeIf { it.isNotBlank() }?.let { appText(R.string.bt_btautomationparts_categorie, it) },
                        g.tag.takeIf { it.isNotBlank() }?.let { appText(R.string.bt_btautomationparts_etiquette, it) },
                        g.members.size.takeIf { it > 0 }?.let { appText(R.string.bt_btautomationparts_torrent, it) },
                    ).joinToString(", ") +
                        " · ${if (g.downloadLimit > 0) Format.rate(g.downloadLimit.toLong()) else "∞"} / ${if (g.uploadLimit > 0) Format.rate(g.uploadLimit.toLong()) else "∞"}",
                    Modifier.weight(1f).padding(8.dp),
                )
                TextButton({ set { it.copy(rateGroups = it.rateGroups - g) } }) { Text(appText(R.string.bt_btautomationparts_retirer)) }
            }
        }
        OutlinedTextField(name, { name = it }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text(appText(R.string.bt_btautomationparts_nom_groupe)) })
        OutlinedTextField(cat, { cat = it }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text(appText(R.string.bt_btautomationparts_categorie_facultatif)) })
        OutlinedTextField(tag, { tag = it }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text(appText(R.string.bt_btautomationparts_etiquette_facultatif)) })
        OutlinedTextField(down, { down = it.filter(Char::isDigit) }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text(appText(R.string.bt_btautomationparts_reception_partagee_kio)) })
        OutlinedTextField(up, { up = it.filter(Char::isDigit) }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text(appText(R.string.bt_btautomationparts_envoi_partage_kio)) })
        TextButton({
            val g = RateGroup(name.trim(), cat.trim(), tag.trim(), emptySet(), BtSettings.rateBytes(down.toLongOrNull() ?: 0), BtSettings.rateBytes(up.toLongOrNull() ?: 0))
            set { it.copy(rateGroups = it.rateGroups.filter { x -> x.name != g.name } + g) }
            name = ""; cat = ""; tag = ""; down = ""; up = ""
        }, Modifier.padding(horizontal = 8.dp), enabled = name.isNotBlank()) { Text(appText(R.string.bt_btautomationparts_ajouter_groupe)) }
    }
}

/** LD-13: a speed test (Cloudflare's public test files), and the limits it proposes. */
@Composable
private fun SpeedTestPart(vm: MainViewModel) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var advice by remember { mutableStateOf<SpeedAdvice.Advice?>(null) }
    var error by remember { mutableStateOf("") }
    Column {
        OrgTitle(appText(R.string.bt_btautomationparts_test_debit))
        OrgNote(appText(R.string.bt_btautomationparts_telecharge_puis_envoie))
        Button({
            running = true; error = ""; advice = null
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { measure() } }
                    .onSuccess { (d, u) -> advice = SpeedAdvice.of(d, u) }.onFailure { error = it.message ?: appText(R.string.bt_btautomationparts_echec) }
                running = false
            }
        }, Modifier.padding(horizontal = 16.dp), enabled = !running) { Text(if (running) appText(R.string.bt_btautomationparts_mesure_cours) else appText(R.string.bt_btautomationparts_mesurer_debit)) }
        advice?.let { ad ->
            OrgNote(ad.explanation)
            TextButton({ vm.updateBt { it.copy(downloadLimit = ad.downloadLimit, uploadLimit = ad.uploadLimit) } }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.bt_btautomationparts_appliquer_ces_limites)) }
        }
        if (error.isNotEmpty()) OrgNote(appText(R.string.bt_btautomationparts_mesure_impossible, error))
    }
}

/** Bytes per second down then up, about 10 seconds each at most. */
private fun measure(): Pair<Long, Long> {
    fun open(u: String) = fr.lillite.partage.core.net.NetGuard.open(URL(u)).apply { connectTimeout = 10_000; readTimeout = 15_000; setRequestProperty("User-Agent", "PartageP2P") }
    val d = open("https://speed.cloudflare.com/__down?bytes=25000000")
    val t0 = System.currentTimeMillis()
    var got = 0L
    d.inputStream.use { s ->
        val buf = ByteArray(64 * 1024)
        var r = 0
        while (r >= 0 && System.currentTimeMillis() - t0 < 10_000) { r = s.read(buf); if (r > 0) got += r }
    }
    val down = SpeedAdvice.rate(got, System.currentTimeMillis() - t0)
    val u = open("https://speed.cloudflare.com/__up").apply { requestMethod = "POST"; doOutput = true; setFixedLengthStreamingMode(5_000_000) }
    val t1 = System.currentTimeMillis()
    u.outputStream.use { o -> val buf = ByteArray(64 * 1024); var left = 5_000_000; while (left > 0) { val n = minOf(left, buf.size); o.write(buf, 0, n); left -= n } }
    u.responseCode
    val up = SpeedAdvice.rate(5_000_000, System.currentTimeMillis() - t1)
    return down to up
}

/** LD-16: monthly mobile data budget. */
@Composable
private fun QuotaPart(vm: MainViewModel, a: BtAutomationSettings, set: SetA) {
    val q = a.quota
    val watch = (vm.getApplication<PartageApp>()).btAutomation
    val used by watch.quota.collectAsState()
    Column(Modifier.padding(bottom = 16.dp)) {
        OrgTitle(appText(R.string.bt_btautomationparts_quota_mensuel_donnees))
        OrgNumber(appText(R.string.bt_btautomationparts_quota_bittorrent_mois), (q.bytes / (1024 * 1024)).toInt(), 0..10_000_000) { v -> set { it.copy(quota = it.quota.copy(bytes = v * 1024L * 1024)) } }
        OrgNumber(appText(R.string.bt_btautomationparts_jour_compte_repart), q.startDay, 1..28) { v -> set { it.copy(quota = it.quota.copy(startDay = v)) } }
        OrgNumber(appText(R.string.bt_btautomationparts_alerte), q.warnPercent, 1..100) { v -> set { it.copy(quota = it.quota.copy(warnPercent = v)) } }
        OrgNote(appText(R.string.bt_btautomationparts_utilise_mois, Format.size(used.used)) + if (q.bytes > 0) appText(R.string.bt_btautomationparts_pause_donnees_mobiles, Format.size(q.bytes)) else "")
        TextButton({ watch.resetQuota() }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.bt_btautomationparts_remettre_compte_zero)) }
    }
}

/** Réglages › BitTorrent › Sécurité (LD-35): leechers, clients, countries, block lists, VPN, I2P. */
@Composable
fun BtSecurityScreen(vm: MainViewModel, bt: BtSettings) {
    val a = bt.automation
    val set = setA(vm)
    val state by vm.engines.torrent.automation.collectAsState()
    val scope = rememberCoroutineScope()
    // the SAM bridge and the router's own state are asked on a background thread (a socket, a
    // binder call), every 5 s: the bridge answers within seconds, the tunnels come minutes later
    val i2p by androidx.compose.runtime.produceState(false to null as String?, bt.i2pBuiltIn) {
        while (bt.i2pBuiltIn) {
            value = withContext(Dispatchers.IO) {
                runCatching { vm.engines.i2pReady() }.getOrDefault(false) to
                    runCatching { fr.lillite.partage.networks.I2pProgress.text(vm.engines.i2pRouterState()) }.getOrNull()
            }
            kotlinx.coroutines.delay(5_000)
        }
    }
    val (i2pReady, i2pProgress) = i2p
    ForgetTypedAddresses()
    LazyColumn(Modifier.fillMaxSize().testTag("bt-securite")) {
        item {
            OrgTitle(appText(R.string.bt_btautomationparts_pairs_font_prendre))
            OrgSwitch(
                appText(R.string.bt_btautomationparts_bannir_sangsues),
                appText(R.string.bt_btautomationparts_clients_connus_jamais),
                a.leechBan,
            ) { v -> set { it.copy(leechBan = v) } }
            OrgNote(appText(R.string.bt_btautomationparts_clients_bannis_expression))
            OrgTextList(appText(R.string.bt_btautomationparts_expression_badclient), a.clientBans, emptyList(), { ClientBans.invalid(listOf(it)).isEmpty() }) { v -> set { it.copy(clientBans = v) } }
        }
        item {
            HorizontalDivider()
            OrgTitle(appText(R.string.bt_btautomationparts_filtre_pays))
            OrgChoice(appText(R.string.bt_btautomationparts_mode), CountryFilter.Mode.entries, a.countryFilter.mode, { it.label }) { v -> set { it.copy(countryFilter = it.countryFilter.copy(mode = v)) } }
            OrgTextList(appText(R.string.bt_btautomationparts_code_pays), a.countryFilter.countries.toList(), listOf("FR", "BE", "CH", "CA", "US", "DE", "NL"), { it.trim().length == 2 && it.all(Char::isLetter) }) { v ->
                set { it.copy(countryFilter = it.countryFilter.copy(countries = v.map { c -> c.uppercase() }.toSet())) }
            }
            OrgNote(appText(R.string.bt_btautomationparts_base_pays_appli, state.countryRanges))
        }
        item {
            HorizontalDivider()
            OrgTitle(appText(R.string.bt_btautomationparts_listes_blocage))
            OrgTextList(appText(R.string.bt_btautomationparts_adresse_https_liste), a.blocklistUrls, emptyList(), { it.startsWith("https://") }) { v -> set { it.copy(blocklistUrls = v) } }
            OrgNumber(appText(R.string.bt_btautomationparts_mise_jour_toutes), a.blocklistRefreshHours, 1..720) { v -> set { it.copy(blocklistRefreshHours = v) } }
            OrgNote(appText(R.string.bt_btautomationparts_fusionnees_sans_doublon, state.blocklistRanges))
            TextButton({ scope.launch { vm.engines.torrent.refreshBlocklistsNow() } }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.bt_btautomationparts_mettre_jour_maintenant)) }
        }
        item {
            HorizontalDivider()
            OrgTitle("VPN")
            OrgSwitch(
                appText(R.string.bt_btautomationparts_tout_couper_interface),
                appText(R.string.bt_btautomationparts_interface_choisie_reglages),
                a.vpnKillSwitch,
            ) { v -> set { it.copy(vpnKillSwitch = v) } }
            OrgNote(
                when (state.vpn) {
                    VpnGuard.State.OFF -> appText(R.string.bt_btautomationparts_aucune_interface_choisie)
                    VpnGuard.State.UP -> appText(R.string.bt_btautomationparts_interface_presente_bittorrent)
                    VpnGuard.State.DOWN -> appText(R.string.bt_btautomationparts_interface_absente_tout)
                },
            )
            OrgSwitch(appText(R.string.bt_btautomationparts_demander_port_vpn), appText(R.string.bt_btautomationparts_methode_proton_vpn), a.vpnNatPmp) { v -> set { it.copy(vpnNatPmp = v) } }
            var gw by rememberSaveable(a.vpnGateway) { mutableStateOf(a.vpnGateway) }
            // saved by its button: each typed letter would reconfigure the engine
            OutlinedTextField(gw, { gw = it.trim() }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text(appText(R.string.bt_btautomationparts_passerelle_vpn)) })
            TextButton({ set { s -> s.copy(vpnGateway = gw) } }, Modifier.padding(horizontal = 8.dp), enabled = gw != a.vpnGateway && gw.isNotBlank()) { Text(appText(R.string.bt_btautomationparts_enregistrer_passerelle)) }
            OrgNumber(appText(R.string.bt_btautomationparts_port_ouvert_autre), a.vpnForwardedPort, 0..65535) { v -> set { it.copy(vpnForwardedPort = v) } }
            OrgNote(if (state.forwardedPort > 0) appText(R.string.bt_btautomationparts_port_ecoute, state.forwardedPort) else state.forwardError.ifBlank { appText(R.string.bt_btautomationparts_aucun_port_demande) })
        }
        item {
            HorizontalDivider()
            OrgTitle(appText(R.string.bt_btautomationparts_routeur_integre))
            // the bridge answers long before the tunnels exist: « ready » only with them
            OrgNote(
                when {
                    !bt.i2pBuiltIn -> appText(R.string.bt_btautomationparts_coupe)
                    i2pProgress != null -> i2pProgress
                    i2pReady -> appText(R.string.bt_btautomationparts_pret_pont_sam)
                    else -> appText(R.string.bt_btautomationparts_demarrage_cours_premier)
                },
            )
        }
        item {
            OrgNote(appText(R.string.bt_btautomationparts_torrents_prives_ces))
        }
    }
}
