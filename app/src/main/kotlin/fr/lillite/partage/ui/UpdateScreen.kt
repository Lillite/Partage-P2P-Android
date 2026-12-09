package fr.lillite.partage.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.BuildConfig
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.update.Updater

/** « Mises à jour » (lot N): check, release notes, download with progress, install, and the three choices. */
@Composable
fun UpdateScreen(vm: MainViewModel) {
    // This screen shows the same thing: the window does not open on top of it.
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.updateLater() }
    val c = LocalContext.current
    val s by vm.settings.collectAsState()
    val state by vm.updater.state.collectAsState()
    // Re-read the « applis inconnues » permission when the user comes back from Android's screen.
    var tick by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val canInstall = remember(tick) { vm.updater.canInstall() }
    val version = remember { runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "?" }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Version installée : $version", style = MaterialTheme.typography.titleMedium)
        if (!BuildConfig.MISE_A_JOUR) {
            Text(
                "Cette version de l'appli a été compilée sans la mise à jour intégrée (par exemple pour F-Droid) : " +
                    "c'est la boutique qui l'a installée qui la met à jour.",
                Modifier.padding(top = 8.dp),
            )
            return@Column
        }
        Text(
            "L'appli lit la liste publique des versions du projet sur GitHub, sans rien envoyer de toi. " +
                "Avant d'installer, elle vérifie que le fichier est bien celui publié et qu'il est signé par la même clé que l'appli installée.",
            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Card(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            Column(Modifier.padding(16.dp)) {
                when (val st = state) {
                    Updater.State.Idle -> Text("Pas encore vérifié pendant cette visite.")
                    Updater.State.Checking -> { Text("Recherche d'une nouvelle version…"); LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)) }
                    is Updater.State.UpToDate -> Text("L'appli est à jour (${st.current}).")
                    is Updater.State.Available -> {
                        Text("Nouvelle version : ${st.release.name ?: st.release.tag}", style = MaterialTheme.typography.titleMedium)
                        if (st.release.prerelease) Text("Version de test", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                        Text("Fichier : ${st.asset.name} (${st.asset.size / 1_048_576} Mo)", style = MaterialTheme.typography.bodySmall)
                        if (st.fixes.isNotEmpty()) {
                            Text(
                                "Corrige ${if (st.fixes.size == 1) "le problème que tu as signalé" else "${st.fixes.size} problèmes que tu as signalés"} : " +
                                    st.fixes.joinToString { "#$it" },
                                Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Notes(st.release.body)
                        Button({ vm.downloadUpdate(st.release, st.asset) }, Modifier.padding(top = 8.dp)) { Text("Télécharger") }
                    }
                    is Updater.State.Downloading -> {
                        Text("Téléchargement de ${st.release.tag}…")
                        val f = if (st.total > 0) (st.done.toFloat() / st.total).coerceIn(0f, 1f) else 0f
                        LinearProgressIndicator({ f }, Modifier.fillMaxWidth().padding(top = 8.dp))
                        Text("${st.done / 1_048_576} / ${st.total / 1_048_576} Mo", style = MaterialTheme.typography.bodySmall)
                    }
                    is Updater.State.Ready -> {
                        Text("${st.release.name ?: st.release.tag} est téléchargée et vérifiée.", style = MaterialTheme.typography.titleMedium)
                        Notes(st.release.body)
                        if (!canInstall) {
                            Text(
                                "Android doit d'abord autoriser l'appli à installer des applis : touche le bouton, active « Autoriser cette source », puis reviens ici.",
                                Modifier.padding(top = 8.dp),
                            )
                            OutlinedButton({
                                runCatching { c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${c.packageName}".toUri())) }
                            }, Modifier.padding(top = 4.dp)) { Text("Autoriser l'installation") }
                        }
                        Button({ vm.installUpdate(st.file) }, Modifier.padding(top = 8.dp), enabled = canInstall) { Text("Installer") }
                        Text(
                            "Les transferts s'arrêtent le temps de l'installation et reprennent ensuite. Android peut demander une confirmation la première fois.",
                            Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Updater.State.Installing -> { Text("Installation en cours…"); LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)) }
                    is Updater.State.Failed -> Text(st.message, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        val busy = state is Updater.State.Checking || state is Updater.State.Downloading || state is Updater.State.Installing
        Button({ vm.checkUpdate() }, enabled = !busy) { Text("Chercher les mises à jour") }
        OutlinedButton(
            { runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/${BuildConfig.DEPOT}/releases".toUri())) } },
            Modifier.padding(top = 4.dp),
        ) { Text("Voir toutes les versions sur GitHub") }

        Line("Vérifier chaque jour", "Une seule requête publique par jour ; une fenêtre dans l'appli et une notification quand une nouvelle version sort", s.autoUpdateCheck) { v -> vm.update { it.copy(autoUpdateCheck = v) } }
        Line("Versions de test", "Proposer aussi les pré-versions (plus récentes, moins éprouvées)", s.preReleases) { v -> vm.update { it.copy(preReleases = v) } }
        Line("Télécharger seule en Wi-Fi", "La nouvelle version est prête à installer quand tu ouvres la notification ; jamais sur données mobiles", s.autoDownloadUpdate) { v -> vm.update { it.copy(autoDownloadUpdate = v) } }
    }
}

@Composable
private fun Notes(body: String?) {
    val text = body?.trim().orEmpty()
    if (text.isEmpty()) return
    Text("Nouveautés", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    // GitHub's notes are Markdown: shown as plain lines, without the formatting marks.
    Text(
        text.lines().joinToString("\n") { it.replace(Regex("^#+\\s*"), "").replace(Regex("^\\s*[*-]\\s+"), "• ").replace("**", "").replace("`", "") }.take(6000),
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun Line(title: String, summary: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, onChange)
    }
}

/**
 * The window that opens by itself anywhere in the app when a new version is out: « Télécharger
 * et installer » in one touch, without going through Réglages › Mises à jour (which stays as it
 * is). « Plus tard » closes it until the app is opened again; « Ignorer cette version » until the
 * next one. It follows the download and the installation, and says plainly when either fails.
 */
@Composable
fun UpdateDialog(vm: MainViewModel, blocked: Boolean) {
    if (!BuildConfig.MISE_A_JOUR) return
    val c = LocalContext.current
    val state by vm.updater.state.collectAsState()
    val closed by vm.updateWindowClosed.collectAsState()
    val fromWindow by vm.updateFromWindow.collectAsState()
    val hidden by vm.updateWindowHidden.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.checkUpdateOnOpen() }
    var tick by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val canInstall = remember(tick, state) { vm.updater.canInstall() }
    // The offered version, kept so that a failure can be retried from the window.
    var offer by remember { androidx.compose.runtime.mutableStateOf<Updater.State.Available?>(null) }
    androidx.compose.runtime.LaunchedEffect(state) { (state as? Updater.State.Available)?.let { offer = it } }
    val shown = fr.lillite.partage.update.UpdatePolicy.windowShown(state, closed, hidden, fromWindow, vm.updater::offered, offer?.release?.tag, canInstall)
    // Another window first (« Nouveautés » after an update): this one follows when it is closed.
    if (!shown || blocked) return
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (state is Updater.State.Downloading || state is Updater.State.Installing) vm.hideUpdateWindow() else vm.updateLater() },
        title = { Text("Nouvelle version disponible") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                when (val st = state) {
                    is Updater.State.Available -> {
                        Text(st.release.name ?: st.release.tag, style = MaterialTheme.typography.titleMedium)
                        if (st.release.prerelease) Text("Version de test", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                        Text("${st.asset.size / 1_048_576} Mo", style = MaterialTheme.typography.bodySmall)
                        if (st.fixes.isNotEmpty()) {
                            Text(
                                "Corrige ${if (st.fixes.size == 1) "le problème que tu as signalé" else "${st.fixes.size} problèmes que tu as signalés"}.",
                                Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Notes(st.release.body)
                        Text(
                            "Avant d'installer, l'appli vérifie que le fichier est bien celui publié et qu'il est signé par la même clé.",
                            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is Updater.State.Downloading -> {
                        Text("Téléchargement de ${st.release.name ?: st.release.tag}…")
                        val f = if (st.total > 0) (st.done.toFloat() / st.total).coerceIn(0f, 1f) else 0f
                        LinearProgressIndicator({ f }, Modifier.fillMaxWidth().padding(top = 8.dp))
                        Text("${st.done / 1_048_576} / ${st.total / 1_048_576} Mo", style = MaterialTheme.typography.bodySmall)
                        Text("Tu peux masquer cette fenêtre : le téléchargement continue, et elle revient si quelque chose bloque.", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    is Updater.State.Ready -> {
                        Text("${st.release.name ?: st.release.tag} est téléchargée et vérifiée.")
                        if (!canInstall) {
                            Text(
                                "Android doit d'abord autoriser l'appli à installer des applis : touche « Autoriser », active « Autoriser cette source », puis reviens ici.",
                                Modifier.padding(top = 8.dp),
                            )
                            OutlinedButton({
                                runCatching { c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${c.packageName}".toUri())) }
                            }, Modifier.padding(top = 4.dp)) { Text("Autoriser") }
                        }
                        Text(
                            "Les transferts s'arrêtent le temps de l'installation et reprennent ensuite. Android peut demander une confirmation la première fois.",
                            Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Updater.State.Installing -> { Text("Installation en cours…"); LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)) }
                    is Updater.State.Failed -> Text(st.message, color = MaterialTheme.colorScheme.error)
                    else -> Unit
                }
            }
        },
        confirmButton = {
            when (val st = state) {
                is Updater.State.Available -> Button({ vm.downloadAndInstallUpdate(st.release, st.asset) }) { Text("Télécharger et installer") }
                is Updater.State.Ready -> Button({ vm.installUpdate(st.file) }, enabled = canInstall) { Text("Installer") }
                is Updater.State.Failed -> offer?.let { o -> Button({ vm.downloadAndInstallUpdate(o.release, o.asset) }) { Text("Réessayer") } }
                else -> Unit
            }
        },
        dismissButton = {
            Row {
                val st = state
                if (st is Updater.State.Available) {
                    androidx.compose.material3.TextButton({ vm.ignoreUpdate(st.release.tag) }) { Text("Ignorer cette version") }
                }
                val busy = st is Updater.State.Downloading || st is Updater.State.Installing
                androidx.compose.material3.TextButton({ if (busy) vm.hideUpdateWindow() else vm.updateLater() }) {
                    Text(if (busy) "Masquer" else if (st is Updater.State.Failed) "Fermer" else "Plus tard")
                }
            }
        },
    )
}
