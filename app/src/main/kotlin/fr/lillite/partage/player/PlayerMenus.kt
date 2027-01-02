package fr.lillite.partage.player

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import fr.lillite.partage.R
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.media.ContactSheet
import fr.lillite.partage.core.media.MediaFacts
import fr.lillite.partage.core.media.PlayerGestures
import fr.lillite.partage.core.media.PlayerSettings
import fr.lillite.partage.core.media.SubtitleNeighbours
import fr.lillite.partage.core.media.SubtitleShift
import fr.lillite.partage.core.media.VoiceBoost
import fr.lillite.partage.files.openToReplace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

internal enum class PlayerMenu { AUDIO, SUBTITLES, VIDEO, CHAPTERS, SPEED, INFO, SHEET, QUEUE, OUTSIDE }

@Composable
internal fun PlayerMenus(m: PlayerMenu, player: ExoPlayer, s: PlayerSettings, item: PlayItem?, items: List<PlayItem>, onOutside: (PlayItem, String?) -> Unit, close: () -> Unit) {
    when (m) {
        PlayerMenu.AUDIO -> TrackDialog(player, C.TRACK_TYPE_AUDIO, R.string.lecteur_pistes_audio, close) { SoundChoices(s) }
        PlayerMenu.VIDEO -> TrackDialog(player, C.TRACK_TYPE_VIDEO, R.string.lecteur_pistes_video, close)
        PlayerMenu.SUBTITLES -> SubtitleDialog(player, item, s, close)
        PlayerMenu.CHAPTERS -> ChapterDialog(player, close)
        PlayerMenu.SPEED -> SpeedDialog(player, close)
        PlayerMenu.INFO -> InfoDialog(item, player, close)
        PlayerMenu.SHEET -> if (item != null) SheetDialog(item, player, close) else LaunchedEffect(Unit) { close() }
        PlayerMenu.QUEUE -> QueueDialog(player, items, close)
        PlayerMenu.OUTSIDE -> if (item != null) OutsideDialog(item, onOutside, close) else LaunchedEffect(Unit) { close() }
    }
}

/** A choice in a list, with the right size and role for TalkBack (LG-11). */
@Composable
internal fun Choice(text: String, selected: Boolean, enabled: Boolean = true, tag: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(text, Modifier.padding(start = 12.dp))
    }
}

/** LG-3: a track's name: its label, language and what it is. */
internal fun trackName(f: androidx.media3.common.Format, index: Int, words: MediaFacts.Words): String {
    val lang = f.language?.takeIf { it != "und" }?.let { Locale.forLanguageTag(it).getDisplayName(Locale.getDefault()) }
    val facts = MediaFacts.facts(MediaInspect.track(f), words)
    return listOfNotNull(f.label, lang, facts).distinct().joinToString(" · ").ifBlank { "#${index + 1}" }
}

/** LG-3: the tracks of one kind (audio or video), the one playing checked. */
@OptIn(UnstableApi::class)
@Composable
private fun TrackDialog(player: ExoPlayer, type: Int, title: Int, close: () -> Unit, more: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    val words = remember { MediaInspect.words(context) }
    val groups = player.currentTracks.groups.filter { it.type == type }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (groups.isEmpty()) Text(stringResource(R.string.lecteur_aucune_piste))
                var n = 0
                groups.forEach { g ->
                    for (i in 0 until g.length) {
                        val f = g.getTrackFormat(i)
                        val k = n++
                        Choice(trackName(f, k, words), g.isTrackSelected(i), g.isTrackSupported(i), "piste-$type-$k") {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(type, false)
                                .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                                .build()
                            close()
                        }
                    }
                }
                more()
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.lecteur_fermer)) } },
    )
}

/** LG-37: louder voices and skipped silences, the same settings as Réglages › Lecteur, heard at once. */
@Composable
private fun SoundChoices(s: PlayerSettings) {
    val prefs = (LocalContext.current.applicationContext as fr.lillite.partage.PartageApp).prefs
    fun set(change: (PlayerSettings) -> PlayerSettings) = prefs.update { it.copy(player = change(it.player).clamped()) }
    Text(stringResource(R.string.lecteur_r_voix), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmall)
    VoiceBoost.entries.forEach { b -> Choice(stringResource(voiceName(b)), b == s.voiceBoost, tag = "voix-${b.name}") { set { it.copy(voiceBoost = b) } } }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 8.dp).testTag("silences")
            .toggleable(s.skipSilence, role = Role.Switch) { v -> set { it.copy(skipSilence = v) } },
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.lecteur_r_silences), Modifier.weight(1f))
        Switch(s.skipSilence, null)
    }
}

internal fun voiceName(b: VoiceBoost): Int = when (b) {
    VoiceBoost.OFF -> R.string.lecteur_voix_eteint
    VoiceBoost.NORMAL -> R.string.lecteur_voix_normal
    VoiceBoost.STRONG -> R.string.lecteur_voix_fort
}

/**
 * LG-3, LG-4: subtitles: the tracks of the file and the files found next to it, « Aucun », a file
 * added through the system's picker, and the delay (for subtitle files: their times are rewritten).
 */
@OptIn(UnstableApi::class)
@Composable
private fun SubtitleDialog(player: ExoPlayer, item: PlayItem?, s: PlayerSettings, close: () -> Unit) {
    val context = LocalContext.current
    var online by remember { mutableStateOf(false) }
    if (online && item != null) {
        val keys = (context.applicationContext as fr.lillite.partage.PartageApp).engines.mediaKeys
        val isPrivate = remember(item.key) { OnlineSubtitles.isPrivate(context, item) }
        OnlineSubtitlesDialog(player, item, keys, s.subtitleLanguages, isPrivate, close)
        return
    }
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var offset by remember { mutableLongStateOf(SubtitleDelays.of(item?.key)) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || item == null) return@rememberLauncherForActivityResult
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        val ext = name.substringAfterLast('.', "srt")
        val sub = SubFile(uri.toString(), SubtitleNeighbours.mimeOf(ext), SubtitleNeighbours.languageOf(name.substringBeforeLast('.').substringAfterLast('.')), name, ext = ext, added = true)
        SubtitleSwap.add(player, item, sub)
        close()
    }
    val words = remember { MediaInspect.words(context) }
    val groups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
    val off = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) || groups.none { it.isSelected }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.lecteur_sous_titres)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Choice(stringResource(R.string.lecteur_aucun), off, tag = "sous-titres-aucun") {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                    close()
                }
                var n = 0
                groups.forEach { g ->
                    for (i in 0 until g.length) {
                        val k = n++
                        Choice(trackName(g.getTrackFormat(i), k, words), !off && g.isTrackSelected(i), g.isTrackSupported(i), "sous-titres-$k") {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                                .build()
                            close()
                        }
                    }
                }
                TextButton({ pick.launch(arrayOf("application/x-subrip", "text/*", "application/*", "*/*")) }, Modifier.testTag("sous-titres-ajouter")) {
                    Text(stringResource(R.string.lecteur_sous_titres_ajouter))
                }
                // LG-16: OpenSubtitles.com, with the user's own key
                if (item != null) {
                    TextButton({ online = true }, Modifier.testTag("sous-titres-chercher-en-ligne")) { Text(stringResource(R.string.st_en_ligne_chercher)) }
                }
                if (item != null && item.subtitles.isNotEmpty()) {
                    Text(stringResource(R.string.lecteur_decalage, offset), style = MaterialTheme.typography.titleSmall)
                    Slider(offset.toFloat(), { offset = (it / STEP_MS).toLong() * STEP_MS }, valueRange = -MAX_DELAY_MS.toFloat()..MAX_DELAY_MS.toFloat(), modifier = Modifier.testTag("sous-titres-decalage"))
                    TextButton({
                        scope.launch {
                            SubtitleDelays.set(item.key, offset)
                            val failed = SubtitleSwap.shifted(context, player, item, offset)
                            if (failed > 0) android.widget.Toast.makeText(context, res.getString(R.string.lecteur_decalage_echec, failed), android.widget.Toast.LENGTH_LONG).show()
                            close()
                        }
                    }) { Text(stringResource(R.string.lecteur_appliquer)) }
                    Text(stringResource(R.string.lecteur_decalage_aide), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.lecteur_fermer)) } },
    )
}

/** The delay chosen for each file's subtitles, for the time the app runs. */
internal object SubtitleDelays {
    private val byKey = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun of(key: String?): Long = key?.let { byKey[it] } ?: 0L

    fun set(key: String, ms: Long) {
        byKey[key] = ms
    }

    /** The original of a shifted copy, so a second delay starts again from the real file. */
    private val originals = java.util.concurrent.ConcurrentHashMap<String, SubFile>()

    fun original(s: SubFile): SubFile = originals[s.uri] ?: s

    fun remember(copy: SubFile, original: SubFile) {
        originals[copy.uri] = original
    }
}

/** Changing the subtitles of the file playing: its MediaItem is rebuilt, the position kept. */
internal object SubtitleSwap {
    fun add(player: ExoPlayer, item: PlayItem, sub: SubFile) = replace(player, item.copy(subtitles = listOf(sub) + item.subtitles.map { it.copy(added = false) }), select = sub)

    /**
     * LG-4: each subtitle file of [item] rewritten [offsetMs] later (a copy in the cache, the
     * original untouched; the local stream read too, any encoding written back as UTF-8).
     * Returns how many files could not be read (they stay as they were).
     */
    suspend fun shifted(context: android.content.Context, player: ExoPlayer, item: PlayItem, offsetMs: Long): Int {
        val dir = File(context.cacheDir, "lecteur-sous-titres").apply { mkdirs() }
        var failed = 0
        val subs = withContext(Dispatchers.IO) {
            item.subtitles.map { s ->
                val original = SubtitleDelays.original(s)
                runCatching {
                    val text = SubtitleShift.decode(read(context, original.uri))
                    val out = File(dir, "${original.uri.hashCode().toUInt()}-$offsetMs.${original.ext}")
                    out.writeBytesAtomically(SubtitleShift.shift(text, original.ext, offsetMs).toByteArray())
                    original.copy(uri = android.net.Uri.fromFile(out).toString()).also { SubtitleDelays.remember(it, original) }
                }.getOrElse {
                    failed++
                    s
                }
            }
        }
        replace(player, item.copy(subtitles = subs), select = null)
        return failed
    }

    /** The bytes of a subtitle file: content:// or file:// by the resolver, the local stream by HTTP. */
    internal fun read(context: android.content.Context, uri: String): ByteArray {
        val u = android.net.Uri.parse(uri)
        if (u.scheme == "http" || u.scheme == "https") {
            val c = java.net.URL(uri).openConnection().apply {
                connectTimeout = READ_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
            }
            return c.getInputStream().use { it.readBytes() }
        }
        return requireNotNull(context.contentResolver.openInputStream(u)) { "illisible" }.use { it.readBytes() }
    }

    private fun replace(player: ExoPlayer, item: PlayItem, select: SubFile?) {
        val i = player.currentMediaItemIndex
        val pos = player.currentPosition
        PlayerSaver.items = PlayerSaver.items + (item.key to item)
        player.replaceMediaItem(i, PlayerActivity.mediaItem(item))
        player.seekTo(i, pos)
        if (select == null) return
        // the file added is chosen over any track picked before, as soon as the tracks are known
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).clearOverridesOfType(C.TRACK_TYPE_TEXT).build()
        val id = PlayerActivity.subtitleId(select)
        player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                val g = tracks.groups.firstOrNull { gr -> gr.type == C.TRACK_TYPE_TEXT && (0 until gr.length).any { gr.getTrackFormat(it).id?.contains(id) == true } } ?: return
                player.removeListener(this)
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, 0)).build()
            }
        })
    }

    private const val READ_TIMEOUT_MS = 15_000
}

/** LG-3: the chapters of the file (Matroska, MP4), each a jump. */
@OptIn(UnstableApi::class)
@Composable
private fun ChapterDialog(player: ExoPlayer, close: () -> Unit) {
    val chapters = remember(player.currentTracks) {
        player.currentTracks.groups.flatMap { g -> (0 until g.length).flatMap { MediaInspect.chapters(g.getTrackFormat(it).metadata) } }
            .distinctBy { it.startMs }.sortedBy { it.startMs }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.lecteur_chapitres)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (chapters.isEmpty()) Text(stringResource(R.string.lecteur_aucun_chapitre))
                val pos = player.currentPosition
                val now = chapters.lastOrNull { it.startMs <= pos }
                chapters.forEachIndexed { i, c ->
                    Choice("${PlayerGestures.clock(c.startMs)}  ${c.title.ifBlank { stringResource(R.string.lecteur_chapitre_n, i + 1) }}", c == now, tag = "chapitre-$i") {
                        player.seekTo(c.startMs)
                        close()
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.lecteur_fermer)) } },
    )
}

/** LG-8: the facts of the file, read by the inspector (also before the file is finished). */
@Composable
internal fun InfoDialog(item: PlayItem?, player: ExoPlayer?, close: () -> Unit) {
    val context = LocalContext.current
    var facts by remember { mutableStateOf<MediaInspect.Facts?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    val uri = item?.uri ?: player?.currentMediaItem?.localConfiguration?.uri?.toString()
    val words = remember { MediaInspect.words(context) }
    LaunchedEffect(uri) {
        if (uri == null) return@LaunchedEffect
        runCatching { MediaInspect.facts(context, uri) }.onSuccess { facts = it }.onFailure { failed = it.message ?: it.javaClass.simpleName }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.lecteur_infos)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("lecteur-infos-texte")) {
                item?.let { Text(it.title, style = MaterialTheme.typography.titleSmall) }
                val f = facts
                when {
                    f != null -> {
                        val name = item?.title.orEmpty()
                        Text(stringResource(R.string.lecteur_infos_conteneur, MediaFacts.container(name)))
                        if (f.durationMs > 0) Text(stringResource(R.string.lecteur_infos_duree, PlayerGestures.clock(f.durationMs)))
                        MediaFacts.overallRate(item?.sizeBytes ?: -1, f.durationMs)?.let { Text(stringResource(R.string.lecteur_infos_debit, MediaFacts.rate(it, words))) }
                        f.tracks.forEach { Text(MediaFacts.line(it, words)) }
                        if (f.chapters.isNotEmpty()) Text(stringResource(R.string.lecteur_infos_chapitres, f.chapters.size))
                    }

                    failed != null -> Text(stringResource(R.string.lecteur_infos_echec, failed!!))

                    else -> LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.lecteur_fermer)) } },
    )
}

/** LG-9: the contact sheet: 9, 12 or 16 frames, saved where the user picks, or shared. */
@Composable
internal fun SheetDialog(item: PlayItem, player: ExoPlayer?, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var count by remember { mutableIntStateOf(ContactSheet.MIN) }
    var done by remember { mutableIntStateOf(-1) }
    var sheet by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        val b = sheet ?: return@rememberLauncherForActivityResult
        if (uri != null) scope.launch(Dispatchers.IO) {
            runCatching { context.contentResolver.openToReplace(uri)?.use { b.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) } }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.lecteur_planche)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val b = sheet
                when {
                    b != null -> Image(b.asImageBitmap(), stringResource(R.string.lecteur_planche), Modifier.fillMaxWidth().testTag("planche-image"))

                    done >= 0 -> {
                        Text(stringResource(R.string.lecteur_planche_avance, done, count))
                        LinearProgressIndicator({ done.toFloat() / count }, Modifier.fillMaxWidth())
                    }

                    else -> listOf(9, 12, 16).forEach { n -> Choice(stringResource(R.string.lecteur_planche_images, n), n == count, tag = "planche-$n") { count = n } }
                }
                failed?.let { Text(stringResource(R.string.lecteur_planche_echec, it)) }
                if (item.isStream) Text(stringResource(R.string.lecteur_planche_en_cours), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            val b = sheet
            if (b == null) {
                TextButton({
                    done = 0
                    scope.launch {
                        val d = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0 } ?: runCatching { MediaInspect.facts(context, item.uri).durationMs }.getOrDefault(-1)
                        runCatching { MediaInspect.sheet(context, item.uri, d, count) { done = it } }
                            .onSuccess { sheet = it }.onFailure {
                                failed = it.message ?: it.javaClass.simpleName
                                done = -1
                            }
                    }
                }, enabled = done < 0, modifier = Modifier.testTag("planche-faire")) { Text(stringResource(R.string.lecteur_planche_faire)) }
            } else {
                Row {
                    TextButton({ save.launch(ContactSheet.fileName(item.title)) }) { Text(stringResource(R.string.lecteur_enregistrer)) }
                    TextButton({
                        scope.launch { runCatching { share(context, b, item.title) }.onFailure { failed = it.message ?: it.javaClass.simpleName } }
                    }) { Text(stringResource(R.string.lecteur_partager)) }
                }
            }
        },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.lecteur_fermer)) } },
    )
}

private suspend fun share(context: android.content.Context, b: Bitmap, title: String) {
    val f = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "partage").apply { mkdirs() }
        File(dir, ContactSheet.fileName(title)).also { out ->
            val bytes = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
            out.writeBytesAtomically(bytes)
        }
    }
    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fichiers", f)
    val i = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(i, context.getString(R.string.lecteur_partager)))
}

private const val STEP_MS = 50L
private const val MAX_DELAY_MS = 10_000L
private const val JPEG_QUALITY = 90
