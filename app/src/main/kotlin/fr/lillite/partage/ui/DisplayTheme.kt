package fr.lillite.partage.ui

import android.app.UiModeManager
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import fr.lillite.partage.Display
import fr.lillite.partage.Display.normalized
import fr.lillite.partage.DisplaySettings

/** The display settings in use (cahier AF), for the rows, the bottom bar and the settings descriptions. */
val LocalDisplay = compositionLocalOf { DisplaySettings() }

/** The phone's density, before Réglages › Apparence changed it (null outside [DisplaySizes]). */
val LocalPhoneDensity = compositionLocalOf<Density?> { null }

/** AF-8: the padding of a list row, its vertical part following « Hauteur des lignes ». */
@Composable
@ReadOnlyComposable
fun Modifier.rowPadding(horizontal: Dp, vertical: Dp): Modifier =
    padding(horizontal = horizontal, vertical = vertical * Display.rowFactor(LocalDisplay.current))

/** AF-16: the contrast chosen in Android (14 and later), from -1 to 1; null before. */
private fun systemContrast(context: android.content.Context): Float? =
    if (Build.VERSION.SDK_INT >= 34) runCatching { context.getSystemService(UiModeManager::class.java)?.contrast }.getOrNull() else null

/** AF-12 to AF-17: the Compose colour scheme built from the accent colour. */
fun accentColorScheme(s: DisplaySettings, dark: Boolean, contrast: Double): ColorScheme {
    val r = Display.roles(Display.scheme(s, s.accent, dark, contrast)).mapValues { Color(it.value) }
    fun c(name: String) = r.getValue(name)
    return (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c("primary"), onPrimary = c("onPrimary"), primaryContainer = c("primaryContainer"), onPrimaryContainer = c("onPrimaryContainer"),
        inversePrimary = c("inversePrimary"),
        secondary = c("secondary"), onSecondary = c("onSecondary"), secondaryContainer = c("secondaryContainer"), onSecondaryContainer = c("onSecondaryContainer"),
        tertiary = c("tertiary"), onTertiary = c("onTertiary"), tertiaryContainer = c("tertiaryContainer"), onTertiaryContainer = c("onTertiaryContainer"),
        background = c("background"), onBackground = c("onBackground"), surface = c("surface"), onSurface = c("onSurface"),
        surfaceVariant = c("surfaceVariant"), onSurfaceVariant = c("onSurfaceVariant"), surfaceTint = c("surfaceTint"),
        inverseSurface = c("inverseSurface"), inverseOnSurface = c("inverseOnSurface"),
        error = c("error"), onError = c("onError"), errorContainer = c("errorContainer"), onErrorContainer = c("onErrorContainer"),
        outline = c("outline"), outlineVariant = c("outlineVariant"), scrim = c("scrim"),
        surfaceBright = c("surfaceBright"), surfaceDim = c("surfaceDim"),
        surfaceContainer = c("surfaceContainer"), surfaceContainerHigh = c("surfaceContainerHigh"), surfaceContainerHighest = c("surfaceContainerHighest"),
        surfaceContainerLow = c("surfaceContainerLow"), surfaceContainerLowest = c("surfaceContainerLowest"),
    )
}

/** AF-11: the scheme with a pure black background, containers darkened but still apart. */
fun ColorScheme.amoled(): ColorScheme {
    fun a(role: String, c: Color) = Color(Display.amoled(role, c.toArgb()))
    return copy(
        background = a("background", background), surface = a("surface", surface), surfaceDim = a("surfaceDim", surfaceDim),
        surfaceContainerLowest = a("surfaceContainerLowest", surfaceContainerLowest), surfaceContainerLow = a("surfaceContainerLow", surfaceContainerLow),
        surfaceContainer = a("surfaceContainer", surfaceContainer), surfaceContainerHigh = a("surfaceContainerHigh", surfaceContainerHigh),
        surfaceContainerHighest = a("surfaceContainerHighest", surfaceContainerHighest), surfaceVariant = a("surfaceVariant", surfaceVariant),
        surfaceBright = a("surfaceBright", surfaceBright),
    )
}

/** AF-19: the chosen font family, null for the phone's own. */
private fun fontFamilyOf(font: String): FontFamily? = when (font) {
    "sans" -> FontFamily.SansSerif
    "serif" -> FontFamily.Serif
    "mono" -> FontFamily.Monospace
    else -> null
}

/** AF-7, AF-19, AF-20: Material's typography with the chosen font, weight and button labels; Material's own at the defaults. */
fun displayTypography(s: DisplaySettings): Typography {
    val base = Typography()
    val family = fontFamilyOf(s.font)
    val label = Display.buttonLabelFactor(s)
    if (family == null && !s.bold && label == 1f) return base
    fun TextStyle.styled(factor: Float = 1f) = copy(
        fontFamily = family ?: fontFamily,
        fontWeight = FontWeight(Display.weight(s, (fontWeight ?: FontWeight.Normal).weight)),
        fontSize = if (factor != 1f && fontSize.isSpecified) fontSize * factor else fontSize,
        lineHeight = if (factor != 1f && lineHeight.isSpecified) lineHeight * factor else lineHeight,
    )
    return base.copy(
        displayLarge = base.displayLarge.styled(), displayMedium = base.displayMedium.styled(), displaySmall = base.displaySmall.styled(),
        headlineLarge = base.headlineLarge.styled(), headlineMedium = base.headlineMedium.styled(), headlineSmall = base.headlineSmall.styled(),
        titleLarge = base.titleLarge.styled(), titleMedium = base.titleMedium.styled(), titleSmall = base.titleSmall.styled(),
        bodyLarge = base.bodyLarge.styled(), bodyMedium = base.bodyMedium.styled(), bodySmall = base.bodySmall.styled(),
        // labelLarge is the text of every Material button
        labelLarge = base.labelLarge.styled(label), labelMedium = base.labelMedium.styled(), labelSmall = base.labelSmall.styled(),
    )
}

/** AF-18: Material's corner sizes, scaled; Material's own at the default. */
fun displayShapes(s: DisplaySettings): Shapes {
    val f = Display.cornerFactor(s)
    if (f == 1f) return Shapes()
    return Shapes(
        extraSmall = RoundedCornerShape((4 * f).dp), small = RoundedCornerShape((8 * f).dp), medium = RoundedCornerShape((12 * f).dp),
        large = RoundedCornerShape((16 * f).dp), extraLarge = RoundedCornerShape((28 * f).dp),
    )
}

/**
 * The app's theme: light, dark or like the phone, Material You (unchanged), plus everything of
 * Réglages › Apparence (cahier AF). At the defaults the colours, the typography, the shapes and
 * the phone's density are exactly those used before.
 */
@Composable
fun DisplayTheme(mode: String, dynamic: Boolean, display: DisplaySettings, content: @Composable () -> Unit) {
    val s = remember(display) { display.normalized() }
    val dark = when (mode) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    val ctx = LocalContext.current
    val base = when {
        Display.usesAccent(s) -> {
            // AF-16: Android's contrast is read only when an accent colour uses it
            val contrast = Display.contrastLevel(s, if (s.contrast == "system") systemContrast(ctx) else null)
            remember(s, dark, contrast) { accentColorScheme(s, dark, contrast) }
        }

        dynamic && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)

        dark -> darkColorScheme()

        else -> lightColorScheme()
    }
    val scheme = if (dark && s.pureBlack) remember(base) { base.amoled() } else base
    val typography = remember(s.font, s.bold, s.buttons) { displayTypography(s) }
    val shapes = remember(s.corners) { displayShapes(s) }
    MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes) {
        DisplaySizes(s, content)
    }
}

/** AF-2 to AF-7, AF-28: density, font scale and touch area; the phone's density stays untouched at the defaults. */
@Composable
fun DisplaySizes(s: DisplaySettings, content: @Composable () -> Unit) {
    // the phone's own density, also inside the live preview, which nests a second DisplaySizes (AF-21)
    val phone = LocalPhoneDensity.current ?: LocalDensity.current
    val widthDp = phoneWidthDp(phone)
    val sizes = Display.density(s, phone.density, phone.fontScale, widthDp)
    val ctx = LocalContext.current
    val scaled = remember(sizes, ctx) { sizes?.let { scaledDensity(ctx, it.first, it.second) } }
    val touch = Display.touchTargetDp(s, Display.uiFactor(s, widthDp))
    val provided = buildList<ProvidedValue<*>> {
        add(LocalDisplay provides s)
        add(LocalPhoneDensity provides phone)
        // the very same Density object at the defaults: Android 14's non-linear font scaling stays (AF-28)
        add(LocalDensity provides (scaled ?: phone))
        add(LocalMinimumInteractiveComponentSize provides touch.dp)
    }
    CompositionLocalProvider(*provided.toTypedArray(), content = content)
}

/**
 * The window width in the phone's dp (AF-5). Before the first measure the window size is still 0:
 * the width of the screen stands in, so the width guard holds from the first frame.
 */
@Composable
@ReadOnlyComposable
fun phoneWidthDp(phone: Density): Float {
    val measured = LocalWindowInfo.current.containerSize.width
    return if (measured > 0) measured / phone.density else LocalResources.current.displayMetrics.widthPixels / phone.density
}

/**
 * AF-2 to AF-4: a density with its own scales. From Android 14, large text sizes grow less than
 * small ones (non-linear font scaling): the same curve is kept for the chosen size, read through
 * the public TypedValue conversions of a configuration that has this font scale.
 */
fun scaledDensity(context: android.content.Context, density: Float, fontScale: Float): Density {
    if (Build.VERSION.SDK_INT < 34) return Density(density, fontScale)
    val metrics = runCatching {
        val config = android.content.res.Configuration(context.resources.configuration).apply { this.fontScale = fontScale }
        context.createConfigurationContext(config).resources.displayMetrics
    }.getOrNull() ?: return Density(density, fontScale)
    return CurvedDensity(density, fontScale, metrics)
}

/** A density whose sp to dp conversion follows Android's own font curve (API 34 and later). */
@androidx.annotation.RequiresApi(34)
private class CurvedDensity(
    override val density: Float,
    override val fontScale: Float,
    private val metrics: android.util.DisplayMetrics,
) : Density {
    override fun Dp.toSp(): TextUnit =
        android.util.TypedValue.deriveDimension(android.util.TypedValue.COMPLEX_UNIT_SP, value * metrics.density, metrics).sp
    override fun TextUnit.toDp(): Dp {
        check(type == TextUnitType.Sp) { "Only Sp can convert to Px" }
        return Dp(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, value, metrics) / metrics.density)
    }
}
