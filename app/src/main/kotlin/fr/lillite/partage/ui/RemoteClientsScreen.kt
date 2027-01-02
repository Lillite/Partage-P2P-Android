package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.remote.RemoteModel
import fr.lillite.partage.remote.setNotify
import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.remote.RemoteState
import fr.lillite.partage.search.seedbox.remote.RemoteStatus
import fr.lillite.partage.search.seedbox.remote.RemoteTorrent
import kotlinx.coroutines.awaitCancellation

/** LE-37: the key of the page, in the registry of pages (BitTorrent › Outils). */
internal const val REMOTES_PAGE = "remotes"

/** LE-38: how the list is sorted and which torrents it shows. */
internal enum class RemoteSort { NAME, PROGRESS, SPEED, ADDED }

internal enum class RemoteFilter { ALL, ACTIVE, DONE, STOPPED }

/** LE-38: the torrents shown, filtered by [filter] and [text], sorted by [sort]. Plain, tested on the JVM. */
internal fun shownTorrents(list: List<RemoteTorrent>, filter: RemoteFilter, sort: RemoteSort, text: String): List<RemoteTorrent> {
    val kept = list.filter { t ->
        (text.isBlank() || t.name.contains(text.trim(), ignoreCase = true)) && when (filter) {
            RemoteFilter.ALL -> true
            RemoteFilter.ACTIVE -> t.state == RemoteState.DOWNLOADING || t.state == RemoteState.SEEDING || t.down > 0 || t.up > 0
            RemoteFilter.DONE -> t.complete
            RemoteFilter.STOPPED -> t.state.stopped
        }
    }
    return when (sort) {
        RemoteSort.NAME -> kept.sortedBy { it.name.lowercase() }
        RemoteSort.PROGRESS -> kept.sortedByDescending { it.progress }
        RemoteSort.SPEED -> kept.sortedByDescending { it.down + it.up }
        RemoteSort.ADDED -> kept.sortedByDescending { it.addedOn }
    }
}

@Composable
fun RemoteClientsScreen(model: RemoteModel, openSeedbox: () -> Unit) {
    val clients by model.clients.collectAsState()
    val v by model.view.collectAsState()
    // LE-38: read every 2 s, only while the page is on screen
    WhileVisible(clients.isNotEmpty()) {
        model.visible(true)
        try {
            awaitCancellation()
        } finally {
            model.visible(false)
        }
    }
    val current = clients.firstOrNull { it.id == v.id }
    if (clients.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("clients-distants")) {
            Text(stringResource(R.string.distants_intro), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
            Text(stringResource(R.string.distants_aucun), modifier = Modifier.padding(vertical = 8.dp))
            Text(stringResource(R.string.distants_autres), style = MaterialTheme.typography.bodySmall)
            TextButton(openSeedbox) { Text(stringResource(R.string.distants_ajouter)) }
        }
        RemoteDialogs(model, current, v)
        return
    }
    var filter by rememberSaveable { mutableStateOf(RemoteFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(RemoteSort.ADDED) }
    var text by rememberSaveable { mutableStateOf("") }
    val shown = shownTorrents(v.torrents, filter, sort, text)
    // one list for the whole page: on a small or turned screen the header scrolls away and the
    // torrents stay reachable (a list under a tall header got no height left at all)
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("distant-liste")) {
        item {
            Column(Modifier.testTag("clients-distants")) {
                Text(stringResource(R.string.distants_intro), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    clients.forEach { c -> FilterChip(c.id == v.id, { model.choose(c.id) }, { Text(c.name) }) }
                    TextButton(openSeedbox) { Text(stringResource(R.string.distants_ajouter)) }
                }
                current?.let { ClientHeader(model, it, v) }
                TorrentFilters(filter, { filter = it }, sort, { sort = it }, text, { text = it })
                if (shown.isEmpty() && v.status != null) Text(stringResource(R.string.distants_aucun_torrent), Modifier.padding(vertical = 8.dp))
            }
        }
        itemsByKey(shown, key = { it.hash }) { t ->
            TorrentRow(model, t)
            HorizontalDivider()
        }
    }
    RemoteDialogs(model, current, v)
}

@Composable
private fun ClientHeader(model: RemoteModel, c: SeedboxConfig, v: RemoteModel.View) {
    var limits by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    if (c.url.trim().startsWith("http://", ignoreCase = true)) {
        Text(stringResource(R.string.distants_http), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    val st = v.status
    when {
        v.error != null && v.untrusted == null -> Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.distants_erreur, v.error), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("distant-erreur"))
                if (v.refused) Text(stringResource(R.string.distants_refuse), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(model::retry) { Text(stringResource(R.string.distants_reessayer)) }
        }

        st == null -> Text(stringResource(R.string.distants_connexion))

        else -> StatusLines(model, st)
    }
    Row(Modifier.switchRow(c.notifyFinished, onChange = model::setNotify), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.distants_notifier))
            Text(stringResource(R.string.distants_notifier_resume), style = MaterialTheme.typography.bodySmall)
        }
        Switch(c.notifyFinished, null, RowControl)
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton({ adding = true }) { Text(stringResource(R.string.distants_ajouter_aimant)) }
        TextButton({ limits = true }) { Text(stringResource(R.string.distants_limites_globales)) }
    }
    if (adding) AddDialog(model, c.name) { adding = false }
    if (limits) LimitsDialog(stringResource(R.string.distants_limites_globales), st?.downLimit ?: 0, st?.upLimit ?: 0, { limits = false }) { d, u -> model.act { setGlobalLimits(d, u) } }
}

@Composable
private fun StatusLines(model: RemoteModel, st: RemoteStatus) {
    Text(stringResource(R.string.distants_etat, st.version, Format.rate(st.down), Format.rate(st.up)), fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("distant-etat"))
    val none = stringResource(R.string.distants_sans_limite)
    Text(
        stringResource(R.string.distants_limites, st.downLimit.takeIf { it > 0 }?.let(Format::rate) ?: none, st.upLimit.takeIf { it > 0 }?.let(Format::rate) ?: none),
        style = MaterialTheme.typography.bodySmall,
    )
    st.freeSpace?.let { Text(stringResource(R.string.distants_libre, Format.size(it)), style = MaterialTheme.typography.bodySmall) }
    Row(Modifier.switchRow(st.altSpeed) { on -> model.act { setAltSpeed(on) } }.testTag("distant-tortue"), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.distants_tortue), Modifier.weight(1f))
        Switch(st.altSpeed, null, RowControl)
    }
}

@Composable
@Suppress("LongParameterList")
private fun TorrentFilters(
    filter: RemoteFilter,
    onFilter: (RemoteFilter) -> Unit,
    sort: RemoteSort,
    onSort: (RemoteSort) -> Unit,
    text: String,
    onText: (String) -> Unit,
) {
    OutlinedTextField(text, onText, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.distants_filtre)) }, singleLine = true)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            RemoteFilter.ALL to R.string.distants_tous, RemoteFilter.ACTIVE to R.string.distants_actifs,
            RemoteFilter.DONE to R.string.distants_termines, RemoteFilter.STOPPED to R.string.distants_arretes,
        ).forEach { (f, label) -> FilterChip(filter == f, { onFilter(f) }, { Text(stringResource(label)) }) }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            RemoteSort.ADDED to R.string.distants_tri_ajout, RemoteSort.NAME to R.string.distants_tri_nom,
            RemoteSort.PROGRESS to R.string.distants_tri_progression, RemoteSort.SPEED to R.string.distants_tri_vitesse,
        ).forEach { (s, label) -> FilterChip(sort == s, { onSort(s) }, { Text(stringResource(label)) }) }
    }
}

@Composable
private fun TorrentRow(model: RemoteModel, t: RemoteTorrent) {
    var menu by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var limits by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { menu = true }.padding(vertical = 8.dp).testTag("distant-" + t.hash)) {
        Text(t.name, fontWeight = FontWeight.SemiBold, maxLines = 2)
        LinearProgressIndicator({ t.progress.toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(vertical = 4.dp))
        Text(
            stringResource(R.string.distants_ligne, (t.progress * 100).toInt(), stateLabel(t.state), Format.rate(t.down), Format.rate(t.up)) +
                (t.eta?.let { " · " + Format.eta(it) } ?: "") + (if (t.error.isNotEmpty()) " · " + t.error else ""),
            style = MaterialTheme.typography.bodySmall,
        )
        DropdownMenu(menu, { menu = false }) {
            val h = listOf(t.hash)
            val item: @Composable (Int, () -> Unit) -> Unit = { label, action ->
                DropdownMenuItem({ Text(stringResource(label)) }, {
                    menu = false
                    action()
                })
            }
            // the menu says it is open (tests), whatever the app's language
            Spacer(Modifier.testTag("distant-menu"))
            if (t.state.stopped) item(R.string.distants_demarrer) { model.act { start(h) } } else item(R.string.distants_arreter) { model.act { stop(h) } }
            item(R.string.distants_fichiers) { detail = true }
            item(R.string.distants_reverifier) { model.act { recheck(h) } }
            item(R.string.distants_reannoncer) { model.act { reannounce(h) } }
            item(R.string.distants_limiter) { limits = true }
            item(R.string.distants_supprimer) { removing = true }
        }
    }
    if (detail) DetailDialog(model, t) { detail = false }
    if (removing) RemoveDialog(model, t) { removing = false }
    if (limits) LimitsDialog(stringResource(R.string.distants_limiter), 0, 0, { limits = false }) { d, u -> model.act { setTorrentLimits(listOf(t.hash), d, u) } }
}

@Composable
internal fun stateLabel(s: RemoteState): String = stringResource(
    when (s) {
        RemoteState.DOWNLOADING -> R.string.distants_etat_DOWNLOADING
        RemoteState.SEEDING -> R.string.distants_etat_SEEDING
        RemoteState.STOPPED -> R.string.distants_etat_STOPPED
        RemoteState.QUEUED -> R.string.distants_etat_QUEUED
        RemoteState.CHECKING -> R.string.distants_etat_CHECKING
        RemoteState.STALLED -> R.string.distants_etat_STALLED
        RemoteState.METADATA -> R.string.distants_etat_METADATA
        RemoteState.MOVING -> R.string.distants_etat_MOVING
        RemoteState.ERROR -> R.string.distants_etat_ERROR
        RemoteState.UNKNOWN -> R.string.distants_etat_UNKNOWN
    },
)
