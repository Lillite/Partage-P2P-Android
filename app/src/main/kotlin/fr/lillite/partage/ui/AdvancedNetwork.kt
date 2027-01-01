package fr.lillite.partage.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Msg
import fr.lillite.partage.core.net.NetworkReach
import fr.lillite.partage.core.net.PortRow
import fr.lillite.partage.core.net.PortRowKind
import fr.lillite.partage.core.net.PortRows
import fr.lillite.partage.core.net.ReachVerdict
import fr.lillite.partage.networks.ConnectionMax
import kotlinx.coroutines.delay

/** CX-43: the networks with a « Connexion avancée » page, the owners of their ports (« DHT Vuze »: the Vuze DHT of BitTorrent, its own UDP port) and the page of their other settings. */
enum class AdvancedNetwork(val route: String, val owners: Set<String>, val settingsRoute: String) {
    BITTORRENT("bt-connexion-avancee", setOf("BitTorrent", "I2P", "DHT Vuze", "Tribler"), "CONNECTION"),
    EMULE("emule-connexion-avancee", setOf("eMule"), "emule"),
}

/** CX-38: official help pages of the boxes, each opened and read before being listed (date in the PR). */
internal val BOX_HELP_PAGES = listOf(
    "Freebox (Free)" to "https://assistance.free.fr/articles/1969",
)

/**
 * CX-43: « Connexion avancée » of one network: the state of its ports in real time (CX-55), the
 * test of CX-44 with what proves each verdict (CX-56), « Remettre au maximum », the guide to open
 * the ports by hand when nothing opened (CX-38), and the way to the network's other connection
 * settings (they keep their single place, OA rule).
 */
@Composable
fun AdvancedConnectionScreen(vm: MainViewModel, network: AdvancedNetwork) {
    var askMax by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("connexion-avancee")) {
        Text(
            stringResource(if (network == AdvancedNetwork.EMULE) R.string.cx_advanced_intro_emule else R.string.cx_advanced_intro_bt),
            Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
        )
        PortsSection(vm, network.owners)
        // LD-43: the Vuze DHT of BitTorrent, its state and why it stops
        if (network == AdvancedNetwork.BITTORRENT) VuzeDhtSection(vm)
        // LH-11: the Tribler node, its state and why it stops
        if (network == AdvancedNetwork.BITTORRENT) TriblerSection(vm)
        Spacer(Modifier.padding(4.dp))
        Text(stringResource(R.string.cx_max_title), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.cx_max_help), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton({ askMax = true }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("remettre-au-maximum")) { Text(stringResource(R.string.cx_max_button)) }
        Column(Modifier.fillMaxWidth().clickable { vm.openSettings(network.settingsRoute) }.padding(16.dp)) {
            Text(stringResource(R.string.cx_all_settings_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.cx_all_settings_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.padding(24.dp))
    }
    if (askMax) {
        val count = if (network == AdvancedNetwork.EMULE) ConnectionMax.EMULE_RESET.size else ConnectionMax.BT_RESET.size
        AlertDialog(
            onDismissRequest = { askMax = false },
            title = { Text(stringResource(R.string.cx_max_confirm_title)) },
            text = { Text(pluralStringResource(if (network == AdvancedNetwork.EMULE) R.plurals.cx_max_confirm_text else R.plurals.cx_max_confirm_text_bt, count, count)) },
            confirmButton = {
                TextButton(
                    {
                        askMax = false
                        vm.connectionToMax(network)
                    },
                    Modifier.testTag("remettre-au-maximum-oui"),
                ) { Text(stringResource(R.string.cx_max_confirm_yes)) }
            },
            dismissButton = { TextButton({ askMax = false }) { Text(stringResource(R.string.cx_cancel)) } },
        )
    }
}

/**
 * CX-55: the ports of [owners] (null: every network) and where each one stands, read every 2 s
 * while on screen; CX-44: the test button and its verdicts; CX-38: the manual guide when every
 * automatic opening failed; CX-37: the cause of a closed port.
 */
@Composable
fun PortsSection(vm: MainViewModel, owners: Set<String>?) {
    val report by vm.engines.portReport.collectAsState()
    val testing by vm.portTestRunning.collectAsState()
    var rows by remember { mutableStateOf(emptyList<PortRow>()) }
    var reach by remember { mutableStateOf(emptyList<NetworkReach>()) }
    var onBox by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf<String?>(null) }
    var box by remember { mutableStateOf<String?>(null) }
    WhileVisible {
        while (true) {
            // the registry is locked while a tick asks the box (seconds): read off the main thread
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                rows = runCatching { vm.engines.portRows().filter { owners == null || it.state.decl.owner in owners } }.getOrDefault(rows)
                reach = runCatching { vm.engines.reachability().filter { owners == null || it.owner in owners } }.getOrDefault(reach)
                // read again each time: the network may change while the page is open
                onBox = runCatching { vm.engines.onBoxNetwork }.getOrDefault(false)
                phone = runCatching { vm.engines.phoneLanAddress() }.getOrNull()
                box = runCatching { vm.engines.boxAddress() }.getOrNull()
            }
            delay(PORTS_REFRESH_MS)
        }
    }
    Column(Modifier.fillMaxWidth().testTag("etat-des-ports")) {
        Text(stringResource(R.string.cx_ports_title), Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.titleMedium)
        reach.forEach { ReachCard(it) }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Button({ vm.testPortsNow() }, enabled = !testing) { Text(stringResource(R.string.cx_test_button)) }
            if (testing) {
                CircularProgressIndicator(Modifier.padding(start = 12.dp).size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.cx_test_running), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(stringResource(R.string.cx_test_help), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        report?.let { r ->
            Text(
                stringResource(R.string.cx_test_done, fr.lillite.partage.core.Format.eta((System.currentTimeMillis() - r.atMillis).coerceAtLeast(0) / 1000)),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
            )
            // CX-62: the kind of NAT, and what it means for the holes punched between peers
            if (r.nat != fr.lillite.partage.ed2k.NatKind.UNKNOWN) {
                val nat = when (r.nat) {
                    fr.lillite.partage.ed2k.NatKind.NONE -> R.string.cx_nat_none
                    fr.lillite.partage.ed2k.NatKind.CONE -> R.string.cx_nat_cone
                    else -> R.string.cx_nat_symmetric
                }
                Text(stringResource(nat), Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("type-de-nat"), style = MaterialTheme.typography.bodySmall)
            }
            // CX-37: the cause is read on eMule's TCP port only, and its words speak of eMule
            r.block?.takeIf { owners == null || "eMule" in owners }?.let { b ->
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("cause-du-blocage")) {
                    Column(Modifier.padding(12.dp)) {
                        Text(stringResource(R.string.cx_block_title, Msg("ports.block.${b.name}.cause").text()), style = MaterialTheme.typography.titleSmall)
                        Text(Msg("ports.block.${b.name}.explain").text(), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (rows.isEmpty()) {
            Text(stringResource(R.string.cx_ports_none), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
        }
        rows.forEach { PortLine(it) }
        if (PortRows.guideNeeded(rows, onBox)) ManualGuide(rows, phone, box)
    }
}

/** BD-8, VT-R1: one network, reachable or not, the likely cause, how to open its ports and what it costs. */
@Composable
internal fun ReachCard(r: NetworkReach) {
    val color = when (r.verdict) {
        ReachVerdict.REACHABLE -> Color(0xFF2E7D32)
        ReachVerdict.PARTLY -> Color(0xFFEF6C00)
        ReachVerdict.BLOCKED -> MaterialTheme.colorScheme.error
        ReachVerdict.UNKNOWN -> MaterialTheme.colorScheme.outline
    }
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("joignable-${r.owner}").semantics(mergeDescendants = true) {}) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            Spacer(Modifier.padding(top = 6.dp).size(10.dp).background(color, CircleShape))
            Column(Modifier.padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(r.title.text(), style = MaterialTheme.typography.titleSmall)
                r.lines.forEach { Text(it.text(), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun PortLine(r: PortRow) {
    val kindText = stringResource(
        when (r.kind) {
            PortRowKind.OPEN -> R.string.cx_kind_open
            PortRowKind.NOT_OPEN -> R.string.cx_kind_not_open
            PortRowKind.CLOSED -> R.string.cx_kind_closed
            PortRowKind.CONFLICT -> R.string.cx_kind_conflict
            PortRowKind.LOCAL_ONLY -> R.string.cx_kind_local
        },
    )
    Row(
        // one reading for TalkBack: the title already says the state (the dot is only its colour)
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
    ) {
        Spacer(Modifier.padding(top = 6.dp).size(10.dp).background(kindColor(r.kind), CircleShape))
        Column(Modifier.padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(r.title.text() + " · " + kindText, style = MaterialTheme.typography.bodyMedium)
            r.lines.forEach { Text(it.text(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun kindColor(k: PortRowKind): Color = when (k) {
    PortRowKind.OPEN -> Color(0xFF2E7D32)
    PortRowKind.NOT_OPEN -> MaterialTheme.colorScheme.outline
    PortRowKind.CLOSED -> MaterialTheme.colorScheme.error
    PortRowKind.CONFLICT -> Color(0xFFEF6C00)
    PortRowKind.LOCAL_ONLY -> MaterialTheme.colorScheme.secondary
}

/** CX-38: when nothing opened by itself, how to open the ports by hand on the box, with the exact rules. */
@Composable
private fun ManualGuide(rows: List<PortRow>, phone: String?, box: String?) {
    val uri = LocalUriHandler.current
    val noBrowser = stringResource(R.string.cx_no_browser)
    val context = androidx.compose.ui.platform.LocalContext.current

    // no browser (work profile, restricted phone): said, never a crash
    fun open(url: String) = runCatching { uri.openUri(url) }.onFailure {
        Journal.w("Réseaux", "guide des ports : $url ne s'ouvre pas", it)
        android.widget.Toast.makeText(context, noBrowser, android.widget.Toast.LENGTH_LONG).show()
    }
    Card(Modifier.fillMaxWidth().padding(12.dp).testTag("guide-ouverture")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.cx_guide_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.cx_guide_step1, box ?: "?"), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.cx_guide_step2), style = MaterialTheme.typography.bodySmall)
            PortRows.forwardRules(rows, phone).forEach { Text("• " + it.text(), style = MaterialTheme.typography.bodySmall) }
            Text(stringResource(R.string.cx_guide_step3, phone ?: "?"), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.cx_guide_step4), style = MaterialTheme.typography.bodySmall)
            box?.let { b ->
                TextButton({
                    Journal.action("guide des ports : page de la box")
                    open("http://$b/")
                }) { Text(stringResource(R.string.cx_guide_open_box)) }
            }
            Text(stringResource(R.string.cx_guide_help_pages), style = MaterialTheme.typography.bodySmall)
            BOX_HELP_PAGES.forEach { (name, url) -> TextButton({ open(url) }) { Text(name) } }
        }
    }
}

private const val PORTS_REFRESH_MS = 2_000L
