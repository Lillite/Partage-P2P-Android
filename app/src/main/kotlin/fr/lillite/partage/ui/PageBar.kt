package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.Display
import fr.lillite.partage.Tabs

/** The icon of a page, in the bar, the rail and the « Plus » panel. */
fun pageIcon(id: String): ImageVector = when (id) {
    Tabs.HOME -> Icons.Default.Home
    Tabs.SEARCH -> Icons.Default.Search
    Tabs.FEED -> Icons.Default.RssFeed
    Tabs.TORRENTS -> Icons.Default.Download
    Tabs.EMULE -> Icons.Default.Hub
    Tabs.FILES -> Icons.Default.Folder
    Tabs.TRANSFERS -> Icons.Default.SwapVert
    else -> Icons.Default.Settings
}

@Composable
private fun PageIcon(id: String, badge: Int) {
    BadgedBox(badge = { if (badge > 0) Badge { Text(badgeText(badge)) } }) { Icon(pageIcon(id), null) }
}

private fun badgeText(n: Int) = if (n > 99) "99+" else n.toString()

/** AF-9: the label of a bar item, or none when « Libellés de la barre du bas » is « Jamais ». */
@Composable
private fun barLabel(text: String): (@Composable () -> Unit)? =
    if (Display.showLabel(LocalDisplay.current, selected = true)) { { Text(text, maxLines = 1) } } else null

/** AF-9, AF-26: without a label, TalkBack still says the page's name. */
@Composable
private fun Modifier.barLabelSemantics(text: String): Modifier =
    if (Display.showLabel(LocalDisplay.current, selected = true)) this else semantics { contentDescription = text }

/**
 * The bottom bar (BB-1): the five chosen pages, then the fixed « Plus » button, whose badge
 * adds up the badges of the pages it holds. « Plus » looks selected while one of its pages is shown.
 */
@Composable
fun PageBar(order: List<String>, current: String, badge: (String) -> Int, open: (String) -> Unit, openMore: () -> Unit) {
    val bar = Tabs.bar(order)
    val more = Tabs.more(order)
    val look = LocalDisplay.current
    NavigationBar(Modifier.testTag("navigation")) {
        bar.forEach { id ->
            NavigationBarItem(
                current == id, { open(id) }, { PageIcon(id, badge(id)) }, Modifier.barLabelSemantics(Tabs.label(id)),
                label = barLabel(Tabs.label(id)), alwaysShowLabel = Display.showLabel(look, selected = false),
            )
        }
        NavigationBarItem(
            current in more, openMore,
            { BadgedBox(badge = { Tabs.moreBadge(order, badge).let { if (it > 0) Badge { Text(badgeText(it)) } } }) { Icon(Icons.Default.MoreHoriz, null) } },
            Modifier.barLabelSemantics("Plus"),
            label = barLabel("Plus"), alwaysShowLabel = Display.showLabel(look, selected = false),
        )
    }
}

/** On a tablet or a wide screen (BB-7): a side rail showing every page, no « Plus » needed. */
@Composable
fun PageRail(order: List<String>, current: String, badge: (String) -> Int, open: (String) -> Unit, customize: () -> Unit) {
    NavigationRail(Modifier.testTag("navigation").verticalScroll(rememberScrollState())) {
        Tabs.order(order).forEach { id ->
            NavigationRailItem(
                current == id, { open(id) }, { PageIcon(id, badge(id)) }, Modifier.barLabelSemantics(Tabs.label(id)),
                label = barLabel(Tabs.label(id)), alwaysShowLabel = Display.showLabel(LocalDisplay.current, selected = false),
            )
        }
        NavigationRailItem(
            false, customize, { Icon(Icons.Default.DragHandle, null) }, Modifier.barLabelSemantics("Ordre"),
            label = barLabel("Ordre"), alwaysShowLabel = Display.showLabel(LocalDisplay.current, selected = false),
        )
    }
}

/**
 * The « Plus » panel (BB-2): every page that is not in the bar, as a grid of icons with their
 * badge, and the way to choose the bar. Pages added later land here by themselves.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MorePages(order: List<String>, current: String, badge: (String) -> Int, open: (String) -> Unit, customize: () -> Unit, close: () -> Unit) {
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding()) {
            Text("Autres pages", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            val more = Tabs.more(order)
            // rows of four tiles: the panel grows with the pages, nothing hidden behind an inner scroll
            more.chunked(4).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { id ->
                        val selected = id == current
                        Surface(
                            Modifier.weight(1f).padding(4.dp).clickable { open(id); close() },
                            shape = MaterialTheme.shapes.medium,
                            color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Column(Modifier.padding(vertical = 14.dp, horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                PageIcon(id, badge(id))
                                Spacer(Modifier.height(6.dp))
                                Text(Tabs.label(id), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            }
                        }
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (more.isEmpty()) Text("Toutes les pages sont dans la barre.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            OutlinedButton({ close(); customize() }, Modifier.fillMaxWidth()) {
                Icon(Icons.Default.DragHandle, null)
                Text("  Personnaliser la barre")
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * Chooses the five pages of the bar and their order (BB-3, BB-4): drag a page by its handle,
 * or move it with Monter / Descendre. The first five are the bar, the others go behind
 * « Plus » ; there are always five, so the bar can never be left empty.
 */
@Composable
fun PageBarDialog(current: List<String>, save: (List<String>) -> Unit, close: () -> Unit) {
    var order by rememberSaveable { mutableStateOf(Tabs.order(current)) }
    val rowHeight = 52.dp
    val headerHeight = 36.dp
    val rowPx = with(LocalDensity.current) { rowHeight.toPx() }
    val headerPx = with(LocalDensity.current) { headerHeight.toPx() }
    // where a row stands: the « Dans « Plus » » header sits between the bar's rows and the others
    fun top(index: Int) = index * rowPx + if (index >= Tabs.BAR) headerPx else 0f
    var dragged by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    fun move(from: Int, to: Int) { order = Tabs.move(order, from, to) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Barre du bas") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Les ${Tabs.BAR} premières pages sont dans la barre ; les autres sont dans « Plus ». Fais glisser une page par sa poignée, ou utilise les flèches.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text("Dans la barre", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                order.forEachIndexed { i, id ->
                    if (i == Tabs.BAR) {
                        Column(Modifier.fillMaxWidth().height(headerHeight), verticalArrangement = Arrangement.Center) {
                            HorizontalDivider()
                            Spacer(Modifier.height(4.dp))
                            Text("Dans « Plus »", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    key(id) {
                        val lifted = dragged == id
                        Row(
                            Modifier.fillMaxWidth().height(rowHeight)
                                .graphicsLayer { translationY = if (lifted) offset else 0f; shadowElevation = if (lifted) 8f else 0f },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                Icons.Default.DragHandle, "Faire glisser",
                                Modifier.size(32.dp).pointerInput(id) {
                                    detectDragGestures(
                                        onDragStart = { dragged = id; offset = 0f },
                                        onDragEnd = { dragged = null; offset = 0f },
                                        onDragCancel = { dragged = null; offset = 0f },
                                    ) { change, delta ->
                                        change.consume()
                                        offset += delta.y
                                        val at = order.indexOf(id)
                                        // the row is laid out at its new place: take off the real jump, header included
                                        // and swap at half that jump, so the row never flips back and forth
                                        val down = if (at < order.size - 1) top(at + 1) - top(at) else Float.MAX_VALUE
                                        val up = if (at > 0) top(at) - top(at - 1) else Float.MAX_VALUE
                                        if (offset > down / 2) { move(at, at + 1); offset -= down }
                                        else if (offset < -up / 2) { move(at, at - 1); offset += up }
                                    }
                                },
                            )
                            Icon(pageIcon(id), null)
                            Text(Tabs.label(id), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            IconButton({ move(i, i - 1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Monter") }
                            IconButton({ move(i, i + 1) }, enabled = i < order.size - 1) { Icon(Icons.Default.KeyboardArrowDown, "Descendre") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ save(order); close() }) { Text("Enregistrer") } },
        dismissButton = {
            Row {
                TextButton({ order = Tabs.ALL }) { Text("Par défaut") }
                TextButton(close) { Text("Annuler") }
            }
        },
    )
}
