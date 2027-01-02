package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.nav.AppPlan

/**
 * OA-80: « Plan de l'appli », every page at its single place, computed from the register (never
 * written by hand). Each place folds and unfolds; a tap on a page (or on a place that is a page
 * itself) opens it, a network's page in its tab.
 */
@Composable
fun AppPlanScreen(vm: MainViewModel) {
    val tree = remember { AppPlan.tree() }
    // the top level unfolded, the rest folded; kept on rotation
    var open by rememberSaveable { mutableStateOf(tree.map { it.title }.toSet()) }
    val shown = remember(open) { visible(tree, "", 0, open) }
    LazyColumn(Modifier.fillMaxSize().testTag("plan-appli")) {
        item {
            Text(
                stringResource(R.string.oa_plan_intro), Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(shown, key = { it.key }) { row ->
            PlanRow(row, row.key in open, { open = if (row.key in open) open - row.key else open + row.key }) {
                row.node.open?.let { o -> o.tab?.let { if (it == fr.lillite.partage.Tabs.SETTINGS) vm.openSettings(null) else vm.goTo(it) } ?: o.route?.let { vm.openSettings(it) } }
            }
        }
    }
}

private class PlanLine(val node: AppPlan.Node, val key: String, val depth: Int)

/** The lines on screen: each node, and the children of the unfolded ones. */
private fun visible(nodes: List<AppPlan.Node>, parent: String, depth: Int, open: Set<String>): List<PlanLine> = nodes.flatMap { n ->
    val key = n.key(parent)
    listOf(PlanLine(n, key, depth)) + if (key in open) visible(n.children, key, depth + 1, open) else emptyList()
}

@Composable
private fun PlanRow(row: PlanLine, unfolded: Boolean, fold: () -> Unit, go: () -> Unit) {
    val n = row.node
    val folds = n.children.isNotEmpty()
    val state = if (!folds) "" else stringResource(if (unfolded) R.string.oa_plan_deplie else R.string.oa_plan_replie)
    Row(
        Modifier.fillMaxWidth().padding(start = (16 + 20 * row.depth).dp, end = 8.dp).testTag("plan-" + row.key),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            (if (!folds) "" else if (unfolded) "▾ " else "▸ ") + AppPlan.shownTitle(n, ::shownPageTitle) { appText(it) },
            Modifier.weight(1f)
                .clickable(role = Role.Button) { if (n.open != null) go() else fold() }
                .semantics { if (folds) stateDescription = state }
                .padding(vertical = 12.dp),
            style = if (row.depth == 0) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
        )
        // a place that is also a page: its title opens it, this button folds it
        if (folds && n.open != null) {
            TextButton(fold, Modifier.testTag("plan-plier-" + row.key)) {
                Text(stringResource(if (unfolded) R.string.oa_plan_replier else R.string.oa_plan_deplier))
            }
        }
    }
}
