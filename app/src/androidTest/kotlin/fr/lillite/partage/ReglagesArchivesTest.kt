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
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** CF-91 : Réglages › Fichiers, un choix pour les archives des torrents publics, un autre pour les privés ; captures claire et sombre. */
@RunWith(AndroidJUnit4::class)
class ReglagesArchivesTest {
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
    fun chaqueSorteDeTorrentASonChoix() {
        val avant = app.prefs.settings.value
        try {
            app.prefs.update { it.copy(files = FilesSettings()) }
            compose.runOnUiThread { vm.openSettings("files") }
            compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("archive-prives")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasTestTag("archive-prives")).performScrollTo()
            app.prefs.update { it.copy(theme = "light") }
            capturer("reglages-archives-clair")
            app.prefs.update { it.copy(theme = "dark") }
            capturer("reglages-archives-sombre")
            // les torrents publics : supprimer aussitôt ; les privés ne bougent pas
            compose.onNode(hasTestTag("archive-publics")).performScrollTo().performClick()
            compose.onNode(hasText(app.getString(R.string.fichiers_archive_supprimer))).performClick()
            compose.waitUntil(5_000) { app.prefs.settings.value.files.archivePublic == ArchiveAfter.DELETE }
            assertEquals(ArchiveAfter.WITH_TORRENT, app.prefs.settings.value.files.archivePrivate)
            // l'interrupteur d'eMule ne change pas le choix affiché pour les torrents
            compose.onNode(hasText(app.getString(R.string.fichiers_ecran_supprimer_archive_apres))).performScrollTo().performClick()
            compose.waitUntil(5_000) { app.prefs.settings.value.files.deleteArchive }
            assertEquals(ArchiveAfter.DELETE, app.prefs.settings.value.files.archivePublic)
        } finally {
            app.prefs.update { avant }
        }
    }
}
