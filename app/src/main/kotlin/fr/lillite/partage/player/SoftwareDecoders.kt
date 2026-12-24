package fr.lillite.partage.player

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** LG-17, LG-18: which software decoders this phone has, as the player will use them. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun SoftwareDecoders() {
    // loading the libraries reads the APK: off the main thread, once per screen
    val said by produceState<Triple<Boolean, Boolean, Boolean>?>(null) {
        value = withContext(Dispatchers.IO) {
            Triple(
                runCatching { androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable() }.getOrDefault(false),
                runCatching { androidx.media3.decoder.av1.Dav1dLibrary.isAvailable() }.getOrDefault(false),
                AssSupport.available,
            )
        }
    }
    val s = said ?: return
    val yes = stringResource(R.string.lecteur_decodeur_present)
    val no = stringResource(R.string.lecteur_decodeur_absent)
    androidx.compose.material3.Text(
        stringResource(R.string.lecteur_decodeurs_logiciels, if (s.first) yes else no, if (s.second) yes else no, if (s.third) yes else no),
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("lecteur-decodeurs-logiciels"),
        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
    )
}
