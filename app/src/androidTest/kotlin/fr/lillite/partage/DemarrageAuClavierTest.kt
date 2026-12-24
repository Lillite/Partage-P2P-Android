package fr.lillite.partage

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Touches pressées PENDANT le démarrage (clavier, manette, boule de commande), comme le singe :
 * sur Android 9, l'appli plantait dans Compose (« Cannot obtain node coordinator ») quand une
 * touche arrivait pendant que la première fenêtre (assistant, Nouveautés) se mettait en place.
 * Les tests habituels attendent que l'écran soit prêt et ne voient pas ce moment.
 */
@RunWith(AndroidJUnit4::class)
class DemarrageAuClavierTest {
    @get:Rule
    val autorisations = AutorisationsAccordees()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as PartageApp

    @Test
    fun premierLancement() = demarrerEnTapant { it.copy(onboardingDone = false, newsSeen = emptyList()) }

    @Test
    fun apresUneMiseAJour() = demarrerEnTapant { it.copy(onboardingDone = true, newsSeen = emptyList()) }

    @Test
    fun lancementOrdinaire() = demarrerEnTapant { it.copy(onboardingDone = true, newsSeen = WhatsNew.titles(app), tourSeen = setOf(fr.lillite.partage.nav.AppTour.ID)) }

    private fun demarrerEnTapant(etat: (UserSettings) -> UserSettings) {
        app.prefs.update(etat)
        instrumentation.setInTouchMode(true)
        val arret = AtomicBoolean(false)
        val ui = instrumentation.uiAutomation
        val tapeur = thread(name = "tapeur") {
            var n = 0
            while (!arret.get()) {
                val t = SystemClock.uptimeMillis()
                if (n % 2 == 0) {
                    val boule = MotionEvent.obtain(t, t, MotionEvent.ACTION_MOVE, -2f, 2f, 0).apply { source = InputDevice.SOURCE_TRACKBALL }
                    ui.injectInputEvent(boule, false)
                    boule.recycle()
                } else {
                    listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach { a ->
                        ui.injectInputEvent(KeyEvent(t, t, a, KeyEvent.KEYCODE_DPAD_DOWN, 0).apply { source = InputDevice.SOURCE_KEYBOARD }, false)
                    }
                }
                n++
                Thread.sleep(PAUSE_MS)
            }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { ecran ->
                Thread.sleep(DUREE_MS)
                arret.set(true)
                tapeur.join()
                instrumentation.waitForIdleSync()
                assertTrue("L'appli doit encore être ouverte", ecran.state.isAtLeast(Lifecycle.State.STARTED))
            }
        } finally {
            arret.set(true)
            tapeur.join()
        }
    }

    private companion object {
        const val PAUSE_MS = 15L
        const val DUREE_MS = 4_000L
    }
}
