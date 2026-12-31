package fr.lillite.partage.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import fr.lillite.partage.R
import fr.lillite.partage.core.media.PlayerGestures
import fr.lillite.partage.core.media.PlayerSettings
import fr.lillite.partage.core.media.Scrub

/** LG-6: swipes seek, set the brightness (left) and the volume (right); double tap jumps; pinch zooms. */
@Composable
internal fun Gestures(player: ExoPlayer, s: PlayerSettings, o: Overlay, scrub: Scrubber) {
    val context = LocalContext.current
    val slop = with(LocalDensity.current) { PlayerGestures.SLOP_DP.dp.toPx() }
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(o.locked, player, s) {
                detectTapGestures(
                    onTap = { o.controls = !o.controls },
                    onDoubleTap = { p -> if (!o.locked) doubleTap(player, s, o, PlayerGestures.tap(p.x, size.width.toFloat())) },
                )
            }
            // one handler for swipes and pinches: two fingers zoom, one finger slides once past the slop
            .pointerInput(o.locked, player, s.scrubPicture) {
                if (o.locked) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val slide = Slide(down.position, player.currentPosition)
                    try {
                        do {
                            val ev = awaitPointerEvent()
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.size >= 2) {
                                if (!slide.pinched) {
                                    // LG-29: a second finger gives the move up
                                    slide.pinched = true
                                    if (scrub.active) o.hint = null
                                    scrub.cancel()
                                }
                                val z = ev.calculateZoom()
                                if (z != 1f) o.zoom = PlayerGestures.zoom(o.zoom, z)
                                ev.changes.forEach { it.consume() }
                            } else if (!slide.pinched && pressed.size == 1) {
                                val c = pressed[0]
                                slide.moved += c.positionChange()
                                if (slide.axis == PlayerGestures.Axis.NONE) {
                                    slide.axis = PlayerGestures.axis(slide.start.x, size.width.toFloat(), slide.moved.x, slide.moved.y, slop)
                                    slide.level = startLevel(slide.axis, audio, context)
                                    if (slide.axis == PlayerGestures.Axis.SEEK) scrub.begin(Scrub.swipeSpan(player.duration), s.scrubPicture)
                                }
                                if (slide.axis != PlayerGestures.Axis.NONE) {
                                    c.consume()
                                    o.hint = slideTo(slide, player, scrub, o, audio, context, size.width.toFloat(), size.height.toFloat())
                                }
                            }
                        } while (ev.changes.any { it.pressed })
                        if (!slide.pinched && slide.axis == PlayerGestures.Axis.SEEK) {
                            scrub.end(PlayerGestures.seekTarget(slide.from, player.duration.coerceAtLeast(0), slide.moved.x, size.width.toFloat()))
                        }
                    } finally {
                        // the screen left under the finger: never stay in scrubbing mode
                        scrub.cancel()
                    }
                }
            },
    )
}

/** One swipe: where it started, how far it went, what it sets. */
private class Slide(val start: Offset, val from: Long) {
    var moved = Offset.Zero
    var axis = PlayerGestures.Axis.NONE
    var level = 0f
    var pinched = false
}

private fun doubleTap(player: ExoPlayer, s: PlayerSettings, o: Overlay, tap: PlayerGestures.Tap) {
    when (tap) {
        PlayerGestures.Tap.BACK -> {
            step(player, -s.seekSeconds)
            o.hint = PlayerGestures.delta(-s.seekSeconds * 1000L)
        }

        PlayerGestures.Tap.FORWARD -> {
            step(player, s.seekSeconds)
            o.hint = PlayerGestures.delta(s.seekSeconds * 1000L)
        }

        PlayerGestures.Tap.TOGGLE -> if (player.isPlaying) player.pause() else player.play()
    }
}

/** LG-1: a jump of [seconds] (negative = back), by the step of the settings as they are now. */
internal fun step(player: Player, seconds: Int) {
    val d = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
    player.seekTo((player.currentPosition + seconds * 1000L).coerceIn(0, d))
}

private fun startLevel(axis: PlayerGestures.Axis, audio: AudioManager, context: Context): Float = when (axis) {
    PlayerGestures.Axis.VOLUME -> audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    PlayerGestures.Axis.BRIGHTNESS -> brightness(context)
    else -> 0f
}

/** Applies a swipe as it goes and says what it set. The exact seek waits for the finger to lift; the picture follows (LG-26). */
private fun slideTo(sl: Slide, player: ExoPlayer, scrub: Scrubber, o: Overlay, audio: AudioManager, context: Context, w: Float, h: Float): String? = when (sl.axis) {
    PlayerGestures.Axis.SEEK -> {
        val t = PlayerGestures.seekTarget(sl.from, player.duration.coerceAtLeast(0), sl.moved.x, w)
        aim(scrub, o, context, t, sl.from)
    }

    PlayerGestures.Axis.VOLUME -> {
        val v = PlayerGestures.level(sl.level, sl.moved.y, h)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (v * max).toInt(), 0)
        context.getString(R.string.lecteur_volume, (v * 100).toInt())
    }

    PlayerGestures.Axis.BRIGHTNESS -> {
        val v = PlayerGestures.level(sl.level, sl.moved.y, h)
        (context as? Activity)?.window?.let { win -> win.attributes = win.attributes.apply { screenBrightness = v.coerceAtLeast(MIN_BRIGHTNESS) } }
        context.getString(R.string.lecteur_luminosite, (v * 100).toInt())
    }

    PlayerGestures.Axis.NONE -> null
}

/** LG-26 to LG-28: shows the picture at [target] when it is there, and says the time, the gap and what is missing. */
internal fun aim(scrub: Scrubber, o: Overlay, context: Context, target: Long, from: Long): String {
    val there = scrub.moveTo(target, o.stream, o.slices, o.size)
    val time = PlayerGestures.clock(target) + "  (" + PlayerGestures.delta(target - from) + ")"
    return if (there) time else time + "\n" + context.getString(R.string.lecteur_partie_absente)
}

private fun brightness(context: Context): Float {
    val w = (context as? Activity)?.window ?: return DEFAULT_BRIGHTNESS
    val b = w.attributes.screenBrightness
    if (b >= 0) return b
    return runCatching { android.provider.Settings.System.getInt(context.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / MAX_SYSTEM_BRIGHTNESS }
        .getOrDefault(DEFAULT_BRIGHTNESS)
}

private const val MIN_BRIGHTNESS = 0.01f
private const val DEFAULT_BRIGHTNESS = 0.5f
private const val MAX_SYSTEM_BRIGHTNESS = 255f
