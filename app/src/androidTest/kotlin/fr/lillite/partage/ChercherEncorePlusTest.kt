package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.FurtherState
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSnapshot
import fr.lillite.partage.core.SourceState
import fr.lillite.partage.ui.SearchFurtherBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** RS-183, RS-192, RS-194 : « Chercher encore plus », « Arrêter » et le bilan, sur l'appareil ; captures claires et sombres. */
@RunWith(AndroidJUnit4::class)
class ChercherEncorePlusTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AutorisationsAccordees()).around(AssistantDejaVu()).around(compose)

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun relancerArreterEtLireLeBilan() {
        for (sombre in listOf(false, true)) {
            var tour by mutableStateOf<FurtherState?>(null)
            var relances = 0
            var arrets = 0
            compose.runOnUiThread {
                compose.activity.setContent {
                    key(sombre) {
                        MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) {
                            Surface {
                                val s = SearchSnapshot(SearchQuery("dvd"), emptyList(), mapOf("Site" to SourceState.Done(9642, more = true)), further = tour)
                                SearchFurtherBar(s, "haut", {
                                    relances++
                                    tour = FurtherState(1, running = true, found = 128)
                                }, {
                                    arrets++
                                    tour = FurtherState(1, running = false, found = 340, failed = 2, stopped = true)
                                })
                            }
                        }
                    }
                }
            }
            val suffixe = if (sombre) "sombre" else "clair"
            capturer("recherche-encore-plus-$suffixe")
            compose.onNodeWithTag("chercher-plus-haut").assertIsDisplayed().performClick()
            compose.onNodeWithTag("chercher-plus-arreter-haut").assertIsDisplayed()
            capturer("recherche-encore-plus-en-cours-$suffixe")
            compose.onNodeWithTag("chercher-plus-arreter-haut").performClick()
            compose.onNodeWithTag("chercher-plus-bilan-haut").assertIsDisplayed()
            compose.onNodeWithTag("chercher-plus-haut").assertIsDisplayed()
            capturer("recherche-encore-plus-bilan-$suffixe")
            assertEquals(1, relances)
            assertEquals(1, arrets)
        }
    }
}
