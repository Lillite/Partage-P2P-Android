package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.lillite.partage.EmuleSettings
import fr.lillite.partage.EmuleSettingsCatalog
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText

/** What the lines of Réglages › eMule need for their help (EM-34) and their marks (EM-35). */
class EmuleHelp(val settings: EmuleSettings, val recommended: EmuleSettings, val expert: Boolean) {
    val differing: Set<String> = if (expert) EmuleSettingsCatalog.differing(settings, recommended) else emptySet()
}

/** Null outside Réglages › eMule: the lines then have no help nor mark. */
val LocalEmuleHelp = staticCompositionLocalOf<EmuleHelp?> { null }

/** Help of one line: [open] (null when the line has no entry) and whether it shows the mark. */
class LineHelp(val open: (() -> Unit)?, val marked: Boolean)

/** EM-34, EM-35: the help of the line titled [title], with its dialog. */
@Composable
fun settingHelp(title: String): LineHelp {
    val ctx = LocalEmuleHelp.current ?: return LineHelp(null, false)
    // lot L3: a line shown in English finds its entries by its French title
    val entries = remember(title) { EmuleSettingsCatalog.forScreen(EmuleScreenTitles.french(title)) }
    if (entries.isEmpty()) return LineHelp(null, false)
    var shown by remember { mutableStateOf(false) }
    if (shown) SettingHelpDialog(title, entries, ctx) { shown = false }
    val marked = entries.any { it.key in ctx.differing }
    return LineHelp({ shown = true }, marked)
}

/** The title of a line, with a discreet dot when it differs from the recommended value (EM-35). */
@Composable
fun TitleWithMark(title: String, marked: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (marked) {
            Text(
                "● ",
                Modifier.semantics { contentDescription = appText(R.string.emule_aide_different) },
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall,
            )
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun SettingHelpDialog(title: String, entries: List<EmuleSettingsCatalog.Entry>, ctx: EmuleHelp, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                entries.forEach { en ->
                    if (entries.size > 1) Text(en.shownLabel, Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                    Text(en.shownHelp, style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.emule_aide_valeur_actuelle, EmuleSettingsCatalog.value(en.key, ctx.settings)), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
                    when (en.kind) {
                        EmuleSettingsCatalog.Kind.TECHNICAL -> Text(
                            stringResource(R.string.emule_aide_valeur_conseillee, EmuleSettingsCatalog.value(en.key, ctx.recommended)),
                            style = MaterialTheme.typography.bodySmall,
                        )

                        else -> Text(
                            stringResource(R.string.emule_aide_personnel),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.emule_aide_compris)) } },
    )
}

/** EM-30, EM-31: what « Réglages recommandés » changes, before applying it. */
@Composable
fun RecommendedDialog(vm: MainViewModel, close: () -> Unit) {
    val changes = remember { vm.emuleRecommendedChanges() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.emule_aide_recommandes)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                if (changes.isEmpty()) {
                    Text(stringResource(R.string.emule_aide_rien))
                } else {
                    Text(
                        stringResource(R.string.emule_aide_explication),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    changes.forEach { c ->
                        Text(stringResource(R.string.emule_aide_changement, EmuleSettingsCatalog.entry(c.key)?.shownLabel ?: c.label, c.before, c.after), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            if (changes.isEmpty()) TextButton(close) { Text(stringResource(R.string.emule_aide_fermer)) }
            else TextButton({ vm.applyEmuleRecommended(); close() }) { Text(stringResource(R.string.emule_aide_appliquer)) }
        },
        dismissButton = { if (changes.isNotEmpty()) TextButton(close) { Text(stringResource(R.string.emule_aide_annuler)) } },
    )
}
