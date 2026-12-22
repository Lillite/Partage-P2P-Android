package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.bittorrent.BtReach
import fr.lillite.partage.bittorrent.ProxyType
import fr.lillite.partage.core.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The sub-tabs of the BitTorrent tab (LA-1), in order; Réglages last, after Outils (OA-19). */
internal val BT_SUB_TABS = listOf("Torrents", "Pairs et envois", "Statistiques", "Journal", "DHT", "Outils", "Réglages")

/**
 * The BitTorrent tab (lot 1a): a status banner always visible, then seven sub-tabs, as the eMule
 * tab. The first sub-tab is the torrent list as it was; each sub-tab comes back where it was left.
 */
@Composable
fun BitTorrentScreen(vm: MainViewModel, modifier: Modifier) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var connection by remember { mutableStateOf(false) }
    // an icon shortcut asking for the paste window brings the list back first (LA-20)
    val pasteAsked by fr.lillite.partage.BtRequests.paste.collectAsState()
    androidx.compose.runtime.LaunchedEffect(pasteAsked) { if (pasteAsked) tab = 0 }
    // OA-19, OA-24: a page asked for Outils or Réglages brings its sub-tab first (the sub-tab opens the page)
    val asked by vm.networkPage.collectAsState()
    androidx.compose.runtime.LaunchedEffect(asked) {
        asked?.takeIf { it.tab == fr.lillite.partage.Tabs.TORRENTS }?.let { r -> BT_SUB_TABS.indexOf(r.sub).takeIf { it >= 0 }?.let { tab = it } }
    }
    Column(modifier.fillMaxSize()) {
        BtStatusBanner(vm) { connection = true }
        PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp, modifier = Modifier.testTag("sous-onglets-bittorrent")) {
            BT_SUB_TABS.forEachIndexed { i, name -> Tab(tab == i, { tab = i }, text = { Text(name) }) }
        }
        Box(Modifier.weight(1f)) {
            KeptPages(BT_SUB_TABS[tab]) { shown ->
                when (shown) {
                    "Torrents" -> TorrentsScreen(vm, Modifier)

                    "Pairs et envois" -> BtPeersTab(vm)

                    // OA-23: the totals (route « stats ») live here; asked from elsewhere, back goes there
                    "Statistiques" -> NetworkPageHost(vm, fr.lillite.partage.Tabs.TORRENTS, "Statistiques") { _, _ -> BtStatsTab(vm) }

                    "Journal" -> BtLogTab(vm)

                    "DHT" -> BtDhtTab(vm)

                    "Réglages" -> NetworkPageHost(vm, fr.lillite.partage.Tabs.TORRENTS, "Réglages") { query, open ->
                        val prefs by vm.settings.collectAsState()
                        fr.lillite.partage.ui.BtSettingsHome(vm, prefs.bt ?: vm.btSettings(), query, open)
                    }

                    else -> NetworkPageHost(vm, fr.lillite.partage.Tabs.TORRENTS, "Outils") { _, open ->
                        BtToolsTab(vm, open) { vm.openNetworkPage(fr.lillite.partage.Tabs.TORRENTS, "Réglages") }
                    }
                }
            }
        }
    }
    if (connection) BtConnectionWindow(vm) { connection = false }
}

/** What the banner and the connection window know, read once a second. */
internal data class BtBannerState(val input: BtReach.Input, val freeBytes: Long, val i2p: String?)

@Composable
internal fun rememberBtBanner(vm: MainViewModel, portTest: Boolean? = null): BtBannerState {
    val stats by vm.stats.collectAsState()
    val status by vm.bt.status.collectAsState()
    val counters by vm.bt.insights.counters.collectAsState()
    val mappings by vm.bt.insights.mappings.collectAsState()
    val settings by vm.settings.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    var port by remember { mutableIntStateOf(0) }
    var free by remember { mutableLongStateOf(-1L) }
    var vpn by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    WhileVisible {
        while (true) {
            withContext(Dispatchers.IO) {
                port = runCatching { vm.bt.listenPort() }.getOrDefault(0)
                if (tick % 30 == 0) free = runCatching { vm.freeSpace() }.getOrDefault(-1L)
                vpn = runCatching { vpnActive(ctx) }.getOrDefault(false)
                paused = runCatching { vm.bt.pausedNow() }.getOrDefault(false)
            }
            tick++
            kotlinx.coroutines.delay(1_000L * settings.btTab.refreshSeconds.coerceIn(1, 10))
        }
    }
    val bt = settings.bt ?: vm.btSettings()
    val ips = vm.bt.externalIps.toList()
    val input = BtReach.Input(
        running = status.running, paused = paused, listenPort = port,
        incomingConnections = (counters["net.has_incoming_connections"] ?: 0L) > 0 || (counters["peer.incoming_connections"] ?: 0L) > 0,
        mappings = mappings.values, externalIps = ips, dhtNodes = stats.dhtNodes, portTest = portTest, vpn = vpn,
        cgnat = ips.any { fr.lillite.partage.ed2k.PortTest.isCgnat(it) }, upnpOn = bt.upnp, natpmpOn = bt.natpmp,
        runningMinutes = vm.bt.sessionStartedAt.takeIf { it > 0 }?.let { (System.currentTimeMillis() - it) / 60_000 } ?: 0,
    )
    val i2p = when {
        bt.i2pBuiltIn -> "I2P intégré"
        bt.proxyType == ProxyType.I2P -> "I2P par une appli externe"
        else -> null
    }
    return BtBannerState(input, free, i2p)
}

/** The banner (LA-2, BU-21): reachability by colour, rates, peers, DHT, ports, addresses, space, turtle, I2P. */
@Composable
fun BtStatusBanner(vm: MainViewModel, onClick: () -> Unit) {
    val st = rememberBtBanner(vm)
    val stats by vm.stats.collectAsState()
    val settings by vm.settings.collectAsState()
    val level = BtReach.level(st.input)
    val bg = when (level) {
        BtReach.Level.OPEN -> MaterialTheme.colorScheme.primaryContainer
        BtReach.Level.CLOSED -> MaterialTheme.colorScheme.errorContainer
        BtReach.Level.UNKNOWN -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val line2 = "↓ ${Format.rate(stats.downloadRate)} · ↑ ${Format.rate(stats.uploadRate)} · ${stats.peers} pairs · ${stats.dhtNodes} nœuds DHT"
    val line3 = buildList {
        if (st.input.listenPort > 0) add("port ${st.input.listenPort}")
        st.input.externalIps.forEach { add(it) }
        if (st.freeBytes >= 0) add("${Format.size(st.freeBytes)} libres")
        st.i2p?.let { add(it) }
    }.joinToString(" · ")
    Surface(
        color = bg,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).testTag("bandeau-bittorrent")
            .semantics(mergeDescendants = true) { contentDescription = "État de BitTorrent : ${level.label}. $line2. $line3. Touchez pour les détails de connexion." },
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
            Column(Modifier.weight(1f)) {
                Text(level.label, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                if (st.input.running) {
                    Text(line2, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (line3.isNotEmpty()) Text(line3, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            // the button follows the user's switch; a slow-down set by the schedule is said apart
            val byHand = (settings.bt ?: vm.btSettings()).altSpeed
            // the banner's own content colour (onPrimaryContainer, onErrorContainer…): the theme's primary
            // colour was nearly invisible on the light banner in the dark theme
            TextButton(
                { vm.updateBt { it.copy(altSpeed = !it.altSpeed) } },
                contentPadding = PaddingValues(horizontal = 8.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
            ) {
                Text(when { byHand -> "Tortue : oui"; stats.altSpeedActive -> "Tortue : planifiée"; else -> "Tortue : non" }, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/** « Connexion BitTorrent » (LA-3, BU-63): why we are (or are not) reachable, the port test and the advice. */
@Composable
fun BtConnectionWindow(vm: MainViewModel, onClose: () -> Unit) {
    var test by remember { mutableStateOf<Triple<String?, Boolean?, String>?>(null) }
    var testing by remember { mutableStateOf(false) }
    val st = rememberBtBanner(vm, portTest = test?.second)
    val mappings by vm.bt.insights.mappings.collectAsState()
    val listens by vm.bt.insights.listens.collectAsState()
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Connexion BitTorrent") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(BtReach.level(st.input).label, fontWeight = FontWeight.SemiBold)
                Text("Port d'écoute : " + if (st.input.listenPort > 0) st.input.listenPort.toString() else "aucun", style = MaterialTheme.typography.bodySmall)
                listens.values.sortedBy { it.type + it.address }.forEach { l ->
                    Text("• ${l.type} ${l.address}:${l.port} " + if (l.ok) "ouvert" else "échec (${l.error})", style = MaterialTheme.typography.bodySmall)
                }
                Text("Ouverture sur la box", Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                if (mappings.isEmpty()) Text(if (st.input.upnpOn || st.input.natpmpOn) "Pas encore de réponse de la box (UPnP, NAT-PMP)." else "UPnP et NAT-PMP sont coupés dans les réglages.", style = MaterialTheme.typography.bodySmall)
                mappings.values.sortedBy { it.transport + it.protocol }.forEach { Text("• " + BtReach.mappingLine(it), style = MaterialTheme.typography.bodySmall) }
                Text("Connexions entrantes : " + if (st.input.incomingConnections) "oui, des pairs nous joignent" else "aucune pour l'instant", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                Text("Adresse vue par les autres : " + st.input.externalIps.ifEmpty { listOf("pas encore connue") }.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                if (st.input.vpn) Text("Un VPN est actif.", style = MaterialTheme.typography.bodySmall)
                if (st.input.cgnat) Text("Adresse partagée par l'opérateur (CGNAT) détectée.", style = MaterialTheme.typography.bodySmall)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Test du port", fontWeight = FontWeight.SemiBold)
                Text(
                    "Un service public (ifconfig.co, le même que pour eMule) essaie de se connecter au port ${st.input.listenPort} : il voit ton adresse publique, rien d'autre. Rien n'est envoyé tant que tu n'appuies pas.",
                    style = MaterialTheme.typography.bodySmall,
                )
                test?.let { (ip, open, detail) ->
                    Text(
                        when (open) { true -> "Port ouvert"; false -> "Port fermé"; null -> "Test impossible" } + " · $detail" + (ip?.let { " · vu depuis $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold,
                    )
                }
                Row {
                    TextButton({
                        testing = true
                        scope.launch {
                            val port = st.input.listenPort
                            test = withContext(Dispatchers.IO) { fr.lillite.partage.ed2k.PortTest.tcp(port) }
                            testing = false
                        }
                    }, enabled = !testing && st.input.listenPort > 0) { Text(if (testing) "Test en cours…" else "Tester le port") }
                    TextButton({ vm.background { vm.bt.reopenNetwork() } }, enabled = st.input.running) { Text("Rouvrir les ports") }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Que faire ?", fontWeight = FontWeight.SemiBold)
                BtReach.advice(st.input).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Fermer") } },
    )
}

/** Whether the phone's traffic goes through a VPN right now (any app), for the advice of LA-3. */
internal fun vpnActive(context: android.content.Context): Boolean {
    val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
}
