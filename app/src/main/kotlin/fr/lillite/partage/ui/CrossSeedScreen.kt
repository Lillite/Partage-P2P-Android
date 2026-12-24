package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.CrossSeedProposal
import fr.lillite.partage.bittorrent.CrossSeedState
import fr.lillite.partage.core.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * LF-16: BitTorrent › Outils › Cross-seed. The torrents found with the same files as a finished
 * one: added (seeding from the files already there, after a check of every piece), proposed (add or
 * ignore), or left out because a piece did not match. A search of every finished torrent can be run
 * at once.
 */
@Composable
internal fun CrossSeedScreen(vm: MainViewModel) {
    val bt = vm.bt
    val proposals by bt.crossSeeds.proposals.collectAsState()
    val torrents by bt.torrents.collectAsState()
    val user by vm.settings.collectAsState()
    val settings = user.bt ?: vm.btSettings()
    val context = LocalContext.current
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun run(action: suspend () -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            message = runCatching { withContext(Dispatchers.IO) { action() } }.getOrElse { it.message ?: it.javaClass.simpleName }
            busy = false
        }
    }

    val names = torrents.associate { it.id to it.name }
    LazyColumn(Modifier.fillMaxWidth().testTag("cross-seed"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.lf_cross_intro), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(if (!settings.crossSeed) R.string.lf_cross_coupe else if (settings.crossSeedAuto) R.string.lf_cross_auto else R.string.lf_cross_manuel),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(
                    onClick = {
                        run {
                            if (bt.crossSeedFinder == null) return@run res.getString(R.string.lf_cross_sans_source)
                            val n = bt.crossSeedSearchAll()
                            res.getQuantityString(R.plurals.lf_cross_trouves, n, n)
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.testTag("cross-chercher"),
                ) { Text(stringResource(if (busy) R.string.lf_cross_recherche else R.string.lf_cross_chercher)) }
                message?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("cross-message")) }
            }
        }
        if (proposals.isEmpty()) item { Text(stringResource(R.string.lf_cross_aucun), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
        items(proposals.sortedByDescending { it.at }, key = { it.id }) { p ->
            ProposalCard(p, names[p.ownedId].orEmpty(), busy, onAdd = {
                run {
                    when (bt.crossSeedAdd(p.id)) {
                        CrossSeedState.ADDED -> res.getString(R.string.lf_cross_ajoute)
                        CrossSeedState.INCOMPLETE -> res.getString(R.string.lf_cross_incomplet)
                        else -> null
                    }
                }
            }, onIgnore = { scope.launch(Dispatchers.IO) { bt.crossSeedIgnore(p.id) } })
        }
    }
}

@Composable
private fun ProposalCard(p: CrossSeedProposal, owned: String, busy: Boolean, onAdd: () -> Unit, onIgnore: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("cross-" + p.id)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(p.name, style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.lf_cross_detail, p.origin, Format.size(p.size), owned), style = MaterialTheme.typography.bodySmall)
            val state = when (p.state) {
                CrossSeedState.PROPOSED -> R.string.lf_cross_etat_propose
                CrossSeedState.ADDED -> R.string.lf_cross_etat_ajoute
                CrossSeedState.INCOMPLETE -> R.string.lf_cross_etat_incomplet
                CrossSeedState.IGNORED -> R.string.lf_cross_etat_ignore
            }
            Text(stringResource(state), color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)
            if (p.state == CrossSeedState.PROPOSED) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onAdd, enabled = !busy) { Text(stringResource(R.string.lf_cross_ajouter)) }
                    TextButton(onClick = onIgnore, enabled = !busy) { Text(stringResource(R.string.lf_cross_ignorer)) }
                }
            }
        }
    }
}
