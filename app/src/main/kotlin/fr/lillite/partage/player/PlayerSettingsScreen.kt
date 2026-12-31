package fr.lillite.partage.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.media.Aspect
import fr.lillite.partage.core.media.Decoding
import fr.lillite.partage.core.media.DefaultPlayer
import fr.lillite.partage.core.media.Languages
import fr.lillite.partage.core.media.PlayerSettings
import fr.lillite.partage.core.media.Rotation
import fr.lillite.partage.core.media.VoiceBoost

/** LG-10: Réglages › Lecteur, one page for BitTorrent, eMule and « Mes fichiers ». */
@Composable
fun PlayerSettingsScreen(vm: MainViewModel) {
    val all by vm.settings.collectAsState()
    val p = all.player
    fun set(change: (PlayerSettings) -> PlayerSettings) = vm.update { it.copy(player = change(it.player).clamped()) }
    var choose by remember { mutableStateOf<Pick?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp).testTag("reglages-lecteur")) {
        Header(R.string.lecteur_r_section_lecture)
        Value(R.string.lecteur_r_defaut, stringResource(defaultName(p.defaultPlayer))) { choose = Pick.DEFAULT }
        Value(R.string.lecteur_r_decodage, stringResource(decodingName(p.decoding))) { choose = Pick.DECODING }
        SoftwareDecoders()
        Steps(R.string.lecteur_r_tampon, p.bufferSeconds, PlayerSettings.MIN_BUFFER, PlayerSettings.MAX_BUFFER, 15, "s") { v -> set { it.copy(bufferSeconds = v) } }
        Steps(R.string.lecteur_r_saut, p.seekSeconds, PlayerSettings.MIN_SEEK, PlayerSettings.MAX_SEEK, 5, "s") { v -> set { it.copy(seekSeconds = v) } }
        Value(R.string.lecteur_r_vitesse, speedLabel(p.speedPercent / 100f)) { choose = Pick.SPEED }
        Toggle(R.string.lecteur_r_suivant, R.string.lecteur_r_suivant_aide, p.playNext) { v -> set { it.copy(playNext = v) } }
        if (p.playNext) Toggle(R.string.lecteur_r_preparer, R.string.lecteur_r_preparer_aide, p.prepareNext) { v -> set { it.copy(prepareNext = v) } }
        Toggle(R.string.lecteur_r_reprise, R.string.lecteur_r_reprise_aide, p.resume) { v -> set { it.copy(resume = v) } }
        if (p.resume) Toggle(R.string.lecteur_r_reprise_seule, R.string.lecteur_r_reprise_seule_aide, p.resumeWithoutAsking) { v -> set { it.copy(resumeWithoutAsking = v) } }
        Toggle(R.string.lecteur_r_arriere_plan, R.string.lecteur_r_arriere_plan_aide, p.backgroundAudio) { v -> set { it.copy(backgroundAudio = v) } }
        Toggle(R.string.lecteur_r_pip, R.string.lecteur_r_pip_aide, p.pictureInPicture) { v -> set { it.copy(pictureInPicture = v) } }
        Toggle(R.string.lecteur_r_ecran, R.string.lecteur_r_ecran_aide, p.keepScreenOn) { v -> set { it.copy(keepScreenOn = v) } }
        HorizontalDivider()
        Header(R.string.lecteur_r_section_son)
        Value(R.string.lecteur_r_voix, stringResource(voiceName(p.voiceBoost)), R.string.lecteur_r_voix_aide) { choose = Pick.VOICE }
        Toggle(R.string.lecteur_r_silences, R.string.lecteur_r_silences_aide, p.skipSilence) { v -> set { it.copy(skipSilence = v) } }
        HorizontalDivider()
        Header(R.string.lecteur_r_section_langues)
        LanguageField(R.string.lecteur_r_langues_audio, p.audioLanguages) { l -> set { it.copy(audioLanguages = l) } }
        LanguageField(R.string.lecteur_r_langues_st, p.subtitleLanguages) { l -> set { it.copy(subtitleLanguages = l) } }
        Toggle(R.string.lecteur_r_st_actifs, R.string.lecteur_r_st_actifs_aide, p.subtitlesOn) { v -> set { it.copy(subtitlesOn = v) } }
        Toggle(R.string.lecteur_r_st_voisins, R.string.lecteur_r_st_voisins_aide, p.subtitlesNearby) { v -> set { it.copy(subtitlesNearby = v) } }
        HorizontalDivider()
        Header(R.string.lecteur_r_section_st)
        Toggle(R.string.lecteur_r_st_systeme, R.string.lecteur_r_st_systeme_aide, p.subtitleSystemStyle) { v -> set { it.copy(subtitleSystemStyle = v) } }
        if (!p.subtitleSystemStyle) {
            Steps(R.string.lecteur_r_st_taille, p.subtitleScale, PlayerSettings.MIN_SCALE, PlayerSettings.MAX_SCALE, 10, "%") { v -> set { it.copy(subtitleScale = v) } }
            Value(R.string.lecteur_r_st_couleur, stringResource(colorName(p.subtitleColor))) { choose = Pick.COLOR }
            Toggle(R.string.lecteur_r_st_fond, R.string.lecteur_r_st_fond_aide, p.subtitleBackground) { v -> set { it.copy(subtitleBackground = v) } }
        }
        Steps(R.string.lecteur_r_st_hauteur, p.subtitleBottom, 0, PlayerSettings.MAX_BOTTOM, 2, "%") { v -> set { it.copy(subtitleBottom = v) } }
        HorizontalDivider()
        // LG-16: subtitles from OpenSubtitles.com, with the user's own key and account
        Header(R.string.st_en_ligne_section)
        OpenSubtitlesSettings(vm.engines.mediaKeys)
        HorizontalDivider()
        Header(R.string.lecteur_r_section_image)
        Toggle(R.string.lecteur_r_gestes, R.string.lecteur_r_gestes_aide, p.gestures) { v -> set { it.copy(gestures = v) } }
        Toggle(R.string.lecteur_r_image_doigt, R.string.lecteur_r_image_doigt_aide, p.scrubPicture) { v -> set { it.copy(scrubPicture = v) } }
        Value(R.string.lecteur_r_format, stringResource(aspectRes(p.aspect))) { choose = Pick.ASPECT }
        Value(R.string.lecteur_r_rotation, stringResource(rotationName(p.rotation))) { choose = Pick.ROTATION }
    }
    when (choose) {
        Pick.DEFAULT -> Choose(R.string.lecteur_r_defaut, DefaultPlayer.entries, p.defaultPlayer, { stringResource(defaultName(it)) }, { choose = null }) { v -> set { it.copy(defaultPlayer = v) } }
        Pick.DECODING -> Choose(R.string.lecteur_r_decodage, Decoding.entries, p.decoding, { stringResource(decodingName(it)) }, { choose = null }) { v -> set { it.copy(decoding = v) } }
        Pick.SPEED -> Choose(R.string.lecteur_r_vitesse, PlayerSettings.SPEEDS, p.speedPercent, { speedLabel(it / 100f) }, { choose = null }) { v -> set { it.copy(speedPercent = v) } }
        Pick.VOICE -> Choose(R.string.lecteur_r_voix, VoiceBoost.entries, p.voiceBoost, { stringResource(voiceName(it)) }, { choose = null }) { v -> set { it.copy(voiceBoost = v) } }
        Pick.ASPECT -> Choose(R.string.lecteur_r_format, Aspect.entries, p.aspect, { stringResource(aspectRes(it)) }, { choose = null }) { v -> set { it.copy(aspect = v) } }
        Pick.ROTATION -> Choose(R.string.lecteur_r_rotation, Rotation.entries, p.rotation, { stringResource(rotationName(it)) }, { choose = null }) { v -> set { it.copy(rotation = v) } }
        Pick.COLOR -> Choose(R.string.lecteur_r_st_couleur, COLORS, p.subtitleColor, { stringResource(colorName(it)) }, { choose = null }) { v -> set { it.copy(subtitleColor = v) } }
        null -> Unit
    }
}

private enum class Pick { DEFAULT, DECODING, SPEED, ASPECT, ROTATION, COLOR, VOICE }

private val COLORS = listOf(0xFFFFFFFF, 0xFFFFEB3B, 0xFF00E5FF, 0xFF76FF03)

private fun colorName(c: Long): Int = when (c) {
    0xFFFFEB3B -> R.string.lecteur_couleur_jaune
    0xFF00E5FF -> R.string.lecteur_couleur_cyan
    0xFF76FF03 -> R.string.lecteur_couleur_vert
    else -> R.string.lecteur_couleur_blanc
}

private fun defaultName(d: DefaultPlayer): Int = when (d) {
    DefaultPlayer.BUILT_IN -> R.string.lecteur_integre
    DefaultPlayer.VLC -> R.string.lecteur_vlc
    DefaultPlayer.ASK -> R.string.lecteur_demander
}

private fun decodingName(d: Decoding): Int = when (d) {
    Decoding.AUTO -> R.string.lecteur_decodage_auto
    Decoding.HARDWARE_ONLY -> R.string.lecteur_decodage_materiel
    Decoding.SOFTWARE_FIRST -> R.string.lecteur_decodage_logiciel
}

private fun rotationName(r: Rotation): Int = when (r) {
    Rotation.FOLLOW_VIDEO -> R.string.lecteur_rotation_video
    Rotation.FOLLOW_PHONE -> R.string.lecteur_rotation_telephone
    Rotation.LANDSCAPE -> R.string.lecteur_rotation_paysage
    Rotation.PORTRAIT -> R.string.lecteur_rotation_portrait
}

@Composable
private fun Header(title: Int) =
    Text(stringResource(title), Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Toggle(title: Int, help: Int, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Switch) { onChange(!value) }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(help), style = MaterialTheme.typography.bodySmall)
        }
        Switch(value, null)
    }
}

@Composable
private fun Value(title: Int, value: String, help: Int? = null, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        Text(value, style = MaterialTheme.typography.bodySmall)
        help?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun Steps(title: Int, value: Int, min: Int, max: Int, step: Int, unit: String, onChange: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        // the setting is written when the finger lifts, not at each notch
        var moving by remember(value) { mutableStateOf(value) }
        Text(stringResource(title) + " : $moving $unit", style = MaterialTheme.typography.titleMedium)
        Slider(
            moving.toFloat(), { moving = ((it - min) / step).toInt() * step + min },
            onValueChangeFinished = { if (moving != value) onChange(moving) },
            valueRange = min.toFloat()..max.toFloat(), steps = ((max - min) / step - 1).coerceAtLeast(0),
        )
    }
}

/** LG-3: the preferred languages, typed as « fr, en » (empty: the app's language then English). */
@Composable
private fun LanguageField(title: Int, value: List<String>, onChange: (List<String>) -> Unit) {
    // typed freely, kept when the field is left or « Terminé » pressed (never rewritten while typing)
    var text by remember { mutableStateOf(value.joinToString(", ")) }
    fun commit() {
        val tags = text.split(',', ' ', ';').mapNotNull { Languages.tag(it) }
        if (tags != value) onChange(tags)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        OutlinedTextField(
            text, { text = it },
            Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) commit() },
            label = { Text(stringResource(title)) }, singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { commit() }),
            supportingText = { Text(stringResource(R.string.lecteur_r_langues_aide)) },
        )
    }
}

@Composable
private fun <T> Choose(title: Int, options: List<T>, current: T, name: @Composable (T) -> String, close: () -> Unit, pick: (T) -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { o ->
                    Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton) {
                        pick(o)
                        close()
                    }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(o == current, null)
                        Text(name(o), Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.lecteur_fermer)) } },
    )
}
