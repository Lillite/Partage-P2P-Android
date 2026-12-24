package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.media.DefaultPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** LG-10: Réglages › Lecteur opens from the register, writes its settings; captures light and dark. */
@RunWith(AndroidJUnit4::class)
class LecteurReglagesTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AutorisationsAccordees()).around(AssistantDejaVu()).around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun pageLecteur() {
        val avant = app.prefs.settings.value
        try {
            compose.runOnUiThread { vm.openSettings("player-settings") }
            compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("reglages-lecteur")).fetchSemanticsNodes().isNotEmpty() }
            app.prefs.update { it.copy(theme = "light") }
            capturer("reglages-lecteur-clair")
            app.prefs.update { it.copy(theme = "dark") }
            capturer("reglages-lecteur-sombre")
            // « Lecteur par défaut » → « Demander à chaque fois »
            compose.onNode(hasText(app.getString(R.string.lecteur_r_defaut))).performClick()
            compose.onNode(hasText(app.getString(R.string.lecteur_demander))).performClick()
            compose.waitUntil(5_000) { app.prefs.settings.value.player.defaultPlayer == DefaultPlayer.ASK }
            assertEquals(DefaultPlayer.ASK, app.prefs.settings.value.player.defaultPlayer)
        } finally {
            app.prefs.update { avant }
        }
    }
}
