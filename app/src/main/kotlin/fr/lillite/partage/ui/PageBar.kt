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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Remove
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
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.Display
import fr.lillite.partage.Tabs
import fr.lillite.partage.i18n.appText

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
 * The bottom bar (BB-1, OA-10): the chosen pages (1 to 5), then the fixed « Plus » button, whose
 * badge adds up the badges of the pages it holds. « Plus » looks selected while one of its pages
 * is shown. The Accueil's badge gains those of its pages left outside the bar (OA-14).
 */
@Composable
fun PageBar(order: List<String>, size: Int, current: String, badge: (String) -> Int, open: (String) -> Unit, openMore: () -> Unit) {
    val bar = Tabs.bar(order, size)
    val more = Tabs.more(order, size)
    val look = LocalDisplay.current
    NavigationBar(Modifier.testTag("navigation")) {
        bar.forEach { id ->
            val n = if (id == Tabs.HOME) Tabs.homeBadge(order, badge, size) else badge(id)
            NavigationBarItem(
                current == id, { open(id) }, { PageIcon(id, n) }, Modifier.barLabelSemantics(shownTabLabel(id)),
                label = barLabel(shownTabLabel(id)), alwaysShowLabel = Display.showLabel(look, selected = false),
            )
        }
        NavigationBarItem(
            current in more, openMore,
            { BadgedBox(badge = { Tabs.moreBadge(order, badge, size).let { if (it > 0) Badge { Text(badgeText(it)) } } }) { Icon(Icons.Default.MoreHoriz, null) } },
            Modifier.barLabelSemantics(appText(R.string.ux_pagebar_plus)),
            label = barLabel(appText(R.string.ux_pagebar_plus)), alwaysShowLabel = Display.showLabel(look, selected = false),
        )
    }
}

/**
 * On a tablet or a wide screen (BB-7, OA-15): a side rail with the bar's pages and « Plus », like
 * the bar; with [all] (« Tout afficher dans le rail »), every page as before.
 */
@Composable
fun PageRail(
    order: List<String>, size: Int, all: Boolean, current: String, badge: (String) -> Int,
    open: (String) -> Unit, openMore: () -> Unit, customize: () -> Unit,
) {
    val look = LocalDisplay.current
    NavigationRail(Modifier.testTag("navigation").verticalScroll(rememberScrollState())) {
        (if (all) Tabs.order(order) else Tabs.bar(order, size)).forEach { id ->
            val n = if (id == Tabs.HOME && !all) Tabs.homeBadge(order, badge, size) else badge(id)
            NavigationRailItem(
                current == id, { open(id) }, { PageIcon(id, n) }, Modifier.barLabelSemantics(shownTabLabel(id)),
                label = barLabel(shownTabLabel(id)), alwaysShowLabel = Display.showLabel(look, selected = false),
            )
        }
        if (!all) {
            val more = Tabs.more(order, size)
            NavigationRailItem(
                current in more, openMore,
                { BadgedBox(badge = { Tabs.moreBadge(order, badge, size).let { if (it > 0) Badge { Text(badgeText(it)) } } }) { Icon(Icons.Default.MoreHoriz, null) } },
                Modifier.barLabelSemantics(appText(R.string.ux_pagebar_plus)),
                label = barLabel(appText(R.string.ux_pagebar_plus)), alwaysShowLabel = Display.showLabel(look, selected = false),
            )
        }
        NavigationRailItem(
            false, customize, { Icon(Icons.Default.DragHandle, null) }, Modifier.barLabelSemantics(appText(R.string.ux_pagebar_ordre)),
            label = barLabel(appText(R.string.ux_pagebar_ordre)), alwaysShowLabel = Display.showLabel(look, selected = false),
        )
    }
}

/**
 * GE-4: on a very wide window (Tabs.useDrawer), a permanent navigation drawer with the same pages
 * as the rail, their badges, « Plus » and « Ordre de la barre », names always written in full.
 */
@Composable
fun PageDrawer(
    order: List<String>, size: Int, all: Boolean, current: String, badge: (String) -> Int,
    open: (String) -> Unit, openMore: () -> Unit, customize: () -> Unit,
) {
    val padding = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
    // the sheet fills the window's height; only its content scrolls (a scrolled sheet would stop under its last line)
    PermanentDrawerSheet(Modifier.width(240.dp).testTag("navigation")) {
        // « tiroir »: what tells the drawer from the rail in the tests (both are « navigation »)
        Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup().testTag("tiroir")) {
            Spacer(Modifier.height(12.dp))
            (if (all) Tabs.order(order) else Tabs.bar(order, size)).forEach { id ->
                val n = if (id == Tabs.HOME && !all) Tabs.homeBadge(order, badge, size) else badge(id)
                NavigationDrawerItem(
                    label = { Text(shownTabLabel(id)) }, selected = current == id, onClick = { open(id) },
                    icon = { PageIcon(id, n) }, modifier = padding,
                )
            }
            if (!all) {
                val more = Tabs.more(order, size)
                val n = Tabs.moreBadge(order, badge, size)
                NavigationDrawerItem(
                    label = { Text(appText(R.string.ux_pagebar_plus)) }, selected = current in more, onClick = openMore,
                    icon = { Icon(Icons.Default.MoreHoriz, null) }, badge = { if (n > 0) Badge { Text(badgeText(n)) } }, modifier = padding,
                )
            }
            NavigationDrawerItem(
                label = { Text(appText(R.string.ux_pagebar_ordre)) }, selected = false, onClick = customize,
                icon = { Icon(Icons.Default.DragHandle, null) }, modifier = padding,
            )
        }
    }
}

/** Lot L9: a page's name in the app's language ([Tabs.label] stays French for the journal). */
internal fun shownTabLabel(id: String): String = appText(Tabs.labelRes(id))

/**
 * The « Plus » panel (BB-2): every page that is not in the bar, as a grid of icons with their
 * badge, and the way to choose the bar. Pages added later land here by themselves.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MorePages(order: List<String>, size: Int, current: String, badge: (String) -> Int, open: (String) -> Unit, customize: () -> Unit, close: () -> Unit) {
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding()) {
            Text(appText(R.string.ux_pagebar_autres_pages), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            val more = Tabs.more(order, size)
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
                                PageIcon(id, if (id == Tabs.HOME) Tabs.homeBadge(order, badge, size) else badge(id))
                                Spacer(Modifier.height(6.dp))
                                Text(shownTabLabel(id), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            }
                        }
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (more.isEmpty()) Text(appText(R.string.ux_pagebar_toutes_pages_sont), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            OutlinedButton({ close(); customize() }, Modifier.fillMaxWidth()) {
                Icon(Icons.Default.DragHandle, null)
                Text(appText(R.string.ux_pagebar_personnaliser_barre))
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * Chooses the pages of the bar, how many (1 to 5, OA-10) and their order (BB-3, BB-4): drag a page
 * by its handle, or move it with Monter / Descendre. The first ones are the bar; the others go
 * behind « Plus », except the pages the Accueil opens (OA-25), marked « sur l'Accueil », which can
 * still be put in the bar. The bar never has fewer than one page. On a wide screen, the rail can
 * show every page (OA-15).
 */
@Composable
fun PageBarDialog(
    current: List<String>, currentSize: Int, railAll: Boolean,
    save: (order: List<String>, size: Int, railAll: Boolean) -> Unit, close: () -> Unit,
) {
    var order by rememberSaveable { mutableStateOf(Tabs.order(current)) }
    var size by rememberSaveable { mutableIntStateOf(Tabs.size(currentSize)) }
    var rail by rememberSaveable { mutableStateOf(railAll) }
    val rowHeight = 52.dp
    val headerHeight = 36.dp
    val rowPx = with(LocalDensity.current) { rowHeight.toPx() }
    val headerPx = with(LocalDensity.current) { headerHeight.toPx() }

    // where a row stands: the « Hors de la barre » header sits between the bar's rows and the others
    fun top(index: Int) = index * rowPx + if (index >= size) headerPx else 0f
    var dragged by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    fun move(from: Int, to: Int) { order = Tabs.move(order, from, to) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.ux_pagebar_barre_bas)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    androidx.compose.ui.res.pluralStringResource(R.plurals.oa_barre_explication, size, size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                // OA-10: from one page to five in the bar
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.oa_barre_taille, size), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    IconButton({ size = Tabs.size(size - 1) }, Modifier.testTag("barre-moins"), enabled = size > 1) {
                        Icon(Icons.Default.Remove, stringResource(R.string.oa_barre_moins))
                    }
                    IconButton({ size = Tabs.size(size + 1) }, Modifier.testTag("barre-plus"), enabled = size < Tabs.BAR) {
                        Icon(Icons.Default.Add, stringResource(R.string.oa_barre_plus))
                    }
                }
                Text(appText(R.string.ux_pagebar_barre), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                order.forEachIndexed { i, id ->
                    if (i == size) {
                        Column(Modifier.fillMaxWidth().height(headerHeight), verticalArrangement = Arrangement.Center) {
                            HorizontalDivider()
                            Spacer(Modifier.height(4.dp))
                            Text(stringResource(R.string.oa_barre_hors), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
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
                                Icons.Default.DragHandle, appText(R.string.ux_pagebar_faire_glisser),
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
                            // one line (rows have a fixed height for the drag): the name, then where it is found
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                Text(shownTabLabel(id), Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                // OA-25: where a page outside the bar is found
                                if (i >= size) {
                                    Text(
                                        " · " + stringResource(if (id in Tabs.ON_HOME) R.string.oa_sur_accueil else R.string.oa_dans_plus),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            IconButton({ move(i, i - 1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, appText(R.string.ux_pagebar_monter)) }
                            IconButton({ move(i, i + 1) }, enabled = i < order.size - 1) { Icon(Icons.Default.KeyboardArrowDown, appText(R.string.ux_pagebar_descendre)) }
                        }
                    }
                }
                // OA-15: on a tablet or a wide screen, the rail can show every page
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().switchRow(rail) { rail = it }.padding(top = 4.dp).testTag("rail-tout"), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.oa_rail_tout), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(rail, null, RowControl)
                }
            }
        },
        confirmButton = { TextButton({ save(order, size, rail); close() }) { Text(appText(R.string.ux_emuleschedule_enregistrer)) } },
        dismissButton = {
            Row {
                TextButton({ order = Tabs.ALL; size = Tabs.DEFAULT_BAR; rail = false }) { Text(appText(R.string.ux_pagebar_defaut)) }
                TextButton(close) { Text(appText(R.string.ux_emuleschedule_annuler)) }
            }
        },
    )
}
