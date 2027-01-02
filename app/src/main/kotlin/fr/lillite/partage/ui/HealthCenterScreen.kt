package fr.lillite.partage.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.Display
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtReach
import fr.lillite.partage.core.Journal
import fr.lillite.partage.ed2k.EmuleHealth
import fr.lillite.partage.health.HealthCenter
import fr.lillite.partage.health.HealthCenter.Light
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.networks.EnginesProbe
import fr.lillite.partage.networks.NetworkStates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** OA-53: the table is read again every few seconds, only while the page is on screen. */
private const val REFRESH_MS = 3_000L

/** OA-52: away from the page, the Accueil's card and the mark on Réglages are read again this often while the app is on screen. */
private const val WATCH_MS = 60_000L

/** The page's title; a constant, so the settings index (IndexReglages) does not list it as a line of « Application ». */
internal const val HEALTH_TITLE = "Centre de santé"

/** One reading of the Centre de santé, made on IO. */
internal class HealthReading(val input: HealthCenter.Input)

/**
 * OA-52: keeps the Accueil's card and the mark on Réglages up to date while the app is on screen,
 * the Centre de santé open or not. Composed once in the app's root; it reads every [WATCH_MS].
 */
@Composable
fun HealthWatch(vm: MainViewModel) {
    val ctx = LocalContext.current
    WhileVisible {
        val probe = EnginesProbe(vm)
        while (true) {
            val r = readHealth(vm, ctx, probe)
            val lines = HealthCenter.lines(r.input.copy(anomalies = Journal.anomalies.value.size))
            vm.setHealth(HealthCenter.worst(lines), HealthCenter.summary(lines))
            delay(WATCH_MS)
        }
    }
}

/**
 * OA-50, OA-53: every value of the table, read on IO from what the app already knows. BitTorrent's
 * reach is built as in the BitTorrent tab's banner (rememberBtBanner), from the same values.
 */
internal suspend fun readHealth(vm: MainViewModel, ctx: android.content.Context, probe: EnginesProbe): HealthReading =
    withContext(Dispatchers.IO) {
        val s = vm.settings.value
        val full = runCatching { probe.context(s) }
        val net = full.getOrElse { probe.quick() }
        val input = runCatching { vm.emuleHealthInput() }.getOrNull()
        val points = input?.let { runCatching { EmuleHealth.check(it) }.getOrNull() }.orEmpty()
        val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
        val bt = btReach(vm, ctx)
        HealthReading(
            HealthCenter.Input(
                btOn = s.bittorrent, bt = BtReach.level(bt), btAdvice = BtReach.advice(bt).firstOrNull().orEmpty(), btPort = bt.listenPort,
                cgnat = bt.cgnat,
                emuleOn = s.ed2k || s.kad,
                emule = input?.let { runCatching { EmuleHealth.summary(it, points) }.getOrNull() },
                emulePoints = points,
                emulePorts = appText(R.string.diag_healthcenterscreen_tcp_udp, s.emule.tcpPort) + (if (s.emule.udpPort == 0) s.emule.tcpPort + 10 else s.emule.udpPort),
                networks = runCatching { NetworkStates.all(s, net) }.getOrDefault(emptyMap()),
                networksStarted = vm.networksStarted,
                vpn = net.vpn || bt.vpn,
                vpnKnown = full.isSuccess || bt.vpn,
                vpnRequired = s.vpnKillSwitch || s.emule.vpnOnly,
                freeBytes = runCatching { vm.freeSpace() }.getOrDefault(-1L),
                minFreeBytes = s.emule.minFreeMb.toLong() shl 20,
                batteryOptimized = pm?.let { !it.isIgnoringBatteryOptimizations(ctx.packageName) },
                notificationsAllowed = runCatching { androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled() }.getOrNull(),
                unseenCrashes = runCatching { vm.crashes.unseenStops() }.getOrDefault(0),
                unseenErrors = runCatching { vm.crashes.unseen() - vm.crashes.unseenStops() }.getOrDefault(0),
                backupOn = s.backupEveryDays > 0,
                backup = fr.lillite.partage.automation.BackupNotices.state(ctx).value,
                damaged = runCatching { fr.lillite.partage.core.files.DamagedFiles.recent(ctx.filesDir) }.getOrDefault(emptyList()),
                toRepair = fr.lillite.partage.health.BaseWatch.damaged(ctx),
                passage = fr.lillite.partage.automation.HandoverArrival.waiting.value,
                folders = vm.engines.folderProblems.value.values.toList(),
                internet = vm.internet.state.value,
                exposed = fr.lillite.partage.files.ShareGuard.exposed(vm.engines.shareGuard.places.value).values.sumOf { it.found.count },
                triblerOn = runCatching { vm.btSettings().tribler }.getOrDefault(false),
                tribler = runCatching { vm.engines.triblerView() }.getOrNull(),
            ),
        )
    }

/** BitTorrent's reach from the engine's current values, the same fields as rememberBtBanner. */
private fun btReach(vm: MainViewModel, ctx: android.content.Context): BtReach.Input {
    val settings = vm.settings.value
    val bt = settings.bt ?: vm.btSettings()
    val counters = vm.bt.insights.counters.value
    val ips = vm.bt.externalIps.toList()
    return BtReach.Input(
        running = vm.bt.status.value.running, paused = runCatching { vm.bt.pausedNow() }.getOrDefault(false),
        listenPort = runCatching { vm.bt.listenPort() }.getOrDefault(0),
        incomingConnections = (counters["net.has_incoming_connections"] ?: 0L) > 0 || (counters["peer.incoming_connections"] ?: 0L) > 0,
        mappings = vm.bt.insights.mappings.value.values, externalIps = ips, dhtNodes = vm.stats.value.dhtNodes, portTest = null,
        vpn = runCatching { vpnActive(ctx) }.getOrDefault(false),
        cgnat = ips.any { fr.lillite.partage.ed2k.PortTest.isCgnat(it) }, upnpOn = bt.upnp, natpmpOn = bt.natpmp,
        runningMinutes = vm.bt.sessionStartedAt.takeIf { it > 0 }?.let { (System.currentTimeMillis() - it) / 60_000 } ?: 0,
    )
}

/**
 * OA-50 to OA-53: the Centre de santé, at the top of Réglages. One table of how the app stands, each
 * line with its light in words, « Pourquoi » and the page that fixes it; « Tout réparer » shows its
 * list before doing anything; the « Diagnostic » part holds the log, the crash reports, the app's
 * health and « Garder l'appli active ». [open] opens a page (a network's page in its tab).
 */
@Composable
fun HealthCenterScreen(vm: MainViewModel, open: (String) -> Unit) {
    val ctx = LocalContext.current
    val anomalies by Journal.anomalies.collectAsState()
    // OA-53: nothing is shown nor published before the first reading (an empty one would say « tout va bien »)
    var read by remember { mutableStateOf<HealthReading?>(null) }
    WhileVisible {
        val probe = EnginesProbe(vm)
        while (true) {
            read = readHealth(vm, ctx, probe)
            delay(REFRESH_MS)
        }
    }
    val now = read
    if (now == null) {
        Text(stringResource(R.string.oa_sante_lecture), Modifier.padding(16.dp).testTag("centre-sante-lecture"))
        return
    }
    val input = now.input.copy(anomalies = anomalies.size)
    val unseen = now.input.unseenCrashes
    val lines = HealthCenter.lines(input)
    val repairs = HealthCenter.repairs(input)
    // OA-52: the summary of the Accueil's card and the mark on Réglages, at once while the page is open
    val worst = HealthCenter.worst(lines)
    val summary = HealthCenter.summary(lines)
    LaunchedEffect(worst, summary) { vm.setHealth(worst, summary) }
    var asking by rememberSaveable { mutableStateOf(false) }
    if (asking) {
        RepairDialog(repairs, { asking = false }) {
            vm.runRepairs(repairs)
            asking = false
        }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("centre-sante")) {
        item {
            Text(HealthCenter.summary(lines), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
            Button({ asking = true }, Modifier.padding(horizontal = 16.dp).testTag("tout-reparer"), enabled = repairs.isNotEmpty()) {
                Text(stringResource(R.string.oa_sante_tout_reparer))
            }
            if (repairs.isEmpty()) {
                Text(
                    stringResource(R.string.oa_sante_rien_a_reparer), Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider(Modifier.padding(top = 8.dp))
        }
        items(lines, key = { it.id }) { l -> HealthLine(l) { r -> if (r != null) open(r) else openNotificationSettings(ctx) } }
        item {
            Text(
                stringResource(R.string.oa_sante_diagnostic), Modifier.padding(start = 16.dp, top = 16.dp).semantics { heading() },
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
            )
            // OA-52, JD-1: one entry for the log, the crash reports, the app's health and bug reports
            Entry(DIAGNOSTIC_TITLE, diagnosticSummary(unseen)) { open("diagnostic") }
            Entry(appText(R.string.diag_healthcenterscreen_garder_appli_active), appText(R.string.diag_healthcenterscreen_appli_arrete_ecran)) { open("keepalive") }
            Entry(appText(R.string.mesure_titre), appText(R.string.mesure_resume)) { open("mesures") }
        }
    }
}

/** One line of the table: its light said in words (never a colour alone), its sentence, « Pourquoi » and « Ouvrir ». */
@Composable
private fun HealthLine(l: HealthCenter.Line, open: (String?) -> Unit) {
    var why by rememberSaveable(l.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().findMark(l.title).padding(horizontal = 16.dp, vertical = 8.dp).testTag("sante-${l.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(lightColor(l.light), CircleShape))
            Text(l.title, Modifier.padding(start = 8.dp).weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(l.light.label, style = MaterialTheme.typography.labelMedium, color = lightColor(l.light))
        }
        Text(l.text, style = MaterialTheme.typography.bodyMedium)
        if (why && l.why.isNotBlank()) Text(l.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row {
            if (l.why.isNotBlank()) TextButton({ why = !why }) { Text(stringResource(R.string.oa_sante_pourquoi)) }
            if (l.route != null || l.id == "permissions") TextButton({ open(l.route) }) { Text(stringResource(R.string.oa_sante_ouvrir)) }
        }
    }
    HorizontalDivider()
}

@Composable
private fun lightColor(l: Light): Color = healthColor(l, MaterialTheme.colorScheme.background.luminance() < 0.5f) ?: MaterialTheme.colorScheme.error

/** AL-7: one shade per theme, so that the word stays readable (contrast of 4.5 or more); null = the theme's error colour. */
internal fun healthColor(l: Light, dark: Boolean): Color? = when (l) {
    Light.GREEN -> if (dark) Color(0xFF81C784) else Color(0xFF2E7D32)
    Light.ORANGE -> if (dark) Color(0xFFFFB74D) else Color(0xFF8A5300)
    Light.RED -> null
}

/** OA-51: what « Tout réparer » will do, shown first; nothing runs before « Réparer ». */
@Composable
private fun RepairDialog(repairs: List<HealthCenter.Repair>, close: () -> Unit, run: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.oa_sante_tout_reparer)) },
        text = {
            Column {
                Text(stringResource(R.string.oa_sante_liste), style = MaterialTheme.typography.bodyMedium)
                repairs.forEach { Text("• " + it.label, Modifier.padding(top = 4.dp)) }
                Text(stringResource(R.string.oa_sante_aucun_reglage), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(run, Modifier.testTag("tout-reparer-oui"), enabled = repairs.isNotEmpty()) { Text(stringResource(R.string.oa_sante_reparer)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.oa_sante_annuler)) } },
    )
}

private fun openNotificationSettings(ctx: android.content.Context) {
    runCatching {
        ctx.startActivity(
            android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

@Composable
private fun Entry(title: String, summary: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().findMark(title).clickable(onClick = onClick).rowPadding(16.dp, 12.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        val shown = Display.summary(LocalDisplay.current, summary)
        if (shown != null) Text(shown, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else if (summary.isNotBlank()) Spacer(Modifier.semantics { contentDescription = summary })
    }
}
