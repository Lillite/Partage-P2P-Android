package fr.lillite.partage.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import fr.lillite.partage.R
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.media.OpenSubtitles
import fr.lillite.partage.core.media.OpenSubtitlesHash
import fr.lillite.partage.core.media.SubtitleNeighbours
import fr.lillite.partage.search.media.MediaKeys
import fr.lillite.partage.ui.RowControl
import fr.lillite.partage.ui.checkRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * LG-16, the account part of Réglages › Lecteur: how to get a key (with the direct link), the
 * key and the account typed once and sealed, checked against OpenSubtitles, the day's quota.
 */
@Composable
internal fun OpenSubtitlesSettings(keys: MediaKeys) {
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val kept by keys.keys.collectAsState()
    var key by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<Checked?>(null) }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("reglages-opensubtitles")) {
        Text(stringResource(R.string.st_en_ligne_aide), style = MaterialTheme.typography.bodySmall)
        TextButton({ uri.openUri(OpenSubtitles.KEY_PAGE) }, Modifier.testTag("opensubtitles-lien")) { Text(stringResource(R.string.st_en_ligne_lien)) }
        val hasKey = kept[OnlineSubtitles.KEY] != null
        val hasUser = kept[OnlineSubtitles.USER] != null
        Text(stringResource(if (hasKey) R.string.st_en_ligne_cle_gardee else R.string.st_en_ligne_cle_absente), style = MaterialTheme.typography.bodyMedium)
        Secret(R.string.st_en_ligne_cle, key, "opensubtitles-cle", password = true) { key = it }
        Secret(R.string.st_en_ligne_compte, user, "opensubtitles-compte", password = false) { user = it }
        Secret(R.string.st_en_ligne_mdp, pass, "opensubtitles-mdp", password = true) { pass = it }
        if (hasUser) Text(stringResource(R.string.st_en_ligne_compte_garde, kept[OnlineSubtitles.USER].orEmpty()), style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                {
                    busy = true
                    scope.launch {
                        status = withContext(Dispatchers.IO) { save(keys, key, user, pass) }
                        key = ""
                        pass = ""
                        busy = false
                    }
                },
                enabled = !busy && (key.isNotBlank() || hasKey),
                modifier = Modifier.testTag("opensubtitles-verifier"),
            ) { Text(stringResource(R.string.st_en_ligne_verifier)) }
            if (busy) CircularProgressIndicator(Modifier.padding(start = 12.dp))
            if (hasKey) {
                TextButton({
                    // six sealed writes: off the main thread
                    scope.launch {
                        withContext(Dispatchers.IO) { OnlineSubtitles.forget(keys) }
                        status = null
                    }
                }, Modifier.testTag("opensubtitles-oublier")) { Text(stringResource(R.string.st_en_ligne_oublier)) }
            }
        }
        status?.let { c ->
            val text = when (c) {
                is Checked.Quota -> stringResource(R.string.st_en_ligne_quota, c.left)
                is Checked.PerDay -> stringResource(R.string.st_en_ligne_quota_jour, c.allowed)
                Checked.KeyOk -> stringResource(R.string.st_en_ligne_cle_ok)
                is Checked.Waiting -> stringResource(R.string.st_en_ligne_vpn)
                is Checked.Refused -> stringResource(R.string.st_en_ligne_erreur, c.why)
            }
            Text(text, Modifier.testTag("opensubtitles-etat"), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** What the check said. */
private sealed interface Checked {
    data class Quota(val left: Int) : Checked

    /** The account's downloads a day, when OpenSubtitles does not say how many are left. */
    data class PerDay(val allowed: Int) : Checked

    data object KeyOk : Checked

    data class Waiting(val why: String) : Checked

    data class Refused(val why: String) : Checked
}

/** Keeps what was typed (blank = keep the one already sealed), then checks it: the account's quota, or why not. */
private fun save(keys: MediaKeys, key: String, user: String, pass: String): Checked {
    if (key.isNotBlank()) keys.set(OnlineSubtitles.KEY, key)
    if (user.isNotBlank()) keys.set(OnlineSubtitles.USER, user)
    if (pass.isNotBlank()) keys.set(OnlineSubtitles.PASSWORD, pass)
    OnlineSubtitles.waiting()?.let { return Checked.Waiting(it) }
    return runCatching {
        val a = OnlineSubtitles.signIn(keys)
        // a key alone: one search tells if OpenSubtitles accepts it
        if (a == null) OpenSubtitles(requireNotNull(keys[OnlineSubtitles.KEY]), OnlineSubtitles.http, OnlineSubtitles.base).search("0000000000000000", 1, null, emptyList())
        if (a == null) return@runCatching Checked.KeyOk
        val left = runCatching { OnlineSubtitles.client(keys).remaining() }.getOrNull()
        left?.let { keys.set(OnlineSubtitles.REMAINING, it.toString()) }
        left?.let { Checked.Quota(it) } ?: a.allowedDownloads?.let { Checked.PerDay(it) } ?: Checked.KeyOk
    }.getOrElse { Checked.Refused(it.message ?: it.javaClass.simpleName) }
}

@Composable
private fun Secret(label: Int, value: String, tag: String, password: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth().testTag(tag), label = { Text(stringResource(label)) }, singleLine = true,
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Text, autoCorrectEnabled = false),
    )
}

/**
 * LG-16, LG-19, LG-20 in the player: subtitles for the file playing, by its hash first (a
 * finished file), by its name when allowed (a private torrent needs the yes ticked here); the
 * one chosen is downloaded, kept next to the app's cache and shown at once. While the VPN is
 * down the search waits and goes as soon as it is back.
 */
@Composable
internal fun OnlineSubtitlesDialog(player: ExoPlayer, item: PlayItem, keys: MediaKeys, languages: List<String>, privateTorrent: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var byName by remember { mutableStateOf(!privateTorrent) }
    var found by remember { mutableStateOf<List<OpenSubtitles.Found>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var waiting by remember { mutableStateOf<String?>(null) }
    // the downloads left as last said by OpenSubtitles (after a check or a download)
    val quota = remember { keys[OnlineSubtitles.REMAINING]?.toIntOrNull() }
    var round by remember { mutableIntStateOf(0) }
    val noKey = !OnlineSubtitles.configured(keys)
    LaunchedEffect(byName, round) {
        if (noKey) return@LaunchedEffect
        found = null
        error = null
        while (true) {
            waiting = OnlineSubtitles.waiting()
            if (waiting == null) break
            delay(WAIT_MS)
        }
        val r = withContext(Dispatchers.IO) { runCatching { search(keys, item, languages, OpenSubtitles.query(item.title, privateTorrent, byName)) } }
        r.onSuccess { found = it }.onFailure { error = it.message ?: it.javaClass.simpleName }
    }
    AlertDialog(
        onDismissRequest = close,
        modifier = Modifier.testTag("sous-titres-en-ligne"),
        title = { Text(stringResource(R.string.st_en_ligne_titre)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when {
                    noKey -> Text(stringResource(R.string.st_en_ligne_sans_cle))
                    waiting != null -> Text(stringResource(R.string.st_en_ligne_vpn), Modifier.testTag("sous-titres-vpn"))
                    error != null -> Text(stringResource(R.string.st_en_ligne_erreur, error.orEmpty()))
                    found == null -> CircularProgressIndicator()
                    found.isNullOrEmpty() -> Text(stringResource(R.string.st_en_ligne_rien))
                }
                if (privateTorrent && !noKey) {
                    Row(Modifier.checkRow(byName) { byName = it }.testTag("sous-titres-par-nom"), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(byName, null, RowControl)
                        Text(stringResource(R.string.st_en_ligne_nom_prive), style = MaterialTheme.typography.bodySmall)
                    }
                }
                quota?.let { Text(stringResource(R.string.st_en_ligne_quota, it), style = MaterialTheme.typography.bodySmall) }
                found.orEmpty().forEachIndexed { i, f ->
                    Column(
                        Modifier.fillMaxWidth().clickable {
                            scope.launch {
                                val got = withContext(Dispatchers.IO) { runCatching { fetch(context, keys, f) } }
                                got.onSuccess { (sub, left) ->
                                    SubtitleSwap.add(player, item, sub)
                                    val said = left?.let { res.getString(R.string.st_en_ligne_charge_quota, it) } ?: res.getString(R.string.st_en_ligne_charge)
                                    android.widget.Toast.makeText(context, said, android.widget.Toast.LENGTH_LONG).show()
                                    close()
                                }.onFailure { error = it.message }
                            }
                        }.padding(vertical = 8.dp).testTag("sous-titres-resultat-$i"),
                    ) {
                        Text(f.release.ifBlank { f.fileName })
                        Text(
                            listOfNotNull(
                                f.language,
                                stringResource(R.string.st_en_ligne_exact).takeIf { f.hashMatch },
                                stringResource(R.string.st_en_ligne_machine).takeIf { f.machineMade },
                                stringResource(R.string.st_en_ligne_malentendants).takeIf { f.hearingImpaired },
                                pluralStringResource(R.plurals.st_en_ligne_telechargements, f.downloads, f.downloads),
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                if (error != null) OutlinedButton({ round++ }) { Text(stringResource(R.string.st_en_ligne_reessayer)) }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.lecteur_fermer)) } },
    )
}

/** By hash for a whole file on disk (a torrent's file once finished too; says no name), by [name] when allowed. */
private fun search(keys: MediaKeys, item: PlayItem, languages: List<String>, name: String?): List<OpenSubtitles.Found> {
    // a torrent's file is read from disk (file://) once finished: then its hash is whole
    val finished = !item.isStream || item.uri.startsWith("file:")
    val file = item.path?.takeIf { finished }?.let { java.io.File(it) }?.takeIf { OpenSubtitles.hashable(it, item.sizeBytes) }
    val hash = file?.let { runCatching { OpenSubtitlesHash.of(it) }.getOrNull() }
    if (hash == null && name == null) return emptyList()
    val langs = languages.map { it.substringBefore('-').lowercase() }.ifEmpty { listOf(java.util.Locale.getDefault().language) }
    return withToken(keys) { it.search(hash, file?.length(), name, langs) }
}

/** Downloads [f] into the app's cache (sous-titres/) and gives it as a subtitle file, with the downloads left. */
private fun fetch(context: android.content.Context, keys: MediaKeys, f: OpenSubtitles.Found): Pair<SubFile, Int?> {
    val d = withToken(keys) { it.download(f.fileId) }
    d.remaining?.let { keys.set(OnlineSubtitles.REMAINING, it.toString()) }
    val text = OnlineSubtitles.client(keys).fetch(d.link)
    val dir = java.io.File(context.cacheDir, "sous-titres").apply { mkdirs() }
    val name = d.fileName.ifBlank { f.fileName }.replace(Regex("""[^\p{L}\p{N}._ -]"""), "_").take(NAME_MAX).ifBlank { "sous-titres.srt" }
    val out = java.io.File(dir, "${f.fileId}-$name")
    out.writeBytesAtomically(text.toByteArray())
    val ext = name.substringAfterLast('.', "srt").lowercase()
    val sub = SubFile(android.net.Uri.fromFile(out).toString(), SubtitleNeighbours.mimeOf(ext), f.language.ifBlank { null }, f.release.ifBlank { name }, ext = ext, added = true)
    return sub to d.remaining
}

/** A refused token (401) signs in again once. */
private fun <T> withToken(keys: MediaKeys, call: (OpenSubtitles) -> T): T = try {
    call(OnlineSubtitles.client(keys))
} catch (e: OpenSubtitles.Failure) {
    if (e.code != UNAUTHORIZED) throw e
    OnlineSubtitles.dropToken(keys)
    call(OnlineSubtitles.client(keys))
}

private const val WAIT_MS = 3_000L
private const val NAME_MAX = 120
private const val UNAUTHORIZED = 401
