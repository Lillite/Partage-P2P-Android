package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainActivity
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.UserSettings
import fr.lillite.partage.core.Journal
import fr.lillite.partage.networks.CheckResult
import fr.lillite.partage.networks.Control
import fr.lillite.partage.networks.EnginesProbe
import fr.lillite.partage.networks.Family
import fr.lillite.partage.networks.ItemState
import fr.lillite.partage.networks.NetContext
import fr.lillite.partage.networks.NetItem
import fr.lillite.partage.networks.NetworkCatalog
import fr.lillite.partage.networks.NetworkChecker
import fr.lillite.partage.networks.NetworkStates
import fr.lillite.partage.networks.Remedy
import fr.lillite.partage.networks.StateKind
import fr.lillite.partage.networks.Verdict
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the page holds while it is open: the context snapshot and the last results of « Vérifier ». */
private class PageModel(val probe: EnginesProbe) {
    val checker = NetworkChecker(probe)
    var context by mutableStateOf(NetContext())
    var results by mutableStateOf<Map<fr.lillite.partage.networks.Check, CheckResult>>(emptyMap())
    var running by mutableStateOf<Set<String>>(emptySet())
}

/** RX: Réglages › Tous les réseaux, every network and each of its parts, switch, state and check. */
@Composable
fun AllNetworksScreen(vm: MainViewModel) {
    val settings by vm.settings.collectAsState()
    val model = remember { PageModel(EnginesProbe(vm)) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var filter by rememberSaveable { mutableStateOf("") }
    // RX-3: the first three families open; what the user opens or closes is kept while the page lives
    var openRaw by rememberSaveable { mutableStateOf(listOf(Family.BITTORRENT, Family.I2P, Family.EMULE).joinToString(",") { it.name }) }
    val open = openRaw.split(',').filter { it.isNotEmpty() }.toSet()
    var applyAsk by remember { mutableStateOf(false) }
    var pick by remember { mutableStateOf<NetItem?>(null) }
    var i2pAsk by remember { mutableStateOf(false) }
    var allWait by remember { mutableStateOf(0L) }

    // RX-8: every 2 s, only while the page is on screen
    WhileVisible { while (true) { model.context = model.probe.context(vm.settings.value); allWait = model.checker.waitBeforeAll(); delay(REFRESH_MS) } }

    val states = NetworkStates.all(settings, model.context)
    fun set(item: NetItem, s: (UserSettings) -> UserSettings) {
        Journal.action("tous les réseaux : ${item.title}")
        vm.update(s)
    }
    fun check(items: List<NetItem>, key: String) {
        Journal.action("tous les réseaux : vérifier $key")
        model.running = model.running + key
        scope.launch {
            try {
                val c = model.probe.context(vm.settings.value).also { model.context = it }
                val got = if (key == ALL) model.checker.all(vm.settings.value, c) else model.checker.run(items, vm.settings.value, c)
                got?.let { list -> model.results = model.results + list.associateBy { it.check } }
            } finally {
                model.running = model.running - key
                allWait = model.checker.waitBeforeAll()
            }
        }
    }
    fun remedy(r: Remedy) {
        when (r) {
            Remedy.ALLOW_LOCAL_NETWORK -> (ctx as? MainActivity)?.askLocalNetwork()
            Remedy.START_NETWORKS -> vm.startNetworks()
            Remedy.APPLY_NOW -> applyAsk = true
            Remedy.RECHECK_KAD -> vm.recheckKadFirewall()
            Remedy.OPEN_EMULE -> vm.openSettings("emule")
            Remedy.OPEN_I2P -> vm.openSettings("SECURITY")
            Remedy.OPEN_PROTECTION -> vm.openSettings("protection")
        }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("tous-les-reseaux")) {
        item {
            Summary(settings, model.context, allWait, ALL in model.running, onStart = { vm.startNetworks() }, onCheckAll = { check(NetworkCatalog.items, ALL) }) {
                val text = NetworkChecker.report(model.results.values.toList(), vm.settings.value, model.context)
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Tous les réseaux", text))
                Journal.action("tous les réseaux : rapport copié")
            }
        }
        // RX-10: BitTorrent changes at the next start only
        if (model.context.started && settings.bittorrent != model.context.bt.running && model.context.bt.headline.isNotBlank()) item {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text(if (settings.bittorrent) "BitTorrent démarrera au prochain démarrage des réseaux." else "BitTorrent s'arrêtera au prochain démarrage des réseaux.", style = MaterialTheme.typography.bodyMedium)
                    TextButton({ applyAsk = true }) { Text(Remedy.APPLY_NOW.label) }
                }
            }
        }
        item {
            OutlinedTextField(
                filter, { filter = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), singleLine = true,
                placeholder = { Text("Filtrer : i2p, dht, kad, port…") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (filter.isNotEmpty()) IconButton({ filter = "" }) { Icon(Icons.Default.Close, "Effacer le filtre") } },
            )
        }
        val shown = NetworkCatalog.filter(filter).groupBy { it.family }
        Family.entries.forEach { f ->
            val items = shown[f] ?: return@forEach
            val expanded = f.name in open || filter.isNotBlank()
            item(key = "f:" + f.name) {
                FamilyHeader(f, items, settings, expanded, f.name in model.running, { openRaw = (if (f.name in open) open - f.name else open + f.name).joinToString(",") }, { check(items, f.name) }) { p -> vm.openSettings(p) }
            }
            if (expanded) items(items, key = { it.id }) { item ->
                ItemRow(
                    item, settings, states.getValue(item.id), item.check?.let { model.results[it] }, checking = item.id in model.running,
                    onCheck = { check(listOf(item), item.id) }, onPick = { pick = item }, onRemedy = ::remedy,
                ) { v ->
                    if (item.id == "i2p.router" && v) i2pAsk = true else (item.control as? Control.Switch)?.let { sw -> set(item) { s -> sw.set(s, v) } }
                }
            }
        }
        item { Spacer(Modifier.padding(24.dp)) }
    }

    if (applyAsk) AlertDialog(
        onDismissRequest = { applyAsk = false },
        title = { Text("Redémarrer les réseaux ?") },
        text = { Text("BitTorrent et eMule s'arrêtent puis redémarrent avec les réglages choisis. Les transferts en cours reprennent tout seuls.") },
        confirmButton = {
            TextButton({
                applyAsk = false
                Journal.action("tous les réseaux : appliquer maintenant")
                // stopping waits for the resume data (seconds): off the main thread, in the app's own
                // scope (leaving the page must not leave the networks stopped), then start again
                vm.background { vm.engines.stop(); vm.engines.start() }
                vm.ensureRunning()
            }) { Text("Redémarrer") }
        },
        dismissButton = { TextButton({ applyAsk = false }) { Text("Annuler") } },
    )
    // RX-13: the built-in router's cost, said once before it starts
    if (i2pAsk) AlertDialog(
        onDismissRequest = { i2pAsk = false },
        title = { Text("Allumer le routeur I2P intégré ?") },
        text = { Text(NetworkCatalog.item("i2p.router")!!.help + " Il relaie aussi des données pour les autres utilisateurs d'I2P (réglable), ce qui consomme du débit et un peu de batterie.") },
        confirmButton = {
            TextButton({
                i2pAsk = false
                val it = NetworkCatalog.item("i2p.router")!!
                set(it) { s -> (it.control as Control.Switch).set(s, true) }
            }) { Text("Allumer") }
        },
        dismissButton = { TextButton({ i2pAsk = false }) { Text("Annuler") } },
    )
    pick?.let { item -> PickDialog(item, settings, { pick = null }) { v -> (item.control as Control.Pick).let { p -> set(item) { s -> p.set(s, v) } }; pick = null } }
}

private const val ALL = "tout"
private const val REFRESH_MS = 2_000L

@Composable
private fun Summary(s: UserSettings, c: NetContext, allWait: Long, checking: Boolean, onStart: () -> Unit, onCheckAll: () -> Unit, onCopy: () -> Unit) {
    val (on, all) = NetworkCatalog.countOn(s)
    Card(Modifier.fillMaxWidth().padding(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("$on éléments activés sur $all", style = MaterialTheme.typography.titleMedium)
            Text(
                "Connexion : " + when { c.offline -> "aucune"; c.mobile -> "données mobiles"; else -> "Wi-Fi ou réseau illimité" } + (if (c.vpn) " · VPN en marche" else "") +
                    " · réseaux " + if (c.started) "démarrés" else "arrêtés",
                style = MaterialTheme.typography.bodySmall,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!c.started) Button(onStart) { Text(Remedy.START_NETWORKS.label) }
                OutlinedButton(onCheckAll, enabled = !checking && allWait == 0L) {
                    Text(when { checking -> "Vérification…"; allWait > 0 -> "Tout vérifier (dans ${(allWait + 999) / 1000} s)"; else -> "Tout vérifier" })
                }
                TextButton(onCopy) { Text("Copier le rapport") }
            }
        }
    }
}

@Composable
private fun FamilyHeader(f: Family, items: List<NetItem>, s: UserSettings, expanded: Boolean, checking: Boolean, onToggle: () -> Unit, onCheck: () -> Unit, onPage: (String) -> Unit) {
    HorizontalDivider()
    Column(Modifier.fillMaxWidth().clickable(onClick = onToggle).rowPadding(16.dp, 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(f.title, style = MaterialTheme.typography.titleLarge)
                Text("${items.count { it.isOn(s) }} activé(s) sur ${items.size} · ${f.summary}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (expanded) "Replier" else "Déplier")
        }
        if (expanded) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (items.any { it.check != null }) TextButton(onCheck, enabled = !checking) { Text(if (checking) "Vérification…" else "Vérifier ${f.title}") }
            f.page?.let { p -> TextButton({ onPage(p) }) { Text("Tous les réglages de ${f.title}") } }
        }
    }
}

@Composable
private fun ItemRow(item: NetItem, s: UserSettings, st: ItemState, result: CheckResult?, checking: Boolean, onCheck: () -> Unit, onPick: () -> Unit, onRemedy: (Remedy) -> Unit, onSwitch: (Boolean) -> Unit) {
    val defaults = NetworkCatalog.defaults(s)
    val changed = NetworkCatalog.changed(item, s)
    val c = item.control
    val base = Modifier.fillMaxWidth().padding(start = 12.dp)
    // RX-20: one TalkBack stop per row: name, value, state, the switch's role
    val row = when (c) {
        is Control.Switch -> base.toggleable(c.get(s), role = Role.Switch, onValueChange = onSwitch)
        is Control.Pick -> base.clickable(onClick = onPick)
        is Control.Info -> base
    }.semantics { stateDescription = item.valueText(s) + ", " + st.text }
    Column(row.rowPadding(16.dp, 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium)
                Display.summary(LocalDisplay.current, item.help)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            when (c) {
                is Control.Switch -> Switch(c.get(s), null)
                is Control.Pick -> Text(item.valueText(s), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                is Control.Info -> Text(item.valueText(s), style = MaterialTheme.typography.labelLarge)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(stateColor(st.kind), CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(st.text, style = MaterialTheme.typography.bodySmall)
        }
        Text(
            "Défaut : " + item.valueText(defaults) + (if (changed) " · modifié" else ""),
            style = MaterialTheme.typography.labelSmall, color = if (changed) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // RX-14: one « Vérifier » per item that has something to measure
        if (item.check != null) TextButton(onCheck, enabled = !checking) { Text(if (checking) "Vérification…" else "Vérifier") }
        result?.let { r ->
            Text("Vérification : " + r.text, style = MaterialTheme.typography.bodySmall, color = verdictColor(r.verdict), modifier = Modifier.semantics { contentDescription = "Vérification : " + r.text })
            r.remedy?.let { TextButton({ onRemedy(it) }) { Text(it.label) } }
        }
    }
}

@Composable
private fun stateColor(k: StateKind): Color = when (k) {
    StateKind.RUNNING, StateKind.ON -> Color(0xFF2E7D32)
    StateKind.WAITING -> Color(0xFFF9A825)
    StateKind.NO_EFFECT -> MaterialTheme.colorScheme.outline
    StateKind.OFF -> MaterialTheme.colorScheme.outlineVariant
    StateKind.ERROR -> MaterialTheme.colorScheme.error
}

@Composable
private fun verdictColor(v: Verdict): Color = when (v) {
    Verdict.OK -> MaterialTheme.colorScheme.onSurface
    Verdict.WARN -> MaterialTheme.colorScheme.tertiary
    Verdict.FAIL -> MaterialTheme.colorScheme.error
    Verdict.SKIPPED -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** RX-11: a several-way choice, each value with its help sentence. */
@Composable
private fun PickDialog(item: NetItem, s: UserSettings, onDismiss: () -> Unit, onChoose: (String) -> Unit) {
    val p = item.control as Control.Pick
    val cur = p.get(s)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.title) },
        text = {
            Column {
                p.choices.forEach { ch ->
                    Row(Modifier.fillMaxWidth().selectable(ch.value == cur, role = Role.RadioButton) { onChoose(ch.value) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(ch.value == cur, null)
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(ch.label, style = MaterialTheme.typography.bodyLarge)
                            Text(ch.help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Fermer") } },
    )
}
