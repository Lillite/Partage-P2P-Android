package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.security.LeakCheck
import fr.lillite.partage.core.security.LockMode
import fr.lillite.partage.core.security.Totp
import fr.lillite.partage.security.askUnlock
import fr.lillite.partage.security.findActivity
import fr.lillite.partage.security.lockUnavailable
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Réglages › Outils › Protection (lot P, CF-78 à CF-84): lock, protected screen, encrypted
 * private data, wipe of the traces, leak test, VPN kill switch, web interface security.
 */
@Composable
fun ProtectionScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val ctx = LocalContext.current
    val activity = remember(ctx) { ctx.findActivity() }
    val scope = rememberCoroutineScope()
    var wipe by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // ---- CF-78 ----
        Title("Verrou de l'appli")
        val why = remember { lockUnavailable(ctx) }
        LockMode.entries.forEach { m ->
            Row(
                Modifier.fillMaxWidth().selectable(LockMode.of(s.appLock) == m) {
                    if (LockMode.of(s.appLock) == m) return@selectable
                    // Loosening or changing the lock asks who is there first, tightening it does not need to.
                    val change = { vm.update { it.copy(appLock = m.name) } }
                    if (LockMode.of(s.appLock) != LockMode.OFF && activity != null && why == null) askUnlock(activity) { ok -> if (ok) change() } else change()
                }.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(LockMode.of(s.appLock) == m, null)
                Text(m.label, Modifier.padding(start = 8.dp))
            }
        }
        Small(why ?: "Empreinte, visage, ou le code du téléphone. Les transferts continuent pendant que l'appli est verrouillée.")
        if (LockMode.of(s.appLock) != LockMode.OFF) {
            Text("Redemander après : " + delayLabel(s.appLockDelayS), Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall)
            Row(Modifier.padding(horizontal = 8.dp)) {
                listOf(0, 30, 60, 300, 900, 3600).forEach { d ->
                    TextButton({ vm.update { it.copy(appLockDelayS = d) } }, enabled = s.appLockDelayS != d) { Text(delayLabel(d)) }
                }
            }
        }

        // ---- CF-79 ----
        Title("Écran protégé")
        listOf(
            0 to "Non",
            1 to "Aperçu masqué dans les applis récentes",
            2 to "Aperçu masqué et captures d'écran bloquées",
        ).forEach { (v, label) ->
            Row(
                Modifier.fillMaxWidth().selectable(s.secureScreen == v) { vm.update { it.copy(secureScreen = v) } }.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(s.secureScreen == v, null)
                Text(label, Modifier.padding(start = 8.dp))
            }
        }
        if (android.os.Build.VERSION.SDK_INT < 33) Small("Sur cette version d'Android, masquer l'aperçu bloque aussi les captures d'écran.")

        // ---- CF-80 ----
        Title("Données privées")
        ProtToggle(
            "Chiffrer les données privées",
            "Conversations, amis, historiques, recherches, souhaits : chiffrés avec une clé gardée dans le coffre d'Android, illisibles hors de l'appli. " +
                "Un changement s'applique à chaque fichier à sa prochaine écriture.",
            s.encryptPrivate,
        ) { v -> vm.update { it.copy(encryptPrivate = v) } }

        // ---- CF-81 ----
        Title("Effacer les traces")
        Small("Historique et flux des recherches, conversations, journal et rapports de plantage, téléchargements terminés et historique BitTorrent, connexions à l'interface web. Recherches enregistrées, souhaits, amis et réglages sont gardés.")
        OutlinedButton({ wipe = true }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { Text("Effacer les traces…") }

        // ---- CF-82 ----
        Title("Test de fuite")
        LeakTestPart(vm)

        // ---- CF-83 ----
        Title("Coupure générale")
        ProtToggle(
            "Tout arrêter si le VPN tombe",
            "BitTorrent, eMule et la recherche sur les sites s'arrêtent ensemble dès que le VPN se coupe, avec une alerte, et reprennent quand il revient. " +
                "Activée sans VPN, tout reste arrêté jusqu'à ce qu'un VPN soit actif.",
            s.vpnKillSwitch,
        ) { v -> vm.update { it.copy(vpnKillSwitch = v) } }

        // ---- CF-84 ----
        Title("Interface web")
        WebUiSecurity(vm, scope)
        Row(Modifier.padding(16.dp)) {}
    }
    if (wipe) WipeDialog(vm) { wipe = false }
}

@Composable
private fun LeakTestPart(vm: MainViewModel) {
    val report by vm.leakReport.collectAsState()
    val running by vm.leakRunning.collectAsState()
    Small(
        "Compare l'adresse que les autres voient vraiment (nœuds DHT, trackers, serveur eMule, Kad) avec celle de ta connexion sans VPN, " +
            "et montre les serveurs DNS utilisés. Pour connaître l'adresse sans VPN, l'appli interroge une fois api.ipify.org, seulement quand tu appuies.",
    )
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Button({ vm.runLeakTest() }, enabled = !running) { Text("Lancer le test") }
        if (running) CircularProgressIndicator(Modifier.padding(start = 12.dp).size(20.dp))
    }
    report?.let { r ->
        val (title, color) = when (r.verdict.level) {
            LeakCheck.Level.OK -> "Aucune fuite" to MaterialTheme.colorScheme.primary
            LeakCheck.Level.LEAK -> "Fuite détectée" to MaterialTheme.colorScheme.error
            LeakCheck.Level.UNKNOWN -> (if (r.vpnUp) "Résultat incomplet" else "Pas de VPN") to MaterialTheme.colorScheme.onSurfaceVariant
        }
        Text(title, Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.titleMedium, color = color)
        SelectionContainer {
            Column(Modifier.padding(horizontal = 16.dp)) {
                r.verdict.lines.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(r.at)), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun WebUiSecurity(vm: MainViewModel, scope: kotlinx.coroutines.CoroutineScope) {
    val s by vm.settings.collectAsState()
    var shown by remember { mutableStateOf<String?>(null) }
    var hasSecret by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { hasSecret = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.webUiTotpSecret() != null } }
    ProtToggle(
        "Code à usage unique",
        "En plus du mot de passe, un code à 6 chiffres donné par une appli d'authentification sur un autre appareil (valable 30 secondes, jamais deux fois).",
        s.webUiTotp,
    ) { v ->
        if (v && !hasSecret) scope.launch { shown = vm.newWebUiTotpSecret(); hasSecret = true; vm.update { it.copy(webUiTotp = true) } }
        else vm.update { it.copy(webUiTotp = v) }
    }
    if (s.webUiTotp) {
        TextButton({ scope.launch { shown = vm.newWebUiTotpSecret(); hasSecret = true } }, Modifier.padding(horizontal = 8.dp)) { Text("Nouvelle clé (l'ancienne ne marchera plus)") }
    }
    ProtToggle("Alerte sur le téléphone", "Une notification à chaque connexion réussie, et après 3 échecs de suite.", s.webUiLoginAlert) { v -> vm.update { it.copy(webUiLoginAlert = v) } }
    LoginLogPart(vm)
    shown?.let { secret -> TotpSetupDialog(secret) { shown = null } }
}

@Composable
private fun TotpSetupDialog(secret: String, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Ajouter la clé à ton appli d'authentification") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "1. Sur un autre appareil, ouvre une appli d'authentification : Aegis, 2FAS, Google Authenticator, Microsoft Authenticator ou celle de ton gestionnaire de mots de passe.\n" +
                        "2. Choisis « Ajouter » puis « Scanner un QR code », et vise ce code.\n" +
                        "3. Sans appareil photo : choisis « Saisir une clé » et tape la clé ci-dessous (type « basé sur le temps »).\n" +
                        "4. Sur la page de connexion de l'interface web, tape le code à 6 chiffres que l'appli affiche.",
                    style = MaterialTheme.typography.bodySmall,
                )
                QrCode(Totp.uri(secret, "interface web"), Modifier.padding(vertical = 12.dp).size(200.dp).align(Alignment.CenterHorizontally))
                SelectionContainer { Text(secret.chunked(4).joinToString(" "), style = MaterialTheme.typography.titleMedium) }
                Text("Cette clé n'est montrée qu'une fois. Elle reste chiffrée dans le coffre d'Android.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClose) { Text("C'est fait") } },
    )
}

@Composable
private fun LoginLogPart(vm: MainViewModel) {
    val count by vm.webLoginCount.collectAsState()
    val list = remember(count) { vm.webLogins.all() }
    Text("Journal des connexions (${list.size})", Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall)
    if (list.isEmpty()) Small("Aucune tentative de connexion pour l'instant.")
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM) }
    list.take(50).forEach { e ->
        Text(
            fmt.format(Date(e.at)) + "  " + e.address + "  " + e.outcome.label + if (e.guest) " (invité)" else "",
            Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall,
            color = if (e.outcome == fr.lillite.partage.core.security.LoginEvent.Outcome.OK) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
        )
    }
    if (list.isNotEmpty()) TextButton({ vm.clearWebLogins() }, Modifier.padding(horizontal = 8.dp)) { Text("Vider le journal") }
}

@Composable
private fun WipeDialog(vm: MainViewModel, onClose: () -> Unit) {
    var files by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Effacer les traces ?") },
        text = {
            Column {
                Text("Historique et flux des recherches, conversations, journal, rapports de plantage, téléchargements terminés, historique BitTorrent et connexions à l'interface web seront effacés pour de bon.")
                Row(Modifier.fillMaxWidth().clickable { files = !files }.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(files, { files = it })
                    Text("Mettre aussi les fichiers terminés à la corbeille (récupérables tant que la corbeille les garde ; les torrents terminés quittent la liste)")
                }
            }
        },
        confirmButton = { TextButton({ vm.wipeTraces(files); onClose() }) { Text("Effacer", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClose) { Text("Annuler") } },
    )
}

private fun delayLabel(s: Int) = when {
    s == 0 -> "aussitôt"
    s < 60 -> "$s s"
    s < 3600 -> "${s / 60} min"
    else -> "${s / 3600} h"
}

@Composable
private fun Title(text: String) {
    HorizontalDivider(Modifier.padding(top = 8.dp))
    Text(text, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Small(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ProtToggle(title: String, summary: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, onChange)
    }
}
