package fr.lillite.partage

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Une erreur de tâche de fond a son rapport, sans passer pour un plantage ni en chasser un. */
@RunWith(AndroidJUnit4::class)
class RapportsTachesDeFondTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(app.cacheDir, "essai-rapports").apply {
        deleteTree()
        mkdirs()
    }
    private val reports = CrashReports(object : ContextWrapper(app) {
        override fun getFilesDir(): File = dir
        override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences("essai-$name", Context.MODE_PRIVATE)
    })

    @After fun clean() {
        dir.deleteTree()
        app.deleteSharedPreferences("essai-plantages")
    }

    @Test fun uneErreurDeFondNePasseJamaisPourUnPlantage() {
        reports.record("java", IllegalStateException("plantage"))
        val crash = reports.list().single()
        // des erreurs toutes différentes : au plus dix gardées, et le plantage reste
        repeat(15) { i -> reports.background("Essai : relevé", erreur("fr.lillite.partage.Essai$i")) }
        assertEquals(11, reports.list().size)
        assertEquals(crash, reports.lastStop())
        assertEquals(1, reports.unseenStops())
        assertEquals(11, reports.unseen())
        // la même erreur remplace son rapport
        val again = erreur("fr.lillite.partage.Essai14")
        reports.background("Essai : relevé", again)
        assertEquals(11, reports.list().size)
        val text = reports.list().first { it != crash }.readText()
        assertTrue(text, text.contains("Tâche : Essai : relevé (l'appli a continué)") && text.contains("Signature : "))
        assertEquals("tache-de-fond", CrashReports.kindOf(text))
    }

    private fun erreur(classe: String) = IllegalStateException("imprévu").apply { stackTrace = arrayOf(StackTraceElement(classe, "releve", "Essai.kt", 1)) }
}
