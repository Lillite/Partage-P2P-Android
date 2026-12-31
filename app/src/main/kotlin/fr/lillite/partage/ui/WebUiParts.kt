package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.WEB_UI_LOCAL_NETWORKS
import fr.lillite.partage.bittorrent.web.Cidr
import fr.lillite.partage.webui.WebUiProblem

/*
 * Parts of Réglages › Interface web (LE-6, LE-13): the networks and names it answers, why it is
 * closed in the phone's language, and the rows the page is made of.
 */

@Composable
internal fun WebUiNetworks(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    var allowed by remember(s.webUiAllowed) { mutableStateOf(s.webUiAllowed) }
    var trusted by remember(s.webUiTrusted) { mutableStateOf(s.webUiTrusted) }
    var hosts by remember(s.webUiHosts) { mutableStateOf(s.webUiHosts) }
    OutlinedTextField(
        allowed, { allowed = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("webui-reseaux"),
        label = { Text(stringResource(R.string.webui_reseaux)) }, minLines = 3,
        supportingText = { Text(invalidLines(allowed)?.let { stringResource(R.string.webui_lignes_invalides, it) } ?: stringResource(R.string.webui_reseaux_aide)) },
    )
    OutlinedTextField(
        trusted, { trusted = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("webui-confiance"),
        label = { Text(stringResource(R.string.webui_confiance)) }, minLines = 1,
        supportingText = { Text(invalidLines(trusted)?.let { stringResource(R.string.webui_lignes_invalides, it) } ?: stringResource(R.string.webui_confiance_aide)) },
    )
    OutlinedTextField(
        hosts, { hosts = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("webui-noms"),
        label = { Text(stringResource(R.string.webui_noms)) }, minLines = 2,
        supportingText = { Text(stringResource(R.string.webui_noms_aide)) },
    )
    Row(Modifier.padding(horizontal = 8.dp)) {
        TextButton(
            { vm.update { it.copy(webUiAllowed = allowed.trim().ifEmpty { WEB_UI_LOCAL_NETWORKS }, webUiTrusted = trusted.trim(), webUiHosts = hosts.trim()) } },
            Modifier.testTag("webui-reseaux-enregistrer"),
            enabled = allowed != s.webUiAllowed || trusted != s.webUiTrusted || hosts != s.webUiHosts,
        ) { Text(stringResource(R.string.webui_enregistrer)) }
        TextButton({
            allowed = WEB_UI_LOCAL_NETWORKS
            vm.update { it.copy(webUiAllowed = WEB_UI_LOCAL_NETWORKS) }
        }) { Text(stringResource(R.string.webui_reseaux_defaut)) }
    }
}

/** The lines that are not a network, null when all are (LE-6: they are ignored, the user is told). */
internal fun invalidLines(text: String): String? =
    text.split('\n', ',', ';').map { it.trim() }.filter { it.isNotEmpty() && Cidr.parse(it) == null }.joinToString(", ").ifEmpty { null }

@Composable
internal fun WToggle(title: String, summary: String, value: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = onChange).padding(horizontal = 16.dp, vertical = 10.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, null)
    }
}

@Composable
internal fun WHeading(text: String) {
    HorizontalDivider()
    Text(text, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun WSmall(text: String, tag: String? = null) {
    Text(
        text, Modifier.padding(horizontal = 16.dp, vertical = 4.dp).let { if (tag != null) it.testTag(tag) else it },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun problemText(p: WebUiProblem, port: Int): String = when (p) {
    WebUiProblem.TOTP_KEY -> stringResource(R.string.webui_err_totp)
    WebUiProblem.SECRETS -> stringResource(R.string.panne_webui_coffre)
    WebUiProblem.CERT -> stringResource(R.string.webui_err_cert)
    WebUiProblem.PORT_TAKEN -> stringResource(R.string.webui_err_port, port.toString())
    WebUiProblem.OTHER -> stringResource(R.string.webui_err_autre)
}
