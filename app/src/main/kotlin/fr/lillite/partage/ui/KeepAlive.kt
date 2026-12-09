package fr.lillite.partage.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.MainViewModel

/** What Android and the phone's maker do to apps in the background, checked now (CF-76). */
private data class KeepState(val optimized: Boolean, val restricted: Boolean, val bucket: Int)

private fun keepState(c: Context): KeepState {
    val pm = c.getSystemService(PowerManager::class.java)
    val am = c.getSystemService(android.app.ActivityManager::class.java)
    return KeepState(
        optimized = !pm.isIgnoringBatteryOptimizations(c.packageName),
        restricted = Build.VERSION.SDK_INT >= 28 && am.isBackgroundRestricted,
        bucket = if (Build.VERSION.SDK_INT >= 28) c.getSystemService(android.app.usage.UsageStatsManager::class.java).appStandbyBucket else 0,
    )
}

/** Steps of the phone's maker, in simple words (paths from dontkillmyapp.com, checked). */
private fun makerSteps(): Pair<String, List<String>> = when (Build.MANUFACTURER.lowercase()) {
    "oneplus" -> "OnePlus" to listOf(
        "Ouvre les applis récentes, appuie longuement sur Partage P2P et touche le cadenas : l'appli est « verrouillée » et ne sera plus fermée.",
        "Réglages > Batterie > Optimisation de la batterie : en haut à droite, choisis « Toutes les applis », puis Partage P2P > « Ne pas optimiser ».",
        "Dans le même écran, menu à trois points > Optimisation avancée : coupe « Optimisation approfondie » si l'appli s'arrête encore.",
        "OnePlus remet parfois ces réglages à zéro après une mise à jour du téléphone : vérifie-les de temps en temps.",
    )
    else -> Build.MANUFACTURER to listOf(
        "Verrouille l'appli dans les applis récentes si ton téléphone le permet (appui long sur sa fenêtre).",
        "Dans les réglages de batterie du téléphone, choisis « Ne pas optimiser » ou « Sans restriction » pour Partage P2P.",
        "Si le téléphone a un « lancement automatique » ou une « gestion des applis en arrière-plan », autorise Partage P2P.",
    )
}

/** « Garder l'appli active » (CF-76): what is wrong right now, and one button per fix. */
@Composable
fun KeepAliveScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val st = remember(refresh) { keepState(ctx) }
    val (maker, steps) = remember { makerSteps() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(
            "Pour télécharger écran éteint, Android et le fabricant du téléphone doivent laisser l'appli tourner. Voici où tu en es.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Card(Modifier.padding(vertical = 8.dp)) {
            Column(Modifier.padding(12.dp)) {
                Text((if (st.optimized) "À faire : " else "Fait : ") + "optimisation de la batterie " + if (st.optimized) "active" else "désactivée pour l'appli")
                Text((if (st.restricted) "À faire : " else "Fait : ") + "activité en arrière-plan " + if (st.restricted) "restreinte par Android" else "autorisée")
                if (st.bucket >= 40) Text("À surveiller : Android range l'appli parmi celles peu utilisées (groupe ${st.bucket}).")
            }
        }
        if (st.optimized) Button({
            // Asks Android directly; some phones refuse, then their list of apps opens.
            // Allowed for a P2P app that keeps transfers running (not distributed on Play); the user confirms in Android's dialog.
            @android.annotation.SuppressLint("BatteryLife")
            val ask = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${ctx.packageName}".toUri())
            runCatching {
                ctx.startActivity(ask)
            }.onFailure { runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
            fr.lillite.partage.core.Journal.action("assistant anti-arrêt : batterie")
        }) { Text("Ne plus optimiser la batterie de l'appli") }
        OutlinedButton({
            runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${ctx.packageName}".toUri())) }
        }, Modifier.padding(top = 8.dp)) { Text("Ouvrir les réglages Android de l'appli") }
        Text("Sur ton téléphone ($maker)", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmall)
        steps.forEachIndexed { i, s -> Text("${i + 1}. $s", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium) }
        TextButton({
            val page = if (Build.MANUFACTURER.equals("oneplus", true)) "https://dontkillmyapp.com/oneplus" else "https://dontkillmyapp.com/"
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, page.toUri())) }
        }) { Text("Le guide complet pour chaque téléphone (dontkillmyapp.com)") }
        TextButton({ refresh++ }) { Text("Vérifier à nouveau") }
    }
}

/** After the phone stopped the app from outside (CF-76): a short explanation and the way to the assistant. */
@Composable
fun ExternalStopDialog(vm: MainViewModel) {
    var why by remember { mutableStateOf(vm.crashes.externalStop()) }
    val w = why ?: return
    AlertDialog(
        onDismissRequest = { vm.crashes.externalStopSeen(); why = null },
        title = { Text("L'appli a été arrêtée") },
        text = { Text("La dernière fois, l'appli a été arrêtée de l'extérieur ($w) : par toi, ou par le gestionnaire de batterie du téléphone. Les transferts se sont alors interrompus. L'assistant explique comment l'éviter.") },
        confirmButton = { TextButton({ vm.crashes.externalStopSeen(); why = null; vm.openSettings("keepalive") }) { Text("Ouvrir l'assistant") } },
        dismissButton = { TextButton({ vm.crashes.externalStopSeen(); why = null }) { Text("Plus tard") } },
    )
}
