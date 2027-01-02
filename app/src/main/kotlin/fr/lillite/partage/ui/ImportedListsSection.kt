package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.IMPORT_MIN_FREE_GB_MAX
import fr.lillite.partage.IMPORT_PERCENT_MAX
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.index.ImportHistory
import fr.lillite.partage.core.index.ListOrigin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/**
 * RS-111: the « Listes importées » part of the Index page: each list with its torrents, its
 * pastilles and its last import, a removal that keeps what another list or the DHT gave
 * (RS-97), the history of the imports with their errors, and the room an import leaves (RS-99).
 * Read again after every import or removal ([running] changes).
 */
@Composable
internal fun ImportedListsSection(vm: MainViewModel, running: String?) {
    var lists by remember { mutableStateOf<List<ListOrigin>?>(null) }
    var history by remember { mutableStateOf<List<ImportHistory.Entry>>(emptyList()) }
    var removing by remember { mutableStateOf<String?>(null) }
    // read when the page opens and again once an import or a removal ends (never at each progress: the index is busy)
    val idle = running == null
    LaunchedEffect(idle) {
        if (idle) {
            lists = vm.importedLists()
            history = vm.importHistory()
        }
    }
    Text(stringResource(R.string.listes_titre), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    val l = lists
    when {
        l == null -> Text(stringResource(R.string.index_lecture), style = MaterialTheme.typography.bodySmall)
        l.isEmpty() -> Text(stringResource(R.string.listes_aucune), style = MaterialTheme.typography.bodySmall)
        else -> l.forEach { o -> ListRow(o, enabled = running == null) { removing = o.name } }
    }
    removing?.let { name ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.listes_retirer_titre, name)) },
            text = { Text(stringResource(R.string.listes_retirer_texte)) },
            confirmButton = {
                TextButton(enabled = idle, onClick = {
                    removing = null
                    vm.removeList(name)
                }) { Text(stringResource(R.string.listes_retirer)) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.listes_annuler)) } },
        )
    }
    PublicListsSection(vm, running)
    UpdatePace(vm)
    RoomSettings(vm)
    Text(stringResource(R.string.listes_historique), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    if (history.isEmpty()) Text(stringResource(R.string.listes_historique_vide), style = MaterialTheme.typography.bodySmall)
    history.take(HISTORY_SHOWN).forEach { HistoryRow(it) }
}

/** One list: its name, torrents, pastilles and last import, and its « Retirer » button. */
@Composable
private fun ListRow(o: ListOrigin, enabled: Boolean, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("liste-${o.name}"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(o.name, style = MaterialTheme.typography.bodyMedium)
            Text(
                pluralStringResource(R.plurals.listes_ligne, o.torrents, Format.count(o.torrents.toLong()), Format.count(o.suspect.toLong()), day(o.last)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val description = stringResource(R.string.listes_retirer_titre, o.name)
        OutlinedButton(onClick = onRemove, enabled = enabled, modifier = Modifier.semantics { contentDescription = description }) {
            Text(stringResource(R.string.listes_retirer))
        }
    }
}

/**
 * RS-109: the size of the index, beyond 5 millions too, within the free space less the room an
 * import leaves; its cost in space and in search time, as the bench measured it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IndexSizeChoice(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    // a smaller size takes torrents away: asked first, with how many
    var asked by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    // read off the main thread: the index may be busy writing an import
    val scope = rememberCoroutineScope()
    Text(stringResource(R.string.index_taille_choix), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        INDEX_SIZES.forEach { n ->
            val label = if (n == 0) stringResource(R.string.index_taille_auto) else stringResource(R.string.index_taille_millions, n / MILLION)
            FilterChip(s.indexMaxTorrents == n, {
                scope.launch {
                    val gone = withContext(Dispatchers.IO) { vm.indexSizeEffect(n).second }
                    if (gone > 0) asked = n to gone else vm.setIndexMaxTorrents(n)
                }
            }, { Text(label) }, Modifier.testTag("index-taille-$n"))
        }
    }
    asked?.let { (n, gone) ->
        AlertDialog(
            onDismissRequest = { asked = null },
            title = { Text(stringResource(R.string.index_taille_reduire_titre)) },
            text = { Text(pluralStringResource(R.plurals.index_taille_reduire, gone, Format.count(gone.toLong()))) },
            confirmButton = {
                TextButton({
                    vm.setIndexMaxTorrents(n)
                    asked = null
                }, Modifier.testTag("index-taille-confirmer")) { Text(stringResource(R.string.index_taille_reduire_ok)) }
            },
            dismissButton = { TextButton({ asked = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
    val wanted = s.indexMaxTorrents
    if (wanted > 0) {
        // what the size chosen gives now (not the screen's last reading)
        val capacity by produceState<Int?>(null, wanted, s.importMinFreeGb, s.importFreePercent) {
            value = withContext(Dispatchers.IO) { vm.indexSizeEffect(wanted).first }
        }
        Text(
            stringResource(
                R.string.index_taille_cout,
                Format.size(wanted.toLong() * fr.lillite.partage.core.index.ImportSpace.BYTES_PER_TORRENT),
                capacity?.let { Format.count(it.toLong()) } ?: "…",
            ),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
        )
    }
    Text(stringResource(R.string.index_taille_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** RS-103: how often the lists of the catalogue imported once are looked at again (Wi-Fi and charging). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpdatePace(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    Text(stringResource(R.string.listes_maj_titre), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        UPDATE_PACES.forEach { days ->
            val label = if (days == 0) stringResource(R.string.listes_maj_jamais) else pluralStringResource(R.plurals.listes_maj_jours, days, days)
            FilterChip(s.listUpdateDays == days, { vm.setListUpdateDays(days) }, { Text(label) }, Modifier.testTag("listes-maj-$days"))
        }
    }
    Text(stringResource(R.string.listes_maj_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** RS-99: the room an import leaves free, in GB and in % of the storage (the bigger wins). */
@Composable
private fun RoomSettings(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    var gb by remember(s.importMinFreeGb) { mutableFloatStateOf(s.importMinFreeGb.toFloat()) }
    var pct by remember(s.importFreePercent) { mutableFloatStateOf(s.importFreePercent.toFloat()) }
    Text(stringResource(R.string.listes_place_titre), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.listes_place_go, gb.roundToInt()), style = MaterialTheme.typography.bodySmall)
    Slider(
        gb, { gb = it }, Modifier.testTag("listes-place-go"),
        valueRange = 1f..IMPORT_MIN_FREE_GB_MAX.toFloat(), steps = IMPORT_MIN_FREE_GB_MAX - 2,
        onValueChangeFinished = { vm.setImportRoom(gb.roundToInt(), pct.roundToInt()) },
    )
    Text(stringResource(R.string.listes_place_pourcent, pct.roundToInt()), style = MaterialTheme.typography.bodySmall)
    Slider(
        pct, { pct = it }, Modifier.testTag("listes-place-pourcent"),
        valueRange = 0f..IMPORT_PERCENT_MAX.toFloat(), steps = IMPORT_PERCENT_MAX - 1,
        onValueChangeFinished = { vm.setImportRoom(gb.roundToInt(), pct.roundToInt()) },
    )
    Text(stringResource(R.string.listes_place_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** One import of the history: when, which list, what it added or why it failed. */
@Composable
private fun HistoryRow(e: ImportHistory.Entry) {
    val added = pluralStringResource(R.plurals.listes_historique_ajoutes, e.added, Format.count(e.added.toLong())) +
        (if (e.stoppedForSpace) " · " + stringResource(R.string.listes_historique_place) else "") +
        (if (e.resumedAt > 0) " · " + stringResource(R.string.listes_historique_repris, Format.count(e.resumedAt)) else "")
    val what = when {
        e.error != null -> stringResource(R.string.listes_historique_erreur, e.error.orEmpty())
        e.unchanged -> stringResource(R.string.listes_historique_inchangee)
        else -> added
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text("${dateTime(e.at)} · ${e.origin}", style = MaterialTheme.typography.bodySmall)
        Text(
            what, style = MaterialTheme.typography.bodySmall,
            color = if (e.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun day(ms: Long): String = DateFormat.getDateInstance(DateFormat.SHORT).format(Date(ms))

private fun dateTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))

private const val HISTORY_SHOWN = 30

/** RS-109: the sizes offered (0 = automatic, up to 5 millions). */
private val INDEX_SIZES = listOf(0, 5_000_000, 10_000_000, 20_000_000, 50_000_000)

/** RS-104: the daily caps offered (0: off). */
internal val ENRICH_CAPS = listOf(0, 5_000, 20_000, 100_000)

/**
 * RS-104: the enrichment of imported torrents: what it does and shows (the phone's address, to the
 * trackers and peers asked), its daily cap, and what it brought.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EnrichChoice(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    Text(stringResource(R.string.enrich_titre), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.enrich_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ENRICH_CAPS.forEach { n ->
            val label = if (n == 0) stringResource(R.string.enrich_jamais) else stringResource(R.string.enrich_par_jour, Format.count(n.toLong()))
            FilterChip(s.enrichPerDay == n, { vm.setEnrichPerDay(n) }, { Text(label) }, Modifier.testTag("enrich-$n"))
        }
    }
    val status by produceState<fr.lillite.partage.bittorrent.EnrichStatus?>(null, s.enrichPerDay) {
        // off: nothing read at all
        while (s.enrichPerDay > 0) {
            value = vm.enrichStatus()
            kotlinx.coroutines.delay(ENRICH_STATUS_MS)
        }
    }
    status?.takeIf { s.enrichPerDay > 0 }?.let { st ->
        Text(
            stringResource(
                R.string.enrich_etat, Format.count(st.askedToday.toLong()), Format.count(s.enrichPerDay.toLong()), Format.count(st.waiting.toLong()),
                Format.count(st.names), Format.count(st.sourced),
            ),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private const val ENRICH_STATUS_MS = 30_000L
private const val MILLION = 1_000_000

/** RS-103: the paces offered (days; 0 = never, 30 by default). */
private val UPDATE_PACES = listOf(0, 7, 30, 90)
