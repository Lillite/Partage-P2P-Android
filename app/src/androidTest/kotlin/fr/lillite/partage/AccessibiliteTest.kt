package fr.lillite.partage

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * AC-5 (lot L4): the Accessibility Test Framework checks the main screens (touch targets of 48 dp,
 * contrast, a name on every control). Any error fails the test, with the node and the rule it breaks.
 */
@RunWith(AndroidJUnit4::class)
class AccessibiliteTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(FilsAuEchec())
        .around(compose)

    private fun onglet(nom: String) = compose.onNode(hasText(nom) and isSelectable() and hasAnyAncestor(hasTestTag("navigation")))

    @Test
    fun ecransPrincipauxSansErreurDAccessibilite() {
        compose.enableAccessibilityChecks()
        for (nom in listOf("Accueil", "Recherche", "Flux", "Torrents")) {
            onglet(nom).performClick()
            compose.waitForIdle()
            compose.onRoot().tryPerformAccessibilityChecks()
        }
    }
}
