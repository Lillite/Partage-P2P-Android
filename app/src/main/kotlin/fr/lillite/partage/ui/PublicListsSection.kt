package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.index.ListCatalog

/**
 * RS-100, RS-108: the lists of the catalogue, each with what it holds, its size, its date and
 * the room it takes, and a button that gets it. The backups of closed sites are apart, under
 * their own heading, as the maintainer chose (30 Dec. 2026).
 */
@Composable
internal fun PublicListsSection(vm: MainViewModel, running: String?, skip: Set<String> = emptySet()) {
    val c = vm.publicLists.let { all -> all.copy(lists = all.lists.filter { it.id !in skip }) }
    Text(stringResource(R.string.listes_publiques_titre), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.listes_publiques_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    c.public.forEach { PublicList(vm, it, running) }
    // RS-101: Internet Archive, harvested by collections rather than downloaded as one list
    ArchiveHarvestSection(vm, running)
    InstanceSection(vm, running)
    if (c.closed.isNotEmpty()) {
        Text(stringResource(R.string.listes_publiques_fermes), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.listes_publiques_fermes_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        c.closed.forEach { PublicList(vm, it, running) }
    }
}

@Composable
private fun PublicList(vm: MainViewModel, e: ListCatalog.Entry, running: String?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("liste-publique-${e.id}"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(e.name, style = MaterialTheme.typography.bodyMedium)
            // the same rule as every text of the app (French resources kept for an unsupported language)
            val french = stringResource(R.string.listes_publiques_langue) == "fr"
            Text(if (french) e.about else e.aboutEn ?: e.about, style = MaterialTheme.typography.bodySmall)
            Text(details(e, french), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val label = stringResource(if (e.direct) R.string.listes_publiques_importer else R.string.listes_publiques_telecharger)
        val description = "$label : ${e.name}"
        OutlinedButton(
            onClick = { vm.getPublicList(e) },
            // a list read as it arrives waits for the import under way; one sent by BitTorrent does not
            enabled = !e.direct || running == null,
            modifier = Modifier.semantics { contentDescription = description },
        ) { Text(label) }
    }
}

/** Format, torrents, size, date and the room the torrents take in the index (RS-99 cost per torrent). */
@Composable
private fun details(e: ListCatalog.Entry, french: Boolean): String = listOfNotNull(
    (if (french) e.format else e.formatEn ?: e.format).takeIf { it.isNotEmpty() },
    e.torrents?.let { stringResource(R.string.listes_publiques_torrents, Format.count(it)) },
    e.bytes?.let { stringResource(R.string.listes_publiques_taille, Format.size(it)) },
    e.date?.let { stringResource(R.string.listes_publiques_date, it) },
    if (french) e.updated else e.updatedEn ?: e.updated,
    e.torrents?.let { stringResource(R.string.listes_publiques_place, Format.size(it * fr.lillite.partage.core.index.ImportSpace.BYTES_PER_TORRENT)) },
).joinToString(" · ")
