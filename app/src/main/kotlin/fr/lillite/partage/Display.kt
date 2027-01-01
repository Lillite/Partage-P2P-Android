package fr.lillite.partage

import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.dynamiccolor.DynamicScheme
import com.materialkolor.hct.Hct
import com.materialkolor.quantize.QuantizerCelebi
import com.materialkolor.scheme.SchemeContent
import com.materialkolor.scheme.SchemeExpressive
import com.materialkolor.scheme.SchemeFidelity
import com.materialkolor.scheme.SchemeFruitSalad
import com.materialkolor.scheme.SchemeMonochrome
import com.materialkolor.scheme.SchemeNeutral
import com.materialkolor.scheme.SchemeRainbow
import com.materialkolor.scheme.SchemeTonalSpot
import com.materialkolor.scheme.SchemeVibrant
import com.materialkolor.score.Score
import kotlinx.serialization.Serializable

/**
 * How the app looks (cahier AF, Réglages › Apparence et affichage). Every default reproduces the
 * look the app had before these settings: with them, nothing in the theme is replaced.
 */
@Serializable
data class DisplaySettings(
    /** AF-2: text size in percent, on top of the size chosen in Android (70 to 160). */
    val textScale: Int = 100,
    /** AF-3: the text size no longer follows the size chosen in Android. */
    val textIndependent: Boolean = false,
    /** AF-4: size of the whole interface in percent: margins, icons, buttons and text (70 to 130). */
    val uiScale: Int = 100,
    /** AF-7: "small", "normal" or "large" buttons (touch area 40, 48 or 56 dp). */
    val buttons: String = "normal",
    /** AF-8: "tight", "normal" or "airy" list rows. */
    val rows: String = "normal",
    /** AF-9: labels of the bottom bar: "always", "selected" (the open page only) or "never". */
    val barLabels: String = "always",
    /** AF-10: the explanations under each setting are hidden (the help button stays). */
    val hideSummaries: Boolean = false,
    /** AF-11: pure black background and surfaces in dark mode (AMOLED screens). */
    val pureBlack: Boolean = false,
    /** AF-12 to AF-14: accent colour (ARGB); 0: none, the colours of the phone or of the app are used. */
    val accent: Int = 0,
    /** AF-15: palette built from the accent colour, see [Display.STYLES]. */
    val paletteStyle: String = "tonal",
    /** AF-16: contrast of the computed colours: "system", "standard", "medium", "high" or "reduced". */
    val contrast: String = "system",
    /** AF-17: generation of the Material colour rules: "2021", "2025" or "2026". */
    val colorSpec: String = "2025",
    /** AF-18: corners: "square", "normal" or "round". */
    val corners: String = "normal",
    /** AF-19: font: "system", "sans", "serif" or "mono". */
    val font: String = "system",
    /** AF-20: every text style one step bolder. */
    val bold: Boolean = false,
)

/**
 * Pure rules of the display settings (cahier AF), without Android or Compose: tested on the JVM.
 * One small, pure rule per cahier line keeps each one testable on its own, hence many functions.
 */
@Suppress("TooManyFunctions")
object Display {
    val TEXT_RANGE = 70..160
    val UI_RANGE = 70..130
    const val STEP = 5

    /** AF-5: the interface keeps at least this width (dp), or its own width when the screen is narrower. */
    const val MIN_WIDTH_DP = 320f

    /** AF-22: seconds to confirm a new size before it goes back by itself. */
    const val CONFIRM_SECONDS = 15

    val BUTTONS = listOf("small" to "Petits", "normal" to "Normaux", "large" to "Grands")
    val ROWS = listOf("tight" to "Serrées", "normal" to "Normales", "airy" to "Aérées")
    val BAR_LABELS = listOf("always" to "Toujours", "selected" to "Onglet ouvert", "never" to "Jamais")
    val CONTRASTS = listOf("system" to "Comme le téléphone", "standard" to "Standard", "medium" to "Moyen", "high" to "Élevé", "reduced" to "Réduit")
    val SPECS = listOf("2021" to "Material 2021", "2025" to "Material 2025 (Expressive)", "2026" to "Material 2026")
    val CORNERS = listOf("square" to "Carrés", "normal" to "Normaux", "round" to "Arrondis")
    val FONTS = listOf("system" to "Celle du téléphone", "sans" to "Sans empattement", "serif" to "Avec empattement", "mono" to "Chasse fixe")
    val STYLES = listOf(
        "tonal" to "Tonal", "neutral" to "Neutre", "vibrant" to "Vibrant", "expressive" to "Expressif",
        "fidelity" to "Fidélité", "content" to "Contenu", "rainbow" to "Arc-en-ciel", "fruit" to "Salade de fruits",
        "monochrome" to "Monochrome",
    )

    /** AF-12: the accent swatches, with their name for TalkBack (AF-26). */
    val SWATCHES = listOf(
        0xFF6750A4.toInt() to "Violet", 0xFF1E88E5.toInt() to "Bleu", 0xFF00897B.toInt() to "Sarcelle",
        0xFF43A047.toInt() to "Vert", 0xFF7CB342.toInt() to "Vert pomme", 0xFFFDD835.toInt() to "Jaune",
        0xFFFB8C00.toInt() to "Orange", 0xFFE53935.toInt() to "Rouge", 0xFFD81B60.toInt() to "Rose",
        0xFF8E24AA.toInt() to "Mauve", 0xFF6D4C41.toInt() to "Brun", 0xFF546E7A.toInt() to "Gris bleu",
    )

    private fun <T> pick(value: String, options: List<Pair<String, T>>, default: String) =
        if (options.any { it.first == value }) value else default

    private fun stepped(v: Int, range: IntRange) = (Math.round(v / STEP.toFloat()) * STEP).coerceIn(range)

    /** AF-27: values out of range brought back in, unknown words back to their default. */
    fun DisplaySettings.normalized() = copy(
        textScale = stepped(textScale, TEXT_RANGE),
        uiScale = stepped(uiScale, UI_RANGE),
        buttons = pick(buttons, BUTTONS, "normal"),
        rows = pick(rows, ROWS, "normal"),
        barLabels = pick(barLabels, BAR_LABELS, "always"),
        paletteStyle = pick(paletteStyle, STYLES, "tonal"),
        contrast = pick(contrast, CONTRASTS, "system"),
        colorSpec = pick(colorSpec, SPECS, "2025"),
        corners = pick(corners, CORNERS, "normal"),
        font = pick(font, FONTS, "system"),
        accent = if (accent == 0) 0 else accent or 0xFF000000.toInt(),
    )

    /** AF-28: only these settings touch the density; at their default the phone's own is kept untouched. */
    fun changesDensity(s: DisplaySettings) = s.textScale != 100 || s.textIndependent || s.uiScale != 100

    /** AF-5: the largest scale (percent, on the 5 % steps) allowed on a screen [widthDp] wide. */
    fun maxUiPercent(widthDp: Float): Int = (Math.floor(maxUiFactor(widthDp) * 100.0 / STEP).toInt() * STEP).coerceAtLeast(100)

    /** AF-5: the largest interface scale (as a factor) that keeps [MIN_WIDTH_DP] on a screen [widthDp] wide. */
    fun maxUiFactor(widthDp: Float): Float = maxOf(1f, widthDp / MIN_WIDTH_DP)

    /** AF-5: the interface factor really used on a screen [widthDp] wide. */
    fun uiFactor(s: DisplaySettings, widthDp: Float): Float =
        if (widthDp <= 0f) s.uiScale / 100f else minOf(s.uiScale / 100f, maxUiFactor(widthDp)) // width not measured yet

    /**
     * AF-2 to AF-5: density and font scale to use, or null to keep the phone's (AF-28).
     * [density] and [fontScale] are the phone's; [widthDp] the window width in the phone's dp.
     */
    fun density(s: DisplaySettings, density: Float, fontScale: Float, widthDp: Float): Pair<Float, Float>? {
        if (!changesDensity(s)) return null
        val font = (if (s.textIndependent) 1f else fontScale) * s.textScale / 100f
        return density * uiFactor(s, widthDp) to font
    }

    /** AF-7: minimum touch area (dp). */
    fun touchTargetDp(s: DisplaySettings) = when (s.buttons) { "small" -> 40; "large" -> 56; else -> 48 }

    /** Smallest touch area on the screen, in the phone's dp, whatever the scale (AF-26). */
    const val MIN_TOUCH_DP = 40

    /**
     * AF-7, AF-26: touch area in the scaled dp of the interface ([uiFactor]): never under
     * [MIN_TOUCH_DP] of the phone, so a shrunk interface keeps buttons easy to hit.
     */
    fun touchTargetDp(s: DisplaySettings, uiFactor: Float): Int =
        maxOf(touchTargetDp(s), Math.ceil(MIN_TOUCH_DP / uiFactor.coerceAtLeast(0.1f).toDouble()).toInt())

    /** AF-7: size factor of the button labels. */
    fun buttonLabelFactor(s: DisplaySettings) = when (s.buttons) { "small" -> 0.9f; "large" -> 1.15f; else -> 1f }

    /** AF-8: factor of the vertical margins of list rows. */
    fun rowFactor(s: DisplaySettings) = when (s.rows) { "tight" -> 0.5f; "airy" -> 1.5f; else -> 1f }

    /** AF-9: whether the label of a bar item shows; null keeps Material's default (always shown). */
    fun showLabel(s: DisplaySettings, selected: Boolean) = when (s.barLabels) { "never" -> false; "selected" -> selected; else -> true }

    /** AF-18: factor of the corner sizes. */
    fun cornerFactor(s: DisplaySettings) = when (s.corners) { "square" -> 0.5f; "round" -> 1.5f; else -> 1f }

    /** AF-20: weight of a text style (100 to 900), one step bolder when asked. */
    fun weight(s: DisplaySettings, weight: Int) = if (s.bold) (weight + 100).coerceAtMost(900) else weight

    /** AF-16: contrast level of the computed colours; [system] is Android's (14 and later), null before. */
    fun contrastLevel(s: DisplaySettings, system: Float?): Double = when (s.contrast) {
        "standard" -> 0.0
        "medium" -> 0.5
        "high" -> 1.0
        "reduced" -> -1.0
        else -> system?.toDouble()?.coerceIn(-1.0, 1.0) ?: 0.0
    }

    /** AF-12: an accent colour is chosen and replaces the phone's colours. */
    fun usesAccent(s: DisplaySettings) = s.accent != 0

    /** AF-13: a pure hue (0 to 359°) as an accent colour, saturated enough for every style. */
    fun hueColor(hue: Int): Int = Hct.from(((hue % 360) + 360) % 360.0, 48.0, 50.0).toInt()

    /** AF-13: the hue of an accent colour, to place the slider. */
    fun hueOf(argb: Int): Int = Math.round(Hct.fromInt(argb).hue).toInt() % 360

    private fun spec(s: DisplaySettings) = when (s.colorSpec) {
        "2021" -> ColorSpec.SpecVersion.SPEC_2021
        "2026" -> ColorSpec.SpecVersion.SPEC_2026
        else -> ColorSpec.SpecVersion.SPEC_2025
    }

    /** AF-15 to AF-17: the full Material scheme built from [seed]. */
    fun scheme(s: DisplaySettings, seed: Int, dark: Boolean, contrast: Double): DynamicScheme {
        val hct = Hct.fromInt(seed)
        val v = spec(s)
        return when (s.paletteStyle) {
            "neutral" -> SchemeNeutral(hct, dark, contrast, v)
            "vibrant" -> SchemeVibrant(hct, dark, contrast, v)
            "expressive" -> SchemeExpressive(hct, dark, contrast, v)
            "fidelity" -> SchemeFidelity(hct, dark, contrast, v)
            "content" -> SchemeContent(hct, dark, contrast, v)
            "rainbow" -> SchemeRainbow(hct, dark, contrast, v)
            "fruit" -> SchemeFruitSalad(hct, dark, contrast, v)
            "monochrome" -> SchemeMonochrome(hct, dark, contrast, v)
            else -> SchemeTonalSpot(hct, dark, contrast, v)
        }
    }

    /** The colour roles used by the app, by their Material name, as ARGB. */
    fun roles(d: DynamicScheme): Map<String, Int> = linkedMapOf(
        "primary" to d.primary, "onPrimary" to d.onPrimary, "primaryContainer" to d.primaryContainer, "onPrimaryContainer" to d.onPrimaryContainer,
        "inversePrimary" to d.inversePrimary,
        "secondary" to d.secondary, "onSecondary" to d.onSecondary, "secondaryContainer" to d.secondaryContainer, "onSecondaryContainer" to d.onSecondaryContainer,
        "tertiary" to d.tertiary, "onTertiary" to d.onTertiary, "tertiaryContainer" to d.tertiaryContainer, "onTertiaryContainer" to d.onTertiaryContainer,
        "background" to d.background, "onBackground" to d.onBackground, "surface" to d.surface, "onSurface" to d.onSurface,
        "surfaceVariant" to d.surfaceVariant, "onSurfaceVariant" to d.onSurfaceVariant, "surfaceTint" to d.surfaceTint,
        "inverseSurface" to d.inverseSurface, "inverseOnSurface" to d.inverseOnSurface,
        "error" to d.error, "onError" to d.onError, "errorContainer" to d.errorContainer, "onErrorContainer" to d.onErrorContainer,
        "outline" to d.outline, "outlineVariant" to d.outlineVariant, "scrim" to d.scrim,
        "surfaceBright" to d.surfaceBright, "surfaceDim" to d.surfaceDim,
        "surfaceContainer" to d.surfaceContainer, "surfaceContainerHigh" to d.surfaceContainerHigh, "surfaceContainerHighest" to d.surfaceContainerHighest,
        "surfaceContainerLow" to d.surfaceContainerLow, "surfaceContainerLowest" to d.surfaceContainerLowest,
    )

    private const val BLACK = 0xFF000000.toInt()

    /** Roles that become pure black with [DisplaySettings.pureBlack] (AF-11). */
    val BLACK_ROLES = setOf("background", "surface", "surfaceDim", "surfaceContainerLowest")

    /** Container roles darkened, not blackened, so that cards and menus stay apart from the background (AF-11). */
    val DARKENED_ROLES = setOf("surfaceContainerLow", "surfaceContainer", "surfaceContainerHigh", "surfaceContainerHighest", "surfaceVariant", "surfaceBright")

    /** AF-10: the explanation shown under a setting, or null when they are hidden. */
    fun summary(s: DisplaySettings, text: String): String? = if (s.hideSummaries || text.isBlank()) null else text

    /** AF-26: what TalkBack and the page say for a percentage. */
    fun percentLabel(v: Int) = "$v %"

    /** AF-11: [argb] of the role [role] for an AMOLED screen. */
    fun amoled(role: String, argb: Int): Int = when (role) {
        in BLACK_ROLES -> BLACK

        in DARKENED_ROLES -> {
            fun c(shift: Int) = ((argb shr shift and 0xFF) * 0.55f).toInt() shl shift
            (argb and BLACK) or c(16) or c(8) or c(0)
        }

        else -> argb
    }

    /** AF-14: the main colour of an image (its ARGB pixels), the way Android picks one from the wallpaper. */
    fun dominantColor(pixels: IntArray): Int? {
        val opaque = pixels.filter { (it ushr 24) >= 0xF0 }.toIntArray()
        if (opaque.isEmpty()) return null
        return Score.score(QuantizerCelebi.quantize(opaque, 128), desired = 1, fallbackColorArgb = null).firstOrNull()
    }

    /** AF-6: the presets, by id, with their label and what they set. */
    enum class Preset(val label: String, val settings: (DisplaySettings) -> DisplaySettings) {
        STANDARD("Standard", { it.copy(textScale = 100, textIndependent = false, uiScale = 100, buttons = "normal", rows = "normal", barLabels = "always", hideSummaries = false) }),
        COMPACT("Compact", { it.copy(textScale = 90, textIndependent = false, uiScale = 90, buttons = "small", rows = "tight", barLabels = "selected", hideSummaries = false) }),
        MINIMAL("Très compact", { it.copy(textScale = 85, textIndependent = false, uiScale = 80, buttons = "small", rows = "tight", barLabels = "never", hideSummaries = true) }),
        COMFORT("Grand confort", { it.copy(textScale = 120, textIndependent = false, uiScale = 110, buttons = "large", rows = "airy", barLabels = "always", hideSummaries = false) }),
    }

    /** AF-6: the preset that matches [s] (the other settings, colours or font, do not count), or null. */
    fun presetOf(s: DisplaySettings): Preset? = Preset.entries.firstOrNull { it.settings(s) == s }

    /** AF-22: the size settings whose change asks « Garder cet affichage ? ». */
    fun needsConfirm(before: DisplaySettings, after: DisplaySettings) =
        before.textScale != after.textScale || before.uiScale != after.uiScale || before.textIndependent != after.textIndependent

    /** The theme settings that existed before cahier AF, with the new ones: what « Réinitialiser » and « Annuler » handle. */
    data class Look(val theme: String, val dynamicColor: Boolean, val display: DisplaySettings)

    /** AF-24: the look of a fresh install (same defaults as UserSettings). */
    val DEFAULT_LOOK = Look("system", true, DisplaySettings())

    /** AF-21: [s] with the value of the slider being dragged ([key] "text" or "ui"), shown in the preview only. */
    fun preview(s: DisplaySettings, key: String?, value: Int?): DisplaySettings = when {
        value == null -> s
        key == "text" -> s.copy(textScale = value)
        key == "ui" -> s.copy(uiScale = value)
        else -> s
    }

    /** AF-25: the icon offers « Affichage par défaut » as soon as the display differs from it. */
    fun offersRescue(s: DisplaySettings) = s.normalized() != DisplaySettings()

    /** AF-1: words that find the Apparence page in the settings searches. */
    val SEARCH_WORDS = listOf("apparence", "affichage", "police", "texte", "taille", "échelle", "compact", "épuré", "thème", "couleur", "accent", "amoled", "noir", "contraste", "boutons", "lignes", "zoom", "navigateur", "pages web")

    /** AF-1: whether a search [query] (already lower case) leads to the Apparence page. */
    fun matches(query: String): Boolean {
        fun plain(t: String) = java.text.Normalizer.normalize(t.trim().lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        val q = plain(query)
        return q.length >= 3 && SEARCH_WORDS.any { plain(it).startsWith(q) || q.startsWith(plain(it)) }
    }

    /** AF-22: the display a pending « Garder cet affichage ? » goes back to: the first one, when changes pile up. */
    fun revertTarget(pending: DisplaySettings?, before: DisplaySettings) = pending ?: before

    /** AF-23: « Annuler les changements » has something to undo. */
    fun canUndo(now: Look, opening: Look) = now != opening

    /** AF-24: « Réinitialiser l'affichage » has something to reset. */
    fun canReset(now: Look) = now.theme != DEFAULT_LOOK.theme || now.dynamicColor != DEFAULT_LOOK.dynamicColor || now.display.normalized() != DisplaySettings()

    /** AF-22: seconds left before going back, from the moment [startMs] the change was made. */
    fun secondsLeft(startMs: Long, nowMs: Long): Int =
        (CONFIRM_SECONDS - ((nowMs - startMs).coerceAtLeast(0) / 1000).toInt()).coerceAtLeast(0)
}
