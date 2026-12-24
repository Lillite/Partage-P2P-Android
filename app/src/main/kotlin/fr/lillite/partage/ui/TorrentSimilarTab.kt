package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.SIMILAR_DHT
import fr.lillite.partage.bittorrent.SIMILAR_HISTORY
import fr.lillite.partage.bittorrent.SIMILAR_LIST
import fr.lillite.partage.bittorrent.SIMILAR_VUZE
import fr.lillite.partage.bittorrent.SimilarTorrents
import fr.lillite.partage.core.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * LF-8: the « Semblables » tab of a torrent's detail, each line saying why it is there; LF-17: the
 * torrents found by their file roots in the DHT Vuze, then the stars of their reviews (LF-13).
 */
@Composable
fun SimilarTab(vm: MainViewModel, id: String) {
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    val matches by produceState<List<SimilarTorrents.Match>?>(null, id) {
        // the local list at once, then the torrents found by their file roots, then the stars:
        // the DHT Vuze never holds back what is already known
        val local = withContext(Dispatchers.IO) { keepOnError(emptyList()) { vm.bt.similarTo(id) } }
        value = local
        val more = keepOnError(local) { vm.bt.similarWithRoots(id) }
        value = more
        if (more.isNotEmpty()) value = keepOnError(more) { vm.bt.similarReviews(id, more) }
    }
    val list = matches
    if (list == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    if (list.isEmpty()) {
        Text(stringResource(R.string.lf_semblables_vide), Modifier.padding(16.dp).testTag("semblables-vide"))
        return
    }
    LazyColumn(Modifier.fillMaxSize().testTag("semblables")) {
        items(list, key = { it.facts.where + it.facts.id }) { m ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(m.facts.name, style = MaterialTheme.typography.bodyMedium)
                    val why = when (m.why) {
                        SimilarTorrents.Why.SAME_CONTENT -> stringResource(R.string.lf_pourquoi_contenu)
                        SimilarTorrents.Why.ANNOUNCED_CONTENT -> stringResource(R.string.lf_pourquoi_annonce)
                        SimilarTorrents.Why.SAME_FILES -> stringResource(R.string.lf_pourquoi_fichiers, m.sharedFiles)
                        SimilarTorrents.Why.SAME_NAME -> stringResource(R.string.lf_pourquoi_nom)
                    }
                    val where = when (m.facts.where) {
                        SIMILAR_HISTORY -> stringResource(R.string.lf_ou_historique)
                        SIMILAR_DHT -> stringResource(R.string.lf_ou_dht)
                        SIMILAR_VUZE -> stringResource(R.string.lf_ou_vuze)
                        else -> stringResource(R.string.lf_ou_liste)
                    }
                    val size = if (m.facts.size > 0) Format.size(m.facts.size) + " · " else ""
                    Text(size + why + " · " + where, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    m.stars?.let { stars ->
                        Text(
                            stringResource(R.string.lf_avis_etoiles, String.format(androidx.compose.ui.platform.LocalConfiguration.current.locales[0], "%.1f", stars), m.reviews),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("semblables-avis"),
                        )
                    }
                }
                if (m.facts.where != SIMILAR_LIST) {
                    TextButton({
                        scope.launch {
                            val r = runCatching {
                                if (m.facts.where == SIMILAR_HISTORY) vm.bt.addFromHistory(m.facts.id)
                                else vm.bt.addMagnet(similarMagnet(m.facts))
                            }
                            vm.copyMessage(r.fold({ res.getString(R.string.lf_ajoute) }, { res.getString(R.string.lf_erreur, it.message ?: "") }))
                        }
                    }) { Text(stringResource(R.string.lf_ajouter)) }
                }
            }
            HorizontalDivider()
        }
    }
}

/** [f]'s answer, or [keep] when it fails; leaving the tab still stops it (cancellation goes through). */
private suspend fun <T> keepOnError(keep: T, f: suspend () -> T): T = try {
    f()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") e: Exception) {
    // the tab keeps what it already has: a lookup that failed only means fewer lines
    keep
}

/**
 * The magnet of a torrent seen in the DHT index: « btih » for a v1 hash (40 hex), « btmh » with
 * the multihash prefix 1220 for a v2 one (64 hex, BEP 52); the name with « %20 », never « + ».
 */
internal fun similarMagnet(f: SimilarTorrents.Facts): String {
    val v1 = f.v1Hash ?: f.id.takeIf { it.length == 40 }
    val v2 = f.v2Hash ?: f.id.takeIf { it.length == 64 }
    val xt = listOfNotNull(v1?.let { "xt=urn:btih:$it" }, v2?.let { "xt=urn:btmh:1220$it" })
    val dn = java.net.URLEncoder.encode(f.name, "UTF-8").replace("+", "%20")
    return "magnet:?" + (xt + "dn=$dn").joinToString("&")
}
