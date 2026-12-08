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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLink
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.SourceState

private const val PAGE = 20

private val categories = listOf(
    Category.ALL to "Tout", Category.VIDEO to "Vidéo", Category.AUDIO to "Audio",
    Category.DOCUMENT to "Documents", Category.ARCHIVE to "Archives", Category.PROGRAM to "Logiciels", Category.IMAGE to "Images",
)

@Composable
fun SearchScreen(vm: MainViewModel, modifier: Modifier) {
    var text by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf(Category.ALL) }
    var addLink by rememberSaveable { mutableStateOf(false) }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val snapshot by vm.search.collectAsState()

    Column(modifier.fillMaxSize()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("Titre, mots-clés…") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (text.isNotEmpty()) IconButton({ text = "" }) { Icon(Icons.Default.Close, "Effacer") } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.search(text, category) }),
            )
            IconButton({ addLink = true }) { Icon(Icons.Default.AddLink, "Ajouter un lien") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            categories.forEach { (c, label) ->
                FilterChip(selected = category == c, onClick = { category = c; if (text.isNotBlank()) vm.search(text, c) }, label = { Text(label) })
            }
        }

        val s = snapshot
        if (s != null) {
            if (!s.finished) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            SourcesLine(s.sources)
            // Pages of 20: the list stays light even with thousands of results.
            var page by rememberSaveable(s.query.text, s.query.category) { mutableIntStateOf(0) }
            val pages = maxOf(1, (s.hits.size + PAGE - 1) / PAGE)
            if (page >= pages) page = pages - 1
            val shown = s.hits.subList(page * PAGE, minOf(s.hits.size, (page + 1) * PAGE))
            val listState = rememberLazyListState()
            LaunchedEffect(page) { listState.scrollToItem(0) }
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                item(key = "entete") {
                    Text("${s.hits.size} résultats" + if (pages > 1) " · page ${page + 1} sur $pages" else "",
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                }
                items(shown, key = { it.key }) { hit ->
                    HitRow(hit) { chosen = hit.key }
                    HorizontalDivider()
                }
                if (pages > 1) item(key = "pages") {
                    Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ page-- }, enabled = page > 0) { Text("‹ Page précédente") }
                        Text("${page + 1} / $pages")
                        TextButton({ page++ }, enabled = page < pages - 1) { Text("Page suivante ›") }
                    }
                }
            }
            s.hits.firstOrNull { it.key == chosen }?.let { hit ->
                AlertDialog(
                    onDismissRequest = { chosen = null },
                    title = { Text(hit.title) },
                    text = {
                        Column {
                            Text(Format.size(hit.size) + " · " + hit.sources + " sources (" + hit.completeSources + " complètes)")
                            Text("Réseaux : " + hit.networks.joinToString { it.label })
                            Text("Trouvé par : " + hit.origins.joinToString())
                        }
                    },
                    confirmButton = { TextButton({ vm.download(hit); chosen = null }) { Text("Télécharger") } },
                    dismissButton = { TextButton({ chosen = null }) { Text("Fermer") } },
                )
            }
        } else {
            Text(
                "Une recherche interroge en même temps les moteurs BitTorrent publics, l'index DHT local, eD2k, Kad, Internet Archive et vos indexeurs. " +
                    "Les résultats identiques sont regroupés et classés par pertinence puis par nombre de sources.",
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    if (addLink) {
        var link by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addLink = false },
            title = { Text("Ajouter un lien") },
            text = { OutlinedTextField(link, { link = it }, label = { Text("magnet:, ed2k:// ou adresse d'un .torrent") }) },
            confirmButton = { TextButton({ vm.openAddLink(link.trim()); addLink = false }, enabled = link.isNotBlank()) { Text("Télécharger") } },
            dismissButton = { TextButton({ addLink = false }) { Text("Annuler") } },
        )
    }
}

@Composable
private fun SourcesLine(sources: Map<String, SourceState>) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        sources.forEach { (name, st) ->
            val label = when (st) {
                SourceState.Running -> "$name…"
                is SourceState.Done -> "$name : ${st.hits}"
                is SourceState.Failed -> "$name : échec"
                SourceState.TimedOut -> "$name : délai dépassé"
            }
            AssistChip(onClick = {}, label = { Text(label, style = MaterialTheme.typography.labelSmall) })
        }
    }
}

@Composable
private fun HitRow(hit: MergedHit, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(hit.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Format.size(hit.size), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.width(12.dp))
            Text("${hit.sources} sources", style = MaterialTheme.typography.bodySmall, color = sourceColor(hit.sources))
            Spacer(Modifier.width(12.dp))
            Text(hit.networks.joinToString(" + ") { it.label }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun sourceColor(n: Int) = when {
    n >= 20 -> MaterialTheme.colorScheme.primary
    n >= 3 -> MaterialTheme.colorScheme.onSurface
    else -> MaterialTheme.colorScheme.error
}
