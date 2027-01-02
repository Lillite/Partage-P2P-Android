package fr.lillite.partage.player

import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import fr.lillite.partage.core.media.Availability
import fr.lillite.partage.core.media.Scrub

/**
 * LG-26 to LG-29: one finger moving through the file, on the picture or on the progress bar. While it
 * moves the player shows the nearest picture (Media3's scrubbing mode); lifted, it goes to the exact
 * place. Without a picture to show (audio, no index, a part not downloaded yet) only the time is said.
 * Main thread.
 */
@OptIn(UnstableApi::class)
internal class Scrubber(private val player: ExoPlayer, private val keepPlace: () -> Unit = {}) {
    /** The finger is down: the controls and the time stay on screen. */
    var active by mutableStateOf(false)
        private set

    /** Where the gesture began: a second finger brings the file back there. */
    var origin = 0L
        private set

    private var picture = false
    private var shown: Long? = null
    private var exact: SeekParameters = SeekParameters.DEFAULT

    /** A gesture covering [spanMs] begins; [wanted] = the setting « L'image suit le doigt ». */
    fun begin(spanMs: Long, wanted: Boolean) {
        if (active) return
        active = true
        origin = player.currentPosition
        shown = null
        picture = wanted && player.videoSize.width > 0 && player.duration > 0 && player.isCurrentMediaItemSeekable &&
            player.playbackState != Player.STATE_IDLE
        if (!picture) return
        // LG-5: the place to resume at is the one before the gesture, not one the finger only passes
        keepPlace()
        exact = player.seekParameters
        val t = Scrub.tolerance(spanMs) * US_PER_MS
        player.setSeekParameters(SeekParameters(t, t))
        PlayerFactory.scrub(player, true)
    }

    /**
     * The finger is on [targetMs]. Returns false when the part of the file is known to be missing: the
     * picture stays, and nothing is asked of the network before the finger lifts.
     */
    fun moveTo(targetMs: Long, stream: Boolean, slices: BooleanArray, sizeBytes: Long): Boolean {
        val showable = Scrub.ready(stream, slices, targetMs, player.duration, sizeBytes)
        val at = Scrub.shown(targetMs, player.duration)
        if (picture && showable && Scrub.moved(shown, at)) {
            shown = at
            player.seekTo(at)
        }
        // parts not known yet, or no duration: nothing is said to be missing
        return !stream || Availability.at(slices, targetMs, player.duration)
    }

    /** The finger lifts on [targetMs]: playback goes on from there, exactly. */
    fun end(targetMs: Long) {
        if (!active) return
        leave()
        player.seekTo(targetMs)
    }

    /** The gesture is given up: back where it began, without a seek when nothing moved. */
    fun cancel() {
        if (!active) return
        val moved = shown != null
        leave()
        if (moved) player.seekTo(origin)
    }

    private fun leave() {
        active = false
        if (!picture) return
        picture = false
        player.setSeekParameters(exact)
        PlayerFactory.scrub(player, false)
    }

    private companion object {
        const val US_PER_MS = 1_000L
    }
}
