package fr.lillite.partage

import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.DiagnosticFile
import fr.lillite.partage.core.Journal
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * JD-4, JD-15, JD-29 : la page unique « Journal, plantages et rapports » s'ouvre sur un vrai
 * Android depuis la recherche des réglages, ses quatre parties sont là, le fichier se prépare et
 * s'enregistre en un appui dans Téléchargements ; captures en clair et en sombre jointes aux
 * rapports de la CI (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class DiagnosticCapturesTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp

    private fun ouvrirPage() {
        compose.onNode(hasText("Plus") and isSelectable() and hasAnyAncestor(hasTestTag("navigation"))).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Réglages").onLast().performClick()
        compose.waitForIdle()
        // JD-3 : « plantage » dans la recherche des réglages mène à la page unique.
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction())).performTextInput("plantage")
        compose.waitForIdle()
        compose.onAllNodesWithText("Journal, plantages et rapports").onLast().performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("diagnostic")).assertExists()
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun pageUniqueClairSombreEtEnregistrement() {
        app.prefs.update { it.copy(theme = "light", diagnosticParts = DiagnosticFile.Preset.CRASHES.parts.mapTo(LinkedHashSet()) { p -> p.id }) }
        ouvrirPage()
        // JD-4 : les quatre parties sont dans la même page (raccourcis en haut).
        listOf("Créer le fichier", "Plantages", "Santé de l'appli", "Journal en direct").forEach {
            compose.onAllNodesWithText(it, substring = true).onFirst().assertExists()
        }
        capturer("diagnostic-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("diagnostic-sombre")

        // JD-13 à JD-15 : préparer puis enregistrer dans Téléchargements, sans autorisation.
        val liste = hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("diagnostic"))
        compose.onNode(liste).performScrollToNode(hasText("Préparer le fichier"))
        compose.onAllNodesWithText("Préparer le fichier").onFirst().performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Fichier prêt", substring = true).fetchSemanticsNodes().isNotEmpty() }
        capturer("diagnostic-sombre-fichier-pret")
        app.prefs.update { it.copy(theme = "light") }
        capturer("diagnostic-clair-fichier-pret")
        compose.onNode(liste).performScrollToNode(hasText("Enregistrer dans Téléchargements"))
        if (Build.VERSION.SDK_INT >= 29) {
            // seulement un fichier de ce lancement : un ancien ne compte pas
            val avant = System.currentTimeMillis() / 1000 - 5
            compose.onAllNodesWithText("Enregistrer dans Téléchargements").onFirst().performClick()
            compose.waitUntil(30_000) { compose.onAllNodesWithText("Enregistré : Téléchargements", substring = true).fetchSemanticsNodes().isNotEmpty() }
            val trouve = app.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.DATE_ADDED} >= ?", arrayOf("diagnostic-partage-%", avant.toString()), null,
            )?.use { it.count } ?: 0
            assertTrue("fichier absent de Téléchargements", trouve > 0)
        }
    }

    /** JD-34, JD-35, JD-42, JD-46 : la période, ses sélecteurs et la liste des morceaux, sur un vrai Android. */
    @Test
    fun periodeEtMorceaux() {
        repeat(4_000) { Journal.i("Essai", "ligne $it ${java.util.UUID.randomUUID()}") }
        app.prefs.update { it.copy(theme = "light", diagnosticParts = setOf(DiagnosticFile.Part.JOURNAL.id), diagnosticSplit = 100_000, diagnosticPeriod = "tout", diagnosticGzip = false) }
        ouvrirPage()
        val liste = compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("diagnostic")))
        liste.performScrollToNode(hasText("Période précise…"))
        compose.onNodeWithText("Période précise…").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Début :").performScrollTo()
        capturer("diagnostic-periode-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("diagnostic-periode-sombre")
        // les sélecteurs : une fenêtre à part, capturée seule
        for ((bouton, nom) in listOf("jour-debut" to "date", "heure-debut" to "heure")) {
            compose.onNodeWithTag(bouton).performScrollTo().performClick()
            compose.onNodeWithText("Choisir").assertExists()
            val fenetre = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
            TestStorage().openOutputFile("captures/diagnostic-periode-$nom.png").use { fenetre.compress(Bitmap.CompressFormat.PNG, 100, it) }
            compose.onNodeWithText("Choisir").performClick()
            compose.waitForIdle()
        }

        // un fichier de plusieurs morceaux, enregistrés tous à la fois
        compose.onNodeWithText("Préparer le fichier").performScrollTo().performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Découpé en", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Découpé en", substring = true).performScrollTo()
        capturer("diagnostic-morceaux-sombre")
        app.prefs.update { it.copy(theme = "light") }
        capturer("diagnostic-morceaux-clair")
        if (Build.VERSION.SDK_INT >= 29) {
            compose.onNodeWithText("Enregistrer dans Téléchargements").performScrollTo().performClick()
            compose.waitUntil(30_000) { compose.onAllNodesWithText("fichiers enregistrés : Téléchargements", substring = true).fetchSemanticsNodes().isNotEmpty() }
        }
    }
}
