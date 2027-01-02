package fr.lillite.partage.player

import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenLockRotation
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import fr.lillite.partage.PartageApp
import fr.lillite.partage.R
import fr.lillite.partage.core.media.Aspect
import fr.lillite.partage.core.media.Availability
import fr.lillite.partage.core.media.PlayerGestures
import fr.lillite.partage.core.media.PlayerSettings
import fr.lillite.partage.player.tv.tvCasting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What the player shows over the picture, changed by the gestures (LG-6). */
internal class Overlay {
    var controls by mutableStateOf(true)
    var locked by mutableStateOf(false)
    var hint by mutableStateOf<String?>(null)
    var zoom by mutableFloatStateOf(1f)

    /** LG-2: the parts of the file already there (empty: a local file, or not read yet). */
    var slices by mutableStateOf(BooleanArray(0))

    /** LG-28: the file still comes through the local stream. */
    var stream by mutableStateOf(false)
    var size by mutableLongStateOf(-1L)

    /** LG-15: the list of TVs is open. */
    var tv by mutableStateOf(false)

    /** AL-6: keys pressed (keyboard, remote): each one gives the controls on screen their time again. */
    var keys by mutableIntStateOf(0)

    /** AL-6: the controls were just called by a key: « Lecture » takes the focus. */
    var byKey by mutableStateOf(false)
}

@OptIn(UnstableApi::class)
@Composable
internal fun PlayerScreen(
    player: ExoPlayer?,
    settings: PlayerSettings,
    inPip: Boolean,
    asking: Boolean,
    items: List<PlayItem>,
    onAnswer: (Boolean, String?) -> Unit,
    onOutside: (PlayItem, String?) -> Unit,
    onClose: () -> Unit,
    onRotation: (Boolean) -> Unit,
    onPip: () -> Unit,
    resume: ResumeOffer? = null,
    onResume: (Boolean?) -> Unit = {},
    openTv: Boolean = false,
    onTvOpened: () -> Unit = {},
) {
    val o = remember { Overlay() }
    Box(
        Modifier.fillMaxSize().background(Color.Black).testTag("lecteur").onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown && !o.locked) o.keys++
            false
        },
    ) {
        if (asking) AskDialog(items.firstOrNull(), onAnswer)
        if (player == null) {
            if (!asking) CircularProgressIndicator(Modifier.align(Alignment.Center))
            return@Box
        }
        val state = rememberPlayerState(player)
        var aspect by remember { mutableStateOf(settings.aspect) }
        val context = LocalContext.current
        val scrub = remember(player) { Scrubber(player) { PlayerSaver.saveNow(context) } }
        DisposableEffect(scrub) { onDispose { scrub.cancel() } }
        Picture(player, settings, aspect, o.zoom, scrub.active)
        if (inPip) return@Box
        val current = items.firstOrNull { it.key == state.mediaId }
        Slices(current, o, scrub.active)
        if (settings.gestures) Gestures(player, settings, o, scrub)
        else Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { o.controls = !o.controls }) })
        // AL-6: with a screen reader the controls stay: finding them again takes longer than their few seconds
        // LG-27: they stay too under a finger still moving along the bar
        val held = rememberTouchExploration() || scrub.active
        LaunchedEffect(o.controls, state.playing, held, o.keys) {
            if (o.controls && state.playing && !held) {
                delay(HIDE_MS)
                o.controls = false
            }
        }
        o.hint?.let { h ->
            Text(h, Modifier.align(Alignment.Center).background(Color(0xAA000000), RoundedCornerShape(8.dp)).padding(16.dp), color = Color.White)
            LaunchedEffect(h, scrub.active) {
                if (scrub.active) return@LaunchedEffect
                delay(HINT_MS)
                o.hint = null
            }
        }
        LaunchedEffect(openTv) {
            if (openTv) {
                o.tv = true
                onTvOpened()
            }
        }
        if (tvCasting(player, current, o)) return@Box
        if (!o.locked) ControlsSwitch(o)
        resume?.let { r -> ResumeChip(r, onResume) }
        if (!scrub.active) Missing(player, current)
        state.error?.let { e ->
            Text(
                stringResource(R.string.lecteur_erreur, e),
                Modifier.align(Alignment.Center).background(Color(0xCC000000), RoundedCornerShape(8.dp)).padding(16.dp).testTag("lecteur-erreur"),
                color = Color.White,
            )
        }
        if (o.locked) {
            IconButton({
                o.locked = false
                o.controls = true
            }, Modifier.align(Alignment.TopEnd).padding(16.dp).testTag("lecteur-deverrouiller")) {
                Icon(Icons.Filled.Lock, stringResource(R.string.lecteur_deverrouiller), tint = Color.White)
            }
            return@Box
        }
        AnimatedVisibility(o.controls, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
            Controls(
                player, state, settings, current, items, o, scrub,
                aspect = aspect, onAspect = {
                    aspect = it
                    o.zoom = 1f
                },
                onOutside = onOutside, onClose = onClose, onRotation = onRotation, onPip = onPip,
            )
        }
    }
}

/** LG-5: « Reprendre à hh:mm », offered when the settings ask before resuming a file. */
internal data class ResumeOffer(val key: String, val positionMs: Long)

@Composable
private fun ResumeChip(r: ResumeOffer, onResume: (Boolean?) -> Unit) {
    Box(Modifier.fillMaxSize().padding(bottom = 140.dp), contentAlignment = Alignment.BottomCenter) {
        Row(Modifier.background(Color(0xCC000000), RoundedCornerShape(8.dp)).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ onResume(true) }, Modifier.testTag("lecteur-reprendre-a")) {
                Text(stringResource(R.string.lecteur_reprendre_a, PlayerGestures.clock(r.positionMs)), color = Color.White)
            }
            TextButton({ onResume(false) }) { Text(stringResource(R.string.lecteur_depuis_debut), color = Color.White) }
        }
    }
    LaunchedEffect(r) {
        delay(RESUME_OFFER_MS)
        onResume(null)
    }
}

/** The picture and the subtitles, drawn by Media3's PlayerView (no controls of its own). */
@OptIn(UnstableApi::class)
@Composable
private fun Picture(player: ExoPlayer, s: PlayerSettings, aspect: Aspect, zoom: Float, scrubbing: Boolean) {
    AndroidView(
        factory = { c ->
            PlayerView(c).apply {
                useController = false
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                setKeepContentOnPlayerReset(true)
                this.player = player
            }
        },
        update = { v ->
            if (v.player !== player) v.player = player
            // each place the finger passes loads for an instant: no waiting circle over the pictures
            v.setShowBuffering(if (scrubbing) PlayerView.SHOW_BUFFERING_NEVER else PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            v.resizeMode = when (aspect) {
                Aspect.FIT, Aspect.RATIO_16_9, Aspect.RATIO_4_3 -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                Aspect.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                Aspect.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                Aspect.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            }
            v.subtitleView?.let {
                style(it, s)
                // LG-17: libass draws ASS over the picture, in the SubtitleView of this player
                AssSupport.show(it, player)
            }
        },
        modifier = Modifier.fillMaxSize().graphicsLayer {
            val r = when (aspect) {
                Aspect.RATIO_16_9 -> RATIO_16_9
                Aspect.RATIO_4_3 -> RATIO_4_3
                else -> 0f
            }
            val v = player.videoSize
            val native = if (v.width > 0 && v.height > 0) v.width * v.pixelWidthHeightRatio / v.height else 0f
            val stretch = if (r > 0f && native > 0f) r / native else 1f
            // « Zoom » goes a step further than « Remplir », which only crops to the screen
            val extra = if (aspect == Aspect.ZOOM) ZOOM_STEP else 1f
            scaleX = zoom * stretch * extra
            scaleY = zoom * extra
        },
    )
}

/** LG-4, LG-11: the subtitles' size, colours, box and height, or the system's caption style. */
@OptIn(UnstableApi::class)
private fun style(v: SubtitleView, s: PlayerSettings) {
    if (s.subtitleSystemStyle) {
        v.setUserDefaultStyle()
        v.setUserDefaultTextSize()
    } else {
        val bg = if (s.subtitleBackground) 0xCC000000.toInt() else android.graphics.Color.TRANSPARENT
        v.setStyle(CaptionStyleCompat(s.subtitleColor.toInt(), bg, android.graphics.Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, android.graphics.Color.BLACK, null))
        v.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * s.subtitleScale / 100f)
    }
    v.setBottomPaddingFraction(s.subtitleBottom / 100f)
}

/** LG-2: a clear message while the player waits for a part of the file that is not downloaded yet. */
@Composable
private fun Missing(player: ExoPlayer, item: PlayItem?) {
    if (item?.torrentId == null) return
    var waiting by remember { mutableStateOf(false) }
    LaunchedEffect(item.key) {
        while (true) {
            waiting = player.playbackState == Player.STATE_BUFFERING
            delay(POLL_MS)
        }
    }
    if (waiting) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Text(stringResource(R.string.lecteur_attente_pieces), Modifier.padding(bottom = 120.dp).background(Color(0xAA000000), RoundedCornerShape(8.dp)).padding(12.dp), color = Color.White)
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun Controls(
    player: ExoPlayer,
    state: PlayerState,
    s: PlayerSettings,
    item: PlayItem?,
    items: List<PlayItem>,
    o: Overlay,
    scrub: Scrubber,
    aspect: Aspect,
    onAspect: (Aspect) -> Unit,
    onOutside: (PlayItem, String?) -> Unit,
    onClose: () -> Unit,
    onRotation: (Boolean) -> Unit,
    onPip: () -> Unit,
) {
    var menu by remember { mutableStateOf<PlayerMenu?>(null) }
    var more by remember { mutableStateOf(false) }
    var rotationLocked by remember { mutableStateOf(false) }
    val play = remember { FocusRequester() }
    LaunchedEffect(o.byKey) {
        if (o.byKey) {
            runCatching { play.requestFocus() }
            o.byKey = false
        }
    }
    Box(Modifier.fillMaxSize().background(Color(0x66000000))) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.lecteur_fermer), tint = Color.White) }
            Text(item?.title ?: player.mediaMetadata.title?.toString().orEmpty(), Modifier.weight(1f), color = Color.White, maxLines = 1)
            IconButton({ menu = PlayerMenu.AUDIO }, Modifier.testTag("lecteur-audio")) { Icon(Icons.Filled.Audiotrack, stringResource(R.string.lecteur_pistes_audio), tint = Color.White) }
            IconButton({ menu = PlayerMenu.SUBTITLES }, Modifier.testTag("lecteur-sous-titres")) { Icon(Icons.Filled.Subtitles, stringResource(R.string.lecteur_sous_titres), tint = Color.White) }
            IconButton({ o.tv = true }, Modifier.testTag("lecteur-tele")) { Icon(Icons.Filled.Cast, stringResource(R.string.tele_lire_sur), tint = Color.White) }
            IconButton({ menu = PlayerMenu.INFO }, Modifier.testTag("lecteur-infos")) { Icon(Icons.Filled.Info, stringResource(R.string.lecteur_infos), tint = Color.White) }
            Box {
                IconButton({ more = true }, Modifier.testTag("lecteur-plus")) { Icon(Icons.Filled.MoreVert, stringResource(R.string.lecteur_plus), tint = Color.White) }
                DropdownMenu(more, { more = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.lecteur_pistes_video)) }, {
                        menu = PlayerMenu.VIDEO
                        more = false
                    })
                    DropdownMenuItem({ Text(stringResource(R.string.lecteur_chapitres)) }, {
                        menu = PlayerMenu.CHAPTERS
                        more = false
                    })
                    DropdownMenuItem({ Text(stringResource(R.string.lecteur_planche)) }, {
                        menu = PlayerMenu.SHEET
                        more = false
                    }, enabled = item != null)
                    DropdownMenuItem({ Text(stringResource(R.string.lecteur_file)) }, {
                        menu = PlayerMenu.QUEUE
                        more = false
                    })
                    DropdownMenuItem({ Text(stringResource(R.string.lecteur_ouvrir_avec)) }, {
                        menu = PlayerMenu.OUTSIDE
                        more = false
                    }, enabled = item != null)
                    DropdownMenuItem({ Text(stringResource(R.string.lecteur_verrouiller)) }, {
                        o.locked = true
                        more = false
                    })
                }
            }
        }
        // the time under the finger is written at the same place: the buttons leave it readable
        val buttons = if (o.hint == null) 1f else 0f
        Row(Modifier.align(Alignment.Center).graphicsLayer { alpha = buttons }, horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ player.seekToPrevious() }, enabled = state.hasPrevious) { Icon(Icons.Filled.SkipPrevious, stringResource(R.string.lecteur_precedent), tint = Color.White) }
            IconButton({ step(player, -s.seekSeconds) }) { Icon(Icons.Filled.Replay10, stringResource(R.string.lecteur_reculer, s.seekSeconds), tint = Color.White) }
            IconButton({ if (player.isPlaying) player.pause() else {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                player.play()
            } }, Modifier.size(72.dp).focusRequester(play).testTag("lecteur-lecture")) {
                Icon(
                    if (state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    stringResource(if (state.playing) R.string.lecteur_pause else R.string.lecteur_lire),
                    Modifier.size(56.dp), tint = Color.White,
                )
            }
            IconButton({ step(player, s.seekSeconds) }) { Icon(Icons.Filled.Forward10, stringResource(R.string.lecteur_avancer, s.seekSeconds), tint = Color.White) }
            IconButton({ player.seekToNextMediaItem() }, enabled = state.hasNext) { Icon(Icons.Filled.SkipNext, stringResource(R.string.lecteur_suivant), tint = Color.White) }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Progress(state, s, o, scrub)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(PlayerGestures.clock(state.position) + " / " + PlayerGestures.clock(state.duration), color = Color.White)
                Spacer(Modifier.weight(1f))
                TextButton({ menu = PlayerMenu.SPEED }, Modifier.testTag("lecteur-vitesse")) {
                    Icon(Icons.Filled.Speed, null, tint = Color.White)
                    Spacer(Modifier.width(4.dp))
                    Text(speedLabel(state.speed), color = Color.White)
                }
                val res = LocalResources.current
                IconButton({
                    val next = Aspect.entries[(aspect.ordinal + 1) % Aspect.entries.size]
                    onAspect(next)
                    o.hint = res.getString(aspectRes(next))
                }) {
                    Icon(Icons.Filled.AspectRatio, stringResource(R.string.lecteur_format_image), tint = Color.White)
                }
                IconButton({
                    rotationLocked = !rotationLocked
                    onRotation(rotationLocked)
                }) {
                    Icon(if (rotationLocked) Icons.Filled.ScreenLockRotation else Icons.Filled.ScreenRotation, stringResource(if (rotationLocked) R.string.lecteur_rotation_libre else R.string.lecteur_rotation_bloquer), tint = Color.White)
                }
                if (s.pictureInPicture && state.video) IconButton(onPip) { Icon(Icons.Filled.PictureInPictureAlt, stringResource(R.string.lecteur_image_dans_image), tint = Color.White) }
                IconButton({ o.locked = true }) { Icon(Icons.Filled.LockOpen, stringResource(R.string.lecteur_verrouiller), tint = Color.White) }
            }
        }
    }
    menu?.let { m -> PlayerMenus(m, player, s, item, items, onOutside) { menu = null } }
}

/** LG-2, LG-28: which parts of a torrent's file are there, read again while someone looks at them. */
@Composable
private fun Slices(item: PlayItem?, o: Overlay, scrubbing: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(item?.key, item?.uri) {
        o.slices = BooleanArray(0)
        o.stream = item?.downloading == true
        o.size = item?.sizeBytes ?: -1
    }
    val looked = o.controls || scrubbing
    LaunchedEffect(item?.key, looked) {
        val id = item?.torrentId ?: return@LaunchedEffect
        if (!looked) return@LaunchedEffect
        val bt = (context.applicationContext as PartageApp).engines.torrent
        while (true) {
            o.slices = withContext(Dispatchers.IO) { runCatching { bt.fileAvailability(id, item.fileIndex) }.getOrNull() } ?: BooleanArray(0)
            delay(AVAILABILITY_MS)
        }
    }
}

/** The progress bar; under it, for a file still downloading, the parts already there (LG-2). */
@Composable
private fun Progress(state: PlayerState, s: PlayerSettings, o: Overlay, scrub: Scrubber) {
    val context = LocalContext.current
    val slices = o.slices
    var dragging by remember { mutableStateOf<Float?>(null) }
    // the bar gone under the finger (picture in picture): never stay in scrubbing mode
    DisposableEffect(scrub) { onDispose { if (dragging != null) scrub.cancel() } }
    val d = state.duration.coerceAtLeast(1)
    Column {
        if (slices.isNotEmpty()) {
            val done = Color(0xFF8BC34A)
            val empty = Color(0x55FFFFFF)
            val label = stringResource(R.string.lecteur_deja_la, (Availability.share(slices) * 100).toInt())
            Canvas(Modifier.fillMaxWidth().height(4.dp).semantics { contentDescription = label }) {
                val w = size.width / slices.size
                slices.forEachIndexed { i, have -> drawRect(if (have) done else empty, Offset(i * w, 0f), Size(w + 0.5f, size.height)) }
            }
        }
        Slider(
            value = dragging ?: (state.position.toFloat() / d).coerceIn(0f, 1f),
            onValueChange = {
                // LG-27: the picture follows the finger here as it does on the picture itself
                if (dragging == null) scrub.begin(state.duration, s.scrubPicture)
                dragging = it
                o.hint = aim(scrub, o, context, (it * d).toLong(), scrub.origin)
            },
            onValueChangeFinished = {
                dragging?.let { scrub.end((it * d).toLong()) }
                dragging = null
            },
            modifier = Modifier.fillMaxWidth().testTag("lecteur-progression"),
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White),
        )
    }
}

internal fun speedLabel(speed: Float): String = ("%.2f".format(java.util.Locale.FRANCE, speed).trimEnd('0').trimEnd(',')) + "×"

internal fun aspectRes(a: Aspect): Int =
    when (a) {
        Aspect.FIT -> R.string.lecteur_format_adapte
        Aspect.FILL -> R.string.lecteur_format_remplir
        Aspect.ZOOM -> R.string.lecteur_format_zoom
        Aspect.RATIO_16_9 -> R.string.lecteur_format_16_9
        Aspect.RATIO_4_3 -> R.string.lecteur_format_4_3
        Aspect.STRETCH -> R.string.lecteur_format_etire
    }

/** LG-7, « Demander » : the built-in player, VLC when installed, or the system's choice. */
@Composable
private fun AskDialog(item: PlayItem?, onAnswer: (Boolean, String?) -> Unit) {
    val context = LocalContext.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { onAnswer(true, null) },
        title = { Text(stringResource(R.string.lecteur_lire_avec)) },
        text = { Text(item?.title.orEmpty()) },
        confirmButton = { TextButton({ onAnswer(true, null) }, Modifier.testTag("lecteur-choix-integre")) { Text(stringResource(R.string.lecteur_integre)) } },
        dismissButton = {
            Row {
                if (Play.installed(context, fr.lillite.partage.core.media.ExternalPlayers.VLC)) {
                    TextButton({ onAnswer(false, fr.lillite.partage.core.media.ExternalPlayers.VLC) }) { Text(fr.lillite.partage.i18n.appText(fr.lillite.partage.R.string.lecteur_vlc)) }
                }
                TextButton({ onAnswer(false, null) }) { Text(stringResource(R.string.lecteur_autre_appli)) }
            }
        },
    )
}

private const val HIDE_MS = 4_000L
private const val HINT_MS = 1_200L
private const val POLL_MS = 1_000L
private const val AVAILABILITY_MS = 2_000L
private const val RATIO_16_9 = 16f / 9f
private const val RATIO_4_3 = 4f / 3f
private const val ZOOM_STEP = 1.25f
private const val RESUME_OFFER_MS = 10_000L
