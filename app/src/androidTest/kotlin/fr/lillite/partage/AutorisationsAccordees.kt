package fr.lillite.partage

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Accorde d'avance les autorisations que l'appli demande au lancement (notifications,
 * réseau local sur Android 17, écriture dans Téléchargements sur Android 9 et 10), pour que la fenêtre système ne cache pas l'écran testé.
 * Une autorisation inconnue de la version d'Android de l'émulateur est simplement ignorée.
 */
class AutorisationsAccordees : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val pkg = instrumentation.targetContext.packageName
            listOf(
                "android.permission.POST_NOTIFICATIONS",
                LocalNetwork.PERMISSION,
                "android.permission.WRITE_EXTERNAL_STORAGE",
            ).forEach {
                runCatching { instrumentation.uiAutomation.grantRuntimePermission(pkg, it) }
            }
            base.evaluate()
        }
    }
}
