package fr.lillite.partage.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import fr.lillite.partage.LaunchPermissions
import fr.lillite.partage.LocalNetwork
import fr.lillite.partage.health.HealthCenter.Light
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Family AL: the first launch and the names TalkBack reads, checked in the sources (the emulator
 * tests PremierLancementTest and LecteurTest check the behaviour itself).
 */
class PremierLancementEtAccesTest {
    private val main = File("src/main/kotlin/fr/lillite/partage")
    private fun source(path: String) = File(main, "$path.kt").readText()
    private fun after(src: String, start: String, end: String): String {
        assertTrue(start, start in src)
        return src.substringAfter(start).substringBefore(end)
    }

    /** AL-1: the assistant closed, the networks start; not when it is only seen again. */
    @Test fun al1NetworksStartWhenTheAssistantCloses() {
        val f = after(source("MainViewModel"), "fun finishOnboarding()", "\n    }\n")
        assertTrue("startOnOpen()" in f)
        assertTrue("seen again: nothing starts, nothing is asked", f.indexOf("if (!first) return") in 0 until f.indexOf("startOnOpen()"))
    }

    /** AL-2: no permission window over the welcome screen. */
    @Test fun al2PermissionsWaitForTheAssistant() {
        val create = after(source("MainActivity"), "private fun create(", "\n    }\n")
        assertFalse("permissions.launch(" in create)
        assertTrue("if (vm.settings.value.onboardingDone) LaunchPermissions.ask(" in create)
        // the same ones as before, on each version of Android
        assertEquals(listOf("android.permission.WRITE_EXTERNAL_STORAGE"), LaunchPermissions.wanted(28, localNetwork = false))
        assertEquals(listOf("android.permission.POST_NOTIFICATIONS"), LaunchPermissions.wanted(33, localNetwork = false))
        assertEquals(listOf("android.permission.POST_NOTIFICATIONS", LocalNetwork.PERMISSION), LaunchPermissions.wanted(37, localNetwork = true))
        // answered after the networks started: eMule opens its ports too
        val granted = after(source("Engines"), "fun onLocalNetworkGranted()", "\n    }\n")
        assertTrue("torrent.reopenNetwork()" in granted && "ed2k.retryPortMapping()" in granted)
    }

    /** AL-3: refused twice, the button leads to Android's settings. */
    @Test fun al3RefusedPermissionsOpenTheSettings() {
        val f = after(source("ui/PermissionAsker"), "fun rememberAsker(", "\n}\n")
        // refused in the window: once (Android still asks), then for good
        assertFalse(LaunchPermissions.blocked(before = false, after = true, silentBefore = false))
        assertTrue(LaunchPermissions.blocked(before = true, after = false, silentBefore = false))
        // the window closed without an answer: asked again; refused for good in an earlier run: said the second time
        assertFalse(LaunchPermissions.blocked(before = false, after = false, silentBefore = false))
        assertTrue(LaunchPermissions.blocked(before = false, after = false, silentBefore = true))
        assertTrue("shouldShowRequestPermissionRationale" in f && "ACTION_APPLICATION_DETAILS_SETTINGS" in f)
    }

    /** AL-4: both real folders are shown. */
    @Test fun al4RealFoldersAreShown() {
        val f = after(source("ui/Onboarding"), "fun FolderStep(", "\n}\n")
        assertTrue("vm.defaultSavePath()" in f && "vm.emuleSavePath()" in f)
        for (d in listOf("values" to "dossier de l", "values-en" to "app\\'s folder")) {
            val line = File("src/main/res/${d.first}/strings_ecrans_divers.xml").readLines().single { "ui_onboarding_telechargements_arrivent_dossier" in it }
            assertFalse(line, d.second in line)
        }
    }

    /** AL-5: every switch, check box and radio button is either the whole row's, or has a name of its own. */
    @Test fun al5EveryControlHasAName() {
        // the preview of Apparence: a picture of a switch, behind one description
        val allowed = setOf("AppearanceScreen.kt")
        val missing = main.walkTopDown().filter { it.extension == "kt" && it.name !in allowed }.flatMap { f ->
            val s = f.readText()
            CONTROL.findAll(s).mapNotNull { m ->
                val args = arguments(s, m.range.last + 1)
                val callback = args.firstOrNull { CALLBACK.containsMatchIn(it) }?.substringAfter('=')?.trim() ?: args.getOrNull(1)
                if (callback == "null" || args.any { ".named(" in it || "contentDescription" in it }) null
                else "${f.name}:${s.take(m.range.first).count { it == '\n' } + 1}"
            }
        }.toList()
        assertEquals("controls TalkBack cannot name", emptyList<String>(), missing)
    }

    /** AL-7: 4.5 at least, on the light and dark backgrounds (Material's own, and pure black for AMOLED). */
    @Test fun al7HealthWordsAreReadable() {
        for ((dark, backgrounds) in listOf(false to listOf(0xFFFEF7FF, 0xFFFFFFFF), true to listOf(0xFF141218, 0xFF000000))) {
            for (l in listOf(Light.GREEN, Light.ORANGE)) {
                val worst = backgrounds.minOf { contrast(healthColor(l, dark)!!, Color(it)) }
                assertTrue("$l dark=$dark : $worst", worst >= 4.5f)
            }
        }
    }

    /** AL-8: titles, the step's place, and one name per button. */
    @Test fun al8AssistantIsReadable() {
        val s = source("ui/Onboarding")
        assertTrue("heading()" in s.lines().single { "fun StepTitle(" in it })
        assertTrue("paneTitle = position" in s && "R.string.al_etape" in s)
        assertTrue("contentDescription = spoken" in after(s, "private fun Permission(", "\n}\n"))
    }

    /** AL-10: each colour has its own name. */
    @Test fun al10ColoursHaveNames() {
        val s = source("ui/EmuleDownloads")
        val colours = Regex("0xFF[0-9A-F]{6}").findAll(s.lines().single { "val CATEGORY_COLORS" in it }).count()
        val names = Regex("""R\.string\.al_couleur_\w+""").findAll(after(s, "val CATEGORY_COLOR_NAMES", "\n)")).map { it.value }.toSet()
        assertEquals(colours, names.size)
    }

    /** AL-11: the four charts that said nothing. */
    @Test fun al11ChartsAreDescribed() {
        assertTrue("contentDescription = spoken" in after(source("ui/EmuleScreen"), "private fun LineChart(", "\n}\n"))
        assertTrue("contentDescription = spoken" in after(source("ui/EmuleDownloads"), "private fun SourceGraph(", "\n}\n"))
        val pieces = after(source("ui/TorrentDetailScreen"), "private fun PiecesTab(", "\n}\n")
        assertTrue("contentDescription = map" in pieces && "contentDescription = spread" in pieces)
    }

    private fun contrast(a: Color, b: Color): Float {
        val (x, y) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (x + 0.05f) / (y + 0.05f)
    }

    /** The arguments of a call, from just after its opening bracket. */
    private fun arguments(s: String, start: Int): List<String> {
        val out = mutableListOf(StringBuilder())
        var depth = 1
        var i = start
        while (depth > 0) {
            val c = s[i++]
            if (c in "([{") depth++
            if (c in ")]}") depth--
            if (c == ',' && depth == 1) out += StringBuilder() else if (depth > 0) out.last().append(c)
        }
        return out.map { it.toString().trim() }
    }

    private companion object {
        val CONTROL = Regex("""(?<![\w.])(?<!fun )(?<!class )(Switch|Checkbox|RadioButton|TriStateCheckbox)\(""")
        val CALLBACK = Regex("""^(onCheckedChange|onClick)\s*=""")
    }
}
