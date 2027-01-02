package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.ui.SelectionBar
import fr.lillite.partage.ui.TextAndButtons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * RS-210 (cahier RS lot 20) on a real Android: in the lines that put a text and its buttons
 * side by side, the text keeps the whole width and the buttons go below, with the text at 200 % on
 * a screen 320 dp wide. Captures light and dark go with the CI reports.
 */
@RunWith(AndroidJUnit4::class)
class LignesBoutonsTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun montrer(theme: String, content: @Composable () -> Unit) {
        val look = vm.settings.value.display
        compose.runOnUiThread {
            compose.activity.setContent {
                Theme(theme, false, look) {
                    val d = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale = 2f)) {
                        Column(Modifier.width(320.dp).testTag("cadre")) { content() }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun bords(tag: String): List<Rect> =
        compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInWindow }

    // the four lines the most crowded before: an hour with four buttons, a long name with two, a
    // rule with its switch and a button, the bar of a selection
    private val lignes: @Composable () -> Unit = {
        TextAndButtons(buttons = {
            TextButton({}) { Text("−1 h") }
            TextButton({}) { Text("−15") }
            TextButton({}) { Text("+15") }
            TextButton({}) { Text("+1 h") }
        }) { Text("Début  08:30", Modifier.weight(1f).testTag("texte"), style = androidx.compose.material3.MaterialTheme.typography.titleLarge) }
        TextAndButtons(buttons = {
            TextButton({}) { Text("Restaurer") }
            TextButton({}) { Text("Effacer") }
        }) { Text("Un.tres.long.nom.de.fichier.sans.espaces.2027.mkv", Modifier.weight(1f).testTag("texte")) }
        TextAndButtons(beside = { Switch(true, {}, Modifier.testTag("interrupteur")) }, buttons = { TextButton({}) { Text("Modifier") } }) {
            Text("Règle 1 : la nuit, débit illimité", Modifier.weight(1f).testTag("texte"))
        }
        SelectionBar(12, onDownload = {}, onAll = {}, onClear = {})
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun rs210LeTexteNEstJamaisEcraseParSesBoutons() {
        montrer("light", lignes)
        val cadre = bords("cadre").first()
        val textes = bords("ligne-texte")
        val boutons = bords("ligne-boutons")
        assertEquals("une ligne de texte et une ligne de boutons par ligne", textes.size, boutons.size)
        textes.zip(boutons).forEach { (t, b) ->
            assertTrue("les boutons montent sur le texte ($t / $b)", b.top >= t.bottom - 0.5f)
            // the line of text has the width of its buttons' line: nothing beside it squeezes it
            assertTrue("ligne de texte plus étroite que ses boutons ($t / $b)", t.width >= b.width - 1f && t.width >= cadre.width * 0.9f)
        }
        val interrupteur = bords("interrupteur").first()
        bords("texte").forEach { t ->
            // the text has the whole line, or the whole line but the switch beside it
            val place = if (t.top < interrupteur.bottom && t.bottom > interrupteur.top) interrupteur.left - cadre.left else cadre.width
            assertTrue("texte écrasé ($t / $cadre)", t.width >= place * 0.8f)
        }
        capturer("lignes-boutons-police-200-clair")
        montrer("dark", lignes)
        capturer("lignes-boutons-police-200-sombre")
    }
}
