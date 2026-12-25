package fr.lillite.partage.player.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SubtitlesOff
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.media.PlayerGestures

/** The start of a fingerprint, enough to tell it from the last one. */
private const val CERT_SHOWN = 23

/** LG-15: the TVs of the network, as they answer; one tap starts the file there. */
@Composable
fun TvPicker(onPick: (TvDevice) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val flow = remember { TvFinder.find(context) }
    val tvs by flow.collectAsState(emptyList())
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("tele-liste"),
        icon = { Icon(Icons.Filled.Cast, null) },
        title = { Text(stringResource(R.string.tele_choisir)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.tele_recherche), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(8.dp))
                tvs.forEach { d ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(d) }.padding(vertical = 12.dp).testTag("tele-" + d.kind.name.lowercase()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(if (d.kind == TvDevice.Kind.CHROMECAST) Icons.Filled.Cast else Icons.Filled.Tv, null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(d.name)
                            Text(
                                stringResource(if (d.kind == TvDevice.Kind.CHROMECAST) R.string.tele_chromecast else R.string.tele_dlna) +
                                    (d.model?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                Text(stringResource(R.string.tele_aide), style = MaterialTheme.typography.bodySmall)
                var forgotten by remember { mutableStateOf(false) }
                TextButton(
                    {
                        TvPins(context).clear()
                        forgotten = true
                    },
                    Modifier.testTag("tele-oublier"),
                    enabled = !forgotten,
                ) { Text(stringResource(if (forgotten) R.string.tele_teles_oubliees else R.string.tele_oublier_teles)) }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.lecteur_fermer)) } },
    )
}

/** LG-15: the remote while the file plays on the TV; « Reprendre sur le téléphone » ends it there. */
@Composable
fun TvRemote(s: TvSession.State, onStop: () -> Unit) {
    val context = LocalContext.current
    var seeking by remember { mutableStateOf(false) }
    var target by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier.fillMaxSize().background(Color(0xFF101418))
            // the player's gestures underneath (double tap, swipes) must not act while the TV plays
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(24.dp).testTag("tele-telecommande"),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(if (s.device.kind == TvDevice.Kind.CHROMECAST) Icons.Filled.Cast else Icons.Filled.Tv, null, Modifier.size(56.dp), tint = Color.White)
            Text(stringResource(R.string.tele_en_cours, s.device.name), color = Color.White, style = MaterialTheme.typography.titleMedium)
            Text(s.title, color = Color(0xFFB0BEC5), maxLines = 2)
            s.verified?.let {
                Text(stringResource(if (s.audioOnly) R.string.tele_authentifiee_audio else R.string.tele_authentifiee, it), color = Color(0xFFA5D6A7), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("tele-verifiee"))
            }
            s.error?.let { Text(stringResource(R.string.tele_erreur, it), color = Color(0xFFFF8A80), modifier = Modifier.testTag("tele-erreur")) }
            s.newCertificate?.let { f ->
                Text(stringResource(R.string.tele_certificat_change, f.take(CERT_SHOWN)), color = Color.White, style = MaterialTheme.typography.bodySmall)
                Button({ TvSession.trustNewCertificate(context) }, Modifier.testTag("tele-garder-certificat")) { Text(stringResource(R.string.tele_garder_certificat)) }
            }
            if (s.starting) LinearProgressIndicator(Modifier.fillMaxWidth())
            val d = s.durationMs.coerceAtLeast(1)
            Slider(
                if (seeking) target else s.positionMs.toFloat() / d,
                {
                    seeking = true
                    target = it
                },
                onValueChangeFinished = {
                    TvSession.seekTo((target * d).toLong())
                    seeking = false
                },
                modifier = Modifier.fillMaxWidth().testTag("tele-position"),
            )
            Text(PlayerGestures.clock(s.positionMs) + " / " + PlayerGestures.clock(s.durationMs), color = Color.White)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ TvSession.step(-10) }) { Icon(Icons.Filled.Replay10, stringResource(R.string.lecteur_reculer, 10), tint = Color.White) }
                IconButton({ TvSession.playPause() }, Modifier.testTag("tele-lecture")) {
                    Icon(if (s.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, stringResource(if (s.playing) R.string.lecteur_pause else R.string.lecteur_lire), Modifier.size(48.dp), tint = Color.White)
                }
                IconButton({ TvSession.step(30) }) { Icon(Icons.Filled.Forward30, stringResource(R.string.lecteur_avancer, 30), tint = Color.White) }
                if (s.hasSubtitles && s.device.kind == TvDevice.Kind.CHROMECAST) {
                    IconButton({ TvSession.subtitles(!s.subtitles) }, Modifier.testTag("tele-sous-titres")) {
                        Icon(if (s.subtitles) Icons.Filled.Subtitles else Icons.Filled.SubtitlesOff, stringResource(R.string.lecteur_sous_titres), tint = Color.White)
                    }
                }
            }
            s.volume?.let { v ->
                Text(stringResource(R.string.tele_volume, v), color = Color.White)
                var level by remember(v) { mutableFloatStateOf(v.toFloat()) }
                Slider(level, { level = it }, onValueChangeFinished = { TvSession.volume(level.toInt()) }, valueRange = 0f..100f, modifier = Modifier.fillMaxWidth().testTag("tele-volume"))
            }
            Button(onStop, Modifier.testTag("tele-reprendre-telephone")) {
                Icon(Icons.Filled.PhoneAndroid, null)
                Text(stringResource(R.string.tele_reprendre_telephone), Modifier.padding(start = 8.dp))
            }
        }
    }
}
