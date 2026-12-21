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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.PartageApp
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private typealias SetA = ((BtAutomationSettings) -> BtAutomationSettings) -> Unit

private fun setA(vm: MainViewModel): SetA = { f -> vm.updateBt { it.copy(automation = f(it.automation)) } }

private fun kibOf(v: Int) = if (v <= 0) 0 else (v / 1024).coerceAtLeast(1)

/** LD-6: settings per tracker host. */
@Composable
internal fun TrackerRulesPart(vm: MainViewModel, a: BtAutomationSettings, set: ((BtAutomationSettings) -> BtAutomationSettings) -> Unit) {
    var editing by remember { mutableStateOf<Int?>(null) }
    OrgTitle("Réglages par tracker (LD-6)")
    OrgNote("Appliqués à l'ajout, là où l'écran d'ajout et les règles n'ont rien choisi.")
    a.trackerRules.forEachIndexed { i, r ->
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ editing = i }, Modifier.weight(1f)) { Text(r.host + (if (r.category.isNotBlank()) " → ${r.category}" else "")) }
            TextButton({ set { it.copy(trackerRules = it.trackerRules.filterIndexed { j, _ -> j != i }) } }) { Text("Retirer") }
        }
    }
    TextButton({ editing = -1 }, Modifier.padding(horizontal = 8.dp)) { Text("Ajouter un réglage par tracker") }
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
            title = { Text("Réglage par tracker") },
            text = {
                Column {
                    OutlinedTextField(host, { host = it.trim() }, singleLine = true, label = { Text("Hôte du tracker (tracker.exemple.org)") })
                    OutlinedTextField(cat, { cat = it }, singleLine = true, label = { Text("Catégorie") })
                    OutlinedTextField(ratio, { ratio = it }, singleLine = true, label = { Text("Ratio à atteindre (vide = général)") })
                    OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit) }, singleLine = true, label = { Text("Minutes de partage (vide = général)") })
                    OutlinedTextField(down, { down = it.filter(Char::isDigit) }, singleLine = true, label = { Text("Réception (Kio/s, 0 = aucune)") })
                    OutlinedTextField(up, { up = it.filter(Char::isDigit) }, singleLine = true, label = { Text("Envoi (Kio/s, 0 = aucune)") })
                }
            },
            confirmButton = {
                TextButton({
                    val r = old.copy(
                        host = host, category = cat.trim(), ratio = ratio.replace(',', '.').toFloatOrNull(), seedMinutes = minutes.toIntOrNull(),
                        downloadLimit = (down.toIntOrNull() ?: 0) * 1024, uploadLimit = (up.toIntOrNull() ?: 0) * 1024,
                    )
                    set { s -> s.copy(trackerRules = if (i < 0) s.trackerRules + r else s.trackerRules.mapIndexed { j, x -> if (j == i) r else x }) }
                    editing = null
                }, enabled = host.contains('.')) { Text("Enregistrer") }
            },
            dismissButton = { TextButton({ editing = null }) { Text("Annuler") } },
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
            OrgTitle("Réseau local et µTP (LD-11)")
            OrgSwitch("Pairs du réseau local hors limites", "Les appareils de la maison ne comptent pas dans les limites.", !bt.limitLanPeers) { v -> vm.updateBt { it.copy(limitLanPeers = !v) } }
            OrgNumber("Limite des connexions µTP : réception (Kio/s, 0 = aucune)", kibOf(a.utpDownloadLimit), 0..1_000_000) { v -> set { it.copy(utpDownloadLimit = v * 1024) } }
            OrgNumber("Limite des connexions µTP : envoi (Kio/s, 0 = aucune)", kibOf(a.utpUploadLimit), 0..1_000_000) { v -> set { it.copy(utpUploadLimit = v * 1024) } }
            OrgNote("Ces limites s'ajoutent aux limites générales (la plus basse l'emporte).")
        }
        item {
            HorizontalDivider()
            OrgTitle("Envoi réglé selon la latence (LD-12)")
            OrgNote(if (bt.autoUploadLimit) "Actif : l'envoi baisse quand la latence monte, comme l'USS d'eMule." else "Coupé dans Réglages › BitTorrent › Vitesse.")
            OrgNumber("Jamais en dessous de (Kio/s)", a.autoUpload.floorKiB, 1..100_000) { v -> set { it.copy(autoUpload = it.autoUpload.copy(floorKiB = v)) } }
            OrgNumber("Jamais au-dessus de (Kio/s, 0 = sans plafond)", a.autoUpload.ceilingKiB, 0..1_000_000) { v -> set { it.copy(autoUpload = it.autoUpload.copy(ceilingKiB = v)) } }
            OrgNumber("Latence en plus tolérée (ms)", a.autoUpload.highDeltaMs, 20..2000) { v -> set { it.copy(autoUpload = it.autoUpload.copy(highDeltaMs = v)) } }
        }
        item { HorizontalDivider(); SpeedTestPart(vm) }
        item {
            HorizontalDivider()
            OrgTitle("Données mobiles, chargeur, itinérance, appels")
            OrgNumber("Données mobiles : réception (Kio/s, 0 = les limites générales) (LD-14)", kibOf(n.mobileDownload), 0..1_000_000) { v -> netF { x -> x.copy(mobileDownload = v * 1024) } }
            OrgNumber("Données mobiles : envoi (Kio/s, 0 = les limites générales)", kibOf(n.mobileUpload), 0..1_000_000) { v -> netF { x -> x.copy(mobileUpload = v * 1024) } }
            OrgSwitch("Partager seulement en Wi-Fi (LD-15)", "Le téléchargement continue sur les données mobiles.", n.uploadOnlyOnWifi) { v -> netF { x -> x.copy(uploadOnlyOnWifi = v) } }
            OrgSwitch("Partager seulement sur chargeur (LD-15)", null, n.uploadOnlyCharging) { v -> netF { x -> x.copy(uploadOnlyCharging = v) } }
            OrgChoice("En itinérance (LD-17)", NetworkLimits.Roaming.entries, n.roaming, { it.label }) { v -> netF { x -> x.copy(roaming = v) } }
            OrgChoice("Pendant un appel (LD-18)", NetworkLimits.CallMode.entries, n.duringCall, { it.label }) { v -> netF { x -> x.copy(duringCall = v) } }
            OrgSwitch("Aussi quand une autre appli joue du son (vidéo, musique)", null, n.duringMedia) { v -> netF { x -> x.copy(duringMedia = v) } }
        }
        item { HorizontalDivider(); QuotaPart(vm, a, set) }
    }
}

/** LD-9, LD-10: groups that share a limit. */
@Composable
private fun GroupsPart(a: BtAutomationSettings, set: SetA) {
    var name by remember { mutableStateOf("") }
    var cat by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf("") }
    var down by remember { mutableStateOf("") }
    var up by remember { mutableStateOf("") }
    Column {
        OrgTitle("Priorités et groupes de débit (LD-8 à LD-10)")
        OrgNote("La priorité de chaque torrent (haute, normale, basse) se choisit dans son menu. Un groupe partage une limite entre tous ses torrents : une catégorie, une étiquette, ou des torrents choisis à la main.")
        a.rateGroups.forEach { g ->
            Row(Modifier.padding(horizontal = 8.dp)) {
                Text(
                    "${g.name} : " + listOfNotNull(
                        g.category.takeIf { it.isNotBlank() }?.let { "catégorie $it" },
                        g.tag.takeIf { it.isNotBlank() }?.let { "étiquette $it" },
                        g.members.size.takeIf { it > 0 }?.let { "$it torrent(s)" },
                    ).joinToString(", ") +
                        " · ${if (g.downloadLimit > 0) Format.rate(g.downloadLimit.toLong()) else "∞"} / ${if (g.uploadLimit > 0) Format.rate(g.uploadLimit.toLong()) else "∞"}",
                    Modifier.weight(1f).padding(8.dp),
                )
                TextButton({ set { it.copy(rateGroups = it.rateGroups - g) } }) { Text("Retirer") }
            }
        }
        OutlinedTextField(name, { name = it }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text("Nom du groupe") })
        OutlinedTextField(cat, { cat = it }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text("Catégorie (facultatif)") })
        OutlinedTextField(tag, { tag = it }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text("Étiquette (facultatif)") })
        OutlinedTextField(down, { down = it.filter(Char::isDigit) }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text("Réception partagée (Kio/s)") })
        OutlinedTextField(up, { up = it.filter(Char::isDigit) }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text("Envoi partagé (Kio/s)") })
        TextButton({
            val g = RateGroup(name.trim(), cat.trim(), tag.trim(), emptySet(), (down.toIntOrNull() ?: 0) * 1024, (up.toIntOrNull() ?: 0) * 1024)
            set { it.copy(rateGroups = it.rateGroups.filter { x -> x.name != g.name } + g) }
            name = ""; cat = ""; tag = ""; down = ""; up = ""
        }, Modifier.padding(horizontal = 8.dp), enabled = name.isNotBlank()) { Text("Ajouter le groupe") }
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
        OrgTitle("Test de débit (LD-13)")
        OrgNote("Télécharge puis envoie quelques mégaoctets de données sans valeur vers le test public de Cloudflare (speed.cloudflare.com). Rien n'est appliqué sans votre accord.")
        Button({
            running = true; error = ""; advice = null
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { measure() } }
                    .onSuccess { (d, u) -> advice = SpeedAdvice.of(d, u) }.onFailure { error = it.message ?: "échec" }
                running = false
            }
        }, Modifier.padding(horizontal = 16.dp), enabled = !running) { Text(if (running) "Mesure en cours…" else "Mesurer le débit") }
        advice?.let { ad ->
            OrgNote(ad.explanation)
            TextButton({ vm.updateBt { it.copy(downloadLimit = ad.downloadLimit, uploadLimit = ad.uploadLimit) } }, Modifier.padding(horizontal = 8.dp)) { Text("Appliquer ces limites") }
        }
        if (error.isNotEmpty()) OrgNote("Mesure impossible : $error")
    }
}

/** Bytes per second down then up, about 10 seconds each at most. */
private fun measure(): Pair<Long, Long> {
    fun open(u: String) = (URL(u).openConnection() as HttpURLConnection).apply { connectTimeout = 10_000; readTimeout = 15_000; setRequestProperty("User-Agent", "PartageP2P") }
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
        OrgTitle("Quota mensuel de données mobiles (LD-16)")
        OrgNumber("Quota BitTorrent par mois (Mio, 0 = aucun)", (q.bytes / (1024 * 1024)).toInt(), 0..10_000_000) { v -> set { it.copy(quota = it.quota.copy(bytes = v * 1024L * 1024)) } }
        OrgNumber("Jour où le compte repart", q.startDay, 1..28) { v -> set { it.copy(quota = it.quota.copy(startDay = v)) } }
        OrgNumber("Alerte à (%)", q.warnPercent, 1..100) { v -> set { it.copy(quota = it.quota.copy(warnPercent = v)) } }
        OrgNote("Utilisé ce mois-ci : ${Format.size(used.used)}" + if (q.bytes > 0) " sur ${Format.size(q.bytes)} ; pause sur les données mobiles une fois atteint." else "")
        TextButton({ watch.resetQuota() }, Modifier.padding(horizontal = 8.dp)) { Text("Remettre le compte à zéro") }
    }
}

/** Réglages › BitTorrent › Sécurité (LD-35): leechers, clients, countries, block lists, VPN, I2P. */
@Composable
fun BtSecurityScreen(vm: MainViewModel, bt: BtSettings) {
    val a = bt.automation
    val set = setA(vm)
    val state by vm.engines.torrent.automation.collectAsState()
    val scope = rememberCoroutineScope()
    // the SAM bridge is asked on a background thread (a socket), every 5 s
    val i2pReady by androidx.compose.runtime.produceState(false, bt.i2pBuiltIn) {
        while (bt.i2pBuiltIn) {
            value = withContext(Dispatchers.IO) { runCatching { vm.engines.i2pReady() }.getOrDefault(false) }
            kotlinx.coroutines.delay(5_000)
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("bt-securite")) {
        item {
            OrgTitle("Pairs qui ne font que prendre")
            OrgSwitch(
                "Bannir les sangsues 3 h (LD-26)",
                "Clients connus pour ne jamais envoyer, progression qui recule ou impossible. Un pair qui vous a envoyé quoi que ce soit n'est jamais banni.",
                a.leechBan,
            ) { v -> set { it.copy(leechBan = v) } }
            OrgNote("Clients bannis par expression régulière sur leur nom (LD-27) :")
            OrgTextList("Expression (ex. ^BadClient)", a.clientBans, emptyList(), { ClientBans.invalid(listOf(it)).isEmpty() }) { v -> set { it.copy(clientBans = v) } }
        }
        item {
            HorizontalDivider()
            OrgTitle("Filtre par pays (LD-28)")
            OrgChoice("Mode", CountryFilter.Mode.entries, a.countryFilter.mode, { it.label }) { v -> set { it.copy(countryFilter = it.countryFilter.copy(mode = v)) } }
            OrgTextList("Code du pays (FR, US…)", a.countryFilter.countries.toList(), listOf("FR", "BE", "CH", "CA", "US", "DE", "NL"), { it.trim().length == 2 && it.all(Char::isLetter) }) { v ->
                set { it.copy(countryFilter = it.countryFilter.copy(countries = v.map { c -> c.uppercase() }.toSet())) }
            }
            OrgNote("Base des pays de l'appli (IPv4 et IPv6). Une adresse sans pays connu (réseau local) n'est jamais bloquée. Plages bloquées : ${state.countryRanges}.")
        }
        item {
            HorizontalDivider()
            OrgTitle("Listes de blocage (LD-29)")
            OrgTextList("Adresse HTTPS d'une liste (P2P, DAT, CIDR, gzip)", a.blocklistUrls, emptyList(), { it.startsWith("https://") }) { v -> set { it.copy(blocklistUrls = v) } }
            OrgNumber("Mise à jour toutes les (heures)", a.blocklistRefreshHours, 1..720) { v -> set { it.copy(blocklistRefreshHours = v) } }
            OrgNote("Fusionnées sans doublon : ${state.blocklistRanges} plages, en plus du filtre IP existant.")
            TextButton({ scope.launch { vm.engines.torrent.refreshBlocklistsNow() } }, Modifier.padding(horizontal = 8.dp)) { Text("Mettre à jour maintenant") }
        }
        item {
            HorizontalDivider()
            OrgTitle("VPN")
            OrgSwitch(
                "Tout couper si l'interface choisie disparaît (LD-30)",
                "Avec une interface choisie dans Réglages › BitTorrent › Connexion (tun0 pour un VPN) : tout passe en pause et reprend à son retour ; aucun paquet ne sort ailleurs.",
                a.vpnKillSwitch,
            ) { v -> set { it.copy(vpnKillSwitch = v) } }
            OrgNote(
                when (state.vpn) {
                    VpnGuard.State.OFF -> "Aucune interface choisie : le VPN n'est pas surveillé."
                    VpnGuard.State.UP -> "Interface présente : BitTorrent passe par elle."
                    VpnGuard.State.DOWN -> "Interface absente : tout est en pause."
                },
            )
            OrgSwitch("Demander un port au VPN par NAT-PMP (LD-31)", "La méthode de Proton VPN (passerelle 10.2.0.1), renouvelée toute seule.", a.vpnNatPmp) { v -> set { it.copy(vpnNatPmp = v) } }
            var gw by remember(a.vpnGateway) { mutableStateOf(a.vpnGateway) }
            // saved by its button: each typed letter would reconfigure the engine
            OutlinedTextField(gw, { gw = it.trim() }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text("Passerelle du VPN") })
            TextButton({ set { s -> s.copy(vpnGateway = gw) } }, Modifier.padding(horizontal = 8.dp), enabled = gw != a.vpnGateway && gw.isNotBlank()) { Text("Enregistrer la passerelle") }
            OrgNumber("Port ouvert par un autre VPN (0 = aucun)", a.vpnForwardedPort, 0..65535) { v -> set { it.copy(vpnForwardedPort = v) } }
            OrgNote(if (state.forwardedPort > 0) "Port écouté : ${state.forwardedPort}" else state.forwardError.ifBlank { "Aucun port demandé au VPN." })
        }
        item {
            HorizontalDivider()
            OrgTitle("Routeur I2P intégré (LD-32)")
            OrgNote(
                if (!bt.i2pBuiltIn) "Coupé." else if (i2pReady) "Prêt : le pont SAM répond."
                else "Démarrage en cours (le premier réamorçage peut prendre une minute par serveur ; il ne bloque plus rien).",
            )
        }
        item {
            OrgNote("Torrents privés : ces protections s'appliquent à eux comme aux autres ; aucun tracker ni aucune source n'y est jamais ajouté.")
        }
    }
}
