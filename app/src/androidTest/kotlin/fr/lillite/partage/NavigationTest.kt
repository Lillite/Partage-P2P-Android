package fr.lillite.partage

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** L'appli démarre sur un vrai Android, chaque onglet s'ouvre sans planter, et l'écran ne reste pas en mémoire. */
@RunWith(AndroidJUnit4::class)
class NavigationTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private fun onglet(nom: String): SemanticsNodeInteraction =
        compose.onNode(hasText(nom) and isSelectable() and hasAnyAncestor(hasTestTag("navigation")))

    @Test
    fun lesOngletsParDefautSontVisibles() {
        ONGLETS.forEach { onglet(it).assertIsDisplayed() }
        onglet("Plus").assertIsDisplayed()
        onglet("Accueil").assertIsSelected()
    }

    @Test
    fun laRechercheSOuvreDepuisLAccueilEtLeRetourYRamene() {
        // OA-13, OA-16 : Recherche n'est plus dans la barre par défaut ; l'Accueil l'ouvre.
        compose.onNode(hasTestTag("accueil-fichiers")).performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("page-a-part")).assertIsDisplayed()
        compose.onNode(hasTestTag("retour-a-part")).performClick()
        compose.waitForIdle()
        onglet("Accueil").assertIsSelected()
    }

    @Test
    fun uneAncienneRouteOuvreLaPageASaPlaceEtLeRetourRamene() {
        // OA-23, OA-90 : « wishes » (ancienne page de Réglages) ouvre la liste de souhaits dans la Recherche
        compose.activityRule.scenario.onActivity { ViewModelProvider(it)[MainViewModel::class.java].openSettings("wishes") }
        compose.waitForIdle()
        compose.onNode(hasText("Liste de souhaits et séries")).assertIsDisplayed()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        onglet("Accueil").assertIsSelected()
    }

    @Test
    fun lesAutresPagesSOuvrentParPlus() {
        // Pages hors de la barre (ordre par défaut) et hors de l'Accueil : ouvertes depuis « Plus ».
        AUTRES_PAGES.forEach { nom ->
            onglet("Plus").performClick()
            compose.waitForIdle()
            // Le panneau est la dernière fenêtre ouverte : sa tuile est le dernier nœud portant ce nom.
            compose.onAllNodesWithText(nom).onLast().performClick()
            compose.waitForIdle()
            onglet("Plus").assertIsSelected()
            compose.onRoot().assertIsDisplayed()
        }
    }

    @Test
    fun chaqueOngletSOuvre() {
        // Deux tours : on revient aussi sur un écran déjà ouvert.
        repeat(2) {
            ONGLETS.forEach { nom ->
                onglet(nom).performClick()
                compose.waitForIdle()
                onglet(nom).assertIsSelected()
                compose.onRoot().assertIsDisplayed()
            }
        }
    }

    @Test
    fun lOngletToucheEstChoisiDesLImageSuivante() {
        // PF-C11 : la barre change d'abord, seule ; la page est construite à l'image d'après. Une page
        // lourde ne retient donc plus l'onglet choisi (retour du mainteneur : 1 à 2 s sur Accueil).
        // L'appli s'ouvre sur l'Accueil (lot 2 OA) : on part du Flux pour vraiment changer d'onglet.
        // « Recherche de fichiers » n'est affiché que par la page d'Accueil (OA-16).
        val accueil = hasText("Recherche de fichiers")
        onglet("Flux").performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(accueil).fetchSemanticsNodes().isEmpty())
        compose.mainClock.autoAdvance = false
        onglet("Accueil").performClick()
        compose.mainClock.advanceTimeByFrame()
        onglet("Accueil").assertIsSelected()
        assertTrue(compose.onAllNodes(accueil).fetchSemanticsNodes().isEmpty())
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNode(accueil).assertIsDisplayed()
    }

    @Test
    fun leClavierNeFaitPasPlanterLaBarreDOnglets() {
        // Clavier, manette ou télécommande : quitter le mode tactile ne doit rien faire planter.
        Clavier.quitterLeModeTactile(compose)
        onglet("Accueil").assertIsDisplayed()
    }

    @Test
    fun lOngletResteChoisiApresUneRotation() {
        onglet("eMule").performClick()
        compose.waitForIdle()
        // Recrée l'écran comme le fait Android lors d'une rotation ou d'un changement de thème.
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        onglet("eMule").assertIsSelected()
    }

    @Test
    fun lAncienEcranEstLibereApresUneRotation() {
        // Fuite de mémoire classique : un objet de longue durée (moteur, service…) garde une
        // référence à l'écran. Après une rotation, l'ancien écran doit pouvoir être libéré.
        assertLibereApresRotation("l'ouverture")
    }

    /** PF-E4 : même contrôle de fuite, page par page : chaque onglet, Réglages (par « Plus ») et la recherche de fichiers. */
    @Test
    fun chaquePageEstLibereeApresUneRotation() {
        ONGLETS.forEach { nom ->
            onglet(nom).performClick()
            compose.waitForIdle()
            assertLibereApresRotation("l'onglet $nom")
        }
        AUTRES_PAGES.forEach { nom ->
            onglet("Plus").performClick()
            compose.waitForIdle()
            compose.onAllNodesWithText(nom).onLast().performClick()
            compose.waitForIdle()
            assertLibereApresRotation("la page $nom")
        }
        // la recherche de fichiers, ouverte depuis l'Accueil (page à part)
        onglet("Accueil").performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("accueil-fichiers")).performClick()
        compose.waitForIdle()
        assertLibereApresRotation("la recherche de fichiers")
    }

    @Suppress("ExplicitGarbageCollectionCall") // voulu : on force le ramasse-miettes pour voir si l'écran est libéré
    private fun assertLibereApresRotation(ou: String) {
        var ancien: java.lang.ref.WeakReference<MainActivity>? = null
        compose.activityRule.scenario.onActivity { ancien = java.lang.ref.WeakReference(it) }
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        val limite = System.currentTimeMillis() + 10_000
        while (ancien?.get() != null && System.currentTimeMillis() < limite) {
            Runtime.getRuntime().gc()
            Runtime.getRuntime().runFinalization()
            Thread.sleep(200)
        }
        if (ancien?.get() != null) {
            // Ce qui garde l'ancien écran : le tas va à la CI, qui écrit le chemin dans le journal
            // (tests-emulateur.sh, resume-tas-gardiens.py --chemins).
            runCatching {
                val f = java.io.File(compose.activity.cacheDir, "fuite.hprof")
                android.os.Debug.dumpHprofData(f.path)
                androidx.test.services.storage.TestStorage().openOutputFile("fuites/fuite-${ou.replace(Regex("[^A-Za-z0-9]+"), "-")}.hprof")
                    .use { out -> f.inputStream().use { it.copyTo(out) } }
                f.delete()
            }
        }
        org.junit.Assert.assertNull("L'ancien écran est resté en mémoire après une rotation sur $ou (fuite)", ancien?.get())
    }

    private companion object {
        // Barre par défaut (cahier OA : quatre pages, puis « Plus ») ; l'Accueil est l'onglet
        // d'ouverture par défaut et ouvre la Recherche, Mes fichiers et Transferts.
        val ONGLETS = listOf("Accueil", "Flux", "Torrents", "eMule")
        val AUTRES_PAGES = listOf("Réglages")
    }
}
