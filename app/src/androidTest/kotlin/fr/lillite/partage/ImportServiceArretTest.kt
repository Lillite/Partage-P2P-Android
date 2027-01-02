package fr.lillite.partage

import android.app.ActivityManager
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * RS-99 (service de premier plan de l'import) : un import si court qu'il finit avant qu'Android
 * ait lancé le service ne fait plus planter l'appli. Avant, l'arrêt détruisait le service avant son
 * passage au premier plan et Android fermait l'appli (ForegroundServiceDidNotStartInTimeException,
 * trouvé par le singe le 2 janv. 2027). Sans le correctif, la série s'arrête sur « Process crashed »,
 * puisque l'appli et le test partagent le même processus.
 */
@RunWith(AndroidJUnit4::class)
class ImportServiceArretTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    @Suppress("DEPRECATION") // getRunningServices still lists the app's own services
    private fun enMarche(): Boolean = compose.activity.getSystemService(ActivityManager::class.java)
        .getRunningServices(Int.MAX_VALUE).any { it.service.className == ImportService::class.java.name }

    @Test
    fun unImportArreteAussitotNeFaitPasPlanterLAppli() {
        val app = compose.activity.applicationContext
        // témoin : un démarrage seul met bien le service en marche, sinon le test ne prouverait rien
        ImportService.start(app, "import")
        val debut = System.currentTimeMillis()
        while (!enMarche() && System.currentTimeMillis() - debut < 5_000) Thread.sleep(100)
        assertTrue("le service d'import n'a pas démarré", enMarche())
        ImportService.stop(app)
        repeat(5) {
            ImportService.start(app, "import")
            ImportService.stop(app)
        }
        // Android ends an app whose service does not go to the foreground within 10 s
        Thread.sleep(12_000)
        compose.waitForIdle()
        assertFalse("le service d'import tourne encore", enMarche())
    }
}
