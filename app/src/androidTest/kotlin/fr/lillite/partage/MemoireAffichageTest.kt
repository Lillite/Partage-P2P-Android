package fr.lillite.partage

import android.content.ComponentCallbacks2
import androidx.compose.ui.graphics.ImageBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.lillite.partage.ui.PosterCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * PF-E2 / PF-E3 sur un vrai Android : les affiches sont comptées en octets, rendues quand Android
 * demande de la mémoire (directement, puis par « am send-trim-memory », le vrai chemin du système),
 * et les moteurs ne sont pas touchés.
 */
@RunWith(AndroidJUnit4::class)
class MemoireAffichageTest {
    private val instr get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instr.targetContext.applicationContext as PartageApp

    private fun remplir(): Int {
        PosterCache.cache.evictAll()
        repeat(COUNT) { PosterCache.cache.put("https://essai.invalid/$it.jpg", ImageBitmap(SIDE, SIDE)) }
        return PosterCache.cache.size()
    }

    @Test
    fun affichesEnOctetsEtRenduesALaDemande() {
        val moteurs = app.engines
        val plein = remplir()
        assertEquals(COUNT * SIDE * SIDE * 4, plein)
        instr.runOnMainSync { app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) }
        assertTrue("moitié gardée : ${PosterCache.cache.size()} sur $plein", PosterCache.cache.size() <= PosterCache.cache.maxSize() / 2)
        instr.runOnMainSync { app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) }
        assertEquals(0, PosterCache.cache.size())
        assertSame(moteurs, app.engines)
    }

    @Test
    fun cheminDuSysteme() {
        remplir()
        val pid = android.os.Process.myPid()
        instr.uiAutomation.executeShellCommand("am send-trim-memory $pid BACKGROUND").use { fd ->
            java.io.FileInputStream(fd.fileDescriptor).readBytes()
        }
        val fin = System.currentTimeMillis() + 10_000
        while (PosterCache.cache.size() > 0 && System.currentTimeMillis() < fin) Thread.sleep(100)
        assertEquals("affiches rendues après am send-trim-memory", 0, PosterCache.cache.size())
    }

    private companion object {
        const val COUNT = 30
        const val SIDE = 100
    }
}
