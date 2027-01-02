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
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtReach
import fr.lillite.partage.bittorrent.ProxyType
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The sub-tabs of the BitTorrent tab (LA-1), in order; Réglages last, after Outils (OA-19). */
internal val BT_SUB_TABS = listOf("Torrents", "Pairs et envois", "Statistiques", "Journal", "DHT", "Outils", "Réglages")

/** The name of a sub-tab in the app's language: [BT_SUB_TABS] are ids (a page asks for its sub-tab by name, lot L3). */
internal fun btTabLabel(name: String): String = when (name) {
    "Torrents" -> appText(R.string.bt_bittorrentscreen_torrents)
    "Pairs et envois" -> appText(R.string.bt_bittorrentscreen_pairs_envois)
    "Statistiques" -> appText(R.string.bt_bittorrentscreen_statistiques)
    "Journal" -> appText(R.string.bt_bittorrentscreen_journal)
    "Outils" -> appText(R.string.bt_bittorrentscreen_outils)
    "Réglages" -> appText(R.string.bt_bittorrentscreen_reglages)
    else -> name
}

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
    SubTabHistory(vm, fr.lillite.partage.Tabs.TORRENTS, BT_SUB_TABS[tab]) { name -> BT_SUB_TABS.indexOf(name).takeIf { it >= 0 }?.let { tab = it } }
    Column(modifier.fillMaxSize()) {
        BtStatusBanner(vm) { connection = true }
        PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp, modifier = Modifier.testTag("sous-onglets-bittorrent")) {
            BT_SUB_TABS.forEachIndexed { i, name -> Tab(tab == i, { tab = i }, text = { Text(btTabLabel(name)) }) }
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
        bt.i2pBuiltIn -> appText(R.string.bt_bittorrentscreen_integre)
        bt.proxyType == ProxyType.I2P -> appText(R.string.bt_bittorrentscreen_appli_externe)
        else -> null
    }
    return BtBannerState(input, free, i2p)
}

/** The banner (LA-2, BU-21): reachability by colour, rates, peers, DHT, ports, addresses, space, turtle, I2P. */
@Composable
fun BtStatusBanner(vm: MainViewModel, onClick: () -> Unit) {
    val st = rememberBtBanner(vm)
    val stats by vm.stats.collectAsState()
    val large = largeText()
    val level = BtReach.level(st.input)
    val bg = when (level) {
        BtReach.Level.OPEN -> MaterialTheme.colorScheme.primaryContainer
        BtReach.Level.CLOSED -> MaterialTheme.colorScheme.errorContainer
        BtReach.Level.UNKNOWN -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val line2 = appText(R.string.bt_bittorrentscreen_pairs_nuds_dht, Format.rate(stats.downloadRate), Format.rate(stats.uploadRate), stats.peers, stats.dhtNodes)
    val line3 = buildList {
        if (st.input.listenPort > 0) add(appText(R.string.bt_bittorrentscreen_port, st.input.listenPort))
        st.input.externalIps.forEach { add(it) }
        if (st.freeBytes >= 0) add(appText(R.string.bt_bittorrentscreen_libres, Format.size(st.freeBytes)))
        st.i2p?.let { add(it) }
    }.joinToString(" · ")
    Surface(
        color = bg,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).testTag("bandeau-bittorrent")
            .semantics(mergeDescendants = true) { contentDescription = appText(R.string.bt_bittorrentscreen_etat_bittorrent_touchez, level.label, line2, line3) },
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
            Column(Modifier.weight(1f)) {
                Text(level.label, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                if (st.input.running) {
                    Text(line2, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (line3.isNotEmpty()) Text(line3, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                // beside the text, it would leave a large one half of the width
                if (large) TurtleButton(vm, stats.altSpeedActive)
            }
            if (!large) TurtleButton(vm, stats.altSpeedActive)
        }
    }
}

@Composable
private fun TurtleButton(vm: MainViewModel, slowed: Boolean) {
    val settings by vm.settings.collectAsState()
    // the button follows the user's switch; a slow-down set by the schedule is said apart
    val byHand = (settings.bt ?: vm.btSettings()).altSpeed
    // the banner's own content colour (onPrimaryContainer, onErrorContainer…): the theme's primary
    // colour was nearly invisible on the light banner in the dark theme
    TextButton(
        { vm.updateBt { it.copy(altSpeed = !it.altSpeed) } },
        contentPadding = PaddingValues(horizontal = 8.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
    ) {
        val turtle = when {
            byHand -> appText(R.string.bt_bittorrentscreen_tortue_oui)
            slowed -> appText(R.string.bt_bittorrentscreen_tortue_planifiee)
            else -> appText(R.string.bt_bittorrentscreen_tortue_non)
        }
        Text(turtle, style = MaterialTheme.typography.labelSmall)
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
        title = { Text(appText(R.string.bt_bittorrentscreen_connexion_bittorrent)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(BtReach.level(st.input).label, fontWeight = FontWeight.SemiBold)
                Text(appText(R.string.bt_bittorrentscreen_port_ecoute) + if (st.input.listenPort > 0) st.input.listenPort.toString() else appText(R.string.bt_mot_aucun), style = MaterialTheme.typography.bodySmall)
                listens.values.sortedBy { it.type + it.address }.forEach { l ->
                    Text("• ${l.type} ${l.address}:${l.port} " + if (l.ok) appText(R.string.bt_bittorrentscreen_ouvert) else appText(R.string.bt_bittorrentscreen_echec, l.error), style = MaterialTheme.typography.bodySmall)
                }
                Text(appText(R.string.bt_bittorrentscreen_ouverture_box), Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                if (mappings.isEmpty()) Text(if (st.input.upnpOn || st.input.natpmpOn) appText(R.string.bt_bittorrentscreen_encore_reponse_box) else appText(R.string.bt_bittorrentscreen_upnp_nat_pmp), style = MaterialTheme.typography.bodySmall)
                mappings.values.sortedBy { it.transport + it.protocol }.forEach { Text("• " + BtReach.mappingLine(it), style = MaterialTheme.typography.bodySmall) }
                val incoming = if (st.input.incomingConnections) appText(R.string.bt_bittorrentscreen_oui_pairs_nous) else appText(R.string.bt_bittorrentscreen_aucune_instant)
                Text(appText(R.string.bt_bittorrentscreen_connexions_entrantes) + incoming, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                Text(appText(R.string.bt_bittorrentscreen_adresse_vue_autres) + st.input.externalIps.ifEmpty { listOf(appText(R.string.bt_bittorrentscreen_encore_connue)) }.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                if (st.input.vpn) Text(appText(R.string.bt_bittorrentscreen_vpn_actif), style = MaterialTheme.typography.bodySmall)
                if (st.input.cgnat) Text(appText(R.string.bt_bittorrentscreen_adresse_partagee_operateur), style = MaterialTheme.typography.bodySmall)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text(appText(R.string.bt_bittorrentscreen_test_port), fontWeight = FontWeight.SemiBold)
                Text(
                    appText(R.string.bt_bittorrentscreen_service_public_ifconfig, st.input.listenPort),
                    style = MaterialTheme.typography.bodySmall,
                )
                test?.let { (ip, open, detail) ->
                    Text(
                        portVerdict(open) + " · $detail" + (ip?.let { appText(R.string.bt_bittorrentscreen_depuis, it) } ?: ""),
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
                    }, enabled = !testing && st.input.listenPort > 0) { Text(if (testing) appText(R.string.bt_bittorrentscreen_test_cours) else appText(R.string.bt_bittorrentscreen_tester_port)) }
                    TextButton({ vm.background { vm.bt.reopenNetwork() } }, enabled = st.input.running) { Text(appText(R.string.bt_bittorrentscreen_rouvrir_ports)) }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text(appText(R.string.bt_bittorrentscreen_faire), fontWeight = FontWeight.SemiBold)
                BtReach.advice(st.input).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClose) { Text(appText(R.string.bt_bittorrentscreen_fermer)) } },
    )
}

/** Whether the phone's traffic goes through a VPN right now (any app), for the advice of LA-3. */
internal fun vpnActive(context: android.content.Context): Boolean {
    val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
}

/** The verdict of the port test in the app's language. */
private fun portVerdict(open: Boolean?): String = when (open) {
    true -> appText(R.string.bt_bittorrentscreen_port_ouvert)
    false -> appText(R.string.bt_bittorrentscreen_port_ferme)
    null -> appText(R.string.bt_bittorrentscreen_test_impossible)
}
