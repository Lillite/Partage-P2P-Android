@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.ExactMatch
import fr.lillite.partage.core.ExactMode
import fr.lillite.partage.core.ExactSearch
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.search.NameFilter
import fr.lillite.partage.core.search.ReleaseCriteria
import fr.lillite.partage.i18n.appPlural
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * OE-53, OE-54, OE-55: the « Exacte » chip under the search field, on or off at each search, and its
 * menu (how exact, accents, case, on at start). [forWorks] offers « same title » (OE-65) too.
 */
@Composable
internal fun ExactChip(vm: MainViewModel, forWorks: Boolean = true) {
    val on by vm.exactOn.collectAsState()
    val settings by vm.settings.collectAsState()
    val stored = ExactSearch.of(settings.exactKind) ?: ExactSearch()
    // « same title » is for works: elsewhere the search runs as « exact phrase », and the menu says so
    val kind = if (!forWorks && stored.mode == ExactMode.SAME_TITLE) stored.copy(mode = ExactMode.PHRASE) else stored
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilterChip(
            on, { vm.setExactOn(!on) },
            label = { Text(appText(R.string.oe_exacte)) },
            modifier = Modifier.testTag("puce-exacte"),
            trailingIcon = {
                Icon(Icons.Default.ArrowDropDown, appText(R.string.oe_exacte_options), Modifier.testTag("menu-exacte").clickable { menu = true })
            },
        )
        DropdownMenu(menu, { menu = false }) {
            ExactModeItem(appText(R.string.oe_exacte_suite), appText(R.string.oe_exacte_suite_aide), kind.mode == ExactMode.PHRASE) {
                vm.setExactKind(kind.copy(mode = ExactMode.PHRASE))
                vm.setExactOn(true)
            }
            ExactModeItem(appText(R.string.oe_exacte_tous), appText(R.string.oe_exacte_tous_aide), kind.mode == ExactMode.ALL_WORDS) {
                vm.setExactKind(kind.copy(mode = ExactMode.ALL_WORDS))
                vm.setExactOn(true)
            }
            if (forWorks) ExactModeItem(appText(R.string.oe_exacte_titre), appText(R.string.oe_exacte_titre_aide), kind.mode == ExactMode.SAME_TITLE) {
                vm.setExactKind(kind.copy(mode = ExactMode.SAME_TITLE))
                vm.setExactOn(true)
            }
            ExactCheckItem(appText(R.string.oe_exacte_accents), kind.accents) { vm.setExactKind(kind.copy(accents = it)) }
            ExactCheckItem(appText(R.string.oe_exacte_majuscules), kind.caseSensitive) { vm.setExactKind(kind.copy(caseSensitive = it)) }
            ExactCheckItem(appText(R.string.oe_exacte_defaut), settings.exactDefault) { vm.setExactDefault(it) }
            Text(appText(R.string.oe_exacte_mots_entiers), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ExactModeItem(label: String, help: String, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column {
                Text(label)
                Text(help, style = MaterialTheme.typography.bodySmall)
            }
        },
        onClick = onClick,
        leadingIcon = { RadioButton(selected, null) },
    )
}

@Composable
private fun ExactCheckItem(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    DropdownMenuItem(text = { Text(label) }, onClick = { onChange(!checked) }, leadingIcon = { Checkbox(checked, null) })
}

/**
 * What a search tab shows of its results, on top of the panel's filters: the exact search (OE-57, unless
 * shown again with « Les voir », OE-60), the languages of the files (OE-51) and the names filter (OE-66).
 * Null when none applies (every result shown, as before).
 */
internal fun tabKeeps(tab: MainViewModel.SearchTab?, names: NameFilter?): ((MergedHit) -> Boolean)? {
    val q = tab?.query?.takeIf { it.exact != null && !tab.exactOff }
    val langs = tab?.fileLanguages.orEmpty()
    val n = names?.takeIf { it.active }
    if (q == null && langs.isEmpty() && n == null) return null
    return { h -> (q == null || ExactMatch.keeps(h.title, q)) && ReleaseCriteria.anyLanguage(h.title, langs) && (n == null || n.keeps(h.title)) }
}

/** Both filters of the screen, one after the other: [a] then [b] (null: none). */
internal fun both(a: ((MergedHit) -> Boolean)?, b: ((MergedHit) -> Boolean)?): ((MergedHit) -> Boolean)? = when {
    a == null -> b
    b == null -> a
    else -> { h -> a(h) && b(h) }
}

/**
 * OE-60: « N résultats écartés » for an exact search, with « Les voir » / « Les cacher de nouveau »
 * (on the spot, no new request) and, for a work, « Relancer avec tous les titres ».
 */
@Composable
internal fun ExactHiddenLine(vm: MainViewModel, tab: MainViewModel.SearchTab, hits: List<MergedHit>) {
    val q = tab.query.takeIf { it.exact != null } ?: return
    // counted off the main thread: thousands of names may be checked
    val hidden by produceState(0, tab.id, hits, q) { value = withContext(Dispatchers.Default) { ExactMatch.hidden(hits.map { it.title }, q) } }
    if (hidden == 0 && tab.work == null) return
    FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.Center) {
        if (hidden > 0) {
            Text(appPlural(R.plurals.oe_pl_ecartes, hidden), Modifier.align(Alignment.CenterVertically).testTag("exacte-ecartes"), style = MaterialTheme.typography.bodySmall)
            TextButton({ vm.setTabExactOff(tab.id, !tab.exactOff) }, Modifier.testTag("exacte-voir")) {
                Text(appText(if (tab.exactOff) R.string.oe_exacte_cacher else R.string.oe_exacte_voir))
            }
        }
        if (tab.work != null) TextButton({ vm.searchWorkAgainWithAllTitles(tab) }, Modifier.testTag("exacte-tous-titres")) { Text(appText(R.string.oe_exacte_tous_titres)) }
    }
}
