package fr.lillite.partage.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.LocalNetwork
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.delay

private const val NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
private const val STORAGE = "android.permission.WRITE_EXTERNAL_STORAGE"

/** The steps, in order; « eMule » (EM-20) only when eMule (servers or Kad) is on. */
private enum class Step { NETWORKS, FOLDER, PERMISSIONS, PORT, EMULE, DONE }

/**
 * First launch (CF-55): the networks to use, where files go, each permission explained in plain
 * words with its own button, a port test, and eMule (EM-20) when it is on. Every step can be skipped; nothing is forced.
 * It comes back from Réglages › « Revoir l'assistant de démarrage ».
 */
@Composable
fun OnboardingScreen(vm: MainViewModel) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val settings by vm.settings.collectAsState()
    val steps = Step.entries.filter { it != Step.EMULE || settings.ed2k || settings.kad }
    // Two quick taps on « Précédent » run before the button disappears (found by the monkey test): keep the step in range.
    if (step !in steps.indices) step = step.coerceIn(0, steps.size - 1)
    val last = steps.size - 1
    // AL-8: said by TalkBack when the step opens (a pane's title), and on the progress bar
    val position = appText(R.string.al_etape, step + 1, steps.size)
    // Drawn in the app's own window, not in a Dialog: a Compose dialog window that receives a key
    // (keyboard, remote, trackball) before its first layout crashes Compose on Android 9
    // (« Cannot obtain node coordinator », found by the monkey test at first launch).
    // Back does nothing here, as before (the assistant is left with « Passer »).
    BackHandler {}
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp)) {
            LinearProgressIndicator({ (step + 1f) / steps.size }, Modifier.fillMaxWidth().semantics { contentDescription = position })
            Column(Modifier.weight(1f).semantics { paneTitle = position }.verticalScroll(rememberScrollState()).padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (steps[step.coerceIn(0, steps.size - 1)]) {
                    Step.NETWORKS -> NetworksStep(vm)
                    Step.FOLDER -> FolderStep(vm)
                    Step.PERMISSIONS -> PermissionsStep(vm)
                    Step.PORT -> PortStep(vm)
                    Step.EMULE -> EmuleStep(vm)
                    Step.DONE -> DoneStep(vm)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ vm.finishOnboarding() }) { Text(appText(R.string.ui_onboarding_passer)) }
                Spacer(Modifier.weight(1f))
                if (step > 0) TextButton({ step = (step - 1).coerceAtLeast(0) }) { Text(appText(R.string.ui_onboarding_precedent)) }
                Button({ if (step < last) step = (step + 1).coerceAtMost(last) else vm.finishOnboarding() }) { Text(if (step < last) appText(R.string.ui_onboarding_suivant) else appText(R.string.ui_onboarding_commencer)) }
            }
        }
    }
}

@Composable
internal fun StepTitle(t: String) = Text(t, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)

@Composable
internal fun StepText(t: String) = Text(t, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun StepSwitch(title: String, text: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = set), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
        Switch(on, null)
    }
}

@Composable
private fun NetworksStep(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    StepTitle(appText(R.string.ui_onboarding_bienvenue_partage))
    StepText(appText(R.string.ui_onboarding_seule_appli_bittorrent))
    StepSwitch(appText(R.string.ui_searchextras_bittorrent), appText(R.string.ui_onboarding_torrents_liens_magnet), s.bittorrent) { v -> vm.update { it.copy(bittorrent = v) } }
    StepSwitch(appText(R.string.ui_onboarding_emule_serveurs), appText(R.string.ui_onboarding_reseau_classique_ideal), s.ed2k) { v -> vm.update { it.copy(ed2k = v) } }
    StepSwitch(appText(R.string.ui_onboarding_emule_kad), appText(R.string.ui_onboarding_reseau_emule_sans), s.kad) { v -> vm.update { it.copy(kad = v) } }
}

@Composable
private fun FolderStep(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { vm.setFinishedFolder(it) } }
    StepTitle(appText(R.string.ui_onboarding_vont_fichiers))
    StepText(appText(R.string.ui_onboarding_telechargements_arrivent_dossier))
    // read again: the folders change once Android 9 and 10 let the app write to Download
    val paths by produceState(vm.defaultSavePath() to vm.emuleSavePath()) {
        while (true) {
            value = vm.defaultSavePath() to vm.emuleSavePath()
            delay(1_000)
        }
    }
    if (s.bittorrent) Text(appText(R.string.al_dossier_bittorrent, paths.first), style = MaterialTheme.typography.bodySmall)
    if (s.ed2k || s.kad) Text(appText(R.string.al_dossier_emule, paths.second), style = MaterialTheme.typography.bodySmall)
    if (Build.VERSION.SDK_INT < 30) StoragePermission(vm)
    StepText(appText(R.string.ui_onboarding_peux_aussi_faire))
    OutlinedButton({ picker.launch(null) }) { Text(if (s.emule.finishedFolder.isBlank()) appText(R.string.ui_onboarding_choisir_dossier_fichiers) else appText(R.string.ui_onboarding_changer_dossier)) }
    if (s.emule.finishedFolder.isNotBlank()) Text(appText(R.string.ui_onboarding_choisi) + vm.shareFolderLabel(s.emule.finishedFolder), style = MaterialTheme.typography.bodySmall)
}

/** AL-2: Android 9 and 10 only: without it, downloads stay in the app's own folder. */
@Composable
private fun StoragePermission(vm: MainViewModel) {
    val ctx = LocalContext.current
    val asker = rememberAsker(vm)
    val granted by produceState(false) {
        while (true) {
            val now = ctx.checkSelfPermission(STORAGE) == PackageManager.PERMISSION_GRANTED
            if (now && !value) vm.refreshFolders()
            value = now
            delay(1_000)
        }
    }
    Permission(appText(R.string.al_stockage), appText(R.string.al_stockage_pourquoi), granted, STORAGE in asker.blocked) { asker.request(STORAGE) }
}

@Composable
private fun PermissionsStep(vm: MainViewModel) {
    val ctx = LocalContext.current
    val asker = rememberAsker(vm)
    // read again every second: the user comes back from Android's settings screens
    val state by produceState(listOf(false, false, false, false)) {
        while (true) {
            val pm = ctx.getSystemService(PowerManager::class.java)
            value = listOf(
                Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
                LocalNetwork.granted(ctx),
                hasAllFilesAccess(),
                pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true,
            )
            delay(1_000)
        }
    }
    StepTitle(appText(R.string.ui_onboarding_autorisations))
    StepText(appText(R.string.ui_onboarding_aucune_obligatoire_voici))
    Permission(
        appText(R.string.ui_onboarding_notifications), appText(R.string.ui_onboarding_voir_progression_etre), state[0], NOTIFICATIONS in asker.blocked,
    ) { if (Build.VERSION.SDK_INT >= 33) asker.request(NOTIFICATIONS) }
    if (LocalNetwork.required()) Permission(
        appText(R.string.ui_onboarding_reseau_local), appText(R.string.ui_onboarding_ouvrir_port_box), state[1], LocalNetwork.PERMISSION in asker.blocked,
    ) { asker.request(LocalNetwork.PERMISSION) }
    if (Build.VERSION.SDK_INT >= 30) Permission(
        appText(R.string.ui_onboarding_tous_fichiers), appText(R.string.ui_onboarding_partager_enregistrer_importe), state[2],
    ) { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, ("package:" + ctx.packageName).toUri())) } }
    Permission(
        appText(R.string.ui_onboarding_batterie_sans_restriction), appText(R.string.ui_onboarding_android_coupe_transferts), state[3],
    ) { runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
}

@Composable
private fun Permission(title: String, why: String, granted: Boolean, blocked: Boolean = false, ask: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(title + if (granted) appText(R.string.ui_onboarding_accordee) else "", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontWeight = FontWeight.SemiBold)
        Text(why, style = MaterialTheme.typography.bodySmall)
        if (granted) return@Column
        if (blocked) Text(appText(R.string.al_refusee), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        val label = appText(if (blocked) R.string.al_ouvrir_reglages else R.string.ui_onboarding_autoriser)
        // AL-8: several buttons say « Autoriser »: TalkBack also says which permission
        val spoken = appText(R.string.em_libelle_valeur, label, title)
        OutlinedButton(ask, Modifier.padding(top = 4.dp).semantics { contentDescription = spoken }) { Text(label) }
    }
}

@Composable
private fun PortStep(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val result by vm.portTest.collectAsState()
    val testing by vm.portTesting.collectAsState()
    val ed2k by vm.ed2kState.collectAsState()
    StepTitle(appText(R.string.ui_onboarding_test_port))
    StepText(
        appText(R.string.ui_onboarding_ton_port_porte),
    )
    if (!s.ed2k && !s.kad) StepText(appText(R.string.ui_onboarding_test_passe_emule))
    else {
        if (!ed2k.running) OutlinedButton({ vm.ensureRunning() }) { Text(appText(R.string.ui_onboarding_demarrer_reseaux)) }
        Button({ vm.testPorts() }, enabled = ed2k.running && !testing) { Text(if (testing) appText(R.string.ui_onboarding_test_cours) else appText(R.string.ui_onboarding_tester_mon_port)) }
        result?.let { r ->
            Text(
                appText(R.string.ui_onboarding_tcp) + when (r.tcpOpen) { true -> appText(R.string.ui_onboarding_ouvert); false -> appText(R.string.ui_onboarding_ferme); null -> r.tcpDetail } +
                    (r.highId?.let { if (it) appText(R.string.ui_onboarding_haute) else appText(R.string.ui_onboarding_basse) } ?: "") +
                    (r.kadOpen?.let { if (it) appText(R.string.ui_onboarding_kad_ouvert) else appText(R.string.ui_onboarding_kad_derriere_pare) } ?: ""),
                fontWeight = FontWeight.SemiBold,
            )
            if (r.tcpOpen == false) StepText(
                appText(R.string.ui_onboarding_port_ferme_tout, ed2k.ports.tcp, ed2k.ports.udp),
            )
        }
    }
}

@Composable
private fun DoneStep(vm: MainViewModel) {
    StepTitle(appText(R.string.ui_onboarding_pret))
    StepText(appText(R.string.ui_onboarding_cherche_fichier_onglet))
    StepText(appText(R.string.ui_onboarding_doute_mot_basse))
    // PN-24: said here, proposed again on the Accueil after a few days
    StepText(appText(R.string.sauvegarde_proposee_texte))
    TextButton({
        vm.finishOnboarding()
        vm.openSettings("fullbackup")
    }) { Text(appText(R.string.sauvegarde_proposee_oui)) }
}
