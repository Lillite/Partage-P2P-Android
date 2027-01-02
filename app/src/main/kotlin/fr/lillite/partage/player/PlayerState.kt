package fr.lillite.partage.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.delay

/** What the controls show of the player, kept up to date from its events and a 4-a-second tick. */
internal class PlayerState {
    var playing by mutableStateOf(false)
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var speed by mutableFloatStateOf(1f)
    var hasNext by mutableStateOf(false)
    var hasPrevious by mutableStateOf(false)
    var video by mutableStateOf(false)
    var tracks by mutableStateOf(androidx.media3.common.Tracks.EMPTY)

    /** The key of the file playing ([PlayItem.key]): the title, the parts bar and the menus follow it. */
    var mediaId by mutableStateOf<String?>(null)

    /** Why playback stopped, said on screen (a part not there yet, a format the phone cannot read…). */
    var error by mutableStateOf<String?>(null)

    fun read(p: Player) {
        // a finger moving through the file holds the playback, it does not pause it (LG-26)
        playing = p.isPlaying || (p.playWhenReady && p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_SCRUBBING)
        position = p.currentPosition
        duration = p.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        speed = p.playbackParameters.speed
        hasNext = p.hasNextMediaItem()
        hasPrevious = p.hasPreviousMediaItem() || p.currentPosition > PREVIOUS_RESTARTS_MS
        video = p.videoSize.width > 0
        tracks = p.currentTracks
        mediaId = p.currentMediaItem?.mediaId
        error = p.playerError?.let { e -> e.cause?.message?.takeIf { it.isNotBlank() } ?: e.errorCodeName }
    }

    private companion object {
        const val PREVIOUS_RESTARTS_MS = 3_000L
    }
}

@Composable
internal fun rememberPlayerState(p: Player): PlayerState {
    val s = remember(p) { PlayerState().also { it.read(p) } }
    DisposableEffect(p) {
        val l = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = s.read(player)
        }
        p.addListener(l)
        onDispose { p.removeListener(l) }
    }
    LaunchedEffect(p) {
        while (true) {
            s.read(p)
            delay(TICK_MS)
        }
    }
    return s
}

private const val TICK_MS = 250L
