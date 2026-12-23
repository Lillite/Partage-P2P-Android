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
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText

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
    "oneplus" -> appText(R.string.diag_keepalive_oneplus) to listOf(
        appText(R.string.diag_keepalive_ouvre_applis_recentes),
        appText(R.string.diag_keepalive_reglages_batterie_optimisation),
        appText(R.string.diag_keepalive_meme_ecran_menu),
        appText(R.string.diag_keepalive_oneplus_remet_parfois),
    )
    else -> Build.MANUFACTURER to listOf(
        appText(R.string.diag_keepalive_verrouille_appli_applis),
        appText(R.string.diag_keepalive_reglages_batterie_telephone),
        appText(R.string.diag_keepalive_telephone_lancement_automatique),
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
            appText(R.string.diag_keepalive_telecharger_ecran_eteint),
            style = MaterialTheme.typography.bodyMedium,
        )
        Card(Modifier.padding(vertical = 8.dp)) {
            Column(Modifier.padding(12.dp)) {
                Text(
                    (if (st.optimized) appText(R.string.diag_keepalive_faire) else appText(R.string.diag_keepalive_fait)) + appText(R.string.diag_keepalive_optimisation_batterie) +
                        if (st.optimized) appText(R.string.diag_keepalive_active) else appText(R.string.diag_keepalive_desactivee_appli),
                )
                Text(
                    (if (st.restricted) appText(R.string.diag_keepalive_faire) else appText(R.string.diag_keepalive_fait)) + appText(R.string.diag_keepalive_activite_arriere_plan) +
                        if (st.restricted) appText(R.string.diag_keepalive_restreinte_android) else appText(R.string.diag_keepalive_autorisee),
                )
                if (st.bucket >= 40) Text(appText(R.string.diag_keepalive_surveiller_android_range, st.bucket))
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
        }) { Text(appText(R.string.diag_keepalive_plus_optimiser_batterie)) }
        OutlinedButton({
            runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${ctx.packageName}".toUri())) }
        }, Modifier.padding(top = 8.dp)) { Text(appText(R.string.diag_keepalive_ouvrir_reglages_android)) }
        Text(appText(R.string.diag_keepalive_ton_telephone, maker), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmall)
        steps.forEachIndexed { i, s -> Text("${i + 1}. $s", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium) }
        TextButton({
            val page = if (Build.MANUFACTURER.equals("oneplus", true)) "https://dontkillmyapp.com/oneplus" else "https://dontkillmyapp.com/"
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, page.toUri())) }
        }) { Text(appText(R.string.diag_keepalive_guide_complet_chaque)) }
        TextButton({ refresh++ }) { Text(appText(R.string.diag_keepalive_verifier_nouveau)) }
    }
}

/** After the phone stopped the app from outside (CF-76): a short explanation and the way to the assistant. */
@Composable
fun ExternalStopDialog(vm: MainViewModel) {
    var why by remember { mutableStateOf(vm.crashes.externalStop()) }
    val w = why ?: return
    AlertDialog(
        onDismissRequest = { vm.crashes.externalStopSeen(); why = null },
        title = { Text(appText(R.string.diag_keepalive_appli_ete_arretee)) },
        text = { Text(appText(R.string.diag_keepalive_derniere_fois_appli, w)) },
        confirmButton = { TextButton({ vm.crashes.externalStopSeen(); why = null; vm.openSettings("keepalive") }) { Text(appText(R.string.diag_keepalive_ouvrir_assistant)) } },
        dismissButton = { TextButton({ vm.crashes.externalStopSeen(); why = null }) { Text(appText(R.string.diag_keepalive_plus_tard)) } },
    )
}
