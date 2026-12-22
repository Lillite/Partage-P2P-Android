@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.ContentKind
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.core.search.ResultSort
import fr.lillite.partage.wishes.WishCriteria
import kotlinx.coroutines.launch


/** Above the results: their order and « Masquer ce que j'ai déjà » (CF-37, CF-38). */
@Composable
internal fun SortAndOwnedRow(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val sort = ResultSort.of(s.searchSort)
    var open by remember { mutableStateOf(false) }
    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column {
            FilterChip(sort != ResultSort.RELEVANCE, { open = true }, label = { Text("Tri : " + sort.label) })
            DropdownMenu(open, { open = false }) {
                ResultSort.entries.forEach { o ->
                    DropdownMenuItem(
                        text = { Text(o.label + if (o == ResultSort.DATE) " (quand la source la donne)" else "") },
                        onClick = { vm.setSearchSort(o); open = false },
                    )
                }
            }
        }
        FilterChip(s.hideOwned, { vm.setHideOwned(!s.hideOwned) }, label = { Text("Masquer ce que j'ai déjà") })
    }
}

/** Several results chosen with a long press (CF-39): all downloaded in one touch. */
@Composable
internal fun SelectionBar(count: Int, onDownload: () -> Unit, onAll: () -> Unit, onClear: () -> Unit) {
    androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClear) { Icon(Icons.Default.Close, "Annuler la sélection") }
            Text("$count sélectionné" + if (count > 1) "s" else "", Modifier.weight(1f), fontWeight = FontWeight.Medium)
            TextButton(onAll) { Text("Tout") }
            Button(onDownload) { Text("Télécharger") }
        }
    }
}

/**
 * Voice search (CF-41): Android's own speech recognition, in the phone's language. Null when the
 * phone has none (no button then).
 */
@Composable
internal fun rememberVoiceSearch(onText: (String) -> Unit): (() -> Unit)? {
    val ctx = LocalContext.current
    val intent = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Que cherches-tu ?")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    }
    val available = remember { intent.resolveActivity(ctx.packageManager) != null }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let(onText)
    }
    return if (available) ({ runCatching { launcher.launch(intent) } }) else null
}

/** The card of the work a result is (CF-42): poster, summary, year, rating, length. */
@Composable
internal fun WorkOfHitDialog(vm: MainViewModel, close: () -> Unit) {
    val state by vm.workOfHit.collectAsState()
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    var follow by remember { mutableStateOf<fr.lillite.partage.core.Work?>(null) }
    val done = { vm.closeWorkLookup(); close() }
    AlertDialog(
        onDismissRequest = done,
        title = { Text("Fiche de l'œuvre") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                when (val st = state) {
                    null, MainViewModel.WorkLookup.Looking -> {
                        Text("Recherche dans les bases de médias…")
                        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                    is MainViewModel.WorkLookup.None -> Text(st.why)
                    is MainViewModel.WorkLookup.Found -> {
                        val w = st.work
                        Row {
                            Poster(w.poster, Modifier.size(width = 92.dp, height = 136.dp))
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(w.title, style = MaterialTheme.typography.titleMedium)
                                Text(listOfNotNull(w.kind.label, w.year?.toString()).joinToString(" · "), style = MaterialTheme.typography.labelLarge)
                                w.rating?.let { Text("Note : " + "%.1f".format(it) + " / 10", style = MaterialTheme.typography.bodySmall) }
                                w.runtime?.let { Text("Durée : " + if (it >= 60) "${it / 60} h ${"%02d".format(it % 60)}" else "$it min", style = MaterialTheme.typography.bodySmall) }
                                if (w.seasons > 0) Text("${w.seasons} saisons", style = MaterialTheme.typography.bodySmall)
                                if (w.episodes > 0) Text("${w.episodes} épisodes", style = MaterialTheme.typography.bodySmall)
                                w.creator?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                Text("Selon : " + w.sources.joinToString(), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        w.overview?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall) }
                        Text(
                            "Reconnue d'après le nom du fichier : vérifie qu'il s'agit bien de la bonne œuvre.",
                            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row {
                            w.page?.let { p -> TextButton({ runCatching { uri.openUri(p) } }) { Text("Voir sur le site") } }
                            if (w.ids.tvmaze != null && (w.kind == WorkKind.SERIES || w.kind == WorkKind.ANIME)) TextButton({ follow = w }) { Text("Suivre cette série") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(done) { Text("Fermer") } },
    )
    follow?.let { w -> w.ids.tvmaze?.let { id -> FollowShowDialog(vm, id, w.title) { follow = null } } }
}

/** Criteria of a wish or a followed series: type, quality, language, size, sources, networks. */
@Composable
private fun CriteriaEditor(c: WishCriteria, onChange: (WishCriteria) -> Unit, showKinds: Boolean = true) {
    if (showKinds) {
        Text("Type", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ContentKind.entries.filter { it != ContentKind.UNKNOWN && it != ContentKind.XXX }.forEach { k ->
                FilterChip(k.name in c.kinds, { onChange(c.copy(kinds = if (k.name in c.kinds) c.kinds - k.name else c.kinds + k.name)) }, label = { Text(k.label) })
            }
        }
    }
    Text("Qualité et langue", style = MaterialTheme.typography.labelMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(720 to "720p+", 1080 to "1080p+", 2160 to "4K").forEach { (r, label) ->
            FilterChip(c.minRes == r, { onChange(c.copy(minRes = if (c.minRes == r) 0 else r)) }, label = { Text(label) })
        }
        listOf("fr" to "Français", "multi" to "MULTI", "vostfr" to "VOSTFR", "en" to "Anglais", "ja" to "Japonais").forEach { (l, label) ->
            FilterChip(c.lang == l, { onChange(c.copy(lang = if (c.lang == l) "" else l)) }, label = { Text(label) })
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        @Composable
        fun num(v: Int, label: String, set: (Int) -> Unit) = OutlinedTextField(
            if (v > 0) v.toString() else "", { set(it.filter(Char::isDigit).take(7).toIntOrNull() ?: 0) }, Modifier.weight(1f),
            label = { Text(label, maxLines = 1) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        num(c.minSizeMb, "Taille min (Mo)") { onChange(c.copy(minSizeMb = it)) }
        num(c.maxSizeMb, "Taille max (Mo)") { onChange(c.copy(maxSizeMb = it)) }
        // can be erased while typing; the engine always asks for 1 source at least
        num(c.minSources, "Sources min") { onChange(c.copy(minSources = it)) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(c.emule, { if (c.bittorrent || !c.emule) onChange(c.copy(emule = !c.emule)) }, label = { Text("eMule") })
        FilterChip(c.bittorrent, { if (c.emule || !c.bittorrent) onChange(c.copy(bittorrent = !c.bittorrent)) }, label = { Text("BitTorrent") })
    }
}

/** Puts a title on the wishlist (CF-43), with what the file must be. */
@Composable
internal fun WishDialog(vm: MainViewModel, text: String, category: Category, initial: WishCriteria, close: () -> Unit) {
    var t by rememberSaveable { mutableStateOf(text) }
    var c by remember { mutableStateOf(initial) }
    val hours = vm.settings.collectAsState().value.wishHours
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Ajouter à ma liste de souhaits") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth(), label = { Text("Titre cherché") }, singleLine = true)
                Text(
                    "Cherché toutes les $hours h sur les réseaux choisis. Le premier fichier qui a tous ces mots et respecte tes critères est téléchargé tout seul, puis le souhait est rempli.",
                    Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall,
                )
                CriteriaEditor(c, { c = it })
                Text(
                    "Jamais depuis un site où tu as un compte (trackers privés) ni depuis une source que tu as ajoutée toi-même : ceux-là, tu les télécharges toi-même. Jamais un faux, ni un fichier que tu as déjà.",
                    Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton({ vm.addWish(t, category, c); close() }, enabled = t.isNotBlank()) { Text("Ajouter") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

/** Follows a series (CF-44): each new episode searched when it airs, with these criteria. */
@Composable
internal fun FollowShowDialog(vm: MainViewModel, tvmaze: Int, name: String, close: () -> Unit) {
    var c by remember { mutableStateOf(WishCriteria(kinds = setOf(ContentKind.TV_SHOW.name))) }
    var past by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Suivre « $name »") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "Le calendrier de diffusion vient de TVmaze. Une heure après la sortie d'un épisode, l'appli le cherche et télécharge le premier fichier de cet épisode qui respecte tes critères.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(Modifier.fillMaxWidth().clickable { past = !past }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Prendre aussi les épisodes déjà sortis", Modifier.weight(1f))
                    Switch(past, { past = it })
                }
                CriteriaEditor(c, { c = it }, showKinds = false)
            }
        },
        confirmButton = { TextButton({ vm.follow(tvmaze, name, c, past); close() }) { Text("Suivre") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

/** Recherche › « Liste de souhaits et séries » (CF-43, CF-44; its place since lot 3b of the cahier OA). */
@Composable
fun WishlistScreen(vm: MainViewModel) {
    val wishes by vm.wishes.collectAsState()
    val shows by vm.followedShows.collectAsState()
    val s by vm.settings.collectAsState()
    var adding by remember { mutableStateOf(false) }
    var showName by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<fr.lillite.partage.core.Work>?>(null) }
    var following by remember { mutableStateOf<fr.lillite.partage.core.Work?>(null) }
    val scope = rememberCoroutineScope()
    val now = System.currentTimeMillis()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(
            "Un titre pas encore trouvé est cherché régulièrement, et téléchargé tout seul dès qu'un fichier respecte tes critères. " +
                "Une série suivie est cherchée épisode par épisode, à sa sortie.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ adding = true }) { Text("Ajouter un souhait") }
            OutlinedButton({ vm.checkWishesNow() }) { Text("Chercher maintenant") }
        }
        Text("Fréquence : toutes les ${s.wishHours} h", style = MaterialTheme.typography.labelMedium)
        androidx.compose.material3.Slider(
            s.wishHours.toFloat(), { vm.setWishHours(it.toInt()) }, valueRange = 1f..24f, steps = 22,
        )

        Text("Souhaits", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
        if (wishes.isEmpty()) Text("Aucun. Ajoute un titre ici, ou depuis la recherche (icône étoile).", style = MaterialTheme.typography.bodySmall)
        wishes.sortedWith(compareBy({ it.done }, { -it.id })).forEach { w ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text(w.text, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(w.criteria.summary(), style = MaterialTheme.typography.bodySmall, maxLines = 2)
                    Text(
                        when {
                            w.done -> "Trouvé " + android.text.format.DateUtils.getRelativeTimeSpanString(w.gotAt) + " : " + w.gotTitle
                            w.lastCheck > 0 -> "Cherché " + android.text.format.DateUtils.getRelativeTimeSpanString(w.lastCheck) + ", rien qui convienne pour l'instant"
                            else -> "Pas encore cherché"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (w.done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    if (w.done) TextButton({ vm.wishAgain(w.id) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text("Chercher à nouveau") }
                }
                if (!w.done) Switch(w.enabled, { vm.setWishEnabled(w.id, it) })
                IconButton({ vm.removeWish(w.id) }) { Icon(Icons.Default.Close, "Retirer") }
            }
            HorizontalDivider()
        }

        Text("Séries suivies", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(showName, { showName = it }, Modifier.weight(1f), label = { Text("Nom de la série") }, singleLine = true)
            TextButton({ scope.launch { found = vm.findShows(showName.trim()) } }, enabled = showName.isNotBlank()) { Text("Chercher") }
        }
        found?.let { list ->
            if (list.isEmpty()) Text("TVmaze ne connaît aucune série de ce nom.", style = MaterialTheme.typography.bodySmall)
            list.take(8).forEach { w ->
                Row(Modifier.fillMaxWidth().clickable { following = w }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Poster(w.poster, Modifier.size(width = 40.dp, height = 58.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(w.title + (w.year?.let { " ($it)" } ?: ""), Modifier.weight(1f))
                    Text("Suivre", color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        if (shows.isEmpty()) Text("Aucune. Cherche une série ci-dessus, ou touche « Suivre cette série » sur sa fiche.", style = MaterialTheme.typography.bodySmall)
        shows.forEach { f ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text(f.name, fontWeight = FontWeight.Medium)
                    Text(f.criteria.summary(), style = MaterialTheme.typography.bodySmall, maxLines = 2)
                    val next = f.next(now)
                    Text(
                        listOfNotNull(
                            "${f.got.size} épisode(s) pris",
                            next?.let { "prochain : " + fr.lillite.partage.core.search.Series.code(it.season, it.number) + " " + android.text.format.DateUtils.getRelativeTimeSpanString(it.airedAt ?: 0L) },
                            if (f.lastCalendar == 0L) "calendrier pas encore lu" else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(f.enabled, { vm.setFollowEnabled(f.tvmaze, it) })
                IconButton({ vm.unfollow(f.tvmaze) }) { Icon(Icons.Default.Close, "Ne plus suivre") }
            }
            HorizontalDivider()
        }
        Text(
            "Calendrier : TVmaze (sans compte). Jamais de téléchargement automatique depuis un tracker privé ni depuis une source que tu as ajoutée toi-même.",
            Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (adding) WishDialog(vm, "", Category.ALL, WishCriteria()) { adding = false }
    following?.let { w -> w.ids.tvmaze?.let { id -> FollowShowDialog(vm, id, w.title) { following = null; found = null; showName = "" } } }
}

/** Saved filters (CF-40): one chip each to apply it, and « Enregistrer ces filtres ». */
@Composable
internal fun SavedFiltersRow(
    saved: List<fr.lillite.partage.wishes.SavedFilter>,
    canSave: Boolean,
    onPick: (fr.lillite.partage.wishes.SavedFilter) -> Unit,
    onSave: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var naming by remember { mutableStateOf(false) }
    Text("Mes filtres", style = MaterialTheme.typography.labelMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        saved.forEach { f ->
            InputChip(false, { onPick(f) }, label = { Text(f.name) },
                trailingIcon = { Icon(Icons.Default.Close, "Supprimer « ${f.name} »", Modifier.size(18.dp).clickable { onDelete(f.name) }) })
        }
        TextButton({ naming = true }, enabled = canSave) { Text("Enregistrer ces filtres") }
    }
    if (naming) {
        var name by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("Nom de ces filtres") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Par exemple : Films 1080p français") }, singleLine = true) },
            confirmButton = { TextButton({ onSave(name.trim()); naming = false }, enabled = name.isNotBlank()) { Text("Enregistrer") } },
            dismissButton = { TextButton({ naming = false }) { Text("Annuler") } },
        )
    }
}
