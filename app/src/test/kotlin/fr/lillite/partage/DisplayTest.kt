package fr.lillite.partage

import com.materialkolor.contrast.Contrast
import com.materialkolor.hct.Hct
import fr.lillite.partage.Display.normalized
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Display settings (cahier AF, Réglages › Apparence et affichage): one test per line of the cahier. */
class DisplayTest {
    private val d = DisplaySettings()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** The repository root, whether the tests run from app/ (Gradle) or from the root. */
    private fun repo(path: String): File = listOf(File(path), File("..", path)).firstOrNull { it.exists() } ?: File("..", path)

    private fun tone(argb: Int) = Hct.fromInt(argb).tone

    @Test fun af1ThePageIsFoundByItsWordsAndOpenedFromTheSettings() {
        listOf("police", "Échelle", "echelle", "compact", "thème", "AMOLED", "apparence").forEach { assertTrue(it, Display.matches(it)) }
        assertFalse(Display.matches("eMule"))
        assertFalse(Display.matches("po"))
        val settings = repo("app/src/main/kotlin/fr/lillite/partage/ui/SettingsScreen.kt").readText()
        assertTrue(settings.contains("\"display\" -> AppearanceScreen("))
        assertTrue(settings.contains("open(\"display\")"))
    }

    @Test fun af2TextSizeMultipliesThePhonesSize() {
        val (_, font) = Display.density(d.copy(textScale = 90), density = 3f, fontScale = 1.3f, widthDp = 400f)!!
        assertEquals(1.17f, font, 0.001f)
        assertEquals(70, d.copy(textScale = 10).normalized().textScale)
        assertEquals(160, d.copy(textScale = 500).normalized().textScale)
        assertEquals(95, d.copy(textScale = 93).normalized().textScale)
    }

    @Test fun af3IndependentTextIgnoresThePhonesSize() {
        val (density, font) = Display.density(d.copy(textIndependent = true, textScale = 90), 3f, 1.3f, 400f)!!
        assertEquals(0.9f, font, 0.001f)
        assertEquals(3f, density, 0.001f)
    }

    @Test fun af4InterfaceScaleChangesTheDensity() {
        val (density, font) = Display.density(d.copy(uiScale = 80), 3f, 1f, 400f)!!
        assertEquals(2.4f, density, 0.001f)
        assertEquals(1f, font, 0.001f)
        assertEquals(130, d.copy(uiScale = 200).normalized().uiScale)
        assertEquals(70, d.copy(uiScale = 0).normalized().uiScale)
    }

    @Test fun af5TheScreenKeepsAtLeast320DpOfWidth() {
        // 360 dp wide: 130 % would leave 277 dp, bounded to 112.5 % (320 dp)
        assertEquals(1.125f, Display.uiFactor(d.copy(uiScale = 130), 360f), 0.001f)
        // narrower than 320 dp: never enlarged, shrinking stays allowed
        assertEquals(1f, Display.uiFactor(d.copy(uiScale = 120), 300f), 0.001f)
        assertEquals(0.8f, Display.uiFactor(d.copy(uiScale = 80), 300f), 0.001f)
        // a wide screen takes the full 130 %
        assertEquals(1.3f, Display.uiFactor(d.copy(uiScale = 130), 600f), 0.001f)
        // the limit shown on the page stays on the 5 % steps
        assertEquals(110, Display.maxUiPercent(360f))
        assertEquals(100, Display.maxUiPercent(300f))
        // width not measured yet: the asked scale, the theme then uses the configuration's width
        assertEquals(1.3f, Display.uiFactor(d.copy(uiScale = 130), 0f), 0.001f)
    }

    @Test fun af6PresetsSetEverySizeAtOnceAndAreRecognised() {
        val compact = Display.Preset.COMPACT.settings(d)
        assertEquals(listOf(90, 90, "small", "tight", "selected"), listOf(compact.textScale, compact.uiScale, compact.buttons, compact.rows, compact.barLabels))
        val minimal = Display.Preset.MINIMAL.settings(d)
        assertTrue(minimal.hideSummaries)
        assertEquals("never", minimal.barLabels)
        assertEquals(Display.Preset.STANDARD, Display.presetOf(d))
        Display.Preset.entries.forEach { p -> assertEquals(p, Display.presetOf(p.settings(d.copy(accent = 0xFF1E88E5.toInt(), font = "serif")))) }
        assertNull(Display.presetOf(d.copy(textScale = 105)))
        // text independent of the phone is not « Standard »
        assertNull(Display.presetOf(d.copy(textIndependent = true)))
        assertFalse(Display.Preset.COMPACT.settings(d.copy(textIndependent = true)).textIndependent)
        // a preset keeps the colours and the font
        assertEquals("serif", Display.Preset.COMPACT.settings(d.copy(font = "serif")).font)
    }

    @Test fun af7ButtonSizeSetsTheTouchAreaAndTheLabels() {
        assertEquals(listOf(40, 48, 56), listOf("small", "normal", "large").map { Display.touchTargetDp(d.copy(buttons = it)) })
        assertEquals(listOf(0.9f, 1f, 1.15f), listOf("small", "normal", "large").map { Display.buttonLabelFactor(d.copy(buttons = it)) })
        // at 100 % the touch area is the chosen one
        assertEquals(40, Display.touchTargetDp(d.copy(buttons = "small"), 1f))
        assertEquals(56, Display.touchTargetDp(d.copy(buttons = "large"), 1.2f))
    }

    @Test fun af8RowHeightSetsTheVerticalMargins() {
        assertEquals(listOf(0.5f, 1f, 1.5f), listOf("tight", "normal", "airy").map { Display.rowFactor(d.copy(rows = it)) })
        // the main lists use the factor
        listOf("SettingsScreen.kt", "TorrentsScreen.kt", "EmuleDownloads.kt", "TransfersScreen.kt", "SearchScreen.kt").forEach {
            assertTrue(it, repo("app/src/main/kotlin/fr/lillite/partage/ui/$it").readText().contains("rowPadding("))
        }
    }

    @Test fun af9BottomBarLabels() {
        assertEquals(listOf(true, true), listOf(true, false).map { Display.showLabel(d, it) })
        assertEquals(listOf(true, false), listOf(true, false).map { Display.showLabel(d.copy(barLabels = "selected"), it) })
        assertEquals(listOf(false, false), listOf(true, false).map { Display.showLabel(d.copy(barLabels = "never"), it) })
    }

    @Test fun af10SummariesCanBeHidden() {
        assertEquals("Texte", Display.summary(d, "Texte"))
        assertNull(Display.summary(d.copy(hideSummaries = true), "Texte"))
        assertNull(Display.summary(d, ""))
    }

    @Test fun af11PureBlackBlackensTheBackgroundAndKeepsContainersApart() {
        val grey = 0xFF303030.toInt()
        Display.BLACK_ROLES.forEach { assertEquals(0xFF000000.toInt(), Display.amoled(it, grey)) }
        val container = Display.amoled("surfaceContainer", grey)
        assertNotEquals(0xFF000000.toInt(), container)
        assertTrue(tone(container) < tone(grey))
        assertEquals(grey, Display.amoled("primary", grey))
    }

    @Test fun af12AnAccentColourBuildsTheWholeScheme() {
        assertFalse(Display.usesAccent(d))
        val blue = 0xFF1E88E5.toInt()
        assertTrue(Display.usesAccent(d.copy(accent = blue)))
        val roles = Display.roles(Display.scheme(d.copy(accent = blue), blue, dark = false, contrast = 0.0))
        assertEquals(36, roles.size)
        // the primary colour keeps the hue of the accent
        val diff = Math.abs(Hct.fromInt(roles.getValue("primary")).hue - Hct.fromInt(blue).hue)
        assertTrue("écart de teinte $diff", minOf(diff, 360 - diff) < 25)
        assertEquals(12, Display.SWATCHES.size)
        // an accent without its alpha byte is made opaque
        assertEquals(blue, d.copy(accent = blue and 0xFFFFFF).normalized().accent)
    }

    @Test fun af13AnyHueCanBeChosen() {
        assertEquals(Display.hueOf(Display.hueColor(350)), Display.hueOf(Display.hueColor(-10)))
        assertEquals(Display.hueOf(Display.hueColor(20)), Display.hueOf(Display.hueColor(380)))
        listOf(0, 90, 200, 359).forEach { h ->
            val c = Display.hueColor(h)
            val back = Display.hueOf(c)
            assertTrue("$h -> $back", minOf(Math.abs(back - h), 360 - Math.abs(back - h)) <= 2)
        }
    }

    @Test fun af14TheMainColourOfAnImage() {
        val red = 0xFFD32F2F.toInt()
        val pixels = IntArray(1000) { if (it < 800) red else 0xFF1976D2.toInt() }
        val found = Display.dominantColor(pixels)!!
        val diff = Math.abs(Hct.fromInt(found).hue - Hct.fromInt(red).hue)
        assertTrue(minOf(diff, 360 - diff) < 15)
        assertNull(Display.dominantColor(IntArray(10)))
    }

    @Test fun af15EveryPaletteStyleGivesItsOwnScheme() {
        val seed = 0xFF00897B.toInt()
        val primaries = Display.STYLES.map { (id, _) -> Display.roles(Display.scheme(d.copy(paletteStyle = id), seed, false, 0.0)) }
        assertEquals(9, primaries.size)
        assertTrue(primaries.map { it.values.toList() }.toSet().size >= 8)
        val mono = Display.roles(Display.scheme(d.copy(paletteStyle = "monochrome"), seed, false, 0.0)).getValue("primary")
        assertTrue(Hct.fromInt(mono).chroma < 5)
    }

    @Test fun af16ContrastFollowsThePhoneOrTheChoice() {
        assertEquals(0.3, Display.contrastLevel(d, 0.3f), 0.001)
        assertEquals(0.0, Display.contrastLevel(d, null), 0.001)
        assertEquals(1.0, Display.contrastLevel(d.copy(contrast = "high"), 0.3f), 0.001)
        assertEquals(-1.0, Display.contrastLevel(d.copy(contrast = "reduced"), null), 0.001)
        val seed = 0xFF6750A4.toInt()
        fun ratio(level: Double) = Display.roles(Display.scheme(d, seed, false, level)).let {
            Contrast.ratioOfTones(tone(it.getValue("primary")), tone(it.getValue("onPrimary")))
        }
        assertTrue(ratio(1.0) > ratio(0.5))
        assertTrue(ratio(0.5) > ratio(0.0))
        assertTrue(ratio(0.0) >= ratio(-1.0))
        assertTrue(ratio(0.0) >= 4.5)
    }

    @Test fun af17EveryColourGenerationWorksWithEveryStyleLightAndDark() {
        val seed = 0xFFE53935.toInt()
        Display.SPECS.forEach { (spec, _) ->
            Display.STYLES.forEach { (style, _) ->
                listOf(false, true).forEach { dark ->
                    val r = Display.roles(Display.scheme(d.copy(colorSpec = spec, paletteStyle = style), seed, dark, 0.0))
                    assertEquals(dark, tone(r.getValue("background")) < 50)
                }
            }
        }
        assertEquals("2025", d.copy(colorSpec = "1999").normalized().colorSpec)
    }

    @Test fun af18CornerSizes() {
        assertEquals(listOf(0.5f, 1f, 1.5f), listOf("square", "normal", "round").map { Display.cornerFactor(d.copy(corners = it)) })
    }

    @Test fun af19FontChoices() {
        assertEquals(listOf("system", "sans", "serif", "mono"), Display.FONTS.map { it.first })
        assertEquals("system", d.copy(font = "comic").normalized().font)
    }

    @Test fun af20BolderText() {
        assertEquals(400, Display.weight(d, 400))
        assertEquals(500, Display.weight(d.copy(bold = true), 400))
        assertEquals(900, Display.weight(d.copy(bold = true), 900))
    }

    @Test fun af21ThePreviewShowsTheSliderWhileItMoves() {
        assertEquals(85, Display.preview(d, "text", 85).textScale)
        assertEquals(75, Display.preview(d, "ui", 75).uiScale)
        assertEquals(d, Display.preview(d, "ui", null))
        assertEquals(d, Display.preview(d, null, 80))
    }

    @Test fun af22ANewSizeAsksToBeKeptAndGoesBackAlone() {
        assertTrue(Display.needsConfirm(d, d.copy(uiScale = 90)))
        assertTrue(Display.needsConfirm(d, d.copy(textScale = 110)))
        assertTrue(Display.needsConfirm(d, d.copy(textIndependent = true)))
        assertFalse(Display.needsConfirm(d, d.copy(accent = 0xFF43A047.toInt())))
        // several changes in a row go back to the display before the first one
        val first = d.copy(uiScale = 90)
        assertEquals(first, Display.revertTarget(first, d.copy(uiScale = 80)))
        assertEquals(d, Display.revertTarget(null, d))
        assertEquals(15, Display.secondsLeft(1_000, 1_000))
        assertEquals(5, Display.secondsLeft(1_000, 11_000))
        assertEquals(0, Display.secondsLeft(1_000, 60_000))
    }

    @Test fun af23UndoGoesBackToTheLookAtOpening() {
        val opening = Display.Look("dark", false, d.copy(uiScale = 90))
        assertFalse(Display.canUndo(opening, opening))
        assertTrue(Display.canUndo(opening.copy(theme = "light"), opening))
        assertTrue(Display.canUndo(opening.copy(display = d.copy(uiScale = 90, pureBlack = true)), opening))
        assertTrue(Display.canUndo(opening.copy(dynamicColor = true), opening))
    }

    @Test fun af24ResetGivesTheLookOfAFreshInstall() {
        assertEquals(Display.Look("system", true, DisplaySettings()), Display.DEFAULT_LOOK)
        assertEquals(DisplaySettings(), DisplaySettings().normalized())
        assertFalse(Display.canReset(Display.DEFAULT_LOOK))
        assertTrue(Display.canReset(Display.DEFAULT_LOOK.copy(theme = "dark")))
        assertTrue(Display.canReset(Display.DEFAULT_LOOK.copy(display = d.copy(font = "mono"))))
    }

    @Test fun af25TheIconOffersTheDefaultDisplayOnceItChanged() {
        assertFalse(Display.offersRescue(d))
        assertTrue(Display.offersRescue(d.copy(uiScale = 75)))
        assertTrue(Display.offersRescue(d.copy(accent = 0xFF8E24AA.toInt())))
    }

    @Test fun af26Accessibility() {
        assertEquals("90 %", Display.percentLabel(90))
        assertEquals(Display.SWATCHES.size, Display.SWATCHES.map { it.second }.toSet().size)
        assertTrue(Display.SWATCHES.all { it.second.isNotBlank() })
        assertTrue(listOf("small", "normal", "large").all { Display.touchTargetDp(d.copy(buttons = it)) >= 40 })
        // a shrunk interface keeps at least 40 dp of the phone to touch: 80 % → 50 scaled dp
        listOf(0.7f, 0.8f, 0.9f, 1f, 1.3f).forEach { f ->
            listOf("small", "normal", "large").forEach { b -> assertTrue(Display.touchTargetDp(d.copy(buttons = b), f) * f >= 40f - 0.01f) }
        }
        assertEquals(50, Display.touchTargetDp(d.copy(buttons = "small"), 0.8f))
    }

    @Test fun af27OldAndDamagedSettingsAreRead() {
        assertEquals(DisplaySettings(), json.decodeFromString(DisplaySettings.serializer(), "{}"))
        val odd = json.decodeFromString(DisplaySettings.serializer(), """{"uiScale":10,"buttons":"géants","futur":true}""").normalized()
        assertEquals(70, odd.uiScale)
        assertEquals("normal", odd.buttons)
        // normalising twice changes nothing
        assertEquals(odd, odd.normalized())
        val s = d.copy(textScale = 85, accent = 0xFF00897B.toInt(), pureBlack = true)
        assertEquals(s, json.decodeFromString(DisplaySettings.serializer(), json.encodeToString(DisplaySettings.serializer(), s)))
    }

    @Test fun af28DefaultsKeepThePhonesDensity() {
        assertFalse(Display.changesDensity(d))
        assertNull(Display.density(d, 2.75f, 1.3f, 400f))
        // colour, font or button settings alone never touch the density
        assertNull(Display.density(d.copy(accent = 0xFF1E88E5.toInt(), font = "serif", buttons = "small", rows = "tight", pureBlack = true), 2.75f, 1.3f, 400f))
        assertNotNull(Display.density(d.copy(uiScale = 95), 2.75f, 1.3f, 400f))
    }

    @Test fun af29Documentation() {
        val origines = repo("docs/origines/AF.md").readText() // famille AF de docs/ORIGINES.md
        (1..30).forEach { assertTrue("AF-$it", origines.contains("| AF-$it |")) }
        assertTrue(repo("docs/PROJETS.md").readText().contains("material-color-utilities"))
        assertTrue(repo("docs/REGLAGES.md").readText().contains("DisplaySettings"))
        val news = WhatsNew.assembled(repo("app/src/main/assets"))
        val day = news.indexOf("## 2026-12-10\n")
        val section = news.indexOf("# Apparence et affichage")
        assertTrue(day >= 0 && section > day)
        // the section sits under the 10 December heading, no other date in between
        assertFalse(news.substring(day + 1, section).contains("\n## "))
    }
}
