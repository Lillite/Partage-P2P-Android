package fr.lillite.partage.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.i18n.appPlural
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.search.media.MediaCatalog
import fr.lillite.partage.search.media.MediaDbInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val kindsShown
    get() = listOf(
        null to appText(R.string.rq_searchscreen_tout), WorkKind.MOVIE to appText(R.string.rq_worksscreen_films), WorkKind.SERIES to appText(R.string.rq_worksscreen_series), WorkKind.ANIME to appText(R.string.rq_worksscreen_animes),
        WorkKind.MUSIC to appText(R.string.rq_worksscreen_musique), WorkKind.BOOK to appText(R.string.rq_worksscreen_livres), WorkKind.GAME to appText(R.string.rq_worksscreen_jeux),
    )

/** The works search: cards from the media databases, then one touch to search the files. */
@Composable
fun WorksPane(vm: MainViewModel, onSettings: () -> Unit, onFiles: () -> Unit) {
    val res by vm.works.collectAsState()
    var kind by rememberSaveable { mutableStateOf<WorkKind?>(null) }
    var chosen by remember { mutableStateOf<Work?>(null) }
    var showErrors by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            kindsShown.forEach { (k, label) -> FilterChip(kind == k, { kind = k }, label = { Text(label) }) }
            TextButton(onSettings) { Text(appText(R.string.rq_worksscreen_bases)) }
        }
        val r = res
        if (r == null) {
            Text(
                appText(R.string.rq_worksscreen_cherche_uvre_film),
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
            )
            return@Column
        }
        if (!r.done) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        val shown = if (kind == null) r.works else r.works.filter { it.kind == kind }
        // OE-38: nothing under the text typed, something under another spelling
        r.retry?.let { Text(appText(R.string.rq_worksscreen_rien_sous_texte, it), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelMedium) }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(appPlural(R.plurals.rq_pl_oeuvres, shown.size) + appText(R.string.rq_worksscreen_bases_ont_repondu, r.answered.size, r.asked.size), style = MaterialTheme.typography.labelMedium)
            if (r.errors.isNotEmpty()) TextButton({ showErrors = !showErrors }) { Text(appText(R.string.rq_worksscreen_erreur, r.errors.size)) }
        }
        if (showErrors) r.errors.forEach { (db, e) ->
            Text("$db : $e", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (r.asked.isEmpty()) Text(appText(R.string.rq_worksscreen_aucune_base_active), Modifier.padding(16.dp))
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown) { w ->
                WorkRow(w) { chosen = w }
                HorizontalDivider()
            }
        }
    }
    chosen?.let { w -> WorkDialog(w, vm, close = { chosen = null }, onFiles = onFiles) }
}

@Composable
private fun WorkRow(w: Work, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Poster(w.poster, Modifier.size(width = 46.dp, height = 68.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(w.title + (w.year?.let { " ($it)" } ?: ""), style = MaterialTheme.typography.bodyLarge)
            val sub = listOfNotNull(w.kind.label, w.originalTitle, w.creator, w.seasons.takeIf { it > 0 }?.let { appPlural(R.plurals.rq_pl_saisons, it) },
                w.episodes.takeIf { it > 0 }?.let { appPlural(R.plurals.rq_pl_episodes, it) }).joinToString(" · ")
            Text(sub, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            Text(w.sources.joinToString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkDialog(w: Work, vm: MainViewModel, close: () -> Unit, onFiles: () -> Unit) {
    val uri = LocalUriHandler.current
    val episodic = w.kind == WorkKind.SERIES || w.kind == WorkKind.ANIME
    var season by rememberSaveable { mutableStateOf("") }
    var episode by rememberSaveable { mutableStateOf("") }
    // CF-43 / CF-44: from the card, a wish or a followed series
    var following by remember { mutableStateOf(false) }
    var wishing by remember { mutableStateOf(false) }
    if (following) w.ids.tvmaze?.let { id -> FollowShowDialog(vm, id, w.title) { following = false } }
    if (wishing) WishDialog(vm, w.title + (w.year?.let { " $it" } ?: ""), fr.lillite.partage.core.Category.ALL, fr.lillite.partage.wishes.WishCriteria()) { wishing = false }
    // OE-16, OE-26: every title of the work, gathered while the card is open
    androidx.compose.runtime.LaunchedEffect(w) { vm.startWorkTitles(w) }
    val collected by vm.workTitles.collectAsState()
    val settings by vm.settings.collectAsState()
    // OE-46: each title with its language, those of the setting first (OE-49)
    val withLang = remember(w, collected, settings.workLanguages) { vm.titleLanguages(w, collected) }
    val choices = remember(withLang) { withLang.map { it.text } }
    val exactOn by vm.exactOn.collectAsState()
    // OE-51: only the files in the languages chosen for the titles
    var fileLangs by remember(w) { mutableStateOf(false) }

    /** The titles the user ticked or unticked; null until they touch one (then the setting decides). */
    var picked by remember(w) { mutableStateOf<Set<String>?>(null) }
    // OE-48, OE-49, OE-59: languages of the setting, the chosen title alone for an exact search
    val defaults = remember(withLang, exactOn, settings.workTitles, settings.workLanguages) { vm.defaultTitles(withLang, exactOn).toSet() }
    val ticked = picked ?: defaults
    fun go(title: String) {
        vm.searchFilesFor(w, title, season.toIntOrNull() ?: 0, episode.toIntOrNull() ?: 0)
        onFiles(); close()
    }
    fun goAll() {
        // untouched: the view model takes the same defaults, once the titles still coming in have arrived (3 s at most)
        val chosen = picked?.let { p -> choices.filter { it in p }.ifEmpty { listOf(w.title) } }
        val langs = if (fileLangs) tickedLanguages(withLang, picked ?: defaults).toSet() else emptySet()
        vm.searchFilesForAll(w, chosen, season.toIntOrNull() ?: 0, episode.toIntOrNull() ?: 0, fileLanguages = langs)
        onFiles(); close()
    }
    val dismiss = { vm.stopWorkTitles(); close() }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(w.title + (w.year?.let { " ($it)" } ?: "")) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                Row {
                    Poster(w.poster, Modifier.size(width = 92.dp, height = 136.dp))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(w.kind.label, style = MaterialTheme.typography.labelLarge)
                        w.originalTitle?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        w.creator?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        if (w.seasons > 0) Text(appPlural(R.plurals.rq_pl_saisons, w.seasons), style = MaterialTheme.typography.bodySmall)
                        if (w.episodes > 0) Text(appPlural(R.plurals.rq_pl_episodes, w.episodes), style = MaterialTheme.typography.bodySmall)
                        w.rating?.let { Text(appText(R.string.rq_worksscreen_note) + String.format(fr.lillite.partage.core.i18n.Texts.numbers(), "%.1f", it) + "/10", style = MaterialTheme.typography.bodySmall) }
                        w.runtime?.let { Text(appText(R.string.rq_worksscreen_duree) + (if (it >= 60) "${it / 60} h ${"%02d".format(it % 60)}" else appText(R.string.rq_searchscreen_min, it)), style = MaterialTheme.typography.bodySmall) }
                        Text(appText(R.string.rq_worksscreen_selon) + w.sources.joinToString(), style = MaterialTheme.typography.labelSmall)
                    }
                }
                w.overview?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, maxLines = 8) }
                val ids = with(w.ids) { listOfNotNull(imdb?.let { "IMDb $it" }, tmdb?.let { "TMDB $it" }, tvdb?.let { "TVDB $it" }, tvmaze?.let { "TVmaze $it" },
                    trakt?.let { "Trakt $it" }, anidb?.let { "AniDB $it" }, mal?.let { "MAL $it" }, anilist?.let { "AniList $it" }, douban?.let { "Douban $it" }) }
                if (ids.isNotEmpty()) Text(ids.joinToString(" · "), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelSmall)
                if (episodic) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(season, { season = it.filter(Char::isDigit).take(3) }, Modifier.weight(1f), label = { Text(appText(R.string.rq_worksscreen_saison)) },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(episode, { episode = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f), label = { Text(appText(R.string.rq_worksscreen_episode)) },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                // OE-26, OE-27: the titles searched together, ticked by default up to the setting
                val known = collected?.titles?.size ?: (w.searchTitles(Int.MAX_VALUE).size)
                val langs = collected?.languages ?: 0
                Text(appText(R.string.rq_worksscreen_titres_cherches_ensemble, ticked.count { it in choices }, choices.size), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium)
                Text(appText(R.string.rq_worksscreen_titres_connus, known) + (if (langs > 0) appText(R.string.rq_worksscreen_langues, langs) else "") +
                    (collected?.let { c -> if (!c.done) appText(R.string.rq_worksscreen_bases_autres_titres, c.answered.size + c.errors.size, c.asked.size) else "" } ?: appText(R.string.rq_worksscreen_recherche_titres)),
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ picked = choices.toSet() }) { Text(appText(R.string.rq_searchscreen_tout)) }
                    TextButton({ picked = setOf(w.title) }) { Text(appText(R.string.rq_worksscreen_aucun)) }
                }
                // OE-53, OE-59: the exact search, from the card too
                ExactChip(vm, forWorks = true)
                WorkLanguagesRow(
                    withLang, ticked, w.originalLanguage, fileLangs,
                    onTicked = { picked = it }, onFileLanguages = { fileLangs = it },
                    onKeep = { keys -> vm.setWorkLanguages(if (keys.size == languagesOf(withLang).size) emptyList() else keys) },
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    withLang.forEach { c ->
                        val t = c.text
                        // OE-46: the language of each title, under it
                        FilterChip(t in ticked, { picked = if (t in ticked) ticked - t else ticked + t }, label = {
                            Column {
                                Text(t, maxLines = 1)
                                Text(titleNote(c), maxLines = 1, style = MaterialTheme.typography.labelSmall)
                            }
                        })
                    }
                }
                Text(appText(R.string.rq_worksscreen_chercher_fichiers_sous), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    w.searchTitles(8).drop(1).forEach { t -> AssistChip({ go(t) }, label = { Text(t, maxLines = 1) }) }
                }
                w.page?.let { p -> TextButton({ runCatching { uri.openUri(p) } }) { Text(appText(R.string.rq_worksscreen_voir_fiche_site)) } }
                if (episodic && w.ids.tvmaze != null) TextButton({ following = true }) { Text(appText(R.string.rq_worksscreen_suivre_cette_serie)) }
                TextButton({ wishing = true }) { Text(appText(R.string.rq_searchscreen_ajouter_liste_souhaits)) }
            }
        },
        confirmButton = { TextButton({ goAll() }) { Text(appText(R.string.rq_worksscreen_chercher_fichiers)) } },
        dismissButton = { TextButton(dismiss) { Text(appText(R.string.rq_searchscreen_fermer)) } },
    )
}

/** A poster, fetched once and kept for the session; nothing while it loads or when there is none. */
@Composable
internal fun Poster(url: String?, modifier: Modifier) {
    val img by produceState<ImageBitmap?>(PosterCache.get(url), url) {
        if (url == null || value != null) return@produceState
        value = withContext(Dispatchers.IO) { PosterCache.load(url) }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/** The media databases: on or off, their keys (with how to get each one), AniDB, IMDb's files, credits. */
@Composable
fun MediaDbsDialog(vm: MainViewModel, close: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val keys by vm.mediaKeys.collectAsState()
    val imdbState by vm.imdbState.collectAsState()
    val uri = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.rq_worksscreen_bases_medias)) },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                Text(appText(R.string.rq_worksscreen_bases_sans_cle),
                    style = MaterialTheme.typography.bodySmall)
                // OE-42: how many titles of a work « Chercher les fichiers » sends
                Text(appText(R.string.rq_worksscreen_titres_uvre_cherches, settings.workTitles), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.titleSmall)
                Text(appText(R.string.rq_worksscreen_chaque_site_recoit),
                    style = MaterialTheme.typography.bodySmall)
                androidx.compose.material3.Slider(settings.workTitles.toFloat(), { val n = kotlin.math.round(it).toInt(); if (n != settings.workTitles) vm.setWorkTitles(n) },
                    valueRange = 1f..fr.lillite.partage.MAX_WORK_TITLES.toFloat(), steps = fr.lillite.partage.MAX_WORK_TITLES - 2)
                // OE-45: how many of them a site with an account gets
                val carefulMax = fr.lillite.partage.core.SearchSource.CAREFUL_TITLES_MAX
                Text(appText(R.string.rq_worksscreen_titres_envoyes_trackers, settings.carefulTitles), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.titleSmall)
                Text(appText(R.string.rq_worksscreen_titre_suivant_envoye, carefulMax),
                    style = MaterialTheme.typography.bodySmall)
                androidx.compose.material3.Slider(settings.carefulTitles.toFloat(), { val n = kotlin.math.round(it).toInt(); if (n != settings.carefulTitles) vm.setCarefulTitles(n) },
                    valueRange = 1f..carefulMax.toFloat(), steps = carefulMax - 2)
                // OE-49: the languages a work's titles are ticked in by default, in order
                WorkLanguagesSetting(settings.workLanguages) { vm.setWorkLanguages(it) }
                for (i in MediaCatalog.ALL.filter { it.id != "imdbfiles" && it.id != "imdbakas" && it.id != "animeoffline" }) {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    DbBlock(i, on = i.id !in settings.mediaDbsOff, keys = keys, setOn = { vm.setMediaDb(i.id, it) },
                        setKey = { f, v -> vm.setMediaKey("${i.id}.$f", v) }, open = { runCatching { uri.openUri(it) } })
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Row(Modifier.switchRow(settings.imdbFiles) { vm.setImdbFiles(it) }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(appText(R.string.rq_worksscreen_imdb_fichiers), style = MaterialTheme.typography.titleSmall)
                        Text(appText(R.string.rq_worksscreen_tous_films_series),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(settings.imdbFiles, null, RowControl)
                }
                if (settings.imdbFiles) {
                    if (imdbState.isNotBlank()) Text(imdbState, style = MaterialTheme.typography.bodySmall)
                    TextButton({ vm.refreshImdbFiles() }) { Text(appText(R.string.rq_worksscreen_mettre_jour_maintenant)) }
                }
                // OE-25, OE-36: the other files kept on the phone, each an option
                val mediaFiles by vm.mediaFilesState.collectAsState()
                for ((id, on, set) in listOf(
                    Triple("imdbakas", settings.imdbAkas, vm::setImdbAkas),
                    Triple("animeoffline", settings.animeOffline, vm::setAnimeOffline),
                )) {
                    val info = MediaCatalog.info(id) ?: continue
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    Row(Modifier.switchRow(on) { set(it) }, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(info.name, style = MaterialTheme.typography.titleSmall)
                            Text(info.content, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(on, null, RowControl)
                    }
                }
                if (settings.imdbAkas || settings.animeOffline) {
                    if (mediaFiles.isNotBlank()) Text(mediaFiles, style = MaterialTheme.typography.bodySmall)
                    TextButton({ vm.refreshMediaFiles() }) { Text(appText(R.string.rq_worksscreen_mettre_jour_ces)) }
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                AniDbAccount(keys, setKey = { f, v -> vm.setMediaKey("anidbudp.$f", v) }, open = { runCatching { uri.openUri(it) } })
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text(appText(R.string.rq_worksscreen_mentions), style = MaterialTheme.typography.titleSmall)
                MediaCatalog.ALL.mapNotNull { it.credit }.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.rq_searchscreen_fermer)) } },
    )
}

@Composable
private fun DbBlock(i: MediaDbInfo, on: Boolean, keys: Map<String, String>, setOn: (Boolean) -> Unit, setKey: (String, String?) -> Unit, open: (String) -> Unit) {
    val hasKeys = i.fields.filter { !it.optional }.all { !keys["${i.id}.${it.id}"].isNullOrBlank() }
    Row(Modifier.switchRow(on, onChange = setOn), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(i.name + if (i.needsKey && !hasKeys) appText(R.string.rq_worksscreen_cle_entrer) else "", style = MaterialTheme.typography.titleSmall)
            Text(i.content, style = MaterialTheme.typography.bodySmall)
        }
        Switch(on, null, RowControl)
    }
    if (!on) return
    for (f in i.fields) KeyField(f.label, keys["${i.id}.${f.id}"], f.secret) { setKey(f.id, it) }
    i.guide?.let { g ->
        if (i.fields.isNotEmpty()) {
            g.steps.forEachIndexed { n, step -> Text("${n + 1}. $step", style = MaterialTheme.typography.bodySmall) }
            g.links.forEach { (label, url) -> TextButton({ open(url) }) { Text(label) } }
        }
    }
}

/** A key field: shows only whether a key is there; typing replaces it, empty removes it. */
@Composable
private fun KeyField(label: String, current: String?, secret: Boolean, save: (String?) -> Unit) {
    var text by remember(current) { mutableStateOf(if (secret) "" else current.orEmpty()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, { text = it }, Modifier.weight(1f), singleLine = true,
            label = { Text(label + if (secret && !current.isNullOrBlank()) appText(R.string.rq_worksscreen_enregistree) else "") },
            visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
        TextButton({ if (text.isNotBlank()) save(text.trim()); if (secret) text = "" }, enabled = text.isNotBlank()) { Text("OK") }
        if (!current.isNullOrBlank()) TextButton({ save(null); text = "" }) { Text(appText(R.string.rq_searchscreen_effacer)) }
    }
}

@Composable
private fun AniDbAccount(keys: Map<String, String>, setKey: (String, String?) -> Unit, open: (String) -> Unit) {
    Text(appText(R.string.rq_worksscreen_anidb_identifier_fichier), style = MaterialTheme.typography.titleSmall)
    Text(appText(R.string.rq_worksscreen_recherche_emule_identifier),
        style = MaterialTheme.typography.bodySmall)
    Text(appText(R.string.rq_worksscreen_cree_compte_anidb), style = MaterialTheme.typography.bodySmall)
    Text(appText(R.string.rq_worksscreen_anidb_exige_chaque), style = MaterialTheme.typography.bodySmall)
    Text(appText(R.string.rq_worksscreen_reglages_ton_compte),
        style = MaterialTheme.typography.bodySmall)
    TextButton({ open("https://wiki.anidb.net/UDP_API_Definition") }) { Text(appText(R.string.rq_worksscreen_ouvrir_page_api)) }
    TextButton({ open("https://anidb.net/") }) { Text(appText(R.string.rq_worksscreen_ouvrir_anidb)) }
    KeyField(appText(R.string.rq_worksscreen_identifiant_anidb), keys["anidbudp.user"], secret = false) { setKey("user", it) }
    KeyField(appText(R.string.rq_worksscreen_mot_passe_anidb), keys["anidbudp.password"], secret = true) { setKey("password", it) }
    KeyField(appText(R.string.rq_worksscreen_cle_api_udp), keys["anidbudp.apikey"], secret = true) { setKey("apikey", it) }
    KeyField(appText(R.string.rq_worksscreen_nom_client_enregistre), keys["anidbudp.client"] ?: "partagep2p", secret = false) { setKey("client", it) }
}
