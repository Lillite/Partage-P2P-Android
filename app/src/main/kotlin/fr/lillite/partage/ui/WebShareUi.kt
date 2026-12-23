package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.web.WebShare
import fr.lillite.partage.bittorrent.web.WebShares
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/** LE-36: how long a link lasts, as the dialog offers it. */
private val DURATIONS = listOf(3_600_000L to R.string.partage_duree_1h, 24 * 3_600_000L to R.string.partage_duree_24h, 7 * 24 * 3_600_000L to R.string.partage_duree_7j)

/** The address a link is reached at, from the first address the web interface answers on. */
private fun linkUrl(addresses: List<String>, share: WebShare): String? = addresses.firstOrNull()?.let { it + WebShares.PREFIX + share.token }

private fun copy(ctx: Context, text: String) {
    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Partage P2P", text))
}

private fun shareText(ctx: Context, text: String, title: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/**
 * LE-36: a temporary link to a finished file, made from the file's menu: how long, how many
 * downloads, and whether it leaves the allowed networks; then the link, its QR code, copy and share.
 */
@Composable
fun WebShareDialog(vm: MainViewModel, file: File, torrentId: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val e = vm.engines
    val scope = rememberCoroutineScope()
    var duration by remember { mutableStateOf(DURATIONS[1].first) }
    var max by remember { mutableStateOf("0") }
    var anyNetwork by remember { mutableStateOf(false) }
    var made by remember { mutableStateOf<Pair<WebShare, String?>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val maxValue = max.trim().toIntOrNull()?.takeIf { it in 0..WebShares.MAX_DOWNLOADS }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("partage-lien"),
        title = { Text(stringResource(R.string.partage_titre, file.name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val done = made
                when {
                    !e.webUiRunning -> Text(stringResource(R.string.partage_interface_arretee), Modifier.testTag("partage-arret"))

                    done == null -> {
                        Text(stringResource(R.string.partage_aide), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.partage_duree), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
                        Column(Modifier.selectableGroup()) {
                            DURATIONS.forEach { (ms, label) ->
                                Row(
                                    Modifier.fillMaxWidth().selectable(duration == ms, role = Role.RadioButton) { duration = ms }.padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(duration == ms, null)
                                    Text(stringResource(label), Modifier.padding(start = 8.dp))
                                }
                            }
                        }
                        OutlinedTextField(
                            max, { max = it.filter(Char::isDigit).take(4) }, Modifier.fillMaxWidth().padding(top = 4.dp).testTag("partage-max"),
                            label = { Text(stringResource(R.string.partage_max)) }, singleLine = true, isError = maxValue == null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                        Row(
                            Modifier.fillMaxWidth().toggleable(anyNetwork, role = Role.Switch) { anyNetwork = it }.padding(vertical = 8.dp).testTag("partage-tout-reseau"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(R.string.partage_tout_reseau), Modifier.weight(1f))
                            Switch(anyNetwork, null)
                        }
                        if (anyNetwork) Text(stringResource(R.string.partage_tout_reseau_aide), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }

                    else -> {
                        val url = done.second
                        if (url == null) {
                            Text(stringResource(R.string.partage_sans_reseau), Modifier.testTag("partage-sans-reseau"))
                        } else {
                            SelectionContainer { Text(url, Modifier.testTag("partage-adresse"), style = MaterialTheme.typography.bodyMedium) }
                            QrCode(url, Modifier.fillMaxWidth().height(220.dp).padding(8.dp))
                            if (done.first.anyNetwork) Text(stringResource(R.string.partage_dehors_aide), style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton({ copy(ctx, url) }, Modifier.testTag("partage-copier")) { Text(stringResource(R.string.partage_copier)) }
                                val title = stringResource(R.string.partage_envoyer)
                                TextButton({ shareText(ctx, url, title) }) { Text(title) }
                            }
                        }
                        Text(stringResource(R.string.partage_expire, DateFormat.getDateTimeInstance().format(Date(done.first.expiresAt))), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            if (e.webUiRunning && made == null) {
                TextButton(
                    {
                        val m = maxValue ?: return@TextButton
                        scope.launch {
                            // the store is sealed by the Keystore: never on the main thread
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    val sh = e.webShares.create(file, file.name, duration, m, anyNetwork, torrentId)
                                    sh to linkUrl(e.webUiAddresses(), sh)
                                }
                            }.onSuccess { made = it }.onFailure { error = it.message }
                        }
                    },
                    Modifier.testTag("partage-creer"), enabled = maxValue != null,
                ) { Text(stringResource(R.string.partage_creer)) }
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.webui_fermer)) } },
    )
}

/** LE-36: the links still valid, on Réglages › Interface web: who downloaded, and revoke. */
@Composable
internal fun WebSharesSection(vm: MainViewModel) {
    val e = vm.engines
    val store by produceState<WebShares?>(null) { value = withContext(Dispatchers.IO) { e.webShares } }
    val shares = store ?: return
    val list by shares.list.collectAsState()
    val scope = rememberCoroutineScope()
    val now = System.currentTimeMillis()
    val live = list.filter { now < it.expiresAt }
    WHeading(stringResource(R.string.partage_section))
    WSmall(stringResource(R.string.partage_section_aide), "partage-liste")
    if (live.isEmpty()) WSmall(stringResource(R.string.partage_aucun))
    val format = remember { DateFormat.getDateTimeInstance() }
    live.forEach { sh ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("partage-" + sh.token), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(sh.name, style = MaterialTheme.typography.bodyMedium)
                val used = if (sh.maxDownloads == 0) {
                    pluralStringResource(R.plurals.partage_telechargements, sh.used, sh.used)
                } else {
                    stringResource(R.string.partage_telechargements_sur, sh.used, sh.maxDownloads)
                }
                Text(stringResource(R.string.partage_ligne, format.format(Date(sh.expiresAt)), used), style = MaterialTheme.typography.bodySmall)
                if (sh.anyNetwork) Text(stringResource(R.string.partage_tous_reseaux), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                sh.downloads.lastOrNull()?.let { d ->
                    Text(stringResource(R.string.partage_dernier, format.format(Date(d.at)), d.address), style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton({ scope.launch { withContext(Dispatchers.IO) { shares.revoke(sh.token) } } }, Modifier.testTag("partage-revoquer")) {
                Text(stringResource(R.string.partage_revoquer))
            }
        }
    }
}
