package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.files.PersonalFiles
import fr.lillite.partage.files.ShareGuard
import fr.lillite.partage.files.ShareQuestions
import fr.lillite.partage.i18n.appText

/** The kinds of personal documents found, in words: « mots de passe ou clés, papiers… ». */
fun personalKinds(kinds: Set<PersonalFiles.Kind>): String = kinds.sorted().joinToString(", ") {
    appText(
        when (it) {
            PersonalFiles.Kind.SECRET -> R.string.prot_genre_secret
            PersonalFiles.Kind.PAPER -> R.string.prot_genre_papier
            PersonalFiles.Kind.DOCUMENT -> R.string.prot_genre_document
            PersonalFiles.Kind.MAIL -> R.string.prot_genre_courrier
            PersonalFiles.Kind.PHOTO -> R.string.prot_genre_photo
            PersonalFiles.Kind.BACKUP -> R.string.prot_genre_sauvegarde
        },
    )
}

/** CM-3: the window shown before personal documents are shared. */
@Composable
fun SharePrivacyDialog(ask: ShareQuestions.Ask, answer: (whole: Boolean) -> Unit, cancel: () -> Unit) {
    val found = ask.found
    val review = ask.why == ShareQuestions.Why.REVIEW
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(appText(if (found == null) R.string.prot_lecture_titre else R.string.prot_titre)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (found == null) {
                    Text(appText(R.string.prot_lecture))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    Text(appText(R.string.prot_trouves, found.count, personalKinds(found.kinds)))
                    found.examples.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                    Text(appText(R.string.prot_risque))
                }
            }
        },
        confirmButton = {
            if (found != null) Column(horizontalAlignment = Alignment.End) {
                Button({ answer(false) }, Modifier.testTag("partage-sans")) { Text(appText(if (review) R.string.prot_garder_prives else R.string.prot_partager_sans)) }
                TextButton({ answer(true) }, Modifier.testTag("partage-tout")) { Text(appText(if (review) R.string.prot_continuer else R.string.prot_partager_tout)) }
                TextButton(cancel) { Text(appText(if (review) R.string.prot_plus_tard else R.string.prot_annuler)) }
            }
        },
        dismissButton = { if (found == null) TextButton(cancel) { Text(appText(R.string.prot_annuler)) } },
    )
}

/** CM-3: above the shared files, the personal documents shared without a choice, or how many are held back. */
@Composable
fun SharePrivacyBanner(vm: MainViewModel) {
    val places by vm.engines.shareGuard.places.collectAsState()
    SharePrivacyBanner(places) { vm.shareQuestions.review(it) }
}

@Composable
internal fun SharePrivacyBanner(places: Map<String, ShareGuard.Place>, review: (Map<String, ShareGuard.Place>) -> Unit) {
    val exposed = ShareGuard.exposed(places)
    val held = places.filterValues { it.choice == ShareGuard.Choice.HELD }
    val shown = exposed.ifEmpty { held }
    if (shown.isEmpty()) return
    val n = shown.values.sumOf { it.found.count }
    Surface(
        color = if (exposed.isEmpty()) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth().testTag("partage-personnels"),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                appText(if (exposed.isEmpty()) R.string.prot_gardes else R.string.prot_exposes, n),
                Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium,
            )
            TextButton({ review(shown) }) { Text(appText(if (exposed.isEmpty()) R.string.prot_changer else R.string.prot_choisir)) }
        }
    }
}

/** CM-3: under a shared folder in the settings, what happens to its personal documents. */
@Composable
fun SharePrivacyLine(vm: MainViewModel, tree: String) {
    val prefs by vm.settings.collectAsState()
    val places by vm.engines.shareGuard.places.collectAsState()
    val choice = ShareGuard.choiceOf(tree, prefs.emule.shareHeld, prefs.emule.shareWhole)
    val place = ShareGuard.Place(choice, places[tree]?.found ?: PersonalFiles.Found())
    if (choice == ShareGuard.Choice.UNDECIDED && place.found.count == 0) return
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            appText(if (choice == ShareGuard.Choice.HELD) R.string.prot_ligne_gardes else R.string.prot_ligne_partages, place.found.count),
            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            color = if (choice == ShareGuard.Choice.UNDECIDED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton({ vm.shareQuestions.review(mapOf(tree to place)) }) { Text(appText(if (choice == ShareGuard.Choice.UNDECIDED) R.string.prot_choisir else R.string.prot_changer)) }
    }
}

/** CM-3: a torrent's files can be read by whoever has it; said before it is made. */
@Composable
fun CreatePrivacyWarning(files: List<String>, leaveOut: (Set<String>) -> Unit) {
    // off the main thread: a folder may hold tens of thousands of files
    val personal by androidx.compose.runtime.produceState(emptyList<String>(), files) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            files.filter { PersonalFiles.kindOf(it.substringAfterLast('/'), it.substringBeforeLast('/', "")) != null }
        }
    }
    if (personal.isEmpty()) return
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth().testTag("creer-personnels")) {
        Column(Modifier.padding(12.dp)) {
            Text(appText(R.string.prot_creer, personal.size, personal.take(3).joinToString(", ") { it.substringAfterLast('/') }), style = MaterialTheme.typography.bodyMedium)
            if (files.size > personal.size) TextButton({ leaveOut(personal.toSet()) }) { Text(appText(R.string.prot_creer_sans)) }
        }
    }
}
