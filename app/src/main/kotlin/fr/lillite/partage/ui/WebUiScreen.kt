package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.webui.WebUiSecrets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Réglages › Interface web (LE-13): the server that lets a computer, Sonarr, Radarr or nzb360 control
 * the app. Its state (port, HTTPS, fingerprint, name on the network), its passwords and API keys
 * (sealed, LE-5, LE-8), HTTPS and its certificate (LE-3, LE-4), the qBittorrent API (LE-14), the
 * allowed and trusted networks (LE-6, LE-7) and the mDNS announce (LE-12).
 */
@Composable
fun WebUiScreen(vm: MainViewModel) {
    val e = vm.engines
    // the sealed file is opened by the Keystore: never on the main thread
    val store by produceState<WebUiSecrets?>(null) { value = withContext(Dispatchers.IO) { e.webUiSecrets } }
    store?.let { WebUiPage(vm, it) } ?: WSmall(stringResource(R.string.webui_chargement), "webui")
}

@Composable
private fun WebUiPage(vm: MainViewModel, store: WebUiSecrets) {
    val s by vm.settings.collectAsState()
    val e = vm.engines
    val secrets by store.state.collectAsState()
    val mdnsName by e.webUiMdns.name.collectAsState()
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("webui")) {
        WToggle(stringResource(R.string.webui_activer), stringResource(R.string.webui_activer_resume), s.webUi, "webui-marche") { v -> vm.update { it.copy(webUi = v) } }
        WebUiState(vm, mdnsName)
        WHeading(stringResource(R.string.webui_section_comptes))
        Passwords(vm, secrets) { message = it }
        WHeading(stringResource(R.string.webui_section_https))
        Https(vm) { message = it }
        WHeading(stringResource(R.string.webui_section_api))
        WToggle(stringResource(R.string.webui_api), stringResource(R.string.webui_api_resume), s.webUiQbtApi, "webui-api") { v -> vm.update { it.copy(webUiQbtApi = v) } }
        WSmall(stringResource(R.string.webui_api_aide))
        ApiKeys(vm, store, secrets) { scope.launch { withContext(Dispatchers.IO) { e.applyWebUi() } } }
        WHeading(stringResource(R.string.webui_section_reseaux))
        WebUiNetworks(vm)
        WToggle(stringResource(R.string.webui_mdns), stringResource(R.string.webui_mdns_resume), s.webUiMdns, "webui-mdns") { v -> vm.update { it.copy(webUiMdns = v) } }
        WSmall(stringResource(R.string.webui_protection))
        WebSharesSection(vm)
    }
    message?.takeIf { it.isNotBlank() }?.let { m ->
        AlertDialog(onDismissRequest = { message = null }, text = { Text(m) }, confirmButton = { TextButton({ message = null }) { Text(stringResource(R.string.webui_fermer)) } })
    }
}

@Composable
private fun WebUiState(vm: MainViewModel, mdnsName: String?) {
    val s by vm.settings.collectAsState()
    val e = vm.engines
    val problem = e.webUiProblem
    val line = when {
        !s.webUi -> stringResource(R.string.webui_etat_arret)
        problem == fr.lillite.partage.webui.WebUiProblem.SECRETS -> problemText(problem, s.webUiPort)
        !e.webUiPasswordSet -> stringResource(R.string.webui_etat_sans_mdp)
        problem != null -> stringResource(R.string.webui_etat_erreur, problemText(problem, s.webUiPort))
        e.webUiRunning -> stringResource(R.string.webui_etat_marche, s.webUiPort, if (s.webUiHttps) "HTTPS" else "HTTP")
        else -> stringResource(R.string.webui_etat_arret)
    }
    WSmall(line, "webui-etat")
    if (s.webUi && e.webUiRunning) {
        // the phone's interfaces are listed once per state, not at each frame
        val addresses by produceState(emptyList<String>(), s.webUiPort, s.webUiHttps, e.webUiFingerprint) {
            value = withContext(Dispatchers.IO) { e.webUiAddresses() }
        }
        WSmall(stringResource(R.string.webui_adresses, addresses.joinToString(", ").ifEmpty { stringResource(R.string.webui_aucun_reseau) }))
        mdnsName?.let { WSmall(stringResource(R.string.webui_mdns_nom, it)) }
        e.webUiFingerprint.takeIf { it.isNotEmpty() }?.let { fp ->
            SelectionContainer { WSmall(stringResource(R.string.webui_empreinte, fp), "webui-empreinte") }
            WSmall(stringResource(R.string.webui_empreinte_aide))
        }
        addresses.firstOrNull()?.let { QrCode(it, Modifier.fillMaxWidth().height(200.dp).padding(16.dp)) }
        PilotQr(addresses)
    }
}

@Composable
private fun Passwords(vm: MainViewModel, secrets: WebUiSecrets.State, say: (String) -> Unit) {
    val s by vm.settings.collectAsState()
    val scope = rememberCoroutineScope()
    // only the passwords' hashes are kept: the fields start empty, and an empty field keeps its password
    var pass by remember { mutableStateOf("") }
    var guest by remember { mutableStateOf("") }
    val passSet = vm.engines.webUiPasswordSet
    val guestSet = secrets.guestSet
    // hashing takes a moment: no second tap, and nothing typed meanwhile is erased
    var busy by remember { mutableStateOf(false) }
    var port by remember { mutableStateOf(s.webUiPort.toString()) }
    val saved = stringResource(R.string.webui_enregistre)
    val failed = stringResource(R.string.webui_err_mdp)
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            pass, { pass = it }, Modifier.weight(1f).testTag("webui-mdp"), label = { Text(stringResource(R.string.webui_mdp)) },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            supportingText = if (passSet) {
                { Text(stringResource(R.string.webui_mdp_garde)) }
            } else {
                null
            },
        )
        OutlinedTextField(
            port, { port = it.filter(Char::isDigit).take(5) }, Modifier.padding(start = 8.dp).weight(0.5f).testTag("webui-port"),
            label = { Text(stringResource(R.string.webui_port)) }, singleLine = true,
        )
    }
    OutlinedTextField(
        guest, { guest = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("webui-invite"),
        label = { Text(stringResource(R.string.webui_mdp_invite)) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
        supportingText = { Text(stringResource(if (guestSet) R.string.webui_mdp_invite_garde else R.string.webui_mdp_invite_aide)) },
    )
    if (passSet) WSmall(stringResource(R.string.webui_mdp_scelle))
    TextButton(
        {
            vm.update { it.copy(webUiPort = (port.toIntOrNull() ?: DEFAULT_PORT).coerceIn(MIN_PORT, MAX_PORT)) }
            val sent = pass to guest
            busy = true
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { vm.engines.setWebUiPasswords(sent.first, sent.second) } }
                busy = false
                if (r.isSuccess && pass == sent.first) pass = ""
                if (r.isSuccess && guest == sent.second) guest = ""
                say(if (r.isSuccess) saved else failed)
            }
        },
        Modifier.padding(horizontal = 8.dp).testTag("webui-enregistrer"),
        enabled = !busy && (pass.length >= MIN_PASSWORD || (pass.isEmpty() && passSet)) && (guest.isEmpty() || (guest.length >= MIN_PASSWORD && guest != pass)),
    ) { Text(stringResource(R.string.webui_enregistrer)) }
    // the screen's scope: the button leaves the screen as soon as the guest is gone
    if (guestSet && passSet) RemoveGuest(vm, scope, say)
}

/** Ends the guest account, after a confirmation. */
@Composable
private fun RemoveGuest(vm: MainViewModel, scope: kotlinx.coroutines.CoroutineScope, say: (String) -> Unit) {
    var asking by remember { mutableStateOf(false) }
    val removed = stringResource(R.string.webui_invite_retire)
    val failed = stringResource(R.string.webui_err_mdp)
    TextButton({ asking = true }, Modifier.padding(horizontal = 8.dp).testTag("webui-retirer-invite")) { Text(stringResource(R.string.webui_retirer_invite)) }
    if (!asking) return
    AlertDialog(
        onDismissRequest = { asking = false },
        text = { Text(stringResource(R.string.webui_retirer_invite_question)) },
        confirmButton = {
            TextButton({
                asking = false
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { vm.engines.setWebUiPasswords("", "", removeGuest = true) } }
                    say(if (r.isSuccess) removed else failed)
                }
            }) { Text(stringResource(R.string.webui_retirer_invite)) }
        },
        dismissButton = { TextButton({ asking = false }) { Text(stringResource(R.string.webui_annuler_invite)) } },
    )
}

@Composable
private fun Https(vm: MainViewModel, say: (String) -> Unit) {
    val s by vm.settings.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf<ByteArray?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { u -> scope.launch { picked = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(u)?.use { it.readBytes() } }.getOrNull() } } }
    }
    val imported = stringResource(R.string.webui_cert_import_ok)
    val notUsable = stringResource(R.string.webui_err_p12)
    WToggle(stringResource(R.string.webui_https), stringResource(R.string.webui_https_resume), s.webUiHttps, "webui-https") { v -> vm.update { it.copy(webUiHttps = v) } }
    if (!s.webUiHttps) return
    WToggle(stringResource(R.string.webui_https_redirection), stringResource(R.string.webui_https_redirection_resume), s.webUiHttpsRedirect, "webui-redirection") { v ->
        vm.update { it.copy(webUiHttpsRedirect = v) }
    }
    val cert = vm.engines.webUiCert
    WSmall(stringResource(if (cert.imported) R.string.webui_cert_importe else R.string.webui_cert_appli))
    Row(Modifier.padding(horizontal = 8.dp)) {
        TextButton({ scope.launch { vm.saving { vm.engines.renewWebUiCert() } } }, Modifier.testTag("webui-renouveler")) { Text(stringResource(R.string.webui_cert_renouveler)) }
        TextButton({ pick.launch(arrayOf("application/x-pkcs12", "application/octet-stream", "*/*")) }) { Text(stringResource(R.string.webui_cert_importer)) }
    }
    if (cert.imported) {
        TextButton({ scope.launch { vm.saving { vm.engines.forgetWebUiCertImport() } } }, Modifier.padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.webui_cert_oublier))
        }
    }
    picked?.let { bytes ->
        var password by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { picked = null },
            title = { Text(stringResource(R.string.webui_cert_importer)) },
            text = {
                OutlinedTextField(password, { password = it }, label = { Text(stringResource(R.string.webui_cert_mdp)) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            },
            confirmButton = {
                TextButton({
                    picked = null
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { vm.engines.importWebUiCert(bytes, password) } }
                        say(if (r.isSuccess) imported else notUsable)
                    }
                }) { Text(stringResource(R.string.webui_enregistrer)) }
            },
            dismissButton = { TextButton({ picked = null }) { Text(stringResource(R.string.webui_annuler)) } },
        )
    }
}

@Composable
private fun ApiKeys(vm: MainViewModel, secrets: fr.lillite.partage.webui.WebUiSecrets, state: WebUiSecrets.State, changed: () -> Unit) {
    val scope = rememberCoroutineScope()
    var label by rememberSaveable { mutableStateOf("") }
    var shown by remember { mutableStateOf<String?>(null) }
    Text(stringResource(R.string.webui_cles), Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall)
    WSmall(stringResource(R.string.webui_cles_aide))
    if (state.keys.isEmpty()) WSmall(stringResource(R.string.webui_aucune_cle))
    state.keys.forEach { k ->
        val rights = stringResource(if (k.full) R.string.webui_cle_droits_complets else R.string.webui_cle_droits_lecture) +
            if (k.fromApi) " · " + stringResource(R.string.webui_cle_par_api) else ""
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(k.label.ifEmpty { k.secret.take(KEY_SHOWN) + "…" }, style = MaterialTheme.typography.bodyMedium)
                Text(rights + " · " + k.secret.take(KEY_SHOWN) + "…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton({
                scope.launch {
                    vm.saving { secrets.removeKey(k.secret) }
                    changed()
                }
            }) { Text(stringResource(R.string.webui_cle_supprimer, k.label.ifEmpty { k.secret.take(KEY_SHOWN) })) }
        }
    }
    OutlinedTextField(label, { label = it.take(MAX_LABEL) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("webui-cle-nom"), label = { Text(stringResource(R.string.webui_cle_nom)) }, singleLine = true)
    Row(Modifier.padding(horizontal = 8.dp)) {
        listOf(true to R.string.webui_cle_complete, false to R.string.webui_cle_lecture).forEach { (full, text) ->
            OutlinedButton(
                {
                    scope.launch {
                        val key = vm.saving { secrets.newKey(full, label.trim()) } ?: return@launch
                        shown = key
                        label = ""
                        changed()
                    }
                },
                Modifier.padding(4.dp).testTag(if (full) "webui-cle-complete" else "webui-cle-lecture"),
            ) { Text(stringResource(text)) }
        }
    }
    shown?.let { key -> ShownKey(key) { shown = null } }
}

@Composable
private fun ShownKey(key: String, close: () -> Unit) {
    val ctx = LocalContext.current
    val clipLabel = stringResource(R.string.webui_cle_presse_papiers)
    var copied by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.webui_cle_montree)) },
        text = {
            Column {
                SelectionContainer { Text(key, Modifier.testTag("webui-cle-montree"), style = MaterialTheme.typography.bodyMedium) }
                QrCode(key, Modifier.fillMaxWidth().height(200.dp).padding(top = 12.dp))
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.webui_fermer)) } },
        dismissButton = {
            TextButton({
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(
                    ClipData.newPlainText(clipLabel, key).apply {
                        // Android 13+: kept out of the clipboard preview
                        description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                    },
                )
                copied = true
            }) { Text(stringResource(if (copied) R.string.webui_copie else R.string.webui_copier)) }
        },
    )
}

private const val DEFAULT_PORT = 8080
private const val MIN_PORT = 1024
private const val MAX_PORT = 65535
private const val MIN_PASSWORD = 8
private const val KEY_SHOWN = 8
private const val MAX_LABEL = 40
