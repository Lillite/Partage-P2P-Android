package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.find.FindEntry
import fr.lillite.partage.core.find.FindKind
import fr.lillite.partage.core.find.FindPins
import fr.lillite.partage.find.findPageEntry

/** OA-70, OA-71: a page's line shown at the place the register gives it today (it may have moved). */
internal fun nowPlaced(list: List<FindEntry>): List<FindEntry> =
    FindPins.current(list) { id -> if (id.startsWith("route:")) findPageEntry(id.removePrefix("route:")) else null }

/**
 * OA-70, OA-71: the pinned pages and settings (all of them, or those of the network [scope]) and,
 * with [recents], the pages and settings opened last. A tap opens the line as the universal search
 * does ([open] replaces that, in the search itself); « Gérer » orders the pins (up, down) and unpins them.
 */
@Composable
fun PinsBlock(vm: MainViewModel, scope: String?, recents: Boolean, open: ((FindEntry) -> Unit)? = null) {
    val pinsRaw by vm.pins.collectAsState()
    val recentRaw by vm.recentPages.collectAsState()
    val settings by vm.settings.collectAsState()
    val pins = nowPlaced(pinsRaw).filter { scope == null || it.path.firstOrNull() == scope }
    val recent = if (recents) nowPlaced(recentRaw) else emptyList()
    var managing by rememberSaveable { mutableStateOf(false) }
    fun go(e: FindEntry) {
        // in the search, its own way: the search closes and « Retour » comes back to it
        if (open != null) return open(e)
        if (e.kind == FindKind.SETTING) vm.addRecentPage(e)
        openFound(vm, e, vm::goTo)
    }
    Column(Modifier.fillMaxWidth().testTag(if (scope == null) "epingles" else "epingles-$scope")) {
        if (pins.isNotEmpty()) {
            Header(stringResource(R.string.oa_epingles)) { TextButton({ managing = true }, Modifier.testTag("epingles-gerer")) { Text(stringResource(R.string.oa_epingles_gerer)) } }
            pins.forEach { e -> FoundLine(e, "epingle") { go(e) } }
        }
        if (recents) {
            if (recent.isNotEmpty()) {
                Header(stringResource(R.string.oa_recents)) { TextButton(vm::clearRecentPages, Modifier.testTag("recents-effacer")) { Text(stringResource(R.string.oa_recents_effacer)) } }
                recent.forEach { e -> FoundLine(e, "recent") { go(e) } }
            }
            // the switch shows with something to keep, or to turn back on
            if (recent.isNotEmpty() || settings.openedPagesOff) Row(
                Modifier.fillMaxWidth().switchRow(!settings.openedPagesOff) { vm.setOpenedPagesOff(!it) }.padding(horizontal = 16.dp, vertical = 4.dp).testTag("recents-garder"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.oa_recents_garder), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Switch(!settings.openedPagesOff, null, RowControl)
            }
        }
        if (pins.isNotEmpty() || (recents && recent.isNotEmpty())) HorizontalDivider()
    }
    if (managing) PinsDialog(vm, nowPlaced(pinsRaw)) { managing = false }
}

@Composable
private fun Header(title: String, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        action()
    }
}

@Composable
private fun FoundLine(e: FindEntry, tag: String, open: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 16.dp, vertical = 8.dp).testTag("$tag-${e.id}")) {
        Text(e.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (e.path.isNotEmpty()) {
            Text(e.path.joinToString(" › "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** OA-70: the order of the pins, one up or down at a time (also with TalkBack), and unpinning. */
@Composable
private fun PinsDialog(vm: MainViewModel, pins: List<FindEntry>, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.oa_epingles_gerer)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("epingles-ordre")) {
                if (pins.isEmpty()) Text(stringResource(R.string.oa_epingles_aucun))
                pins.forEachIndexed { i, e ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(e.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        IconButton({ vm.movePin(e.id, -1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.oa_epingles_monter, e.title)) }
                        IconButton({ vm.movePin(e.id, 1) }, enabled = i < pins.size - 1) { Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.oa_epingles_descendre, e.title)) }
                        IconButton({ vm.togglePin(e) }) { Icon(Icons.Default.Delete, stringResource(R.string.oa_epingles_retirer, e.title)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.oa_epingles_fermer)) } },
    )
}

/** OA-70: the star of a page (in its title bar), to pin or unpin it. */
@Composable
fun PinStar(vm: MainViewModel, route: String) {
    val entry = findPageEntry(route) ?: return
    val pins by vm.pins.collectAsState()
    val pinned = pins.any { it.id == entry.id }
    IconButton({ vm.togglePin(entry) }, Modifier.testTag("epingler-page")) {
        Icon(
            if (pinned) Icons.Default.Star else Icons.Default.StarBorder,
            stringResource(if (pinned) R.string.oa_desepingler else R.string.oa_epingler),
        )
    }
}
