package fr.lillite.partage.ui

import android.Manifest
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.LocalNetwork
import fr.lillite.partage.MainViewModel
import kotlinx.coroutines.delay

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
    if (step >= steps.size) step = steps.size - 1
    val last = steps.size - 1
    // Drawn in the app's own window, not in a Dialog: a Compose dialog window that receives a key
    // (keyboard, remote, trackball) before its first layout crashes Compose on Android 9
    // (« Cannot obtain node coordinator », found by the monkey test at first launch).
    // Back does nothing here, as before (the assistant is left with « Passer »).
    BackHandler {}
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp)) {
            LinearProgressIndicator({ (step + 1f) / steps.size }, Modifier.fillMaxWidth())
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (steps[step]) {
                    Step.NETWORKS -> NetworksStep(vm)
                    Step.FOLDER -> FolderStep(vm)
                    Step.PERMISSIONS -> PermissionsStep()
                    Step.PORT -> PortStep(vm)
                    Step.EMULE -> EmuleStep(vm)
                    Step.DONE -> DoneStep()
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ vm.finishOnboarding() }) { Text("Passer") }
                Spacer(Modifier.weight(1f))
                if (step > 0) TextButton({ step-- }) { Text("Précédent") }
                Button({ if (step < last) step++ else vm.finishOnboarding() }) { Text(if (step < last) "Suivant" else "Commencer") }
            }
        }
    }
}

@Composable
internal fun StepTitle(t: String) = Text(t, style = MaterialTheme.typography.headlineSmall)

@Composable
internal fun StepText(t: String) = Text(t, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun StepSwitch(title: String, text: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
        Switch(on, set)
    }
}

@Composable
private fun NetworksStep(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    StepTitle("Bienvenue dans Partage P2P")
    StepText("Une seule appli pour BitTorrent et eMule. Choisis les réseaux à utiliser : tout est réglé au maximum, tu peux changer d'avis à tout moment dans Réglages.")
    StepSwitch("BitTorrent", "Torrents et liens magnet, le réseau le plus utilisé", s.bittorrent) { v -> vm.update { it.copy(bittorrent = v) } }
    StepSwitch("eMule : serveurs", "Le réseau eD2k classique, idéal pour les fichiers anciens ou rares", s.ed2k) { v -> vm.update { it.copy(ed2k = v) } }
    StepSwitch("eMule : Kad", "Le réseau eMule sans serveur, qui trouve des sources même quand les serveurs ne répondent pas", s.kad) { v -> vm.update { it.copy(kad = v) } }
}

@Composable
private fun FolderStep(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { vm.setFinishedFolder(it) } }
    StepTitle("Où vont les fichiers")
    StepText("Les téléchargements arrivent dans le dossier de l'appli, visible depuis un ordinateur branché en USB et depuis les gestionnaires de fichiers :")
    Text(vm.defaultSavePath(), style = MaterialTheme.typography.bodySmall)
    StepText("Tu peux aussi faire copier les fichiers eMule terminés dans un dossier de ton choix (Téléchargements, carte SD…).")
    OutlinedButton({ picker.launch(null) }) { Text(if (s.emule.finishedFolder.isBlank()) "Choisir un dossier pour les fichiers terminés" else "Changer de dossier") }
    if (s.emule.finishedFolder.isNotBlank()) Text("Choisi : " + vm.shareFolderLabel(s.emule.finishedFolder), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun PermissionsStep() {
    val ctx = LocalContext.current
    // read again every second: the user comes back from Android's settings screens
    val state by produceState(listOf(false, false, false, false)) {
        while (true) {
            val pm = ctx.getSystemService(PowerManager::class.java)
            value = listOf(
                Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
                LocalNetwork.granted(ctx),
                hasAllFilesAccess(),
                pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true,
            )
            delay(1_000)
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    StepTitle("Autorisations")
    StepText("Aucune n'est obligatoire. Voici à quoi chacune sert :")
    Permission(
        "Notifications", "Pour voir la progression, être prévenu quand un fichier est fini et recevoir les messages de tes amis.", state[0],
    ) { if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
    if (LocalNetwork.required()) Permission(
        "Réseau local", "Pour ouvrir le port sur ta box (UPnP) et trouver les appareils de la maison : sans elle, moins de sources.", state[1],
    ) { ask.launch(LocalNetwork.PERMISSION) }
    if (Build.VERSION.SDK_INT >= 30) Permission(
        "Tous les fichiers", "Pour partager ou enregistrer n'importe où sur le téléphone, pas seulement dans le dossier de l'appli.", state[2],
    ) { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, ("package:" + ctx.packageName).toUri())) } }
    Permission(
        "Batterie sans restriction", "Pour qu'Android ne coupe pas les transferts quand l'écran est éteint.", state[3],
    ) { runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
}

@Composable
private fun Permission(title: String, why: String, granted: Boolean, ask: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(title + if (granted) " : accordée" else "", fontWeight = FontWeight.SemiBold)
        Text(why, style = MaterialTheme.typography.bodySmall)
        if (!granted) OutlinedButton(ask, Modifier.padding(top = 4.dp)) { Text("Autoriser") }
    }
}

@Composable
private fun PortStep(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val result by vm.portTest.collectAsState()
    val testing by vm.portTesting.collectAsState()
    val ed2k by vm.ed2kState.collectAsState()
    StepTitle("Test du port")
    StepText(
        "Ton « port » est la porte par laquelle les autres te joignent. Ouvert, tu as l'ID haute sur eMule et plus de pairs sur BitTorrent. " +
            "L'appli demande à ta box de l'ouvrir toute seule (UPnP) ; ce test vérifie depuis Internet que ça a marché.",
    )
    if (!s.ed2k && !s.kad) StepText("Le test passe par eMule, que tu as désactivé : tu pourras le lancer plus tard dans Réglages › eMule.")
    else {
        if (!ed2k.running) OutlinedButton({ vm.ensureRunning() }) { Text("Démarrer les réseaux") }
        Button({ vm.testPorts() }, enabled = ed2k.running && !testing) { Text(if (testing) "Test en cours…" else "Tester mon port") }
        result?.let { r ->
            Text(
                "TCP : " + when (r.tcpOpen) { true -> "ouvert"; false -> "fermé"; null -> r.tcpDetail } +
                    (r.highId?.let { if (it) " · ID haute" else " · ID basse" } ?: "") +
                    (r.kadOpen?.let { if (it) " · Kad ouvert" else " · Kad derrière un pare-feu" } ?: ""),
                fontWeight = FontWeight.SemiBold,
            )
            if (r.tcpOpen == false) StepText(
                "Le port est fermé : tout marche quand même, avec moins de sources. Pour l'ouvrir, active l'UPnP dans les réglages de ta box, " +
                    "ou ouvre à la main le port ${ed2k.ports.tcp} (TCP) et ${ed2k.ports.udp} (UDP) vers ce téléphone.",
            )
        }
    }
}

@Composable
private fun DoneStep() {
    StepTitle("C'est prêt")
    StepText("Cherche un fichier dans l'onglet Recherche, ou colle un lien magnet ou ed2k : l'appli te le propose dès que tu en copies un.")
    StepText("Un doute sur un mot (ID basse, ratio, DHT…) ? Réglages › Aide et glossaire, ou le petit « ? » à côté des réglages.")
}
