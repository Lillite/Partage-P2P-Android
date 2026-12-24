package fr.lillite.partage.player

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R

/** LG-17, LG-18: which software decoders this phone has, as the player will use them. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun SoftwareDecoders() {
    val said = remember {
        val ffmpeg = runCatching { androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable() }.getOrDefault(false)
        val version = if (ffmpeg) runCatching { androidx.media3.decoder.ffmpeg.FfmpegLibrary.getVersion() }.getOrNull() else null
        val av1 = runCatching { androidx.media3.decoder.av1.Dav1dLibrary.isAvailable() }.getOrDefault(false)
        Triple(if (ffmpeg) version.orEmpty() else null, av1, AssSupport.available)
    }
    val yes = stringResource(R.string.lecteur_decodeur_present)
    val no = stringResource(R.string.lecteur_decodeur_absent)
    val ffmpeg = said.first?.let { v -> if (v.isEmpty()) yes else "$yes ($v)" } ?: no
    androidx.compose.material3.Text(
        stringResource(R.string.lecteur_decodeurs_logiciels, ffmpeg, if (said.second) yes else no, if (said.third) yes else no),
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("lecteur-decodeurs-logiciels"),
        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
    )
}
