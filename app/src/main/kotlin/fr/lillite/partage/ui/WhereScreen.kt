package fr.lillite.partage.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Reach
import fr.lillite.partage.core.ReachLine

/**
 * RS-37: « Où je cherche ». Every site, indexer, network and index the search asked, whether it
 * answers, stays mute or is blocked, and what it brought (the files no other source gave first).
 * The networks' own state (nodes, servers, ports) is in the Centre de santé, one tap away.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WhereScreen(vm: MainViewModel) {
    val lines by vm.engines.searchReach.lines.collectAsState()
    var only by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = lines.filter { only == null || it.reach.name == only }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp).testTag("ou-je-cherche")) {
        item {
            Text(stringResource(R.string.ou_aide), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(only == null, { only = null }, { Text(stringResource(R.string.ou_tout, lines.size)) })
                Reach.entries.filter { r -> r != Reach.UNKNOWN }.forEach { r ->
                    val n = lines.count { it.reach == r }
                    if (n > 0) FilterChip(only == r.name, { only = if (only == r.name) null else r.name }, { Text(reachLabel(r) + " (" + n + ")") })
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ vm.openSettings("sante") }) { Text(stringResource(R.string.ou_etat_reseaux)) }
                OutlinedButton({ vm.openSettings("search-sources") }) { Text(stringResource(R.string.ou_sources)) }
                if (lines.isNotEmpty()) OutlinedButton({ vm.background { vm.engines.searchReach.clear() } }) { Text(stringResource(R.string.ou_oublier)) }
            }
            if (lines.isEmpty()) Text(stringResource(R.string.ou_vide), modifier = Modifier.padding(vertical = 16.dp))
        }
        items(shown, key = { it.name }) { ReachRow(it) }
    }
}

@Composable
private fun reachLabel(r: Reach): String = stringResource(
    when (r) {
        Reach.ANSWERS -> R.string.ou_repond
        Reach.MUTE -> R.string.ou_muet
        Reach.BLOCKED -> R.string.ou_bloque
        Reach.FAILING -> R.string.ou_erreur
        Reach.UNKNOWN -> R.string.ou_inconnu
    },
)

@Composable
private fun ReachRow(l: ReachLine) {
    val color = when (l.reach) {
        Reach.ANSWERS -> MaterialTheme.colorScheme.primary
        Reach.MUTE, Reach.FAILING -> MaterialTheme.colorScheme.error
        Reach.BLOCKED -> MaterialTheme.colorScheme.tertiary
        Reach.UNKNOWN -> Color.Unspecified
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("ou-" + l.name)) {
        Text(l.name, style = MaterialTheme.typography.titleSmall)
        Text(reachLabel(l.reach), color = color, style = MaterialTheme.typography.bodyMedium)
        Text(
            pluralStringResource(R.plurals.ou_recherches, l.asked, l.asked) + " · " +
                pluralStringResource(R.plurals.ou_resultats, l.hits.toInt().coerceAtLeast(0), l.hits) + " · " +
                pluralStringResource(R.plurals.ou_seul, l.onlyHere.toInt().coerceAtLeast(0), l.onlyHere),
            style = MaterialTheme.typography.bodySmall,
        )
        val answered = if (l.lastAnswerAt > 0) DateUtils.getRelativeTimeSpanString(l.lastAnswerAt).toString() else stringResource(R.string.ou_jamais)
        Text(stringResource(R.string.ou_derniere_reponse, answered), style = MaterialTheme.typography.bodySmall)
        if (l.reach != Reach.ANSWERS) l.lastMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = color) }
        if (l.reach == Reach.BLOCKED) Text(stringResource(R.string.ou_bloque_aide), style = MaterialTheme.typography.bodySmall)
        HorizontalDivider(Modifier.padding(top = 6.dp))
    }
}
