package fr.lillite.partage

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Marque l'assistant de premier lancement et les « Nouveautés » comme déjà vus, comme le ferait
 * le bouton « Passer » : l'écran testé n'est pas caché par eux. L'assistant lui-même est testé
 * à part (PremierLancementTest).
 */
class AssistantDejaVu : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
            app.prefs.update { it.copy(onboardingDone = true, newsSeen = WhatsNew.titles(app), tourSeen = it.tourSeen + fr.lillite.partage.nav.AppTour.ID) }
            base.evaluate()
        }
    }
}
