package fr.lillite.partage

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fr.lillite.partage.automation.BackupNotices
import fr.lillite.partage.automation.Backups
import fr.lillite.partage.automation.Restores
import fr.lillite.partage.core.backup.BackupContent
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/** PN-3 on a real app: prepared, then put in place by the next start, or nothing at all. */
@RunWith(AndroidJUnit4::class)
class RestaurationTest {
    private val app = ApplicationProvider.getApplicationContext<PartageApp>()
    private val mine = File(app.filesDir, "essai-restauration.txt")
    private val folder = File(app.filesDir, "restauration")

    @After fun tearDown() {
        mine.delete()
        folder.deleteTree()
        BackupNotices.missingSeen(app)
    }

    @Test fun theNextStartPutsEverythingInPlaceAndTellsWhatIsMissing() {
        mine.writeText("ancien")
        val settings = app.prefs.toJson(app.prefs.settings.value).toString()
        val parts = mapOf("fichiers/${mine.name}" to "nouveau", "reglages.json" to settings, "inconnu/x" to "?", "fichiers/flux.db.a-vider" to "").mapValues { it.value.toByteArray() }
        Restores.stage(app, app.engines, BackupContent(parts), keepOwn = true)
        assertEquals("changed before the next start", "ancien", mine.readText())
        assertTrue("settings in clear", folder.listFiles()!!.none { settings.take(40) in it.readText() })
        Restores.putFilesBack(app, app.prefs)
        assertEquals("nouveau", mine.readText())
        assertFalse("an order to empty a healthy base", File(app.filesDir, "flux.db.a-vider").exists())
        Restores.putRestBack(app, app.engines)
        assertFalse(folder.exists())
        assertEquals(listOf("inconnu/x"), BackupNotices.state(app).value.missing)
        assertEquals(settings, app.prefs.toJson(app.prefs.settings.value).toString())
    }

    @Test fun aRestoreThatFailsChangesNothing() {
        mine.writeText("ancien")
        val gone = File(app.cacheDir, "absent")
        val content = BackupContent(mapOf("fichiers/${mine.name}" to "nouveau".toByteArray()), mapOf(Backups.FLUX_PART to gone))
        assertThrows(IOException::class.java) { Restores.stage(app, app.engines, content, keepOwn = true) }
        assertFalse(folder.exists())
        Restores.putFilesBack(app, app.prefs)
        assertEquals("ancien", mine.readText())
    }
}
