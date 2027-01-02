package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.FurtherState
import fr.lillite.partage.core.SearchFurther
import fr.lillite.partage.core.SearchSnapshot
import fr.lillite.partage.core.UnifiedSearch
import fr.lillite.partage.i18n.appText
import kotlin.math.roundToInt

/** RS-183: whether « Chercher encore plus » is offered: the search stopped, or waits for the list to be read. */
internal fun furtherOffered(s: SearchSnapshot): Boolean = s.sources.isNotEmpty() && (s.finished || s.hasMore || s.capped) && s.further?.running != true &&
    !(s.capped && s.limit >= UnifiedSearch.MAX_HITS_EVER)

/** RS-192, RS-193: what the last round of « Chercher encore plus » brought, in one or two sentences. */
internal fun furtherText(f: FurtherState): String {
    if (f.running) return appText(R.string.recherche_plus_en_cours, f.found)
    val found = when (f.found) {
        0 -> when {
            f.nothingLeft -> appText(R.string.recherche_plus_rien)
            f.noAnswer -> appText(R.string.recherche_plus_aucune_reponse)
            f.atLimit || f.memoryFull || f.stopped -> null
            else -> appText(R.string.recherche_plus_zero)
        }

        1 -> appText(R.string.recherche_plus_un)

        else -> appText(R.string.recherche_plus_trouves, f.found)
    }
    return listOfNotNull(
        found,
        appText(R.string.recherche_plus_sans_reponse, f.failed).takeIf { f.failed > 0 && !f.noAnswer },
        appText(R.string.recherche_plus_memoire).takeIf { f.memoryFull },
        appText(R.string.recherche_plus_maximum, UnifiedSearch.MAX_HITS_EVER).takeIf { f.atLimit },
        appText(R.string.recherche_plus_pages).takeIf { f.pagesLeft && !f.atLimit && !f.memoryFull },
        appText(R.string.recherche_plus_arretee).takeIf { f.stopped },
    ).joinToString(" ")
}

/**
 * RS-183 to RS-194: « Chercher encore plus » with what it found, above the list and below it
 * ([place]: one tag each). While it runs, the button stops it.
 */
@Composable
internal fun SearchFurtherBar(s: SearchSnapshot, place: String, onMore: () -> Unit, onStop: () -> Unit, modifier: Modifier = Modifier) {
    val f = s.further
    val offered = furtherOffered(s)
    if (f == null && !offered) return
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        if (f != null) Text(furtherText(f), Modifier.testTag("chercher-plus-bilan-$place"), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (f?.running == true) OutlinedButton(onStop, Modifier.testTag("chercher-plus-arreter-$place")) { Text(appText(R.string.recherche_plus_arreter)) }
            else if (offered) FilledTonalButton(onMore, Modifier.testTag("chercher-plus-$place")) { Text(appText(R.string.recherche_plus)) }
        }
    }
}

/** RS-196: how many further requests each source gets at one push. */
@Composable
internal fun FurtherQueriesSetting(value: Int, onChange: (Int) -> Unit) {
    Text(appText(R.string.recherche_plus_reglage, value), Modifier.padding(top = 8.dp))
    Slider(
        value.toFloat(), { v -> v.roundToInt().let { if (it != value) onChange(it) } }, Modifier.testTag("chercher-plus-reglage"),
        valueRange = 1f..SearchFurther.QUERIES_MAX.toFloat(), steps = SearchFurther.QUERIES_MAX - 2,
    )
    Text(appText(R.string.recherche_plus_reglage_aide), style = MaterialTheme.typography.bodySmall)
}
