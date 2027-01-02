// One settings page: its small parts (sliders, swatches, chips) stay together.
@file:Suppress("TooManyFunctions")
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import fr.lillite.partage.Display
import fr.lillite.partage.Display.normalized
import fr.lillite.partage.DisplaySettings
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.WebPageSettings
import fr.lillite.partage.WebPages
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Réglages › Apparence et affichage (cahier AF): text size, interface scale, presets, buttons,
 * rows, bottom bar, AMOLED black, accent colour, palette, contrast, font, corners, with a live
 * preview, « Garder cet affichage ? », undo and reset. Everything is applied to the whole app at
 * once; a slider being dragged shows in the preview only, until it is let go.
 */
@Composable
fun AppearanceScreen(vm: MainViewModel) {
    val prefs by vm.settings.collectAsState()
    val s = prefs.display
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // AF-23: the look when the page was opened
    val opening = remember { Display.Look(prefs.theme, prefs.dynamicColor, prefs.display) }
    // AF-21: the slider being dragged and its value
    var dragKey by remember { mutableStateOf<String?>(null) }
    var dragValue by remember { mutableStateOf<Int?>(null) }
    // AF-22: kept by the view model, so that a rotation or leaving the page keeps the way back
    val keep by vm.displayKeep.collectAsState()
    var resetAsk by remember { mutableStateOf(false) }

    fun set(change: (DisplaySettings) -> DisplaySettings) {
        val before = vm.settings.value.display
        val after = change(before).normalized()
        if (after == before) return
        vm.update { it.copy(display = after) }
        if (Display.needsConfirm(before, after)) vm.askKeepDisplay(before)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val c = withContext(Dispatchers.IO) { imageColor(ctx, uri) }
            if (c != null) set { it.copy(accent = c) } else vm.copyMessage(appText(R.string.apparence_ecran_impossible_lire_couleur))
        }
    }

    Column(Modifier.fillMaxSize()) {
        // AF-21: the preview stays on top while the settings scroll under it
        Preview(Display.preview(s, dragKey, dragValue))
        HorizontalDivider()
        // OA-31: a line found by « Rechercher partout » is scrolled to and highlighted
        val list = androidx.compose.foundation.lazy.rememberLazyListState()
        FindSeek(list, "display")
        LazyColumn(Modifier.weight(1f), state = list) {
            item {
                // CF-62 (LG-1): the language of the app alone
                Heading(appText(R.string.apparence_ecran_langue))
                val activity = remember(ctx) {
                    generateSequence(ctx) { (it as? android.content.ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? android.app.Activity }
                }
                var language by remember { mutableStateOf(fr.lillite.partage.i18n.AppLanguage.chosen(ctx)) }
                Chips(fr.lillite.partage.i18n.AppLanguage.CHOICES, language, enabled = activity != null) { tag ->
                    if (tag != language && activity != null) {
                        language = tag
                        fr.lillite.partage.i18n.AppLanguage.choose(activity, tag)
                    }
                }
                Text(
                    appText(R.string.apparence_ecran_automatique_suit_langue),
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // OA-41: Essentiels or Tous, for every settings page (eMule's simple mode follows)
                Heading(appText(R.string.apparence_ecran_reglages_affiches))
                Toggle(
                    appText(R.string.apparence_ecran_afficher_tous_reglages),
                    appText(R.string.apparence_ecran_sinon_seulement_essentiels),
                    prefs.allSettings,
                ) { v -> vm.setAllSettings(v) }
                Heading(appText(R.string.apparence_ecran_taille_densite))
                Label(appText(R.string.apparence_ecran_prereglages))
                Chips(Display.Preset.entries.map { it to choice(it.label) }, Display.presetOf(s)) { p -> set { p.settings(it) } }
                Percent(
                    appText(R.string.apparence_ecran_taille_texte), if (dragKey == "text") dragValue ?: s.textScale else s.textScale, Display.TEXT_RANGE,
                    { dragKey = "text"; dragValue = it }, { v -> dragKey = null; dragValue = null; set { it.copy(textScale = v) } },
                )
                Toggle(appText(R.string.apparence_ecran_texte_independant_telephone), appText(R.string.apparence_ecran_taille_depend_plus), s.textIndependent) { v -> set { it.copy(textIndependent = v) } }
                Percent(
                    appText(R.string.apparence_ecran_echelle_interface), if (dragKey == "ui") dragValue ?: s.uiScale else s.uiScale, Display.UI_RANGE,
                    { dragKey = "ui"; dragValue = it }, { v -> dragKey = null; dragValue = null; set { it.copy(uiScale = v) } },
                )
                // AF-5: say when the width guard applies
                val widthDp = phoneWidthDp(LocalPhoneDensity.current ?: LocalDensity.current)
                val max = Display.maxUiPercent(widthDp)
                if (s.uiScale > max) {
                    Text(
                        appText(R.string.apparence_ecran_limitee_cet_ecran, max),
                        Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    )
                }
                Label(appText(R.string.apparence_ecran_taille_boutons))
                Segmented(shown(Display.BUTTONS), s.buttons) { v -> set { it.copy(buttons = v) } }
                Label(appText(R.string.apparence_ecran_hauteur_lignes_listes))
                Segmented(shown(Display.ROWS), s.rows) { v -> set { it.copy(rows = v) } }
                Label(appText(R.string.apparence_ecran_libelles_barre_bas))
                Segmented(shown(Display.BAR_LABELS), s.barLabels) { v -> set { it.copy(barLabels = v) } }
                Toggle(appText(R.string.apparence_ecran_masquer_descriptions), appText(R.string.apparence_ecran_textes_explication_sous), s.hideSummaries) { v -> set { it.copy(hideSummaries = v) } }

                Heading(appText(R.string.apparence_ecran_theme_couleurs))
                Label(appText(R.string.apparence_ecran_theme))
                Segmented(listOf("system" to appText(R.string.apparence_ecran_telephone), "light" to appText(R.string.apparence_ecran_clair), "dark" to appText(R.string.apparence_ecran_sombre)), prefs.theme) { v -> vm.update { it.copy(theme = v) } }
                Toggle(appText(R.string.apparence_ecran_noir_pur_mode), appText(R.string.apparence_ecran_fond_noir_ecrans), s.pureBlack) { v -> set { it.copy(pureBlack = v) } }
                Toggle(
                    appText(R.string.apparence_ecran_couleurs_fond_ecran),
                    if (Display.usesAccent(s)) appText(R.string.apparence_ecran_remplacees_couleur_accent) else appText(R.string.apparence_ecran_material_you_android),
                    prefs.dynamicColor,
                ) { v -> vm.update { it.copy(dynamicColor = v) } }
                Label(appText(R.string.apparence_ecran_couleur_accent))
                Swatches(s.accent) { c -> set { it.copy(accent = c) } }
                HueSlider(s.accent) { c -> set { it.copy(accent = c) } }
                Row(Modifier.padding(horizontal = 16.dp)) {
                    OutlinedButton({ picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text(appText(R.string.apparence_ecran_couleur_tiree_image)) }
                }
                val accent = Display.usesAccent(s)
                Label(appText(R.string.apparence_ecran_style_palette) + if (accent) "" else appText(R.string.apparence_ecran_couleur_accent2))
                Chips(shown(Display.STYLES), s.paletteStyle, enabled = accent) { v -> set { it.copy(paletteStyle = v) } }
                Label(appText(R.string.apparence_ecran_contraste) + if (accent) "" else appText(R.string.apparence_ecran_couleur_accent2))
                Chips(shown(Display.CONTRASTS), s.contrast, enabled = accent) { v -> set { it.copy(contrast = v) } }
                Label(appText(R.string.apparence_ecran_generation_couleurs) + if (accent) "" else appText(R.string.apparence_ecran_couleur_accent2))
                Chips(Display.SPECS, s.colorSpec, enabled = accent) { v -> set { it.copy(colorSpec = v) } }

                Heading(appText(R.string.apparence_ecran_texte_formes))
                Label(appText(R.string.apparence_ecran_police))
                Chips(shown(Display.FONTS), s.font) { v -> set { it.copy(font = v) } }
                Toggle(appText(R.string.apparence_ecran_texte_plus_gras), appText(R.string.apparence_ecran_chaque_texte_gagne), s.bold) { v -> set { it.copy(bold = v) } }
                Label(appText(R.string.apparence_ecran_coins))
                Segmented(shown(Display.CORNERS), s.corners) { v -> set { it.copy(corners = v) } }

                WebPagesSection(prefs.webPages) { change -> vm.update { it.copy(webPages = WebPages.normalized(change(it.webPages))) } }

                Heading(appText(R.string.apparence_ecran_revenir_arriere))
                val now = Display.Look(prefs.theme, prefs.dynamicColor, prefs.display)
                Entry(appText(R.string.apparence_ecran_annuler_changements), appText(R.string.apparence_ecran_revenir_affichage_avait), enabled = Display.canUndo(now, opening)) {
                    vm.forgetKeepDisplay()
                    vm.update { it.copy(theme = opening.theme, dynamicColor = opening.dynamicColor, display = opening.display) }
                }
                Entry(appText(R.string.apparence_ecran_reinitialiser_affichage), appText(R.string.apparence_ecran_tout_revient_comme), enabled = Display.canReset(now)) { resetAsk = true }
                Text(
                    appText(R.string.apparence_ecran_appli_devient_difficile),
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    // AF-22: « Garder cet affichage ? », back to the previous display after 15 s
    keep?.let { (_, start) ->
        // the count only shows the time left: the view model goes back on its own
        var nowMs by remember(start) { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(start) {
            while (Display.secondsLeft(start, System.currentTimeMillis()) > 0) {
                delay(250)
                nowMs = System.currentTimeMillis()
            }
        }
        AlertDialog(
            onDismissRequest = {},
            title = { Text(appText(R.string.apparence_ecran_garder_cet_affichage)) },
            text = { Text(appText(R.string.apparence_ecran_sans_reponse_affichage, Display.secondsLeft(start, nowMs))) },
            confirmButton = { TextButton({ vm.keepDisplay(true) }) { Text(appText(R.string.apparence_ecran_garder)) } },
            dismissButton = { TextButton({ vm.keepDisplay(false) }) { Text(appText(R.string.apparence_ecran_revenir)) } },
        )
    }
    if (resetAsk) {
        AlertDialog(
            onDismissRequest = { resetAsk = false },
            title = { Text(appText(R.string.apparence_ecran_reinitialiser_affichage2)) },
            text = { Text(appText(R.string.apparence_ecran_taille_texte_echelle)) },
            confirmButton = {
                TextButton({
                    val d = Display.DEFAULT_LOOK
                    vm.forgetKeepDisplay()
                    vm.update { it.copy(theme = d.theme, dynamicColor = d.dynamicColor, display = d.display) }
                    resetAsk = false
                }) { Text(appText(R.string.apparence_ecran_reinitialiser)) }
            },
            dismissButton = { TextButton({ resetAsk = false }) { Text(appText(R.string.apparence_ecran_annuler)) } },
        )
    }
}

/** AF-31 to AF-34: how the web pages opened inside the app look, and the sites that keep their own look. */
@Composable
private fun WebPagesSection(s: WebPageSettings, set: ((WebPageSettings) -> WebPageSettings) -> Unit) {
    Heading(appText(R.string.pages_web_titre))
    Note(appText(R.string.pages_web_ou))
    Label(appText(R.string.pages_web_sombres))
    // chips, not one row in three equal parts: « Comme l'appli » was cut there
    Chips(
        listOf("app" to appText(R.string.pages_web_suivre_appli), "always" to appText(R.string.pages_web_toujours), "never" to appText(R.string.pages_web_jamais)),
        s.dark,
    ) { v -> set { it.copy(dark = v) } }
    // off the main thread: the first question loads the phone's web engine
    val darkens by androidx.compose.runtime.produceState(true) { value = withContext(Dispatchers.Default) { WebPageLook.darkensPages() } }
    Note(appText(if (darkens) R.string.pages_web_sombres_detail else R.string.pages_web_moteur_ancien))
    Toggle(appText(R.string.pages_web_forcer_zoom), appText(R.string.pages_web_forcer_zoom_detail), s.forceZoom) { v -> set { it.copy(forceZoom = v) } }
    Percent(appText(R.string.pages_web_taille_texte), s.textPercent, WebPages.TEXT_RANGE, {}) { v -> set { it.copy(textPercent = v) } }
    if (s.lightSites.isNotEmpty() || s.ownZoomSites.isNotEmpty()) Label(appText(R.string.pages_web_exceptions))
    s.lightSites.sorted().forEach { site ->
        Entry(site, appText(R.string.pages_web_exception_claire)) { set { it.copy(lightSites = it.lightSites - site) } }
    }
    s.ownZoomSites.sorted().forEach { site ->
        Entry(site, appText(R.string.pages_web_exception_zoom)) { set { it.copy(ownZoomSites = it.ownZoomSites - site) } }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** AF-21: a sample of the app drawn with [p]: a download row, buttons, a switch, chips, a bottom bar. */
@Composable
private fun Preview(p: DisplaySettings) {
    DisplaySizes(p) {
        MaterialTheme(colorScheme = MaterialTheme.colorScheme, typography = displayTypography(p), shapes = displayShapes(p)) {
            Card(Modifier.fillMaxWidth().padding(8.dp).semantics { contentDescription = appText(R.string.apparence_ecran_apercu_affichage) }) {
                Text(appText(R.string.apparence_ecran_apercu), Modifier.padding(start = 12.dp, top = 8.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Row(Modifier.fillMaxWidth().rowPadding(12.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(appText(R.string.apparence_ecran_exemple_fichier_mkv), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        LinearProgressIndicator({ 0.6f }, Modifier.fillMaxWidth().padding(vertical = 4.dp))
                        Display.summary(p, appText(R.string.apparence_ecran_sources))?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    IconButton({}) { Icon(Icons.Default.Pause, appText(R.string.apparence_ecran_pause)) }
                }
                Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button({}) { Text(appText(R.string.apparence_ecran_telecharger)) }
                    OutlinedButton({}) { Text(appText(R.string.apparence_ecran_annuler)) }
                    Switch(true, {})
                }
                Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(true, {}, { Text("eMule") })
                    FilterChip(false, {}, { Text("BitTorrent") })
                }
                // no system inset inside the card: the real bottom bar takes it
                NavigationBar(windowInsets = WindowInsets(0, 0, 0, 0)) {
                    listOf(
                        Icons.Default.Home to appText(R.string.apparence_ecran_accueil),
                        Icons.Default.Search to appText(R.string.apparence_ecran_recherche),
                        Icons.Default.Download to appText(R.string.apparence_ecran_torrents),
                        Icons.Default.Settings to appText(R.string.apparence_ecran_reglages),
                    )
                        .forEachIndexed { i, (icon, label) ->
                            NavigationBarItem(
                                i == 1, {}, { Icon(icon, if (Display.showLabel(p, selected = true)) null else label) },
                                label = if (Display.showLabel(p, selected = true)) { { Text(label, maxLines = 1) } } else null,
                                alwaysShowLabel = Display.showLabel(p, selected = false),
                            )
                        }
                }
            }
        }
    }
}

/** AF-2, AF-4, AF-26: a percentage slider; [moving] while dragged (preview only), [done] once let go. */
@Composable
private fun Percent(title: String, value: Int, range: IntRange, moving: (Int) -> Unit, done: (Int) -> Unit) {
    var v by remember(value) { mutableIntStateOf(value) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(appText(R.string.flux_ecran_attribut, title, Display.percentLabel(v)), style = MaterialTheme.typography.titleMedium)
        Slider(
            v.toFloat(), { f -> v = (f / Display.STEP).roundToInt() * Display.STEP; moving(v) },
            Modifier.semantics { contentDescription = title; stateDescription = Display.percentLabel(v) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first) / Display.STEP - 1,
            onValueChangeFinished = { done(v) },
        )
    }
}

/** AF-12, AF-26: « Aucune » and the twelve swatches, each named for TalkBack. */
@Composable
private fun Swatches(current: Int, pick: (Int) -> Unit) {
    FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(current == 0, { pick(0) }, { Text(appText(R.string.apparence_ecran_aucune)) })
        Display.SWATCHES.forEach { (c, frenchName) ->
            val name = choice(frenchName)
            val selected = current == c
            Box(
                Modifier.minimumInteractiveComponentSize()
                    .selectable(selected, role = Role.RadioButton) { pick(c) }
                    .semantics { contentDescription = name }
                    .size(40.dp).background(Color(c), CircleShape)
                    .border(if (selected) 3.dp else 1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                // the check mark stays readable on light swatches (yellow) as on dark ones
                if (selected) Icon(Icons.Default.Check, null, tint = if (Color(c).luminance() > 0.5f) Color.Black else Color.White)
            }
        }
    }
}

/** AF-13: any hue, applied once the slider is let go. */
@Composable
private fun HueSlider(accent: Int, pick: (Int) -> Unit) {
    var hue by remember(accent) { mutableIntStateOf(if (accent == 0) 0 else Display.hueOf(accent)) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(appText(R.string.apparence_ecran_teinte_libre), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(8.dp))
        Slider(
            hue.toFloat(), { hue = it.roundToInt() },
            Modifier.weight(1f).semantics { contentDescription = appText(R.string.apparence_ecran_teinte_libre); stateDescription = appText(R.string.apparence_ecran_degres, hue) },
            valueRange = 0f..359f,
            onValueChangeFinished = { pick(Display.hueColor(hue)) },
        )
        Spacer(Modifier.width(8.dp))
        Box(Modifier.size(28.dp).background(Color(Display.hueColor(hue)), CircleShape))
    }
}

@Composable
private fun <T> Chips(options: List<Pair<T, String>>, current: T?, enabled: Boolean = true, pick: (T) -> Unit) {
    FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (v, label) -> FilterChip(current == v, { pick(v) }, { Text(label) }, enabled = enabled) }
    }
}

@Composable
private fun Segmented(options: List<Pair<String, String>>, current: String, pick: (String) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        options.forEachIndexed { i, (v, label) ->
            SegmentedButton(current == v, { pick(v) }, SegmentedButtonDefaults.itemShape(i, options.size)) { Text(label, maxLines = 1) }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Label(text: String) {
    Text(text, Modifier.padding(start = 16.dp, top = 8.dp, bottom = 2.dp), style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun Toggle(title: String, summary: String, value: Boolean, onChange: (Boolean) -> Unit) {
    // AC-4: the whole row is one switch for TalkBack (title, summary and state read together)
    Row(Modifier.fillMaxWidth().findMark(title).toggleable(value, role = Role.Switch, onValueChange = onChange).rowPadding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Display.summary(LocalDisplay.current, summary)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(value, null)
    }
}

@Composable
private fun Entry(title: String, summary: String, enabled: Boolean = true, onClick: () -> Unit) {
    val color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Column(Modifier.fillMaxWidth().findMark(title).clickable(enabled = enabled, onClick = onClick).rowPadding(16.dp, 12.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = color)
        Display.summary(LocalDisplay.current, summary)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** AF-14: the main colour of a picked image, read from a small copy (about 128 px), off the main thread. */
private fun imageColor(context: Context, uri: Uri): Int? = runCatching {
    val bitmap = decodeSmall(context, uri)
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    bitmap.recycle()
    Display.dominantColor(pixels)
}.getOrNull()

/** Android 9 and later (minSdk 28): ImageDecoder, scaled down while decoding. */
private fun decodeSmall(context: Context, uri: Uri): android.graphics.Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        val w = info.size.width.coerceAtLeast(1)
        val h = info.size.height.coerceAtLeast(1)
        val f = 128f / maxOf(w, h)
        if (f < 1f) decoder.setTargetSize((w * f).toInt().coerceAtLeast(1), (h * f).toInt().coerceAtLeast(1))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

/** Lot L3: the French labels of the choices of [Display] (data of its lists and tests), shown in the language of the app. */
private val CHOICE_LABELS = mapOf(
    "Petits" to R.string.apparence_choix_petits,
    "Normaux" to R.string.apparence_choix_normaux,
    "Grands" to R.string.apparence_choix_grands,
    "Serrées" to R.string.apparence_choix_serrees,
    "Normales" to R.string.apparence_choix_normales,
    "Aérées" to R.string.apparence_choix_aerees,
    "Toujours" to R.string.apparence_choix_toujours,
    "Onglet ouvert" to R.string.apparence_choix_onglet_ouvert,
    "Jamais" to R.string.apparence_choix_jamais,
    "Comme le téléphone" to R.string.apparence_choix_comme_le_telephone,
    "Standard" to R.string.apparence_choix_standard,
    "Moyen" to R.string.apparence_choix_moyen,
    "Élevé" to R.string.apparence_choix_eleve,
    "Réduit" to R.string.apparence_choix_reduit,
    "Carrés" to R.string.apparence_choix_carres,
    "Arrondis" to R.string.apparence_choix_arrondis,
    "Celle du téléphone" to R.string.apparence_choix_celle_du_telephone,
    "Sans empattement" to R.string.apparence_choix_sans_empattement,
    "Avec empattement" to R.string.apparence_choix_avec_empattement,
    "Chasse fixe" to R.string.apparence_choix_chasse_fixe,
    "Tonal" to R.string.apparence_choix_tonal,
    "Neutre" to R.string.apparence_choix_neutre,
    "Vibrant" to R.string.apparence_choix_vibrant,
    "Expressif" to R.string.apparence_choix_expressif,
    "Fidélité" to R.string.apparence_choix_fidelite,
    "Contenu" to R.string.apparence_choix_contenu,
    "Arc-en-ciel" to R.string.apparence_choix_arc_en_ciel,
    "Salade de fruits" to R.string.apparence_choix_salade_de_fruits,
    "Monochrome" to R.string.apparence_choix_monochrome,
    "Violet" to R.string.apparence_choix_violet,
    "Bleu" to R.string.apparence_choix_bleu,
    "Sarcelle" to R.string.apparence_choix_sarcelle,
    "Vert" to R.string.apparence_choix_vert,
    "Vert pomme" to R.string.apparence_choix_vert_pomme,
    "Jaune" to R.string.apparence_choix_jaune,
    "Orange" to R.string.apparence_choix_orange,
    "Rouge" to R.string.apparence_choix_rouge,
    "Rose" to R.string.apparence_choix_rose,
    "Mauve" to R.string.apparence_choix_mauve,
    "Brun" to R.string.apparence_choix_brun,
    "Gris bleu" to R.string.apparence_choix_gris_bleu,
    "Compact" to R.string.apparence_choix_compact,
    "Très compact" to R.string.apparence_choix_tres_compact,
    "Grand confort" to R.string.apparence_choix_grand_confort,
)

private fun choice(label: String): String = CHOICE_LABELS[label]?.let { appText(it) } ?: label

private fun shown(list: List<Pair<String, String>>): List<Pair<String, String>> = list.map { (id, label) -> id to choice(label) }
