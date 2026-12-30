package fr.lillite.partage

import android.app.ApplicationExitInfo
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.decodeKeepingTheRest
import fr.lillite.partage.files.Trash
import fr.lillite.partage.files.UnfinishedWork
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** The app killed or its files damaged at the worst moment: the user loses neither a setting nor a file. */
class PannesAppliTest {
    private val dir: File = Files.createTempDirectory("pannes-appli").toFile()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @After fun tearDown() { dir.deleteRecursively() }

    @Test fun oneUnreadableSettingDoesNotResetTheOthers() {
        val mine = UserSettings(wifiOnly = true, lowBatteryPercent = 37, emule = EmuleSettings(altPercent = 42))
        val doc = json.encodeToJsonElement(UserSettings.serializer(), mine) as JsonObject
        val emule = JsonObject(doc.getValue("emule") as JsonObject + ("altRates" to JsonPrimitive("peut-être")))
        val damaged = JsonObject(doc + ("emule" to emule) + ("chargingOnly" to JsonPrimitive("?"))).toString()
        val lost = ArrayList<String>()
        assertEquals(mine, json.decodeKeepingTheRest(UserSettings.serializer(), damaged) { lost += it })
        assertEquals(setOf("emule.altRates", "chargingOnly"), lost.toSet())
    }

    @Test fun killedByAndroidIsNotACrash() {
        assertFalse(CrashReports.isCrash(ApplicationExitInfo.REASON_SIGNALED, 9))
        assertFalse(CrashReports.isCrash(ApplicationExitInfo.REASON_LOW_MEMORY, 0))
        assertTrue(CrashReports.isCrash(ApplicationExitInfo.REASON_SIGNALED, 11))
        assertTrue(CrashReports.isCrash(ApplicationExitInfo.REASON_CRASH, 0))
        assertTrue(CrashReports.isCrash(ApplicationExitInfo.REASON_CRASH_NATIVE, 0))
    }

    /** DG-66: Android 17 stopping the app for its memory is told apart from the phone's battery manager. */
    @Test fun memoryLimitIsNamed() {
        assertTrue(CrashReports.isMemoryLimit(17, null))
        assertTrue(CrashReports.isMemoryLimit(ApplicationExitInfo.REASON_OTHER, "MemoryLimiter:AnonSwap"))
        assertFalse(CrashReports.isMemoryLimit(ApplicationExitInfo.REASON_OTHER, "[UNKNOWN] o-kill(79)"))
        assertFalse(CrashReports.isMemoryLimit(ApplicationExitInfo.REASON_OTHER, null))
        assertFalse(CrashReports.isCrash(17, 0))
    }

    @Test fun transfersHeldWhenTheAppWasKilledGoOnAfterTheHold() {
        val file = File(dir, "attente.tsv")
        val a = NetworkId.BITTORRENT to "aa"
        val b = NetworkId.ED2K to "bb"
        HeldTransfers(file).apply {
            hold(listOf(a, b))
            save()
        }

        val next = HeldTransfers(file) // the app was killed, then started again
        assertTrue(a in next && b in next)
        assertEquals("aucun transfert encore rendu par les moteurs", emptyList<String>(), next.release(emptyMap<Pair<NetworkId, String>, String>(), 2_000))
        assertEquals(listOf("A"), next.release(mapOf(a to "A"), 4_000))
        assertEquals(listOf("B"), next.release(mapOf(a to "A", b to "B"), 6_000))
        next.save()
        assertTrue(HeldTransfers(file).isEmpty())
    }

    /** The user started it again, then paused it: that pause is theirs, whatever list it was on. */
    @Test fun aTransferPausedByHandAfterwardsIsNotStartedAgain() {
        val a = NetworkId.ED2K to "aa"
        val b = NetworkId.ED2K to "bb"
        val list = HeldTransfers(File(dir, "widget.tsv"))
        list.hold(listOf(a, b))
        list.follow(mapOf(a to TransferState.DOWNLOADING, b to TransferState.DOWNLOADING), 0) // the pause is on its way
        list.follow(mapOf(a to TransferState.PAUSED, b to TransferState.PAUSED), 0)
        list.follow(mapOf(a to TransferState.STALLED, b to TransferState.ERROR), 0) // a started by hand, b in error
        list.follow(mapOf(a to TransferState.PAUSED, b to TransferState.PAUSED), 0) // then paused by hand
        assertEquals(listOf(b), list.all())
        assertEquals(listOf(b), HeldTransfers(File(dir, "widget.tsv")).all())
    }

    /** eMule may start long after the app (mobile data refused, VPN awaited): its downloads still go on. */
    @Test fun aNetworkStartedLongAfterStillGetsItsTransfersBack() {
        val a = NetworkId.ED2K to "aa"
        val removed = NetworkId.ED2K to "retire"
        val list = HeldTransfers(File(dir, "tard.tsv"))
        list.hold(listOf(a, removed))
        val torrents = mapOf((NetworkId.BITTORRENT to "t") to "T")
        list.release(torrents, 0)
        assertEquals(emptyList<String>(), list.release(torrents, 2 * HeldTransfers.ABSENT_MS))
        assertEquals(listOf("A"), list.release(torrents + (a to "A"), 3 * HeldTransfers.ABSENT_MS))
        assertTrue(removed in list)
        list.release(torrents + (a to "A"), 5 * HeldTransfers.ABSENT_MS)
        assertTrue("retiré par l'utilisateur : oublié", list.isEmpty())
    }

    @Test fun theTidyingOfAFinishedFileInterruptedByAKillIsTakenUpAgainOnce() {
        val file = File(dir, "a-ranger.txt")
        UnfinishedWork(file).apply {
            begin("bt:1")
            begin("bt:2")
            end("bt:1")
        } // killed during the second
        val next = UnfinishedWork(file)
        assertEquals(listOf("bt:2"), next.left)
        assertEquals("tuée avant la reprise : toujours là", listOf("bt:2"), UnfinishedWork(file).left)
        next.end("bt:2") // taken up again…
        next.begin("bt:2")
        next.begin("bt:3")
        // …and it brings the app down: not at every start
        assertEquals(listOf("bt:3"), UnfinishedWork(file).left)
    }

    @Test fun aFileInTheTrashIsNeverForgotten() {
        val f = File(dir, "photo.jpg").apply { writeText("image") }
        assertNotNull(Trash(dir) { 7 }.put(f))
        val index = File(dir, ".corbeille/index.json")
        assertTrue(index.readText().contains("photo.jpg"))
        index.writeText("") // damaged by a power cut
        val again = Trash(dir) { 7 }
        val item = again.items.value.single()
        assertEquals(5L, item.bytes)
        assertEquals("image", again.restore(item)!!.readText())
    }

    @Test fun aFileThatCannotMoveToTheTrashStaysInItsPlace() {
        val f = File(dir, "photo.jpg").apply { writeText("image") }
        File(dir, ".corbeille").writeText("") // no folder can be made there
        val t = Trash(dir) { 7 }
        assertEquals(null, t.put(f))
        assertTrue(f.isFile)
        assertEquals(emptyList<Trash.Item>(), t.items.value)
    }

    @Test fun aCopyThatFailsLeavesNoCutFileUnderTheFinalName() {
        val folder = HashMap<String, String>()
        fun copy(full: Boolean, canRename: Boolean = true) = FinishedFiles.copyWhole<StringBuilder>(
            "film.mkv",
            create = { n -> StringBuilder(n).also { folder[n] = "" } },
            write = { n ->
                folder[n.toString()] = "mor"
                assertTrue("coupé sous son nom définitif", !canRename || "film.mkv" !in folder)
                if (full) throw IOException("plus de place")
                folder[n.toString()] = "morceaux"
            },
            rename = { n, to ->
                check(canRename) { "non pris en charge" }
                folder[to] = folder.remove(n.toString()).orEmpty()
                n.setLength(0)
                n.append(to)
            },
            delete = { folder.remove(it.toString()) },
            old = { n -> n.takeIf { it in folder }?.let(::StringBuilder) },
        )
        assertTrue(runCatching { copy(full = true) }.isFailure)
        assertEquals(emptyMap<String, String>(), folder)
        assertTrue(runCatching { copy(full = true, canRename = false) }.isFailure)
        assertEquals(emptyMap<String, String>(), folder)
        folder["film.mkv.partiel"] = "mor" // cut by a kill
        copy(full = false)
        assertEquals(mapOf("film.mkv" to "morceaux"), folder)
        folder.clear()
        copy(full = false, canRename = false)
        assertEquals(mapOf("film.mkv" to "morceaux"), folder)
    }

    /** The package of an update stays in the cache once installed: tens of megabytes an almost full phone needs. */
    @Test fun theInstalledPackageDoesNotStayOnThePhone() {
        val cache = java.nio.file.Files.createTempDirectory("cache").toFile()
        val apk = File(cache, "mise-a-jour/partage.apk")
        val extension = File(cache, "extension-rar/rar.apk")
        val other = File(cache, "images-publiques/affiche.0")
        listOf(apk, extension, other).forEach {
            it.parentFile!!.mkdirs()
            it.writeText("x")
        }
        fr.lillite.partage.update.deleteOldPackages(cache)
        assertEquals(listOf(false, false, true), listOf(apk, extension, other).map { it.exists() })
        cache.deleteRecursively()
    }
}
