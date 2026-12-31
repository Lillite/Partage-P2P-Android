@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.TitleChoice
import fr.lillite.partage.core.TitleLanguages
import fr.lillite.partage.i18n.appText

/** OE-46: the name of a title's language, in the app's language (« japonais », « romaji », « langue inconnue »). */
internal fun languageName(key: String): String = when {
    key == TitleLanguages.UNKNOWN -> appText(R.string.oe_langue_inconnue)
    key == TitleLanguages.ROMAJI -> appText(R.string.oe_langue_romaji)
    TitleLanguages.special(key) -> appText(R.string.oe_langue_transcription)
    else -> TitleLanguages.label(key, java.util.Locale.getDefault().language) ?: key
}

/** OE-46: what a title chip says after the title: its language, and for a derived form the title it comes from. */
internal fun titleNote(c: TitleChoice): String =
    languageName(c.lang) + (c.from?.let { " · " + appText(R.string.oe_langue_derivee, it) } ?: "")

/** The languages of [choices], in their order, each with its number of titles. */
internal fun languagesOf(choices: List<TitleChoice>): List<Pair<String, Int>> =
    choices.groupingBy { it.lang }.eachCount().let { counts -> choices.map { it.lang }.distinct().map { it to counts.getValue(it) } }

/** The languages whose titles are all ticked (OE-47): what « Garder ce choix » keeps and the files filter uses. */
internal fun tickedLanguages(choices: List<TitleChoice>, ticked: Set<String>): List<String> =
    languagesOf(choices).map { it.first }.filter { l -> choices.filter { it.lang == l }.all { it.text in ticked } }

/**
 * OE-47 to OE-51: « Langues de recherche » on a work's card. One chip per language of the titles (with
 * its number of titles), « Toutes », « Aucune », « VO »; a language ticks or unticks all its titles, the
 * titles stay ticked one by one after. Under it: keep the choice as the default (OE-49) and the files
 * filter in these languages (OE-51).
 */
@Composable
internal fun WorkLanguagesRow(
    choices: List<TitleChoice>,
    ticked: Set<String>,
    originalLanguage: String?,
    fileLanguages: Boolean,
    onTicked: (Set<String>) -> Unit,
    onFileLanguages: (Boolean) -> Unit,
    onKeep: (List<String>) -> Unit,
) {
    val langs = languagesOf(choices)
    val vo = originalLanguage?.let { TitleLanguages.key(it) }?.takeIf { l -> l.isNotEmpty() && langs.any { it.first == l } }
    var kept by remember(choices) { mutableStateOf(false) }
    Column(Modifier.padding(top = 8.dp)) {
        Text(appText(R.string.oe_langues_recherche), style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(ticked.containsAll(choices.map { it.text }), { onTicked(choices.map { it.text }.toSet()) },
                label = { Text(appText(R.string.oe_langue_toutes)) }, modifier = Modifier.testTag("langue-toutes"),
            )
            FilterChip(ticked.none { t -> choices.any { it.text == t } }, { onTicked(emptySet()) },
                label = { Text(appText(R.string.oe_langue_aucune)) }, modifier = Modifier.testTag("langue-aucune"),
            )
            if (vo != null) {
                val voTitles = choices.filter { it.lang == vo }.map { it.text }.toSet()
                FilterChip(ticked == voTitles, { onTicked(voTitles) }, label = { Text(appText(R.string.oe_langue_vo)) }, modifier = Modifier.testTag("langue-vo"))
            }
            langs.forEach { (l, n) ->
                val mine = choices.filter { it.lang == l }.map { it.text }
                val all = ticked.containsAll(mine)
                FilterChip(all, { onTicked(if (all) ticked - mine.toSet() else ticked + mine) },
                    label = { Text(appText(R.string.oe_langue_compte, languageName(l), n)) }, modifier = Modifier.testTag("langue-$l"),
                )
            }
        }
        if (ticked.none { t -> choices.any { it.text == t } }) Text(appText(R.string.oe_langue_aucune_titre), style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(fileLanguages, onFileLanguages, Modifier.testTag("langue-fichiers").named(appText(R.string.oe_langue_fichiers)))
            Text(appText(R.string.oe_langue_fichiers), style = MaterialTheme.typography.bodySmall)
        }
        if (fileLanguages) Text(appText(R.string.oe_langue_fichiers_aide), style = MaterialTheme.typography.bodySmall)
        TextButton(
            {
                onKeep(tickedLanguages(choices, ticked))
                kept = true
            },
            Modifier.testTag("langue-garder"),
        ) {
            Text(appText(if (kept) R.string.oe_langue_gardee else R.string.oe_langue_garder))
        }
    }
}

/** The languages offered by the setting (OE-49): those titles are most often given in. */
internal val SETTING_LANGUAGES = listOf(
    "fr", "en", "ja", TitleLanguages.ROMAJI, "ko", "zh-hans", "zh-hant", "es", "pt", "it", "de", "ru", "ar", "nl", "pl", "tr", "sv", "hi", "th", "vi",
)

/**
 * OE-49: « Langues de recherche des œuvres » in the settings of the works: the languages ticked, in the
 * order they come first on each card (moved up with a button: no drag, readable by TalkBack), and the
 * others under them. None ticked: every language, as before.
 */
@Composable
internal fun WorkLanguagesSetting(current: List<String>, onChange: (List<String>) -> Unit) {
    Column(Modifier.padding(top = 6.dp)) {
        Text(appText(R.string.oe_reglage_langues), style = MaterialTheme.typography.titleSmall)
        Text(appText(R.string.oe_reglage_langues_aide), style = MaterialTheme.typography.bodySmall)
        val order = current + SETTING_LANGUAGES.filter { it !in current }
        order.forEach { l ->
            val on = l in current
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(on, { onChange(if (on) current - l else current + l) }, Modifier.testTag("reglage-langue-$l").named(languageName(l)))
                Text(languageName(l), Modifier.weight(1f))
                val i = current.indexOf(l)
                if (i > 0) IconButton({ onChange(current.toMutableList().also { m -> m.add(i - 1, m.removeAt(i)) }) }) {
                    Icon(Icons.Default.KeyboardArrowUp, appText(R.string.oe_monter, languageName(l)))
                }
            }
        }
    }
}
