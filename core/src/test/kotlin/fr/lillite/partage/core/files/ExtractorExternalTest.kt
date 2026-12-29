package fr.lillite.partage.core.files

import fr.lillite.partage.core.Journal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** RAR through an outside reader (the RAR extension): it only ever writes where it is told. */
class ExtractorExternalTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rarHead = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)

    private fun rar(name: String, size: Int = 64) = tmp.newFile(name).apply { writeBytes(rarHead + ByteArray(size)) }

    /** A fake reader: [entries] are (name, bytes, dir, link); it writes what the sink allows. */
    private class Fake(
        val entries: List<Entry>,
        val outcome: Extractor.ExternalOutcome = Extractor.ExternalOutcome.Ok,
        val overrun: Boolean = false,
    ) : Extractor.External {
        class Entry(val name: String, val bytes: ByteArray = ByteArray(0), val dir: Boolean = false, val link: Boolean = false)

        var volumes: List<File> = emptyList()
        var password: String? = null
        val skipped = ArrayList<String>()
        val budgets = ArrayList<Long>()

        override fun extract(volumes: List<File>, password: CharArray?, sink: Extractor.ExternalSink, cancelled: () -> Boolean, progress: (Long) -> Unit): Extractor.ExternalOutcome {
            this.volumes = volumes
            this.password = password?.let { String(it) }
            var total = 0L
            for (e in entries) {
                val t = sink.target(e.name, e.dir, e.link)
                if (t == null) { skipped += e.name; continue }
                budgets += t.budget
                // A well-behaved reader stops at the budget and fails; [overrun] plays a broken one.
                if (!overrun && e.bytes.size > t.budget) {
                    t.file.writeBytes(e.bytes.copyOf(t.budget.toInt()))
                    return Extractor.ExternalOutcome.Failed("le contenu dépasse la place disponible")
                }
                t.file.writeBytes(e.bytes)
                total += e.bytes.size
                progress(total)
            }
            return outcome
        }
    }

    @Test fun withoutTheExtensionRarSaysHowToOpenIt() {
        val a = rar("Film.rar")
        assertEquals(Extractor.Kind.RAR, Extractor.kindOf(a))
        val r = Extractor.extract(a) as Extractor.Result.Unsupported
        assertEquals(Extractor.RAR_MISSING, r.reason)
        assertTrue(r.rarExtensionMissing)
        // in English too: the app tests the flag, never the translated text
        fr.lillite.partage.core.i18n.Texts.locale = java.util.Locale.ENGLISH
        try {
            val en = Extractor.extract(a) as Extractor.Result.Unsupported
            assertTrue(en.rarExtensionMissing)
            // the reason is translated, so comparing it with the French one would miss the case
            assertFalse(en.reason == r.reason)
        } finally { fr.lillite.partage.core.i18n.Texts.locale = java.util.Locale.FRANCE }
    }

    @Test fun entriesLandInsideTheFolderOnly() {
        val a = rar("Album.rar")
        val fake = Fake(
            listOf(
                Fake.Entry("01.mp3", ByteArray(100) { 1 }),
                Fake.Entry("cd2", dir = true),
                Fake.Entry("cd2/02.mp3", ByteArray(50) { 2 }),
                Fake.Entry("../dehors.txt", ByteArray(10)),
                Fake.Entry("/etc/passwd", ByteArray(10)),
                Fake.Entry("C:/Windows/x.exe", ByteArray(10)),
                Fake.Entry("lien", link = true),
            ),
        )
        val r = Extractor.extract(a, rar = fake) as Extractor.Result.Done
        assertEquals(File(tmp.root, "Album"), r.dir)
        assertEquals(3, r.files)
        assertEquals(160L, r.bytes)
        assertEquals(50L, File(r.dir, "cd2/02.mp3").length())
        assertFalse(File(tmp.root, "dehors.txt").exists())
        assertTrue(fake.skipped.containsAll(listOf("../dehors.txt", "C:/Windows/x.exe", "lien", "cd2")))
        // An absolute name is kept inside the folder (as zip and 7z do), never written at its real place.
        assertTrue(File(r.dir, "etc/passwd").isFile)
        assertFalse(File(r.dir, "lien").exists())
        assertFalse(File(tmp.root, ".Album.extraction").exists())
    }

    @Test fun eachFileGetsWhatIsLeftOfTheSpace() {
        val a = rar("Gros.rar")
        val fake = Fake(listOf(Fake.Entry("a.bin", ByteArray(600)), Fake.Entry("b.bin", ByteArray(600))))
        val r = Extractor.extract(a, rar = fake, limits = Extractor.Limits(maxBytes = 1000))
        assertTrue(r is Extractor.Result.Failed)
        assertEquals(listOf(1000L, 400L), fake.budgets)
        assertFalse("rien ne reste d'une extraction ratée", File(tmp.root, "Gros").exists())
        assertFalse(File(tmp.root, ".Gros.extraction").exists())
    }

    @Test fun aReaderWritingPastItsBudgetIsStopped() {
        val a = rar("Bombe.rar", size = 10)
        val fake = Fake(listOf(Fake.Entry("a.bin", ByteArray(5000)), Fake.Entry("b.bin", ByteArray(10))), overrun = true)
        val r = Extractor.extract(a, rar = fake, limits = Extractor.Limits(maxBytes = 1000)) as Extractor.Result.Failed
        assertTrue(r.reason, r.reason.contains("place"))
        assertFalse(File(tmp.root, "Bombe").exists())
    }

    @Test fun passwordAskedThenGiven() {
        val a = rar("Secret.rar")
        assertEquals(Extractor.Result.NeedsPassword, Extractor.extract(a, rar = Fake(listOf(Fake.Entry("x.txt", ByteArray(3))), Extractor.ExternalOutcome.NeedsPassword)))
        assertFalse(File(tmp.root, ".Secret.extraction").exists())
        val fake = Fake(listOf(Fake.Entry("x.txt", ByteArray(3))))
        assertTrue(Extractor.extract(a, password = "mot-de-passe".toCharArray(), rar = fake) is Extractor.Result.Done)
        assertEquals("mot-de-passe", fake.password)
    }

    @Test fun thePasswordIsNeverLogged() {
        val secret = "PasCeMotDePasse-7f3a9c"
        val a = rar("Prive.rar")
        Extractor.extract(a, password = secret.toCharArray(), rar = Fake(emptyList(), Extractor.ExternalOutcome.Failed("mot de passe incorrect")))
        Extractor.extract(a, password = secret.toCharArray(), rar = Fake(listOf(Fake.Entry("x.txt", ByteArray(3)))))
        Journal.flush()
        assertTrue(Journal.recent().none { it.contains(secret) })
        assertTrue(Journal.files().none { f -> Journal.readable(f).any { it.contains(secret) } })
    }

    @Test fun failureLeavesNothing() {
        val a = rar("Abime.rar")
        val r = Extractor.extract(a, rar = Fake(listOf(Fake.Entry("x.txt", ByteArray(3))), Extractor.ExternalOutcome.Failed("l'archive est abîmée")))
        assertEquals(Extractor.Result.Failed("l'archive est abîmée"), r)
        assertTrue(tmp.root.listFiles()!!.all { it == a })
    }

    @Test fun newStyleVolumesInOrder() {
        val first = rar("Serie.part01.rar")
        val v3 = rar("Serie.part03.rar")
        val v2 = rar("Serie.part02.rar")
        rar("Autre.part02.rar")
        assertEquals(listOf(first, v2, v3), Extractor.rarVolumes(first))
        assertEquals(listOf(first, v2, v3), Extractor.volumes(first))
        assertTrue(Extractor.isLaterVolume(v2))
        assertEquals(Extractor.Result.LaterVolume, Extractor.extract(v2, rar = Fake(emptyList())))
        val fake = Fake(listOf(Fake.Entry("e01.mkv", ByteArray(5))))
        Extractor.extract(first, rar = fake)
        assertEquals(listOf(first, v2, v3), fake.volumes)
    }

    @Test fun volumesStopAtAGap() {
        val first = rar("Film.part1.rar")
        rar("Film.part3.rar")
        assertEquals(listOf(first), Extractor.rarVolumes(first))
    }

    @Test fun oldStyleVolumes() {
        val first = rar("Vieux.rar")
        val r00 = tmp.newFile("Vieux.r00")
        val r01 = tmp.newFile("Vieux.r01")
        tmp.newFile("Vieux.r03")
        assertEquals(listOf(first, r00, r01), Extractor.rarVolumes(first))
        assertTrue(Extractor.isLaterVolume(r00))
    }

    @Test fun singleArchive() {
        val a = rar("Seul.rar")
        assertEquals(listOf(a), Extractor.rarVolumes(a))
        assertNull(Extractor.rarVolumes(a).drop(1).firstOrNull())
    }
}
