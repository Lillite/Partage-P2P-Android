package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.ui.InstallReady
import fr.lillite.partage.ui.ReadyTitle
import fr.lillite.partage.update.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/** PR-27 : une mise à jour sans empreinte publiée le dit, et ne s'installe que sur demande. Captures en clair et en sombre. */
@RunWith(AndroidJUnit4::class)
class MiseAJourEcranTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun montrer(sombre: Boolean, verifiee: Boolean, installer: () -> Unit) {
        val prete = Updater.State.Ready(Updater.Release("v1.0.0", name = "Partage P2P 1.0.0"), File("x"), checked = verifiee)
        compose.runOnUiThread {
            compose.activity.setContent {
                key(sombre, verifiee) {
                    MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) {
                        Surface {
                            Column(Modifier.padding(16.dp)) {
                                ReadyTitle(prete)
                                InstallReady(prete, enabled = true, install = installer)
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun capturer(nom: String) {
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun sansEmpreintePublieeLAppliPrevient() {
        var demandes = 0
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            montrer(sombre, verifiee = false) { demandes++ }
            compose.onNodeWithTag("maj-non-verifiee").assertExists()
            capturer("mise-a-jour-sans-empreinte-$nom")
        }
        assertEquals(0, demandes)
        compose.onNode(hasText(app.getString(R.string.maj_installer_quand_meme))).performClick()
        assertEquals(1, demandes)
    }

    @Test fun avecEmpreinteRienNeChange() {
        montrer(sombre = false, verifiee = true) { }
        compose.onNodeWithTag("maj-non-verifiee").assertDoesNotExist()
        compose.onNode(hasText(app.getString(R.string.ui_updatescreen_installer))).assertExists()
    }
}
