package fr.lillite.partage

import android.view.KeyEvent
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry

/** Gestes au clavier (ou manette, télécommande, boule de commande) pour les tests sur émulateur. */
object Clavier {
    /**
     * Comme un vrai utilisateur : l'écran est d'abord touché du doigt (mode tactile), puis une touche
     * est pressée, ce qui fait quitter le mode tactile et donner le focus à un élément de l'écran.
     * C'est ce passage qu'a fait planter le singe sur Android 9. Sans le mode tactile d'abord, une
     * touche envoyée par un test ne rejoue pas ce chemin.
     */
    fun quitterLeModeTactile(compose: ComposeTestRule) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DPAD_UP).forEach {
            instrumentation.setInTouchMode(true)
            compose.waitForIdle()
            instrumentation.sendKeyDownUpSync(it)
            compose.waitForIdle()
        }
    }
}
