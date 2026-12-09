package fr.lillite.partage

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import leakcanary.DetectLeaksAfterTestSuccess
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** L'appli démarre sur un vrai Android et chaque onglet s'ouvre sans planter ni fuir. */
@RunWith(AndroidJUnit4::class)
class NavigationTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(DetectLeaksAfterTestSuccess())
        .around(compose)

    private fun onglet(nom: String): SemanticsNodeInteraction =
        compose.onNode(hasText(nom) and isSelectable() and hasAnyAncestor(hasTestTag("navigation")))

    @Test
    fun lesQuatreOngletsSontVisibles() {
        ONGLETS.forEach { onglet(it).assertIsDisplayed() }
        onglet("Recherche").assertIsSelected()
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
    fun lOngletResteChoisiApresUneRotation() {
        onglet("Réglages").performClick()
        compose.waitForIdle()
        // Recrée l'écran comme le fait Android lors d'une rotation ou d'un changement de thème.
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        onglet("Réglages").assertIsSelected()
    }

    private companion object {
        val ONGLETS = listOf("Recherche", "Torrents", "eMule", "Réglages")
    }
}
