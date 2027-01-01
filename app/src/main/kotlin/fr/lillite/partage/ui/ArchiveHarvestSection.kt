package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.index.ArchiveHarvest

/**
 * RS-101: the Internet Archive harvest: on or off (every day on Wi-Fi and charging), the
 * collections harvested (the five of the cahier, and any other the user adds), and a pass now.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArchiveHarvestSection(vm: MainViewModel, running: String?) {
    val s by vm.settings.collectAsState()
    Text(stringResource(R.string.ia_titre), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.ia_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.ia_chaque_jour), Modifier.weight(1f))
        Switch(s.archiveHarvest, vm::setArchiveHarvest, Modifier.testTag("ia-chaque-jour").named(stringResource(R.string.ia_chaque_jour)))
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        (ArchiveHarvest.DEFAULT_COLLECTIONS + s.archiveCollections).distinct().forEach { c ->
            FilterChip(c in s.archiveCollections, { vm.toggleArchiveCollection(c) }, { Text(c) }, Modifier.testTag("ia-collection-$c"))
        }
    }
    var other by rememberSaveable { mutableStateOf("") }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(other, { other = it.trim() }, Modifier.weight(1f), singleLine = true, label = { Text(stringResource(R.string.ia_autre_collection)) })
        TextButton({
            vm.toggleArchiveCollection(other)
            other = ""
        }, enabled = other.isNotEmpty()) { Text(stringResource(R.string.ia_ajouter)) }
    }
    val harvesting by vm.archiveRunning.collectAsState()
    if (harvesting) {
        OutlinedButton({ vm.stopArchiveHarvest() }, Modifier.testTag("ia-arreter")) { Text(stringResource(R.string.ia_arreter)) }
    } else {
        OutlinedButton({ vm.harvestArchiveNow() }, enabled = running == null, modifier = Modifier.testTag("ia-maintenant")) {
            Text(stringResource(R.string.ia_maintenant))
        }
    }
}
