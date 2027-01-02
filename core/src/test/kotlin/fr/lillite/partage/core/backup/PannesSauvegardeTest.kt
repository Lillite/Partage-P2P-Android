package fr.lillite.partage.core.backup

import fr.lillite.partage.core.automation.memoryRun
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.random.Random

/** Cahier « Résistance aux pannes » : sauvegarde et restauration (PN-3, PN-4, PN-11, PN-15). */
class PannesSauvegardeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val password = "mot de passe".toCharArray()
    private val rounds = 20_000

    // ---- PN-15 ----

    /** The bytes are those of the system's AES-GCM: old backups open, and an older version opens the new ones. */
    @Test fun theFormatDoesNotChange() {
        for (size in listOf(0, 1, 15, 16, 17, 65_536, 200_001)) {
            val parts = mapOf("a" to Random(size).nextBytes(size), "b" to byteArrayOf(1))
            val new = java.io.ByteArrayOutputStream().also { BackupFile.write(BackupContent(parts), password, it, rounds) }.toByteArray()
            val old = BackupArchive.unzip(BackupArchive.decrypt(new, password))
            assertEquals(parts.keys, old.keys)
            parts.forEach { (n, b) -> assertArrayEquals(b, old[n]) }
            val file = tmp.newFile().apply { writeBytes(BackupArchive.encrypt(BackupArchive.zip(parts), password, rounds = rounds)) }
            val read = BackupFile.read(file, password, { it == "a" }) { tmp.newFile() }
            assertEquals(setOf("b"), read.parts.keys)
            assertArrayEquals(parts["a"], read.open("a")!!.use { it.readBytes() })
        }
    }

    @Test fun aDamagedBackupIsRefusedBeforeAnythingIsRead() {
        val good = java.io.ByteArrayOutputStream().also { BackupFile.write(BackupContent(mapOf("a" to ByteArray(5_000))), password, it, rounds) }.toByteArray()
        fun read(bytes: ByteArray, pw: CharArray = password) =
            BackupFile.read(tmp.newFile().apply { writeBytes(bytes) }, pw, { true }) { error("nothing to write") }
        assertThrows(BackupArchive.WrongPassword::class.java) { read(good, "autre".toCharArray()) }
        for (at in listOf(8, 28, good.size / 2, good.size - 1)) {
            assertThrows(BackupArchive.WrongPassword::class.java) { read(good.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }) }
        }
        assertThrows(BackupArchive.WrongPassword::class.java) { read(good.copyOf(good.size - 10)) }
        assertThrows(BackupArchive.NotABackup::class.java) { read(ByteArray(10)) }
        assertThrows(BackupArchive.NotABackup::class.java) { read(ByteArray(1_000)) }
    }

    /** A disk that fills up at any byte, the tag included: the reason is told, and what was written never passes for a backup. */
    @Test fun aBackupThatCannotBeWrittenFailsWithItsReason() {
        val parts = BackupContent(mapOf("a" to Random(1).nextBytes(40)))
        val whole = java.io.ByteArrayOutputStream().also { BackupFile.write(parts, password, it, rounds) }.size()
        for (room in 0 until whole) {
            val kept = java.io.ByteArrayOutputStream()
            val disk = object : OutputStream() {
                override fun write(b: Int) = if (kept.size() < room) kept.write(b) else throw java.io.IOException("ENOSPC")
            }
            val e = assertThrows(java.io.IOException::class.java) { BackupFile.write(parts, password, disk, rounds) }
            assertEquals("ENOSPC", e.message)
            val cut = File(tmp.root, "cut").apply { writeBytes(kept.toByteArray()) }
            assertThrows(Exception::class.java) { BackupFile.read(cut, password, { true }) { error("read before the check") } }
                .let { assertTrue("$room: $it", it is BackupArchive.WrongPassword || it is BackupArchive.NotABackup) }
        }
    }

    /** The biggest index and Flux a backup takes, in an app that has little memory left. */
    @Test fun aBigBackupDoesNotFillTheMemory() {
        assertEquals("fait", memoryRun(96, BigBackup::class.java, tmp.root.path))
    }

    object BigBackup {
        @JvmStatic fun main(args: Array<String>) {
            val dir = File(args[0])
            val big = listOf("index" to 64, "flux" to 32).associate { (n, mib) ->
                n to File(dir, n).also { f -> f.outputStream().use { o -> repeat(mib) { i -> o.write(Random(i).nextBytes(1 shl 20)) } } }
            }
            val file = File(dir, "s.ppsav")
            val pw = "mot de passe".toCharArray()
            file.outputStream().use { BackupFile.write(BackupContent(mapOf("reglages.json" to ByteArray(9)), big), pw, it, 10_000) }
            val back = BackupFile.read(file, pw, { it != "reglages.json" }) { File.createTempFile("spool", null, dir) }
            big.forEach { (n, f) -> check(back.files.getValue(n).length() == f.length()) }
            println("fait")
        }
    }

    // ---- PN-11 ----

    /** A folder in memory; [canRename] false: like some online storages. */
    private class Folder(val canRename: Boolean = true, val canDelete: Boolean = true) : BackupFolder {
        val files = HashMap<String, ByteArray>()
        var killAt = Int.MAX_VALUE

        class Killed : Error()

        override fun list(): Map<String, Long?> = files.mapValues { it.value.size.toLong() }

        /** False: a folder that cannot tell whether the file arrived. */
        var tells = true

        override fun write(name: String, content: (OutputStream) -> Unit): Boolean {
            val bo = java.io.ByteArrayOutputStream()
            content(bo)
            val all = bo.toByteArray()
            files[name] = all.copyOf(minOf(all.size, killAt))
            // the end of the app: nothing after this runs, the cleaning neither
            if (all.size > killAt) dead = true
            if (dead) throw Killed()
            return tells
        }

        var dead = false

        override fun rename(from: String, to: String): Boolean {
            if (canRename) files[to] = files.remove(from)!!
            return canRename
        }

        override fun delete(name: String) {
            if (!canDelete) throw UnsupportedOperationException()
            if (!dead) files.remove(name)
        }
    }

    private fun name(day: Int) = BackupRotation.name(java.time.LocalDateTime.of(2026, 12, day, 3, 0))

    private fun run(folder: Folder, state: BackupStateFile, day: Int, keep: Int = 2) =
        ScheduledBackup(folder, state).run(name(day), keep) { it.write(ByteArray(1_000)) }

    @Test fun aBackupCutByTheEndOfTheAppNeverPushesAGoodOneOut() {
        for (canRename in listOf(true, false)) {
            val file = File(tmp.root, "etat-$canRename.json")
            val folder = Folder(canRename)
            run(folder, BackupStateFile(file), 1)
            run(folder, BackupStateFile(file), 2)
            assertEquals(setOf(name(1), name(2)), folder.files.keys)
            folder.killAt = 500
            if (!canRename) folder.files["autre.txt"] = ByteArray(1)
            assertThrows(Folder.Killed::class.java) { run(folder, BackupStateFile(file), 3) }
            assertTrue("a backup's name on half a file", name(3) !in folder.files)
            folder.dead = false
            folder.killAt = Int.MAX_VALUE
            run(folder, BackupStateFile(file), 4)
            assertEquals(setOf(name(2), name(4)), folder.files.keys - "autre.txt")
        }
    }

    /** DG-71: a backup that may not have arrived never pushes out the good ones. */
    @Test fun aBackupThatMayNotHaveArrivedPushesNothingOut() {
        val state = BackupStateFile(File(tmp.root, "preuve.json"))
        val folder = Folder()
        run(folder, state, 1)
        run(folder, state, 2)
        folder.tells = false
        (3..6).forEach { run(folder, state, it) }
        assertEquals((1..6).map(::name).toSet(), folder.files.keys)
        assertEquals(name(2), state.complete)
        folder.tells = true
        run(folder, state, 7)
        assertEquals(setOf(name(6), name(7)), folder.files.keys)
    }

    /** PN-31: backups that lack something never push out the last one that has it all. */
    @Test fun theLastCompleteBackupStays() {
        val file = File(tmp.root, "complete.json")
        val folder = Folder(true)
        fun run(day: Int, complete: Boolean) = ScheduledBackup(folder, BackupStateFile(file)).run(name(day), 2, complete) { it.write(ByteArray(1_000)) }
        run(1, true)
        (2..5).forEach { run(it, false) }
        assertEquals(setOf(name(1), name(4), name(5)), folder.files.keys)
        run(6, true)
        assertEquals(setOf(name(5), name(6)), folder.files.keys)
    }

    /** A folder that cannot rename: the name written directly is remembered, and its half file goes next time. */
    @Test fun aFolderThatCannotRenameIsCleanedToo() {
        val state = BackupStateFile(File(tmp.root, "etat.json"))
        val folder = Folder(canRename = false)
        run(folder, state, 1)
        // cut while written under its own name
        folder.files[name(2)] = ByteArray(500)
        state.set(name(2))
        run(folder, BackupStateFile(File(tmp.root, "etat.json")), 3)
        assertEquals(setOf(name(1), name(3)), folder.files.keys)
        assertEquals(null, BackupStateFile(File(tmp.root, "etat.json")).get())
    }

    /** A folder that takes files and nothing else: the backups are still made. */
    @Test fun aFolderThatRefusesTheRestStillGetsItsBackups() {
        val folder = Folder(canRename = false, canDelete = false)
        val state = BackupStateFile(File(tmp.root, "etat.json"))
        listOf(1, 2).forEach { run(folder, state, it) }
        assertTrue(name(1) in folder.files && name(2) in folder.files)
        assertEquals(null, state.get())
    }

    /** The clock set back: the backup just made is not the « oldest » to delete. */
    @Test fun theBackupJustMadeStays() {
        val folder = Folder()
        val state = BackupStateFile(File(tmp.root, "etat.json"))
        listOf(20, 21, 5).forEach { run(folder, state, it) }
        assertTrue(name(5) in folder.files)
    }

    // ---- PN-4 ----

    @Test fun aFailureIsKeptAndToldOnce() {
        val file = File(tmp.root, "etat.json")
        val hour = 3_600_000L
        assertFalse("told before a second try", BackupStateFile(file).failed("hors ligne", hour))
        val again = BackupStateFile(file)
        assertEquals("hors ligne", again.state.value.error)
        assertTrue(again.failed("dossier absent", 2 * hour))
        assertFalse("told at each try", BackupStateFile(file).failed("mot de passe absent", 3 * hour))
        assertEquals("mot de passe absent", BackupStateFile(file).state.value.error)
        assertEquals(hour, BackupStateFile(file).state.value.failingSince)
        BackupStateFile(file).succeeded()
        assertFalse(BackupStateFile(file).failed("a", hour))
        assertFalse("asked by hand: its page tells it", BackupStateFile(file).failed("b", 2 * hour, asked = true))
        assertTrue("silent for ever", BackupStateFile(file).failed("a", 3 * hour))
        BackupStateFile(file).succeeded()
        assertEquals(BackupState(), BackupStateFile(file).state.value)
    }

    // ---- PN-3 ----

    private val secret = "secret".toByteArray()
    private fun mask(b: ByteArray) = ByteArray(b.size) { (b[it].toInt() xor 0x55).toByte() }
    private fun staged(root: File) = StagedRestore(root, ::mask, ::mask)

    private fun phone(): File = tmp.newFolder().also {
        File(it, "a.json").writeText("ancien a")
        File(it, "dir").mkdirs()
        File(it, "dir/b.json").writeText("ancien b")
    }

    private fun prepare(root: File) = staged(root).apply {
        file("a.json") { it.write("nouveau a".toByteArray()) }
        file("dir/b.json") { it.write("nouveau b".toByteArray()) }
        keep("secrets", secret)
        miss("illisible")
    }

    @Test fun aRestoreThatFailsBeforeTheEndChangesNothing() {
        val root = phone()
        val r = prepare(root)
        assertThrows(IOException::class.java) { r.file("c.json") { throw IOException("ENOSPC") } }
        // the app ends here, without a chance to clean
        val next = staged(root)
        assertFalse(next.isReady)
        next.clear()
        assertEquals("ancien a", File(root, "a.json").readText())
        assertEquals(setOf("a.json", "dir"), root.list()!!.toSet())
    }

    @Test fun aRestoreCutWhilePutInPlaceGoesOnAtTheNextStart() {
        val root = phone()
        prepare(root).ready()
        // killed after the first file
        assertTrue(File(root, StagedRestore.FOLDER + "/f0").renameTo(File(root, "a.json")))
        val next = staged(root)
        assertTrue(next.isReady)
        next.placeFiles()
        assertEquals("nouveau a", File(root, "a.json").readText())
        assertEquals("nouveau b", File(root, "dir/b.json").readText())
        val folder = File(root, StagedRestore.FOLDER)
        assertTrue("secret in clear", folder.listFiles()!!.none { String(it.readBytes()).contains("secret") && it.name.startsWith("p") && it.name != "pret.json" })
        assertTrue(next.give("secrets") { assertArrayEquals(secret, it) })
        assertFalse("given twice", next.give("secrets") { error("again") })
        assertEquals(listOf("illisible"), next.finish())
        assertFalse(folder.exists())
    }

    /** A Keystore still busy when the phone starts: the part waits, and is not lost. */
    @Test fun aPartThatDoesNotOpenYetWaitsForTheNextStart() {
        val root = phone()
        prepare(root).ready()
        val busy = StagedRestore(root, ::mask, { error("busy") })
        busy.placeFiles()
        assertFalse(busy.give("secrets") { error("nothing to give") })
        assertEquals(null, busy.finish())
        val next = staged(root)
        assertTrue(next.isReady)
        assertTrue(next.give("secrets") { assertArrayEquals(secret, it) })
        assertEquals(listOf("illisible"), next.finish())
        // a key gone for good does not hold the app for ever
        prepare(root).ready()
        busy.placeFiles()
        repeat(3) { assertEquals(null, busy.finish()) }
        assertEquals(setOf("illisible", "secrets"), busy.finish()!!.toSet())
        assertFalse(busy.isReady)
    }

    @Test fun whatCannotBePutBackIsTold() {
        val root = phone()
        prepare(root).ready()
        File(root, "a.json").delete()
        File(root, "a.json/plein").mkdirs()
        val r = staged(root)
        r.placeFiles()
        assertFalse(r.give("secrets") { error("refusé") })
        assertEquals("nouveau b", File(root, "dir/b.json").readText())
        assertEquals(setOf("illisible", "a.json", "secrets"), staged(root).finish()!!.toSet())
    }

    /** Stopped before the files were moved (full storage): tried again, then told, never forgotten. */
    @Test fun filesNotPlacedYetAreNotForgotten() {
        val root = phone()
        prepare(root).ready()
        val stopped = staged(root)
        assertTrue(stopped.give("secrets") { })
        assertEquals(null, stopped.finish())
        val next = staged(root)
        next.placeFiles()
        assertEquals("nouveau a", File(root, "a.json").readText())
        assertEquals(listOf("illisible"), next.finish())
        prepare(root).ready()
        val never = staged(root)
        assertTrue(never.give("secrets") { })
        repeat(3) { assertEquals(null, never.finish()) }
        assertEquals(setOf("illisible", "a.json", "dir/b.json"), never.finish()!!.toSet())
    }

    /** No room even to note what failed: the file stays aside, and is told once there is room. */
    @Test fun aFailureThatCannotBeNotedIsNotForgotten() {
        val root = phone()
        prepare(root).ready()
        File(root, "a.json").delete()
        File(root, "a.json/plein").mkdirs()
        val marker = File(root, StagedRestore.FOLDER + "/pret.json")
        val plan = marker.readBytes()
        // nothing can be written at its place any more
        assertThrows(java.io.IOException::class.java) {
            staged(root).placeFiles { if (marker.isFile && marker.delete()) File(marker, "plein").mkdirs() }
        }
        File(marker, "plein").delete()
        marker.delete()
        marker.writeBytes(plan)
        val next = staged(root)
        next.placeFiles()
        assertTrue(next.give("secrets") { })
        assertEquals(setOf("illisible", "a.json"), next.finish()!!.toSet())
    }

    @Test fun nothingIsWrittenOutsideTheApp() {
        assertThrows(IllegalArgumentException::class.java) { staged(phone()).file("../x") { } }
    }
}
