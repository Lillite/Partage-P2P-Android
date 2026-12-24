package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.ed2k.EmuleHealth
import fr.lillite.partage.ed2k.HealthAction
import fr.lillite.partage.ed2k.HealthLevel
import fr.lillite.partage.i18n.appText

/** EM-12: the colour of a level, for the summary and the points. */
@Composable
fun healthColor(level: HealthLevel): Color = when (level) {
    HealthLevel.GOOD -> MaterialTheme.colorScheme.primaryContainer
    HealthLevel.INFO -> MaterialTheme.colorScheme.tertiaryContainer
    HealthLevel.FIX -> MaterialTheme.colorScheme.errorContainer
}

/**
 * EM-10 to EM-16: « État d'eMule », point by point in plain words, with the one-tap fixes and the
 * technical details of the former « Connexion eMule » window underneath. Opened from the eMule
 * tab's banner, from the top of Réglages › eMule and from the first-start assistant.
 */
@Composable
fun EmuleHealthScreen(vm: MainViewModel, close: () -> Unit) {
    val state by vm.ed2kState.collectAsState()
    val settings by vm.settings.collectAsState()
    val portTest by vm.portTest.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    var clock by remember { mutableStateOf<Long?>(null) }
    var recommended by remember { mutableStateOf(false) }
    var vpnHelp by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { vm.setFinishedFolder(it) } }
    // EM-10: worked out again every 2 s while the screen is shown
    WhileVisible { while (true) { kotlinx.coroutines.delay(2_000); tick++ } }
    LaunchedEffect(Unit) { clock = vm.emuleClockSkew() }
    // read off the main thread: it looks at the download folder and the IP filter
    val produced by produceState<fr.lillite.partage.ed2k.HealthInput?>(null, tick, state, settings, portTest, clock) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { vm.emuleHealthInput(clock) }.getOrNull() } ?: value
    }
    val input = produced ?: return
    val points = remember(input) { EmuleHealth.check(input) }
    val summary = remember(input, points) { EmuleHealth.summary(input, points) }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.em_emulehealthscreen_etat_emule), Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
                    TextButton(close) { Text(appText(R.string.em_emuledownloads_fermer)) }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Surface(color = healthColor(summary.level), modifier = Modifier.fillMaxWidth()) {
                        Text(summary.text, Modifier.padding(16.dp), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                    }
                    points.forEach { p ->
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(color = healthColor(p.level), shape = MaterialTheme.shapes.small) {
                                    Text(p.level.label, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
                                }
                                Text(p.title, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleSmall)
                            }
                            Text(p.simple, style = MaterialTheme.typography.bodyMedium)
                            if (p.technical.isNotEmpty()) Text(p.technical, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            p.action?.let { a ->
                                OutlinedButton({
                                    when (a) {
                                        HealthAction.PICK_FOLDER -> folder.launch(null)
                                        HealthAction.VPN_HELP -> vpnHelp = true
                                        HealthAction.RECOMMENDED -> recommended = true
                                        else -> vm.emuleHealthAction(a)
                                    }
                                }, Modifier.padding(top = 4.dp)) { Text(a.label) }
                            }
                        }
                        HorizontalDivider()
                    }
                    Row(Modifier.padding(8.dp)) {
                        TextButton({ recommended = true }) { Text(appText(R.string.em_emulehealthscreen_reglages_recommandes)) }
                        TextButton({
                            val e = settings.emule
                            val extra = listOf(
                                appText(R.string.em_emulehealthscreen_profil) + fr.lillite.partage.EmuleProfile.of(e.profile).shownLabel + if (e.profileAuto) appText(R.string.em_emulehealthscreen_automatique) else "",
                                appText(R.string.em_emulehealthscreen_reglages_differents_recommandes) + vm.emuleRecommendedChanges().joinToString { "${it.label} = ${it.before}" }.ifEmpty { appText(R.string.em_emulekadtab_aucun) },
                                appText(R.string.em_emulescreen_ports_tcp_udp, state.ports.tcp, state.ports.udp) + (state.ports.kad?.let { appText(R.string.em_emulescreen_kad2, it) } ?: ""),
                            ) + listOfNotNull(state.externalAddress?.let { appText(R.string.em_emulescreen_adresse_publique_vue, it) })
                            clipboard.setText(AnnotatedString(EmuleHealth.report(input, extra, e.nickname)))
                            vm.copyMessage(appText(R.string.em_emulehealthscreen_diagnostic_copie_adresses))
                        }) { Text(appText(R.string.em_emulehealthscreen_copier_diagnostic)) }
                    }
                    // EM-15: the former « Connexion eMule » window, word for word
                    Text(appText(R.string.em_emulehealthscreen_details_techniques), Modifier.padding(start = 16.dp, top = 8.dp), fontWeight = FontWeight.SemiBold)
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { ConnectionDetails(state) }
                }
            }
        }
    }
    if (recommended) RecommendedDialog(vm) { recommended = false }
    if (vpnHelp) {
        AlertDialog(
            onDismissRequest = { vpnHelp = false },
            title = { Text(appText(R.string.em_emulehealthscreen_haute_donnees_mobiles)) },
            text = {
                Text(
                    EmuleHealth.CGNAT + appText(R.string.em_emulehealthscreen_reglages_emule_vpn),
                )
            },
            confirmButton = { TextButton({ vpnHelp = false }) { Text(appText(R.string.em_emuledownloads_compris)) } },
        )
    }
}
