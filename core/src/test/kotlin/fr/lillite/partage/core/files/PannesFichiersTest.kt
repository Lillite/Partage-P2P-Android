package fr.lillite.partage.core.files

import fr.lillite.partage.core.Due
import fr.lillite.partage.core.MetricHistory
import fr.lillite.partage.core.VolumeBook
import fr.lillite.partage.core.chat.Outbox
import fr.lillite.partage.core.security.PrivateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Fichiers abîmés gardés à côté (PN-8), écriture sûre (PN-9) et heure reculée (PN-10). */
class PannesFichiersTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun aFileThatDoesNotReadBackNeverReplacesTheGoodOne() {
        val f = File(dir.root, "a.bin").apply { writeText("bon") }
        assertTrue(runCatching { f.writeAtomically(verify = { new -> check(new.readText() == "bon2") }) { it.write("abîmé".toByteArray()) } }.isFailure)
        assertEquals("bon", f.readText())
        assertEquals("aucun fichier temporaire laissé", listOf("a.bin"), dir.root.list()!!.toList())
        f.writeAtomically(verify = { new -> check(new.readText() == "bon2") }) { it.write("bon2".toByteArray()) }
        assertEquals("bon2", f.readText())
    }

    @Test fun messagesToSendThatDoNotReadAreKeptAside() {
        val f = File(dir.root, "envois.tsv")
        Outbox(f).add(Outbox.Item(1, "abc", "10.0.0.1", 4662, "bonjour", created = 1))
        f.appendText("2\tabc\t10.0.0")
        val damaged = f.readText()
        val o = Outbox(f)
        assertEquals(listOf(1L), o.all().map { it.id })
        o.add(Outbox.Item(3, "abc", "10.0.0.1", 4662, "suite", created = 2))
        assertEquals(damaged, dir.root.listFiles()!!.single { ".illisible-" in it.name }.readText())
    }

    @Test fun graphsAndVolumesSayWhenTheyCannotBeRead() {
        assertFalse(MetricHistory(listOf("a")).load("{coupé"))
        assertFalse(VolumeBook().load("{coupé"))
        assertTrue(MetricHistory(listOf("a")).run { load(toJson()) })
        assertTrue(VolumeBook().run { load(toJson()) })
    }

    @Test fun damagedFilesAreSaidForAWeek() {
        val f = File(dir.root, "stats.json").apply { writeText("{coupé") }
        DamagedFiles.copy(f)
        DamagedFiles.copy(f)
        assertEquals("la même casse n'est copiée qu'une fois", 1, dir.root.listFiles()!!.count { ".illisible-" in it.name })
        assertEquals(listOf("stats.json"), DamagedFiles.recent(dir.root))
        assertTrue(DamagedFiles.recent(dir.root, System.currentTimeMillis() + 8 * 24 * 3_600_000L).isEmpty())
    }

    /** Un ancien fichier mis de côté aujourd'hui est dit aujourd'hui ; une base qui attend sa reprise aussi. */
    @Test fun anOldFilePutAsideTodayIsSaid() {
        val old = File(dir.root, "secret.bin").apply { writeText("x") }
        old.setLastModified(1_000_000_000_000)
        assertTrue(PrivateStore.keepUnreadable(old))
        File(dir.root, "flux.db.abimee-2").writeText("x")
        assertEquals(setOf("secret.bin", "flux.db"), DamagedFiles.recent(dir.root).toSet())
    }

    @Test fun aDateInTheFutureCountsAsPassed() {
        val now = 1_000_000_000_000
        val day = 86_400_000L
        assertFalse(Due.passed(now - 1_000, day, now))
        assertTrue(Due.passed(now - day, day, now))
        assertTrue("l'heure a reculé d'un an", Due.passed(now + 365 * day, day, now))
        assertFalse("quelques secondes d'avance ne comptent pas", Due.passed(now + 5_000, day, now))
    }
}
