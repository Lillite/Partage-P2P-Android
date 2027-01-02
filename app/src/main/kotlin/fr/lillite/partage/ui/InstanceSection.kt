package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.index.InstanceHarvest

/**
 * RS-102: where each kind of instance tells how to find its address (pages read on 31 déc.: the
 * README of each project; the site bitmagnet.io could not be reached from the work machine).
 */
internal val INSTANCE_HELP = mapOf(
    InstanceHarvest.Kind.BITMAGNET to "https://github.com/bitmagnet-io/bitmagnet",
    InstanceHarvest.Kind.MAGNETICOW to "https://github.com/boramalper/magnetico",
)

/**
 * RS-102: the user's own instance (bitmagnet, magneticow): its kind, address, user name and
 * password (sealed on the phone), where to find them, an import now and the daily new torrents.
 */
@Composable
internal fun InstanceSection(vm: MainViewModel, running: String?) {
    val s by vm.settings.collectAsState()
    val set by vm.instance.collectAsState()
    Text(stringResource(R.string.instance_titre), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.instance_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    // keyed on the instance kept: once it is read (off the main thread), the fields show it
    var kind by rememberSaveable(set?.instance) { mutableStateOf(set?.instance?.kind ?: InstanceHarvest.Kind.BITMAGNET) }
    var url by rememberSaveable(set?.instance) { mutableStateOf(set?.instance?.url.orEmpty()) }
    var user by rememberSaveable(set?.instance) { mutableStateOf(set?.instance?.user.orEmpty()) }
    // the password is never kept by the screen across a rotation, and never shown back
    var password by remember { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        InstanceHarvest.Kind.entries.forEach { k ->
            FilterChip(kind == k, { kind = k }, { Text(stringResource(if (k == InstanceHarvest.Kind.BITMAGNET) R.string.instance_bitmagnet else R.string.instance_magneticow)) }, Modifier.testTag("instance-$k"))
        }
    }
    Text(
        stringResource(if (kind == InstanceHarvest.Kind.BITMAGNET) R.string.instance_ou_bitmagnet else R.string.instance_ou_magneticow),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val links = LocalUriHandler.current
    TextButton({ runCatching { links.openUri(INSTANCE_HELP.getValue(kind)) } }) { Text(stringResource(R.string.instance_guide)) }
    OutlinedTextField(
        url, { url = it.trim() }, Modifier.fillMaxWidth().testTag("instance-adresse"), singleLine = true,
        label = { Text(stringResource(R.string.instance_adresse)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
    )
    OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.instance_utilisateur)) })
    OutlinedTextField(
        password, { password = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(stringResource(if (set?.hasPassword == true) R.string.instance_mot_de_passe_garde else R.string.instance_mot_de_passe)) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton({
            // an empty field keeps the password already sealed for the same instance (null), else what is typed
            val same = set?.instance?.let { it.kind == kind && it.base == url.trimEnd('/') && it.user == user.trim() } == true
            vm.saveInstance(kind, url, user, if (password.isEmpty() && same) null else password)
            password = ""
        }, enabled = url.isNotEmpty(), modifier = Modifier.testTag("instance-enregistrer")) { Text(stringResource(R.string.instance_enregistrer)) }
        if (set != null) TextButton({ vm.removeInstance() }) { Text(stringResource(R.string.instance_oublier)) }
    }
    if (set == null) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.instance_chaque_jour), Modifier.weight(1f))
        Switch(s.instanceDaily, vm::setInstanceDaily, Modifier.testTag("instance-chaque-jour").named(stringResource(R.string.instance_chaque_jour)))
    }
    val importing by vm.instanceRunning.collectAsState()
    if (importing) {
        OutlinedButton({ vm.stopArchiveHarvest() }, Modifier.testTag("instance-arreter")) { Text(stringResource(R.string.instance_arreter)) }
    } else {
        OutlinedButton({ vm.importInstanceNow() }, enabled = running == null, modifier = Modifier.testTag("instance-importer")) {
            Text(stringResource(R.string.instance_importer))
        }
    }
}
