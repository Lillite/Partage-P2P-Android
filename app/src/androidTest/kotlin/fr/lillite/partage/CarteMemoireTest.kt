package fr.lillite.partage

import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.lillite.partage.core.files.FileLimit
import fr.lillite.partage.ui.Folders
import fr.lillite.partage.ui.StoragePlace
import fr.lillite.partage.ui.UsbKeys
import fr.lillite.partage.ui.displayPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** BU-78 on a real Android, with the virtual memory card it can make itself: any folder of it, by its path. */
@RunWith(AndroidJUnit4::class)
class CarteMemoireTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString().trim() }

    private fun <T : Any> attendre(quoi: String, ms: Long = 60_000, lire: () -> T?): T {
        val fin = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < fin) {
            lire()?.let { return it }
            Thread.sleep(500)
        }
        error("Rien après $ms ms : $quoi")
    }

    private fun cartes(): List<StoragePlace> = Folders.places(app).filter { it.removable && !it.dir.path.contains("/Android/") }

    private fun disques() = shell("sm list-disks").lines().filter { it.startsWith("disk:") }.toSet()

    @After fun retirer() {
        shell("sm set-virtual-disk false")
    }

    @Test fun nImporteQuelDossierDUneCarteSUtiliseParSonChemin() {
        assumeTrue("Android 11 ou plus", Build.VERSION.SDK_INT >= 30)
        shell("appops set ${app.packageName} MANAGE_EXTERNAL_STORAGE allow")
        // never a card that was already there: « partition » erases
        val avant = disques()
        val cartesAvant = cartes()
        shell("sm set-virtual-disk true")
        val disque = attendre("disque virtuel") { (disques() - avant).singleOrNull() }
        shell("sm partition $disque public")
        val carte = attendre("carte") { (cartes() - cartesAvant.toSet()).singleOrNull() }

        val dossier = File(carte.dir, "Films choisis")
        assertTrue(Folders.writable(dossier))
        // written out of order, as the pieces of a torrent are
        val film = File(dossier, "film.mkv")
        RandomAccessFile(film, "rw").use { f ->
            f.seek(1_000_000)
            f.write(7)
            f.seek(0)
            f.write(3)
        }
        assertEquals(1_000_001L, film.length())
        assertTrue(film.renameTo(File(dossier, "film fini.mkv")))
        // a small card is made in FAT32
        assertEquals(FileLimit.FAT32, FileLimit.of(dossier))
        assertEquals("${carte.label} › Films choisis", displayPath(dossier.path))
        assertFalse(UsbKeys.closed(carte))

        shell("sm set-virtual-disk false")
        attendre("carte retirée") { true.takeIf { carte !in cartes() } }
        assertFalse("a removed card takes nothing", Folders.writable(dossier))
    }
}
