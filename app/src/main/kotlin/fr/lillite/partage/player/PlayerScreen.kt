package fr.lillite.partage.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What the player shows over the picture, changed by the gestures (LG-6). */
private class Overlay {
    var controls by mutableStateOf(true)
    var locked by mutableStateOf(false)
    var hint by mutableStateOf<String?>(null)
    var zoom by mutableFloatStateOf(1f)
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
) {
    Box(Modifier.fillMaxSize().background(Color.Black).testTag("lecteur")) {
        if (asking) AskDialog(items.firstOrNull(), onAnswer)
        if (player == null) {
            if (!asking) CircularProgressIndicator(Modifier.align(Alignment.Center))
            return@Box
        }
        val o = remember { Overlay() }
        var aspect by remember { mutableStateOf(settings.aspect) }
        Picture(player, settings, aspect, o.zoom)
        if (inPip) return@Box
        if (settings.gestures) Gestures(player, settings, o)
        else Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { o.controls = !o.controls }) })
        LaunchedEffect(o.controls, player.isPlaying) {
            if (o.controls && player.isPlaying) {
                delay(HIDE_MS)
                o.controls = false
            }
        }
        o.hint?.let { h ->
            Text(h, Modifier.align(Alignment.Center).background(Color(0xAA000000), RoundedCornerShape(8.dp)).padding(16.dp), color = Color.White)
            LaunchedEffect(h) {
                delay(HINT_MS)
                o.hint = null
            }
        }
        val current = items.firstOrNull { it.key == player.currentMediaItem?.mediaId }
        Missing(player, current)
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
                player, settings, current, items, o,
                aspect = aspect, onAspect = {
                    aspect = it
                    o.zoom = 1f
                },
                onOutside = onOutside, onClose = onClose, onRotation = onRotation, onPip = onPip,
            )
        }
    }
}

/** The picture and the subtitles, drawn by Media3's PlayerView (no controls of its own). */
@OptIn(UnstableApi::class)
@Composable
private fun Picture(player: ExoPlayer, s: PlayerSettings, aspect: Aspect, zoom: Float) {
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
            v.resizeMode = when (aspect) {
                Aspect.FIT, Aspect.RATIO_16_9, Aspect.RATIO_4_3 -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                Aspect.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                Aspect.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                Aspect.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            }
            v.subtitleView?.let { style(it, s) }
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
            scaleX = zoom * stretch
            scaleY = zoom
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

/** LG-6: swipes seek, set the brightness (left) and the volume (right); double tap jumps; pinch zooms. */
@Composable
private fun Gestures(player: ExoPlayer, s: PlayerSettings, o: Overlay) {
    val context = LocalContext.current
    val slop = with(LocalDensity.current) { PlayerGestures.SLOP_DP.dp.toPx() }
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(o.locked) {
                if (o.locked) return@pointerInput
                detectTransformGestures(panZoomLock = true) { _, _, z, _ -> if (z != 1f) o.zoom = PlayerGestures.zoom(o.zoom, z) }
            }
            .pointerInput(o.locked) {
                detectTapGestures(
                    onTap = { o.controls = !o.controls },
                    onDoubleTap = { p ->
                        if (o.locked) return@detectTapGestures
                        when (PlayerGestures.tap(p.x, size.width.toFloat())) {
                            PlayerGestures.Tap.BACK -> {
                                player.seekBack()
                                o.hint = PlayerGestures.delta(-s.seekSeconds * 1000L)
                            }

                            PlayerGestures.Tap.FORWARD -> {
                                player.seekForward()
                                o.hint = PlayerGestures.delta(s.seekSeconds * 1000L)
                            }

                            PlayerGestures.Tap.TOGGLE -> if (player.isPlaying) player.pause() else player.play()
                        }
                    },
                )
            }
            .pointerInput(o.locked) {
                if (o.locked) return@pointerInput
                var start = Offset.Zero
                var moved = Offset.Zero
                var axis = PlayerGestures.Axis.NONE
                var from = 0L
                var level = 0f
                detectDragGestures(
                    onDragStart = { p ->
                        start = p
                        moved = Offset.Zero
                        axis = PlayerGestures.Axis.NONE
                        from = player.currentPosition
                    },
                    onDragEnd = { if (axis == PlayerGestures.Axis.SEEK) player.seekTo(PlayerGestures.seekTarget(from, player.duration.coerceAtLeast(0), moved.x, size.width.toFloat())) },
                ) { change, drag ->
                    change.consume()
                    moved += drag
                    if (axis == PlayerGestures.Axis.NONE) {
                        axis = PlayerGestures.axis(start.x, size.width.toFloat(), moved.x, moved.y, slop)
                        level = when (axis) {
                            PlayerGestures.Axis.VOLUME -> audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            PlayerGestures.Axis.BRIGHTNESS -> brightness(context)
                            else -> 0f
                        }
                    }
                    val h = size.height.toFloat()
                    when (axis) {
                        PlayerGestures.Axis.SEEK -> {
                            val t = PlayerGestures.seekTarget(from, player.duration.coerceAtLeast(0), moved.x, size.width.toFloat())
                            o.hint = PlayerGestures.clock(t) + "  (" + PlayerGestures.delta(t - from) + ")"
                        }

                        PlayerGestures.Axis.VOLUME -> {
                            val v = PlayerGestures.level(level, moved.y, h)
                            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (v * max).toInt(), 0)
                            o.hint = context.getString(R.string.lecteur_volume, (v * 100).toInt())
                        }

                        PlayerGestures.Axis.BRIGHTNESS -> {
                            val v = PlayerGestures.level(level, moved.y, h)
                            (context as? Activity)?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = v.coerceAtLeast(MIN_BRIGHTNESS) } }
                            o.hint = context.getString(R.string.lecteur_luminosite, (v * 100).toInt())
                        }

                        PlayerGestures.Axis.NONE -> Unit
                    }
                }
            },
    )
}

private fun brightness(context: Context): Float {
    val w = (context as? Activity)?.window ?: return DEFAULT_BRIGHTNESS
    val b = w.attributes.screenBrightness
    if (b >= 0) return b
    return runCatching { android.provider.Settings.System.getInt(context.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / MAX_SYSTEM_BRIGHTNESS }
        .getOrDefault(DEFAULT_BRIGHTNESS)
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
    s: PlayerSettings,
    item: PlayItem?,
    items: List<PlayItem>,
    o: Overlay,
    aspect: Aspect,
    onAspect: (Aspect) -> Unit,
    onOutside: (PlayItem, String?) -> Unit,
    onClose: () -> Unit,
    onRotation: (Boolean) -> Unit,
    onPip: () -> Unit,
) {
    val state = rememberPlayerState(player)
    var menu by remember { mutableStateOf<PlayerMenu?>(null) }
    var more by remember { mutableStateOf(false) }
    var rotationLocked by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color(0x66000000))) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.lecteur_fermer), tint = Color.White) }
            Text(item?.title ?: player.mediaMetadata.title?.toString().orEmpty(), Modifier.weight(1f), color = Color.White, maxLines = 1)
            IconButton({ menu = PlayerMenu.AUDIO }, Modifier.testTag("lecteur-audio")) { Icon(Icons.Filled.Audiotrack, stringResource(R.string.lecteur_pistes_audio), tint = Color.White) }
            IconButton({ menu = PlayerMenu.SUBTITLES }, Modifier.testTag("lecteur-sous-titres")) { Icon(Icons.Filled.Subtitles, stringResource(R.string.lecteur_sous_titres), tint = Color.White) }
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
        Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ player.seekToPreviousMediaItem() }, enabled = state.hasPrevious) { Icon(Icons.Filled.SkipPrevious, stringResource(R.string.lecteur_precedent), tint = Color.White) }
            IconButton({ player.seekBack() }) { Icon(Icons.Filled.Replay10, stringResource(R.string.lecteur_reculer, s.seekSeconds), tint = Color.White) }
            IconButton({ if (player.isPlaying) player.pause() else {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                player.play()
            } }, Modifier.size(72.dp).testTag("lecteur-lecture")) {
                Icon(
                    if (state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    stringResource(if (state.playing) R.string.lecteur_pause else R.string.lecteur_lire),
                    Modifier.size(56.dp), tint = Color.White,
                )
            }
            IconButton({ player.seekForward() }) { Icon(Icons.Filled.Forward10, stringResource(R.string.lecteur_avancer, s.seekSeconds), tint = Color.White) }
            IconButton({ player.seekToNextMediaItem() }, enabled = state.hasNext) { Icon(Icons.Filled.SkipNext, stringResource(R.string.lecteur_suivant), tint = Color.White) }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Progress(player, state, item)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(PlayerGestures.clock(state.position) + " / " + PlayerGestures.clock(state.duration), color = Color.White)
                Spacer(Modifier.weight(1f))
                TextButton({ menu = PlayerMenu.SPEED }, Modifier.testTag("lecteur-vitesse")) {
                    Icon(Icons.Filled.Speed, null, tint = Color.White)
                    Spacer(Modifier.width(4.dp))
                    Text(speedLabel(state.speed), color = Color.White)
                }
                val context = LocalContext.current
                IconButton({
                    val next = Aspect.entries[(aspect.ordinal + 1) % Aspect.entries.size]
                    onAspect(next)
                    o.hint = context.getString(aspectRes(next))
                }) {
                    Icon(Icons.Filled.AspectRatio, stringResource(R.string.lecteur_format_image), tint = Color.White)
                }
                IconButton({
                    rotationLocked = !rotationLocked
                    onRotation(rotationLocked)
                }) {
                    Icon(if (rotationLocked) Icons.Filled.Lock else Icons.Filled.ScreenRotation, stringResource(if (rotationLocked) R.string.lecteur_rotation_libre else R.string.lecteur_rotation_bloquer), tint = Color.White)
                }
                if (s.pictureInPicture && state.video) IconButton(onPip) { Icon(Icons.Filled.PictureInPictureAlt, stringResource(R.string.lecteur_image_dans_image), tint = Color.White) }
                IconButton({ o.locked = true }) { Icon(Icons.Filled.LockOpen, stringResource(R.string.lecteur_verrouiller), tint = Color.White) }
            }
        }
    }
    menu?.let { m -> PlayerMenus(m, player, s, item, items, onOutside) { menu = null } }
}

/** The progress bar; under it, for a file still downloading, the parts already there (LG-2). */
@Composable
private fun Progress(player: ExoPlayer, state: PlayerState, item: PlayItem?) {
    val context = LocalContext.current
    var slices by remember(item?.key) { mutableStateOf(BooleanArray(0)) }
    if (item?.torrentId != null) {
        LaunchedEffect(item.key) {
            val bt = (context.applicationContext as PartageApp).engines.torrent
            while (true) {
                slices = withContext(Dispatchers.IO) { runCatching { bt.fileAvailability(item.torrentId, item.fileIndex) }.getOrNull() } ?: BooleanArray(0)
                delay(AVAILABILITY_MS)
            }
        }
    }
    var dragging by remember { mutableStateOf<Float?>(null) }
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
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                dragging?.let { player.seekTo((it * d).toLong()) }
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
                    TextButton({ onAnswer(false, fr.lillite.partage.core.media.ExternalPlayers.VLC) }) { Text("VLC") }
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
private const val MIN_BRIGHTNESS = 0.01f
private const val DEFAULT_BRIGHTNESS = 0.5f
private const val MAX_SYSTEM_BRIGHTNESS = 255f
private const val RATIO_16_9 = 16f / 9f
private const val RATIO_4_3 = 4f / 3f
