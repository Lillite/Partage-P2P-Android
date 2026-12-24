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

    /** Rempli à 90 % de sa limite en octets, en images de [SIDE] × [SIDE]. */
    private fun remplir(): Int {
        PosterCache.cache.evictAll()
        val count = PosterCache.cache.maxSize() * 9 / 10 / BYTES
        repeat(count) { PosterCache.cache.put("https://essai.invalid/$it.jpg", ImageBitmap(SIDE, SIDE)) }
        assertEquals(count * BYTES, PosterCache.cache.size())
        return count
    }

    @Test
    fun affichesEnOctetsEtRenduesALaDemande() {
        val moteurs = app.engines
        remplir()
        val max = PosterCache.cache.maxSize()
        assertTrue("plus de la moitié avant", PosterCache.cache.size() > max / 2)
        instr.runOnMainSync { app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) }
        assertTrue("moitié gardée : ${PosterCache.cache.size()} sur $max", PosterCache.cache.size() in 1..max / 2)
        instr.runOnMainSync { app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) }
        assertEquals(0, PosterCache.cache.size())
        assertSame(moteurs, app.engines)
    }

    /** La limite en octets tient : au-delà, les plus anciennes affiches partent. */
    @Test
    fun laLimiteEnOctetsTient() {
        val count = remplir()
        repeat(count) { PosterCache.cache.put("https://essai.invalid/plus-$it.jpg", ImageBitmap(SIDE, SIDE)) }
        assertTrue(PosterCache.cache.size() <= PosterCache.cache.maxSize())
        assertEquals(null, PosterCache.cache.get("https://essai.invalid/0.jpg"))
    }

    /** Le vrai chemin d'Android : « am send-trim-memory » (niveau critique, permis à un processus au premier plan). */
    @Test
    fun cheminDuSysteme() {
        remplir()
        val pid = android.os.Process.myPid()
        val sortie = instr.uiAutomation.executeShellCommand("am send-trim-memory $pid RUNNING_CRITICAL").use { fd ->
            String(java.io.FileInputStream(fd.fileDescriptor).readBytes())
        }
        assertTrue("am a refusé : $sortie", !sortie.contains("Exception") && !sortie.contains("Error") && !sortie.contains("Unable"))
        val fin = System.currentTimeMillis() + 10_000
        while (PosterCache.cache.size() > 0 && System.currentTimeMillis() < fin) Thread.sleep(100)
        assertEquals("affiches rendues après am send-trim-memory ($sortie)", 0, PosterCache.cache.size())
    }

    private companion object {
        const val SIDE = 256
        const val BYTES = SIDE * SIDE * 4
    }
}
