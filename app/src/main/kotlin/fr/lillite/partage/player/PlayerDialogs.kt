package fr.lillite.partage.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import fr.lillite.partage.R
import fr.lillite.partage.core.media.ExternalPlayers
import fr.lillite.partage.core.media.PlayerSettings

/** LG-1: speeds from 0.25× to 4×. */
@Composable
internal fun SpeedDialog(player: ExoPlayer, close: () -> Unit) {
    val now = (player.playbackParameters.speed * 100).toInt()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.lecteur_vitesse)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PlayerSettings.SPEEDS.forEach { p ->
                    Choice(speedLabel(p / 100f), p == now, tag = "vitesse-$p") {
                        player.setPlaybackSpeed(p / 100f)
                        close()
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.lecteur_fermer)) } },
    )
}

/** LG-5: the queue: the files after this one in its torrent or folder. */
@Composable
internal fun QueueDialog(player: ExoPlayer, items: List<PlayItem>, close: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.lecteur_file)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val now = player.currentMediaItemIndex
                for (i in 0 until player.mediaItemCount) {
                    val id = player.getMediaItemAt(i).mediaId
                    val name = items.firstOrNull { it.key == id }?.title ?: player.getMediaItemAt(i).mediaMetadata.title?.toString().orEmpty()
                    Choice(name, i == now, tag = "file-$i") {
                        player.seekTo(i, ResumeStore.of(context).get(id)?.positionMs ?: 0)
                        close()
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.lecteur_fermer)) } },
    )
}

/** LG-7: the outside players installed, then the system's choice. */
@Composable
internal fun OutsideDialog(item: PlayItem, onOutside: (PlayItem, String?) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val known = listOf(ExternalPlayers.VLC to "VLC", ExternalPlayers.MPV to "mpv", ExternalPlayers.MX to "MX Player", ExternalPlayers.MX_PRO to "MX Player Pro")
        .filter { Play.installed(context, it.first) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.lecteur_ouvrir_avec)) },
        text = {
            Column {
                known.forEach { (pkg, name) ->
                    Text(name, Modifier.fillMaxWidth().clickable {
                        onOutside(item, pkg)
                        close()
                    }.padding(vertical = 12.dp))
                }
                Text(stringResource(R.string.lecteur_autre_appli), Modifier.fillMaxWidth().clickable {
                    onOutside(item, null)
                    close()
                }.padding(vertical = 12.dp))
                Text(stringResource(R.string.lecteur_ouvrir_avec_aide), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.lecteur_fermer)) } },
    )
}
