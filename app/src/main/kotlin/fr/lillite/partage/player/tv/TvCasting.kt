package fr.lillite.partage.player.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import fr.lillite.partage.player.Overlay
import fr.lillite.partage.player.PlayItem
import fr.lillite.partage.player.PlayerActivity
import fr.lillite.partage.player.SubFile
import kotlinx.coroutines.launch

/**
 * LG-15 in the player: the TV list when asked, the remote while a TV plays (the phone's player
 * paused), and back on the phone at the TV's position. True while the remote covers the player.
 */
@Composable
internal fun TvCasting(player: ExoPlayer, current: PlayItem?, o: Overlay): Boolean {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val casting by TvSession.state.collectAsState()
    if (o.tv && current != null) {
        TvPicker(
            onPick = { d ->
                o.tv = false
                player.pause()
                TvSession.start(context, d, current, player.currentPosition, shownSubtitle(player, current))
            },
            onDismiss = { o.tv = false },
        )
    }
    val s = casting ?: return false
    TvRemote(s) {
        scope.launch {
            val at = TvSession.stop()
            if (at > 0) player.seekTo(at)
            player.play()
        }
    }
    return true
}

/** The subtitle file shown on the phone now, to be shown on the TV too. */
internal fun shownSubtitle(player: ExoPlayer, item: PlayItem): SubFile? {
    if (player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return null
    val ids = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
        .flatMap { g -> (0 until g.length).filter(g::isTrackSelected).mapNotNull { g.getTrackFormat(it).id } }
    return item.subtitles.firstOrNull { s -> ids.any { it.contains(PlayerActivity.subtitleId(s)) } }
}
