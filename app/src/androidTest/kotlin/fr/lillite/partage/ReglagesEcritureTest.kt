package fr.lillite.partage

import android.content.Context
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * PF-D6 : un réglage changé depuis l'écran (fil principal) est appliqué tout de suite, puis
 * encodé, scellé et écrit sur le fil des réglages, dans l'ordre des changements.
 */
@RunWith(AndroidJUnit4::class)
class ReglagesEcritureTest {
    @Test
    fun unReglageChangeDepuisLEcranSEcritHorsDuFilPrincipal() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val app = instr.targetContext.applicationContext as PartageApp
        val avant = app.prefs.settings.value
        try {
            fun surLeDisque() = app.getSharedPreferences("reglages", Context.MODE_PRIVATE).getString("v1", null).orEmpty()
            // Une valeur de départ connue, vérifiée sur le disque : le test ne peut pas réussir sur
            // une valeur laissée par un autre test.
            instr.runOnMainSync { app.prefs.update { it.copy(theme = "system") } }
            app.prefs.flush()
            assertTrue(surLeDisque(), Regex(""""theme"\s*:\s*"system"""").containsMatchIn(surLeDisque()))
            var surLeFilPrincipal = false
            instr.runOnMainSync {
                surLeFilPrincipal = Looper.myLooper() == Looper.getMainLooper()
                app.prefs.update { it.copy(theme = "light") }
                app.prefs.update { it.copy(theme = "dark") }
                // Appliqué tout de suite, sans attendre l'écriture.
                assertEquals("dark", app.prefs.settings.value.theme)
            }
            assertTrue(surLeFilPrincipal)
            app.prefs.flush()
            // Écrit (le fil n'est noté qu'après une écriture réussie), sur le fil des réglages.
            assertEquals("reglages-ecriture", app.prefs.lastWriteThread)
            // Le dernier changement est celui qui est sur le disque.
            assertTrue(surLeDisque(), Regex(""""theme"\s*:\s*"dark"""").containsMatchIn(surLeDisque()))
        } finally {
            app.prefs.update { avant }
            app.prefs.flush()
        }
    }

    /** Avant une restauration (CF-63/65) : chaque changement est sur le disque avant le retour de update. */
    @Test
    fun avantUneRestaurationLEcritureEstImmediate() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val app = instr.targetContext.applicationContext as PartageApp
        val avant = app.prefs.settings.value
        try {
            app.prefs.update { it.copy(theme = "light") }
            app.prefs.commitWrites = true
            app.prefs.update { it.copy(theme = "dark") }
            // Sans flush : déjà écrit, sur le fil de l'appelant, après l'écriture en attente.
            val brut = app.getSharedPreferences("reglages", Context.MODE_PRIVATE).getString("v1", null).orEmpty()
            assertTrue(brut, Regex(""""theme"\s*:\s*"dark"""").containsMatchIn(brut))
            assertEquals(Thread.currentThread().name, app.prefs.lastWriteThread)
        } finally {
            app.prefs.commitWrites = false
            app.prefs.update { avant }
            app.prefs.flush()
        }
    }
}
