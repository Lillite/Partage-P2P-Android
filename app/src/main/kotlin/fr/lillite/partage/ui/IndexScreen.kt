package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.DhtEntry
import fr.lillite.partage.core.ContentKind
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.index.IndexCounts
import fr.lillite.partage.core.index.UNKNOWN_KIND
import kotlinx.coroutines.delay

/** RS-72: route of the Index page (Réglages and BitTorrent › Outils); written out in SettingsScreen, whose tests read the routes there. */
const val INDEX_PAGE = "index"

/**
 * RS-72: the torrents index as a whole. What it holds (with metadata, name only, living, dead,
 * suspect, new today), where it is kept, what the crawler does now, what protects it (RS-60/61)
 * and keeps it fresh (RS-69), a browse by kind of content (a tap searches the name), and the export
 * and import of the whole index (RS-71). The Statistics page keeps its detailed funnel unchanged.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IndexScreen(vm: MainViewModel) {
    val crawl by vm.bt.crawl.collectAsState()
    val running by vm.indexImport.collectAsState()
    var counts by remember { mutableStateOf<IndexCounts?>(null) }
    var refused by remember { mutableLongStateOf(0L) }
    var kind by rememberSaveable { mutableStateOf<String?>(null) }
    var newest by remember { mutableStateOf<List<DhtEntry>>(emptyList()) }
    // read again every 30 s while the page is open, and after an import or export (on a connection of its own)
    LaunchedEffect(running) {
        while (true) {
            counts = vm.indexCounts()
            refused = vm.indexRefused()
            delay(REFRESH_MS)
        }
    }
    LaunchedEffect(kind, running) { newest = vm.indexNewest(NEWEST, setOfNotNull(kind)) }
    val sqlite = exportName(crawl.store).endsWith(".db")
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(if (sqlite) "application/vnd.sqlite3" else "text/csv")) { uri ->
        uri?.let { vm.exportIndex(it) }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importIndex(it) } }
    val f = crawl.funnel
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("page-index"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(stringResource(R.string.index_intro), style = MaterialTheme.typography.bodySmall)
        Heading(R.string.index_titre_contenu)
        val c = counts
        if (c == null) {
            Text(stringResource(R.string.index_lecture), style = MaterialTheme.typography.bodySmall)
        } else {
            Line(R.string.index_total, c.total)
            Line(R.string.index_avec_fichiers, c.withFiles)
            Line(R.string.index_nom_seul, c.nameOnly)
            Line(R.string.index_vivants, c.alive)
            Line(R.string.index_morts, c.dead)
            Line(R.string.index_essaims_lus, c.scraped)
            Line(R.string.index_nouveaux_jour, c.newToday)
            Line(R.string.index_suspects, c.suspect)
        }
        HorizontalDivider()
        Heading(R.string.index_titre_stockage)
        Value(stringResource(R.string.index_moteur), crawl.store.ifEmpty { "—" })
        Value(stringResource(R.string.index_taille), Format.size(crawl.storeBytes))
        Line(R.string.index_capacite, crawl.capacity)
        IndexSizeChoice(vm)
        EnrichChoice(vm)
        HorizontalDivider()
        Heading(R.string.index_titre_exploration)
        Value(stringResource(R.string.index_etat), stringResource(if (crawl.running) R.string.index_en_cours else R.string.index_arretee))
        Line(R.string.index_rythme, crawl.rate)
        Line(R.string.index_lecteurs, crawl.workers)
        Line(R.string.index_attente, crawl.waiting)
        Line(R.string.index_empreintes, crawl.sampled)
        Line(R.string.index_entendus, crawl.passive)
        Line(R.string.index_metadonnees, crawl.fetched)
        HorizontalDivider()
        Heading(R.string.index_titre_protection)
        Line(R.string.index_quota_refuses, f.poisonRefused)
        Line(R.string.index_noms_refuses, refused)
        Text(stringResource(R.string.index_protection_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider()
        Heading(R.string.index_titre_fraicheur)
        Line(R.string.index_revus, f.seenAgain)
        Line(R.string.index_relus, f.rescraped)
        Text(stringResource(R.string.index_fraicheur_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider()
        Heading(R.string.index_titre_parcourir)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(kind == null, { kind = null }, { Text(stringResource(R.string.index_tous)) })
            c?.byKind?.forEach { (k, n) ->
                FilterChip(kind == k, { kind = if (kind == k) null else k }, { Text("${kindLabel(k)} · $n") })
            }
        }
        if (newest.isEmpty()) Text(stringResource(R.string.index_vide), style = MaterialTheme.typography.bodySmall)
        newest.forEach { e -> Entry(e) { vm.searchIndexed(e.name) } }
        HorizontalDivider()
        ImportedListsSection(vm, running)
        HorizontalDivider()
        Heading(R.string.index_titre_export)
        Text(stringResource(R.string.index_export_aide), style = MaterialTheme.typography.bodySmall)
        running?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { export.launch(exportName(crawl.store)) }, enabled = running == null) { Text(stringResource(R.string.index_exporter)) }
            OutlinedButton(onClick = { import.launch(arrayOf("*/*")) }, enabled = running == null) { Text(stringResource(R.string.index_importer)) }
        }
    }
}

/** The file name offered for the export: a SQLite copy, or a CSV when the index is kept in memory. */
internal fun exportName(store: String): String = if (store.contains("SQLite", ignoreCase = true)) "index-torrents.db" else "index-torrents.csv"

/** A kind of content in the user's language; the key of torrents without a kind, as « Inconnu ». */
private fun kindLabel(key: String): String =
    runCatching { ContentKind.valueOf(key).label }.getOrDefault(if (key == UNKNOWN_KIND) ContentKind.UNKNOWN.label else key)

@Composable
private fun Heading(id: Int) = Text(stringResource(id), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)

@Composable
private fun Line(id: Int, value: Number) = Value(stringResource(id), value.toString())

@Composable
private fun Value(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f))
        Text(value, fontFamily = FontFamily.Monospace)
    }
}

/** One torrent of the browse list: name, size, sources, last seen; a tap searches its name. */
@Composable
private fun Entry(e: DhtEntry, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp)) {
        Text(e.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val sources = e.seeds?.let { pluralStringResource(R.plurals.index_sources, it, it) + ", " + (e.peers ?: 0).let { p -> pluralStringResource(R.plurals.index_clients, p, p) } } ?: stringResource(R.string.index_sources_inconnues)
        Text(
            "${Format.size(e.size)} · $sources · ${java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(java.util.Date(e.seen))}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private const val REFRESH_MS = 30_000L
private const val NEWEST = 50
