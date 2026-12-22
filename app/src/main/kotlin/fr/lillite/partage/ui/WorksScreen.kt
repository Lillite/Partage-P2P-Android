package fr.lillite.partage.ui

import android.graphics.BitmapFactory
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.search.media.MediaCatalog
import fr.lillite.partage.search.media.MediaDbInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val kindsShown = listOf(null to "Tout", WorkKind.MOVIE to "Films", WorkKind.SERIES to "Séries", WorkKind.ANIME to "Animés",
    WorkKind.MUSIC to "Musique", WorkKind.BOOK to "Livres", WorkKind.GAME to "Jeux")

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
            TextButton(onSettings) { Text("Bases") }
        }
        val r = res
        if (r == null) {
            Text(
                "Cherche une œuvre (film, série, animé, album, livre, jeu) : les bases de médias répondent ensemble, une fiche par œuvre. " +
                    "Touche une fiche puis « Chercher les fichiers » : ses titres (français, original, japonais…) et ses numéros IMDb, TMDB ou TVDB " +
                    "partent vers tous les réseaux. « Bases » : choisir les bases et entrer les clés.",
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
            )
            return@Column
        }
        if (!r.done) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        val shown = if (kind == null) r.works else r.works.filter { it.kind == kind }
        // OE-38: nothing under the text typed, something under another spelling
        r.retry?.let { Text("Rien sous ce texte : essai avec « $it ».", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelMedium) }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${shown.size} œuvres · ${r.answered.size}/${r.asked.size} bases ont répondu", style = MaterialTheme.typography.labelMedium)
            if (r.errors.isNotEmpty()) TextButton({ showErrors = !showErrors }) { Text("${r.errors.size} en erreur") }
        }
        if (showErrors) r.errors.forEach { (db, e) ->
            Text("$db : $e", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (r.asked.isEmpty()) Text("Aucune base active : ouvre « Bases ».", Modifier.padding(16.dp))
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
            val sub = listOfNotNull(w.kind.label, w.originalTitle, w.creator, w.seasons.takeIf { it > 0 }?.let { "$it saisons" },
                w.episodes.takeIf { it > 0 }?.let { "$it épisodes" }).joinToString(" · ")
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
    val choices = remember(w, collected) { vm.titleChoices(w, collected) }

    /** The titles the user ticked or unticked; null until they touch one (then the setting decides). */
    var picked by remember(w) { mutableStateOf<Set<String>?>(null) }
    val defaults = choices.take(settings.workTitles.coerceIn(1, fr.lillite.partage.MAX_WORK_TITLES)).toSet()
    val ticked = picked ?: defaults
    fun go(title: String) {
        vm.searchFilesFor(w, title, season.toIntOrNull() ?: 0, episode.toIntOrNull() ?: 0)
        onFiles(); close()
    }
    fun goAll() {
        val chosen = picked?.let { p -> choices.filter { it in p }.ifEmpty { listOf(w.title) } }
        vm.searchFilesForAll(w, chosen, season.toIntOrNull() ?: 0, episode.toIntOrNull() ?: 0)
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
                        if (w.seasons > 0) Text("${w.seasons} saisons", style = MaterialTheme.typography.bodySmall)
                        if (w.episodes > 0) Text("${w.episodes} épisodes", style = MaterialTheme.typography.bodySmall)
                        w.rating?.let { Text("Note : " + String.format(java.util.Locale.FRANCE, "%.1f", it) + "/10", style = MaterialTheme.typography.bodySmall) }
                        w.runtime?.let { Text("Durée : " + (if (it >= 60) "${it / 60} h ${"%02d".format(it % 60)}" else "$it min"), style = MaterialTheme.typography.bodySmall) }
                        Text("Selon : " + w.sources.joinToString(), style = MaterialTheme.typography.labelSmall)
                    }
                }
                w.overview?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, maxLines = 8) }
                val ids = with(w.ids) { listOfNotNull(imdb?.let { "IMDb $it" }, tmdb?.let { "TMDB $it" }, tvdb?.let { "TVDB $it" }, tvmaze?.let { "TVmaze $it" },
                    trakt?.let { "Trakt $it" }, anidb?.let { "AniDB $it" }, mal?.let { "MAL $it" }, anilist?.let { "AniList $it" }, douban?.let { "Douban $it" }) }
                if (ids.isNotEmpty()) Text(ids.joinToString(" · "), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelSmall)
                if (episodic) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(season, { season = it.filter(Char::isDigit).take(3) }, Modifier.weight(1f), label = { Text("Saison") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(episode, { episode = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f), label = { Text("Épisode") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                // OE-26, OE-27: the titles searched together, ticked by default up to the setting
                val known = collected?.titles?.size ?: (w.searchTitles(Int.MAX_VALUE).size)
                val langs = collected?.languages ?: 0
                Text("Titres cherchés ensemble (${ticked.count { it in choices }} sur ${choices.size})", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium)
                Text("$known titres connus" + (if (langs > 0) ", $langs langues" else "") +
                    (collected?.let { c -> if (!c.done) " · ${c.answered.size + c.errors.size}/${c.asked.size} bases, d'autres titres arrivent…" else "" } ?: " · recherche des titres…"),
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ picked = choices.toSet() }) { Text("Tout") }
                    TextButton({ picked = setOf(w.title) }) { Text("Aucun") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    choices.forEach { t ->
                        FilterChip(t in ticked, { picked = if (t in ticked) ticked - t else ticked + t }, label = { Text(t, maxLines = 1) })
                    }
                }
                Text("Chercher les fichiers sous un autre titre :", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    w.searchTitles(8).drop(1).forEach { t -> AssistChip({ go(t) }, label = { Text(t, maxLines = 1) }) }
                }
                w.page?.let { p -> TextButton({ runCatching { uri.openUri(p) } }) { Text("Voir la fiche sur le site") } }
                if (episodic && w.ids.tvmaze != null) TextButton({ following = true }) { Text("Suivre cette série") }
                TextButton({ wishing = true }) { Text("Ajouter à ma liste de souhaits") }
            }
        },
        confirmButton = { TextButton({ goAll() }) { Text("Chercher les fichiers") } },
        dismissButton = { TextButton(dismiss) { Text("Fermer") } },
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

private object PosterCache {
    private val cache = android.util.LruCache<String, ImageBitmap>(120)
    fun get(url: String?) = url?.let { cache.get(it) }
    fun load(url: String): ImageBitmap? = runCatching {
        if (!url.startsWith("https://")) return null
        val req = okhttp3.Request.Builder().url(url).header("User-Agent", "PartageP2P").build()
        fr.lillite.partage.search.I2pSites.newCall(fr.lillite.partage.search.Http.client, req).execute().use { r ->
            if (!r.isSuccessful) return null
            val bytes = r.body.bytes().takeIf { it.size < 4 * 1024 * 1024 } ?: return null
            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()?.also { cache.put(url, it) }
        }
    }.getOrNull()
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
        title = { Text("Bases de médias") },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                Text("Les bases sans clé sont actives. Une base à clé s'active dès que sa clé est entrée : chaque clé est la tienne, gratuite " +
                    "pour un usage personnel, et reste chiffrée sur le téléphone. Chaque base est interrogée à son rythme autorisé, avec un cache de 24 h.",
                    style = MaterialTheme.typography.bodySmall)
                // OE-42: how many titles of a work « Chercher les fichiers » sends
                Text("Titres d'une œuvre cherchés ensemble : ${settings.workTitles}", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.titleSmall)
                Text("Chaque site reçoit ces titres l’un après l’autre (trackers privés : réglage ci-dessous). Plus de titres, plus de fichiers trouvés, un peu plus long.",
                    style = MaterialTheme.typography.bodySmall)
                androidx.compose.material3.Slider(settings.workTitles.toFloat(), { val n = kotlin.math.round(it).toInt(); if (n != settings.workTitles) vm.setWorkTitles(n) },
                    valueRange = 1f..fr.lillite.partage.MAX_WORK_TITLES.toFloat(), steps = fr.lillite.partage.MAX_WORK_TITLES - 2)
                // OE-45: how many of them a site with an account gets
                val carefulMax = fr.lillite.partage.core.SearchSource.CAREFUL_TITLES_MAX
                Text("Titres envoyés aux trackers privés et sites à compte : ${settings.carefulTitles}", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.titleSmall)
                Text("Le titre suivant n'est envoyé que si les précédents n'ont rien trouvé, avec au moins 5 secondes d'écart, dans la limite " +
                    "prudente de chaque site : pas de risque d'être banni. $carefulMax au plus.",
                    style = MaterialTheme.typography.bodySmall)
                androidx.compose.material3.Slider(settings.carefulTitles.toFloat(), { val n = kotlin.math.round(it).toInt(); if (n != settings.carefulTitles) vm.setCarefulTitles(n) },
                    valueRange = 1f..carefulMax.toFloat(), steps = carefulMax - 2)
                for (i in MediaCatalog.ALL.filter { it.id != "imdbfiles" && it.id != "imdbakas" && it.id != "animeoffline" }) {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    DbBlock(i, on = i.id !in settings.mediaDbsOff, keys = keys, setOn = { vm.setMediaDb(i.id, it) },
                        setKey = { f, v -> vm.setMediaKey("${i.id}.$f", v) }, open = { runCatching { uri.openUri(it) } })
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("IMDb (fichiers)", style = MaterialTheme.typography.titleSmall)
                        Text("Tous les films et séries d'IMDb, cherchés sur le téléphone. Environ 200 Mo téléchargés en Wi-Fi seulement, " +
                            "une fois par semaine au plus ; seule une version réduite est gardée. Usage personnel et non commercial (conditions d'IMDb).",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(settings.imdbFiles, { vm.setImdbFiles(it) })
                }
                if (settings.imdbFiles) {
                    if (imdbState.isNotBlank()) Text(imdbState, style = MaterialTheme.typography.bodySmall)
                    TextButton({ vm.refreshImdbFiles() }) { Text("Mettre à jour maintenant (Wi-Fi)") }
                }
                // OE-25, OE-36: the other files kept on the phone, each an option
                val mediaFiles by vm.mediaFilesState.collectAsState()
                for ((id, on, set) in listOf(
                    Triple("imdbakas", settings.imdbAkas, vm::setImdbAkas),
                    Triple("animeoffline", settings.animeOffline, vm::setAnimeOffline),
                )) {
                    val info = MediaCatalog.info(id) ?: continue
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(info.name, style = MaterialTheme.typography.titleSmall)
                            Text(info.content, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(on, { set(it) })
                    }
                }
                if (settings.imdbAkas || settings.animeOffline) {
                    if (mediaFiles.isNotBlank()) Text(mediaFiles, style = MaterialTheme.typography.bodySmall)
                    TextButton({ vm.refreshMediaFiles() }) { Text("Mettre à jour ces fichiers maintenant (Wi-Fi)") }
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                AniDbAccount(keys, setKey = { f, v -> vm.setMediaKey("anidbudp.$f", v) }, open = { runCatching { uri.openUri(it) } })
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text("Mentions", style = MaterialTheme.typography.titleSmall)
                MediaCatalog.ALL.mapNotNull { it.credit }.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(close) { Text("Fermer") } },
    )
}

@Composable
private fun DbBlock(i: MediaDbInfo, on: Boolean, keys: Map<String, String>, setOn: (Boolean) -> Unit, setKey: (String, String?) -> Unit, open: (String) -> Unit) {
    val hasKeys = i.fields.filter { !it.optional }.all { !keys["${i.id}.${it.id}"].isNullOrBlank() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(i.name + if (i.needsKey && !hasKeys) " · clé à entrer" else "", style = MaterialTheme.typography.titleSmall)
            Text(i.content, style = MaterialTheme.typography.bodySmall)
        }
        Switch(on, setOn)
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
            label = { Text(label + if (secret && !current.isNullOrBlank()) " (enregistrée)" else "") },
            visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
        TextButton({ if (text.isNotBlank()) save(text.trim()); if (secret) text = "" }, enabled = text.isNotBlank()) { Text("OK") }
        if (!current.isNullOrBlank()) TextButton({ save(null); text = "" }) { Text("Effacer") }
    }
}

@Composable
private fun AniDbAccount(keys: Map<String, String>, setKey: (String, String?) -> Unit, open: (String) -> Unit) {
    Text("AniDB : identifier un fichier eMule", style = MaterialTheme.typography.titleSmall)
    Text("Dans une recherche eMule, « Identifier sur AniDB » dit quel animé, quel épisode et quel groupe correspondent à l'empreinte eD2k " +
        "d'un fichier. Seulement quand tu le demandes, fichier par fichier ; chaque réponse est gardée sur le téléphone pour ne jamais redemander. " +
        "L'appli respecte les règles d'AniDB : 2 à 4 secondes entre deux messages, déconnexion après 30 minutes sans usage, et pause d'au moins " +
        "30 minutes si AniDB le demande. La recherche de titres AniDB, elle, ne demande rien : la liste est sur le téléphone.",
        style = MaterialTheme.typography.bodySmall)
    Text("1. Crée un compte AniDB (gratuit) si tu n'en as pas.", style = MaterialTheme.typography.bodySmall)
    Text("2. AniDB exige que chaque logiciel soit enregistré (nom en minuscules, 4 à 16 lettres). Enregistre le client « partagep2p », version 1, " +
        "depuis ton compte, comme l'explique la page de l'API UDP d'AniDB, puis mets ici ce nom s'il est différent.", style = MaterialTheme.typography.bodySmall)
    Text("3. Dans les réglages de ton compte AniDB, choisis une « clé API UDP » : avec elle, tout est chiffré et ton mot de passe ne circule jamais en clair.",
        style = MaterialTheme.typography.bodySmall)
    TextButton({ open("https://wiki.anidb.net/UDP_API_Definition") }) { Text("Ouvrir la page de l'API UDP d'AniDB") }
    TextButton({ open("https://anidb.net/") }) { Text("Ouvrir AniDB") }
    KeyField("Identifiant AniDB", keys["anidbudp.user"], secret = false) { setKey("user", it) }
    KeyField("Mot de passe AniDB", keys["anidbudp.password"], secret = true) { setKey("password", it) }
    KeyField("Clé API UDP (conseillée)", keys["anidbudp.apikey"], secret = true) { setKey("apikey", it) }
    KeyField("Nom du client enregistré", keys["anidbudp.client"] ?: "partagep2p", secret = false) { setKey("client", it) }
}
