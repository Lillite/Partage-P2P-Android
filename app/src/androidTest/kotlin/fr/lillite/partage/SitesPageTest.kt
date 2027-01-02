package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.search.cardigann.CardigannCatalog
import fr.lillite.partage.ui.SiteRow
import fr.lillite.partage.ui.SitesPage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * RS-200 to RS-202 (cahier RS lot 20f) on a real Android: a site's name is never squeezed by its
 * buttons, with the text at 200 % on a screen 320 dp wide, and the page of the sites fills the
 * screen. Captures light and dark go with the CI reports (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class SitesPageTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    // the kind of names of the capture that showed the fault: long, without spaces, with an account
    private val sites = listOf(
        CardigannCatalog.Site("exemple-compte", "0day.exemple.example", "Exemple is a CHINESE Private Torrent Tracker for MOVIES / TV / GENERAL", "private", "zh-CN", listOf("https://exemple.example/")),
        CardigannCatalog.Site("exemple-public", "1337x", "1337x is a Public torrent site that offers verified torrent downloads", "public", "en-US", listOf("https://exemple.example/")),
    )

    private fun montrer(theme: String, page: @Composable () -> Unit) {
        val look = vm.settings.value.display
        compose.runOnUiThread { compose.activity.setContent { Theme(theme, false, look) { page() } } }
        compose.waitForIdle()
    }

    private fun lignes(theme: String) = montrer(theme) {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale = 2f)) {
            Column(Modifier.width(320.dp)) {
                sites.forEach { s -> SiteRow(s, null, on = true, connected = false, copy = false, settings = {}, open = {}, turn = {}) }
            }
        }
    }

    private fun bords(site: String, tag: String): Rect =
        compose.onAllNodes(hasTestTag(tag) and hasAnyAncestor(hasTestTag("site-$site")), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInWindow

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun rs201LeNomNEstJamaisEcraseParLesBoutons() {
        lignes("light")
        for (s in sites) {
            val nom = bords(s.id, "site-nom")
            val interrupteur = bords(s.id, "site-interrupteur")
            val boutons = bords(s.id, "site-boutons")
            assertTrue("${s.id} : le nom déborde sur l'interrupteur ($nom / $interrupteur)", nom.right <= interrupteur.left + 0.5f)
            assertTrue("${s.id} : les boutons montent sur le nom ($nom / $boutons)", boutons.top >= nom.bottom - 0.5f && boutons.top >= interrupteur.bottom - 0.5f)
            // the name has the whole line but the switch: at 320 dp and 200 %, more than half of it
            assertTrue("${s.id} : nom trop étroit ($nom / $interrupteur)", nom.width > interrupteur.left / 2)
        }
        capturer("sites-lignes-police-200-clair")
        lignes("dark")
        capturer("sites-lignes-police-200-sombre")
    }

    @Test
    fun rs200LeTitreNEstJamaisEcraseParLesActions() {
        montrer("light") {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale = 2f)) {
                Column(Modifier.width(320.dp)) {
                    SitesPage("Sites de recherche", close = {}, action = {
                        androidx.compose.material3.TextButton({}) { Text("Mettre à jour") }
                        androidx.compose.material3.TextButton({}) { Text("Fermer") }
                    }) { Text("contenu") }
                }
            }
        }
        val titre = compose.onAllNodes(hasTestTag("page-sites-titre"), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInWindow
        val page = compose.onAllNodes(hasTestTag("page-sites"), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInWindow
        // the title has a line of its own, nearly the page's whole width
        assertTrue("titre écrasé ($titre / $page)", titre.width >= page.width * 0.8f)
        capturer("sites-barre-police-200-clair")
    }

    @Test
    fun rs200LaPageOccupeToutLEcran() {
        montrer("light") { SitesPage("Sites de recherche", close = {}) { Text("contenu") } }
        val ecran = compose.onAllNodes(isRoot()).fetchSemanticsNodes().maxOf { it.boundsInWindow.width }
        val page = compose.onAllNodes(hasTestTag("page-sites"), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInWindow
        assertTrue("page plus étroite que l'écran ($page / $ecran)", page.width >= ecran - 1f)
        capturer("sites-page-clair")
        montrer("dark") { SitesPage("Sites de recherche", close = {}) { Text("contenu") } }
        capturer("sites-page-sombre")
    }
}
