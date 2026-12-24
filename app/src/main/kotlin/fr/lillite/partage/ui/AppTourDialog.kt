package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.nav.AppTour

/** OA-76: the title and the text of each step of [AppTour.STEPS], in the same order. */
private val STEP_TEXTS = listOf(
    R.string.oa_visite_1_titre to R.string.oa_visite_1_texte,
    R.string.oa_visite_2_titre to R.string.oa_visite_2_texte,
    R.string.oa_visite_3_titre to R.string.oa_visite_3_texte,
    R.string.oa_visite_4_titre to R.string.oa_visite_4_texte,
)

/**
 * OA-76: the guided tour of the reorganisation, one step at a time: where a thing is now, with
 * « Y aller ». Shown once (then « Revoir la visite guidée » in Réglages); « Passer » ends it.
 */
@Composable
fun AppTourDialog(vm: MainViewModel) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val last = AppTour.STEPS.size - 1
    val (title, text) = STEP_TEXTS[step.coerceIn(0, last)]
    AlertDialog(
        onDismissRequest = vm::tourDone,
        modifier = Modifier.testTag("visite"),
        title = { Text(stringResource(title)) },
        text = {
            Column {
                Text(stringResource(text))
                Text(
                    stringResource(R.string.oa_visite_etape, step + 1, AppTour.STEPS.size), Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Row {
                TextButton({
                    vm.tourDone()
                    vm.goToTarget(AppTour.STEPS[step])
                }, Modifier.testTag("visite-y-aller")) { Text(stringResource(R.string.oa_y_aller)) }
                if (step < last) {
                    TextButton({ step++ }, Modifier.testTag("visite-suivant")) { Text(stringResource(R.string.oa_visite_suivant)) }
                } else {
                    TextButton(vm::tourDone, Modifier.testTag("visite-fin")) { Text(stringResource(R.string.oa_visite_fin)) }
                }
            }
        },
        dismissButton = { if (step < last) TextButton(vm::tourDone, Modifier.testTag("visite-passer")) { Text(stringResource(R.string.oa_visite_passer)) } },
    )
}
