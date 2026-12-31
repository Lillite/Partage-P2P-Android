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
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.BuildConfig
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText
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
        Text(appText(R.string.ui_updatescreen_version_installee, version), style = MaterialTheme.typography.titleMedium)
        if (!BuildConfig.MISE_A_JOUR) {
            Text(
                appText(R.string.ui_updatescreen_cette_version_appli),
                Modifier.padding(top = 8.dp),
            )
            return@Column
        }
        Text(
            appText(R.string.ui_updatescreen_appli_lit_liste),
            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Card(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            Column(Modifier.padding(16.dp)) {
                when (val st = state) {
                    Updater.State.Idle -> Text(appText(R.string.ui_updatescreen_encore_verifie_pendant))
                    Updater.State.Checking -> { Text(appText(R.string.ui_updatescreen_recherche_nouvelle_version)); LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)) }
                    is Updater.State.UpToDate -> Text(appText(R.string.ui_updatescreen_appli_jour, st.current))
                    is Updater.State.Available -> {
                        Text(appText(R.string.ui_updatescreen_nouvelle_version, st.release.name ?: st.release.tag), style = MaterialTheme.typography.titleMedium)
                        if (st.release.prerelease) Text(appText(R.string.ui_updatescreen_version_test), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                        Text(appText(R.string.ui_updatescreen_fichier, st.asset.name, st.asset.size / 1_048_576), style = MaterialTheme.typography.bodySmall)
                        if (st.fixes.isNotEmpty()) {
                            Text(
                                (if (st.fixes.size == 1) appText(R.string.ui_updatescreen_corrige_un) else appText(R.string.ui_updatescreen_corrige_plusieurs, st.fixes.size)) +
                                    st.fixes.joinToString { "#$it" },
                                Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Notes(st.release.body)
                        Button({ vm.downloadUpdate(st.release, st.asset) }, Modifier.padding(top = 8.dp)) { Text(appText(R.string.ui_searchextras_telecharger)) }
                    }
                    is Updater.State.Downloading -> {
                        Text(appText(R.string.ui_updatescreen_telechargement, st.release.tag))
                        val f = if (st.total > 0) (st.done.toFloat() / st.total).coerceIn(0f, 1f) else 0f
                        LinearProgressIndicator({ f }, Modifier.fillMaxWidth().padding(top = 8.dp))
                        Text(appText(R.string.ui_updatescreen_mo_sur, st.done / 1_048_576, st.total / 1_048_576), style = MaterialTheme.typography.bodySmall)
                    }
                    is Updater.State.Ready -> {
                        ReadyTitle(st)
                        Notes(st.release.body)
                        if (!canInstall) {
                            Text(
                                appText(R.string.ui_updatescreen_android_doit_abord),
                                Modifier.padding(top = 8.dp),
                            )
                            OutlinedButton({
                                runCatching { c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${c.packageName}".toUri())) }
                            }, Modifier.padding(top = 4.dp)) { Text(appText(R.string.ui_updatescreen_autoriser_installation)) }
                        }
                        InstallReady(st, canInstall, Modifier.padding(top = 8.dp)) { vm.installUpdate(st.file) }
                        Text(
                            appText(R.string.ui_updatescreen_transferts_arretent_temps),
                            Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Updater.State.Installing -> { Text(appText(R.string.ui_updatescreen_installation_cours)); LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)) }
                    is Updater.State.Failed -> Text(st.message, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        val busy = state is Updater.State.Checking || state is Updater.State.Downloading || state is Updater.State.Installing
        Button({ vm.checkUpdate() }, enabled = !busy) { Text(appText(R.string.ui_updatescreen_chercher_mises_jour)) }
        OutlinedButton(
            { runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/${BuildConfig.DEPOT}/releases".toUri())) } },
            Modifier.padding(top = 4.dp),
        ) { Text(appText(R.string.ui_updatescreen_voir_toutes_versions)) }

        Line(appText(R.string.ui_updatescreen_verifier_chaque_jour), appText(R.string.ui_updatescreen_seule_requete_publique), s.autoUpdateCheck) { v -> vm.update { it.copy(autoUpdateCheck = v) } }
        Line(appText(R.string.ui_updatescreen_versions_test), appText(R.string.ui_updatescreen_proposer_aussi_pre), s.preReleases || s.testVersionsUntilStable) { v -> vm.update { it.copy(preReleases = v, testVersionsUntilStable = false) } }
        Line(appText(R.string.ui_updatescreen_telecharger_seule), appText(R.string.ui_updatescreen_nouvelle_version_prete), s.autoDownloadUpdate) { v -> vm.update { it.copy(autoDownloadUpdate = v) } }
    }
}

/** The file's SHA-256 is not published: what that means, before « Installer quand même ». */
@Composable
internal fun UncheckedWarning() {
    Text(
        appText(R.string.maj_sans_empreinte),
        Modifier.padding(top = 8.dp).testTag("maj-non-verifiee"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
    )
}

/** « Téléchargée et vérifiée » only when the SHA-256 was published and is the same; the warning otherwise. */
@Composable
internal fun ReadyTitle(ready: Updater.State.Ready) {
    val title = if (ready.checked) R.string.ui_updatescreen_telechargee_verifiee else R.string.maj_telechargee
    Column {
        Text(appText(title, ready.release.name ?: ready.release.tag), style = MaterialTheme.typography.titleMedium)
        if (!ready.checked) UncheckedWarning()
    }
}

@Composable
internal fun InstallReady(ready: Updater.State.Ready, enabled: Boolean, modifier: Modifier = Modifier, install: () -> Unit) {
    Button(install, modifier, enabled = enabled) {
        Text(appText(if (ready.checked) R.string.ui_updatescreen_installer else R.string.maj_installer_quand_meme))
    }
}

@Composable
private fun Notes(body: String?) {
    val text = body?.trim().orEmpty()
    if (text.isEmpty()) return
    Text(appText(R.string.ui_updatescreen_nouveautes), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    // GitHub's notes are Markdown: shown as plain lines, without the formatting marks.
    Text(
        text.lines().joinToString("\n") { it.replace(Regex("^#+\\s*"), "").replace(Regex("^\\s*[*-]\\s+"), "• ").replace("**", "").replace("`", "") }.take(6000),
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun Line(title: String, summary: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = onChange).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, null)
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
        title = { Text(appText(R.string.ui_updatescreen_nouvelle_version_disponible)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                when (val st = state) {
                    is Updater.State.Available -> {
                        Text(st.release.name ?: st.release.tag, style = MaterialTheme.typography.titleMedium)
                        if (st.release.prerelease) Text(appText(R.string.ui_updatescreen_version_test), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                        Text(appText(R.string.ui_updatescreen_mo, st.asset.size / 1_048_576), style = MaterialTheme.typography.bodySmall)
                        if (st.fixes.isNotEmpty()) {
                            Text(
                                if (st.fixes.size == 1) appText(R.string.ui_updatescreen_corrige_un2) else appText(R.string.ui_updatescreen_corrige_plusieurs2, st.fixes.size),
                                Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Notes(st.release.body)
                        Text(
                            appText(R.string.ui_updatescreen_avant_installer_appli),
                            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is Updater.State.Downloading -> {
                        Text(appText(R.string.ui_updatescreen_telechargement, st.release.name ?: st.release.tag))
                        val f = if (st.total > 0) (st.done.toFloat() / st.total).coerceIn(0f, 1f) else 0f
                        LinearProgressIndicator({ f }, Modifier.fillMaxWidth().padding(top = 8.dp))
                        Text(appText(R.string.ui_updatescreen_mo_sur, st.done / 1_048_576, st.total / 1_048_576), style = MaterialTheme.typography.bodySmall)
                        Text(appText(R.string.ui_updatescreen_peux_masquer_cette), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    is Updater.State.Ready -> {
                        ReadyTitle(st)
                        if (!canInstall) {
                            Text(
                                appText(R.string.ui_updatescreen_android_doit_abord2),
                                Modifier.padding(top = 8.dp),
                            )
                            OutlinedButton({
                                runCatching { c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${c.packageName}".toUri())) }
                            }, Modifier.padding(top = 4.dp)) { Text(appText(R.string.ui_onboarding_autoriser)) }
                        }
                        Text(
                            appText(R.string.ui_updatescreen_transferts_arretent_temps),
                            Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Updater.State.Installing -> { Text(appText(R.string.ui_updatescreen_installation_cours)); LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)) }
                    is Updater.State.Failed -> Text(st.message, color = MaterialTheme.colorScheme.error)
                    else -> Unit
                }
            }
        },
        confirmButton = {
            when (val st = state) {
                is Updater.State.Available -> Button({ vm.downloadAndInstallUpdate(st.release, st.asset) }) { Text(appText(R.string.ui_updatescreen_telecharger_installer)) }
                is Updater.State.Ready -> InstallReady(st, canInstall) { vm.installUpdate(st.file) }
                is Updater.State.Failed -> offer?.let { o -> Button({ vm.downloadAndInstallUpdate(o.release, o.asset) }) { Text(appText(R.string.ui_updatescreen_reessayer)) } }
                else -> Unit
            }
        },
        dismissButton = {
            Row {
                val st = state
                if (st is Updater.State.Available) {
                    androidx.compose.material3.TextButton({ vm.ignoreUpdate(st.release.tag) }) { Text(appText(R.string.ui_updatescreen_ignorer_cette_version)) }
                }
                val busy = st is Updater.State.Downloading || st is Updater.State.Installing
                androidx.compose.material3.TextButton({ if (busy) vm.hideUpdateWindow() else vm.updateLater() }) {
                    Text(if (busy) appText(R.string.ui_updatescreen_masquer) else if (st is Updater.State.Failed) appText(R.string.ui_searchextras_fermer) else appText(R.string.ui_updatescreen_plus_tard))
                }
            }
        },
    )
}
