package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtFileTree
import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.bittorrent.PeerSort
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText

/**
 * The files of a torrent as a tree (lot 1b, LB-1, LB-15, LB-20, LB-28, LB-31), shared by the add
 * window and the detail's Files tab. The screen keeps the state ([FileTreeState]); the tree and
 * its rows are computed off the main thread by [rememberTreeRows] (LB-32).
 */
class FileTreeState {
    var expanded by mutableStateOf(setOf<String>())
    var sort by mutableStateOf(BtFileTree.Sort.TORRENT)
    var query by mutableStateOf("")
    var kinds by mutableStateOf(setOf<BtFileTree.Kind>())
    var asTree by mutableStateOf(true)

    fun toggle(path: String) { expanded = if (path in expanded) expanded - path else expanded + path }
}

/** Search field, kind chips, sort and « Arbre » switch above the list. */
@Composable
fun FileTreeTools(state: FileTreeState, root: BtFileTree.Folder?, modifier: Modifier = Modifier) {
    Column(modifier) {
        OutlinedTextField(
            state.query, { state.query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(appText(R.string.bt_btfiletreeui_filtrer_fichiers)) },
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BtFileTree.Kind.entries.filter { it != BtFileTree.Kind.OTHER }.forEach { k ->
                FilterChip(k in state.kinds, { state.kinds = if (k in state.kinds) state.kinds - k else state.kinds + k }, label = { Text(k.label) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            var open by remember { mutableStateOf(false) }
            androidx.compose.foundation.layout.Box {
                TextButton({ open = true }) { Text(appText(R.string.bt_btfiletreeui_tri, state.sort.label)) }
                DropdownMenu(open, { open = false }) {
                    BtFileTree.Sort.entries.forEach { s -> DropdownMenuItem({ Text(s.label) }, { state.sort = s; open = false }) }
                }
            }
            TextButton({ state.asTree = !state.asTree }) { Text(if (state.asTree) appText(R.string.bt_btfiletreeui_liste_plat) else appText(R.string.bt_btfiletreeui_arbre_dossiers)) }
            if (state.asTree && root != null) {
                TextButton({ state.expanded = if (state.expanded.isEmpty()) BtFileTree.allFolders(root) else emptySet() }) {
                    Text(if (state.expanded.isEmpty()) appText(R.string.bt_btfiletreeui_tout_ouvrir) else appText(R.string.bt_btfiletreeui_tout_fermer))
                }
            }
        }
    }
}

/** The tree of [leaves] and its visible rows, built on a background thread; null until ready. */
@Composable
fun rememberTreeRows(leaves: List<BtFileTree.Leaf>, state: FileTreeState): Pair<BtFileTree.Folder, List<BtFileTree.Row>>? {
    val result by androidx.compose.runtime.produceState<Pair<BtFileTree.Folder, List<BtFileTree.Row>>?>(
        null, leaves, state.expanded, state.sort, state.query, state.kinds,
    ) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val root = BtFileTree.build(leaves)
            root to BtFileTree.rows(root, state.expanded, state.sort, state.query, state.kinds)
        }
    }
    return result
}

/** What a line of the tree can do; null actions are not offered. */
class FileTreeActions(
    val check: (folder: BtFileTree.Folder?, file: BtFileTree.Leaf?, wanted: Boolean) -> Unit,
    val priority: ((folder: BtFileTree.Folder?, file: BtFileTree.Leaf?, FilePriority) -> Unit)? = null,
    /** Extra menu entries of a file (rename, open, share, play) or of a folder (rename). */
    val fileMenu: (@Composable (file: BtFileTree.Leaf, close: () -> Unit) -> Unit)? = null,
    val folderMenu: (@Composable (folder: BtFileTree.Folder, close: () -> Unit) -> Unit)? = null,
    /** Show progress and availability (the detail), or only sizes (the add window). */
    val showProgress: Boolean = false,
)

/** The tree's lines inside the caller's LazyColumn. */
fun LazyListScope.fileTreeRows(rows: List<BtFileTree.Row>, state: FileTreeState, actions: FileTreeActions) {
    items(rows, key = { it.key }) { row -> FileTreeLine(row, state, actions) }
}

@Composable
private fun FileTreeLine(row: BtFileTree.Row, state: FileTreeState, actions: FileTreeActions) {
    val folder = row.folder
    val file = row.file
    val check = when {
        folder != null -> when (folder.check) {
            BtFileTree.Check.ALL -> ToggleableState.On
            BtFileTree.Check.NONE -> ToggleableState.Off
            BtFileTree.Check.SOME -> ToggleableState.Indeterminate
        }

        file!!.priority == FilePriority.SKIP -> ToggleableState.Off

        else -> ToggleableState.On
    }
    val name = folder?.name ?: file!!.name
    val size = folder?.size ?: file!!.size
    val stateText = when (check) {
        ToggleableState.On -> appText(R.string.bt_btfiletreeui_telecharge)
        ToggleableState.Off -> appText(R.string.bt_btfiletreeui_ignore)
        ToggleableState.Indeterminate -> appText(R.string.bt_btfiletreeui_partie)
    }
    Column(Modifier.fillMaxWidth().padding(start = (row.depth * 16).dp, top = 2.dp, bottom = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (folder != null) {
                IconButton({ state.toggle(folder.path) }, Modifier.size(32.dp)) {
                    Icon(
                        if (folder.path in state.expanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight,
                        if (folder.path in state.expanded) appText(R.string.bt_btfiletreeui_fermer_dossier, name) else appText(R.string.bt_btfiletreeui_ouvrir_dossier, name),
                    )
                }
            }
            TriStateCheckbox(
                check, { actions.check(folder, file, check != ToggleableState.On) },
                Modifier.semantics { contentDescription = (if (folder != null) appText(R.string.bt_btfiletreeui_dossier) else appText(R.string.bt_btfiletreeui_fichier)) + name; stateDescription = stateText },
            )
            Column(Modifier.weight(1f).let { if (folder != null) it.clickable { state.toggle(folder.path) } else it }) {
                Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val parts = buildList {
                    if (folder != null) {
                        add("${Format.size(folder.wantedSize)} / ${Format.size(size)}")
                        add(appText(R.string.bt_btfiletreeui_fichier2, folder.all.size))
                    } else {
                        add(if (actions.showProgress) "${Format.size(file!!.done)} / ${Format.size(size)}" else Format.size(size))
                    }
                    if (actions.showProgress) add(appText(R.string.bt_btfiletreeui_text, ((folder?.let { if (it.size <= 0) 1f else it.done.toFloat() / it.size } ?: file!!.progress) * 100).toInt()))
                    // LB-28: copies in the swarm, for a file
                    file?.availability?.takeIf { it >= 0 && actions.showProgress }?.let { add(appText(R.string.bt_btfiletreeui_disponible, "%.0f".format(it))) }
                }
                Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val prio = folder?.priority ?: file?.priority
            var open by remember { mutableStateOf(false) }
            androidx.compose.foundation.layout.Box {
                Text(
                    when {
                        check == ToggleableState.Off -> "…"
                        prio == null -> appText(R.string.bt_btfiletreeui_mixte)
                        else -> prio.label
                    },
                    Modifier.clickable { open = true }.padding(8.dp).semantics { contentDescription = appText(R.string.bt_btfiletreeui_priorite_actions, name) },
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium,
                )
                DropdownMenu(open, { open = false }) {
                    actions.priority?.let { set ->
                        FilePriority.entries.forEach { p -> DropdownMenuItem({ Text(p.label) }, { set(folder, file, p); open = false }) }
                    }
                    if (folder != null) actions.folderMenu?.invoke(folder) { open = false }
                    if (file != null) actions.fileMenu?.invoke(file) { open = false }
                }
            }
        }
        if (actions.showProgress) {
            val p = folder?.let { if (it.size <= 0) 1f else it.done.toFloat() / it.size } ?: file!!.progress
            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(start = 40.dp, top = 2.dp))
        }
    }
}

/** LB-18, LB-19: sort and filter of the peers, and a card per peer with its host name on demand. */
class PeerViewState {
    var by by mutableStateOf(PeerSort.By.ORIGINAL)
    var query by mutableStateOf("")
    var card by mutableStateOf<String?>(null)
}
