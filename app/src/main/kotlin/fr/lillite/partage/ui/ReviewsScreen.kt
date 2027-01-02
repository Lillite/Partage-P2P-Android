@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.mutable.Bep44
import fr.lillite.partage.bittorrent.social.ReviewCodec
import fr.lillite.partage.bittorrent.social.TorrentReview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * LF-13: BitTorrent › Outils › Notes et avis. Choose a public torrent of the list, read everyone's
 * reviews (signatures checked, unwanted words left out) and write, change or take off one's own.
 * Private torrents are never offered: nothing about them goes to a DHT.
 */
@Composable
internal fun ReviewsScreen(vm: MainViewModel) {
    val bt = vm.bt
    val torrents by bt.torrents.collectAsState()
    val mine by bt.myReviews.list.collectAsState()
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    // the engine says which may be named in the DHT (public, on the DHT, v1): asked off the main thread
    // asked again when a torrent comes, leaves, gets its files (magnet) or turns private; null until known
    val shape = torrents.map { Triple(it.id, it.v1Hash, it.isPrivate) }
    val shareable by produceState<Set<String>?>(null, shape) { value = withContext(Dispatchers.IO) { bt.dhtShareableIds() } }
    val list = shareable?.let { known -> torrents.filter { it.id in known }.sortedBy { it.name.lowercase() } }
    // OA-93: the gesture closes the torrent chosen as its button does; the list comes back where it was left
    val t = torrents.firstOrNull { it.id == chosen }
    androidx.activity.compose.BackHandler(enabled = t != null) { chosen = null }
    val listState = rememberLazyListState()
    val panelState = key(chosen) { rememberLazyListState() }
    if (t == null && list == null) {
        // not the list before it is known: a shorter one would forget where it was left
        Text(stringResource(R.string.lf_avis_intro), Modifier.padding(16.dp).testTag("avis"), style = MaterialTheme.typography.bodyMedium)
        return
    }
    LazyColumn(Modifier.fillMaxWidth().testTag("avis"), state = if (t != null) panelState else listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text(stringResource(R.string.lf_avis_intro), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
        // the torrent chosen stays open while the list is asked again (its text typed is kept)
        if (t != null) {
            item { ReviewPanel(vm, t, mine.any { it.torrentId == t.id }) { chosen = null } }
        } else if (list != null) {
            if (list.isEmpty()) item { Text(stringResource(R.string.lf_avis_aucun_torrent), Modifier.padding(horizontal = 16.dp)) }
            items(list, key = { it.id }) { x ->
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clickable { chosen = x.id }.testTag("avis-torrent")) {
                    Column(Modifier.padding(12.dp)) {
                        Text(x.name, style = MaterialTheme.typography.titleSmall)
                        if (mine.any { it.torrentId == x.id }) Text(stringResource(R.string.lf_avis_deja_note), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

/** The review being written: its stars and its text. */
internal class ReviewDraft(val stars: MutableIntState, val text: MutableState<String>)

/** That of the torrent [id], from the user's [own] when there is one: never found again under another torrent. */
@Composable
internal fun rememberReviewDraft(id: String, own: Pair<Int, String>?): ReviewDraft = key(id) {
    ReviewDraft(rememberSaveable { mutableIntStateOf(own?.first ?: 5) }, rememberSaveable { mutableStateOf(own?.second.orEmpty()) })
}

@Composable
private fun ReviewPanel(vm: MainViewModel, t: BtTorrent, hasMine: Boolean, onBack: () -> Unit) {
    val bt = vm.bt
    val context = LocalContext.current
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var reviews by remember(t.id) { mutableStateOf<List<TorrentReview>?>(null) }
    // the user's review, when there is one, is there to be changed
    val own = remember(t.id) { bt.myReviews.list.value.firstOrNull { it.torrentId == t.id }?.record?.let { Bep44.unhex(it) }?.let { ReviewCodec.mineOf(it) } }
    val draft = rememberReviewDraft(t.id, own)
    var stars by draft.stars
    var text by draft.text
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var round by remember { mutableIntStateOf(0) }
    LaunchedEffect(t.id, round) {
        reviews = null
        reviews = runCatching { bt.readReviews(t.id) }.onFailure { message = it.message }.getOrDefault(emptyList())
    }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.lf_avis_retour)) }
        Text(t.name, style = MaterialTheme.typography.titleMedium)
        val r = reviews
        when {
            r == null -> Text(stringResource(R.string.lf_avis_lecture))

            r.isEmpty() -> Text(stringResource(R.string.lf_avis_aucun_avis), Modifier.testTag("avis-vide"))

            else -> {
                Text(pluralStringResource(R.plurals.lf_avis_moyenne, r.size, "%.1f".format(r.map { it.stars }.average()), r.size), style = MaterialTheme.typography.bodyMedium)
                r.forEach { ReviewCard(it) }
            }
        }
        Text(stringResource(R.string.lf_avis_le_votre), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (n in 1..5) FilterChip(selected = stars == n, onClick = { stars = n }, label = { Text("★".repeat(n)) })
        }
        OutlinedTextField(
            value = text,
            // 400 characters at most; the record cuts it again to its 408 bytes of UTF-8 if needed
            onValueChange = { v -> text = if (v.codePointCount(0, v.length) <= ReviewCodec.MAX_TEXT_CHARS) v else v.substring(0, v.offsetByCodePoints(0, ReviewCodec.MAX_TEXT_CHARS)) },
            label = { Text(stringResource(R.string.lf_avis_texte)) },
            supportingText = { Text("${text.codePointCount(0, text.length)} / ${ReviewCodec.MAX_TEXT_CHARS}") },
            modifier = Modifier.fillMaxWidth().testTag("avis-texte"), minLines = 3,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                busy = true
                scope.launch {
                    val problem = runCatching { bt.writeReview(t.id, stars, text) }.getOrElse { it.message ?: it.javaClass.simpleName }
                    message = if (problem.isEmpty()) res.getString(R.string.lf_avis_publie) else res.getString(R.string.lf_avis_attente, problem)
                    busy = false
                    round++
                }
            }, enabled = !busy, modifier = Modifier.testTag("avis-publier")) { Text(stringResource(R.string.lf_avis_publier)) }
            if (hasMine) {
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { bt.forgetReview(t.id) }
                        message = res.getString(R.string.lf_avis_retire)
                        round++
                    }
                }) { Text(stringResource(R.string.lf_avis_retirer)) }
            }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("avis-message")) }
    }
}

@Composable
private fun ReviewCard(r: TorrentReview) {
    Card(Modifier.fillMaxWidth().testTag("avis-carte")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("★".repeat(r.stars) + "☆".repeat(5 - r.stars), style = MaterialTheme.typography.titleSmall)
            if (r.text.isNotBlank()) Text(r.text, style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(R.string.lf_avis_auteur, r.author.take(8), java.text.DateFormat.getDateInstance().format(java.util.Date(r.time * 1000))),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
