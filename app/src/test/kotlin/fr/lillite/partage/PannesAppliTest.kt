package fr.lillite.partage

import android.app.ApplicationExitInfo
import fr.lillite.partage.automation.Backups
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.StartMode
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.DamagedFiles
import fr.lillite.partage.core.files.Seal
import fr.lillite.partage.core.files.decodeKeepingTheRest
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.media.ResumeBook
import fr.lillite.partage.diag.SourcesDuDepot
import fr.lillite.partage.files.FailedCopies
import fr.lillite.partage.files.FolderChoice
import fr.lillite.partage.files.ProvenCopy
import fr.lillite.partage.files.Trash
import fr.lillite.partage.files.UnfinishedWork
import fr.lillite.partage.player.ResumeStore
import kotlinx.coroutines.launch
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

    @After fun tearDown() { dir.deleteTree() }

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

    /** DG-71: refused before the first byte when it would fill the phone. */
    @Test fun aCopyNeverFillsTheStorage() {
        val gib = 1L shl 30
        val phone = ProvenCopy.KEPT_FREE
        assertTrue(ProvenCopy.roomFor(size = 2 * gib, free = 3 * gib, kept = phone))
        assertTrue("il resterait moins de 512 Mio", !ProvenCopy.roomFor(size = 2 * gib, free = 2 * gib + (400L shl 20), kept = phone))
        assertTrue(!ProvenCopy.roomFor(size = 3 * gib, free = 2 * gib, kept = phone))
        // a small file to an almost full key
        assertTrue(ProvenCopy.roomFor(size = 50_000, free = 100L shl 20, kept = ProvenCopy.CARD_KEPT_FREE))
    }

    /** DG-71: the right name and size are not enough, the content is read back before the copy gets its name. */
    @Test fun aCopyReadBackDifferentIsNeverCalledDone() {
        val film = ByteArray(300_000) { (it * 7).toByte() }
        val written = Seal.of(film.inputStream())
        val damaged = film.copyOf().also { it.fill(0, 200_000, 201_000) }
        fun same(back: ByteArray?, size: Long = film.size.toLong()) = ProvenCopy.same(written, size) { back?.inputStream() }
        assertTrue(same(film))
        listOf(damaged, film.copyOf(200_000), null).forEach { assertTrue(!same(it)) }
        // the original changed or was cut while it was read
        assertTrue(!same(film, size = film.size + 1L))
        val folder = HashMap<String, ByteArray>()
        val copy = runCatching {
            FinishedFiles.copyWhole<String>(
                "film.mkv",
                create = { n -> n.also { folder[n] = ByteArray(0) } },
                write = { n ->
                    folder[n] = damaged
                    if (!same(folder[n])) throw IOException("différente")
                },
                rename = { n, to -> folder[to] = folder.remove(n)!! },
                delete = { folder.remove(it) },
                old = { n -> n.takeIf { it in folder } },
            )
        }
        assertTrue(copy.isFailure)
        assertEquals(emptySet<String>(), folder.keys)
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
        cache.deleteTree()
    }

    /** PN-8 : les positions du lecteur illisibles sont gardées à côté, pas écrasées par une liste vide. */
    @Test fun aDamagedResumeBookIsKeptAside() {
        val file = File(dir, "lecteur-reprise.json").apply { writeText("{\"entries\":[{coupé") }
        val s = ResumeStore(file)
        s.put(ResumeBook.Entry(ResumeBook.fileKey("/a.mkv"), "a", 60_000, 600_000, 1))
        assertEquals("{\"entries\":[{coupé", dir.listFiles().orEmpty().single { ".illisible-" in it.name }.readText())
        assertEquals(listOf("lecteur-reprise.json"), DamagedFiles.recent(dir))
        assertNotNull(ResumeStore(file).get(ResumeBook.fileKey("/a.mkv")))
    }

    /** PN-13 : une copie ratée reste dite, même après un redémarrage, jusqu'à ce qu'elle soit faite ou le fichier supprimé. */
    @Test fun aFailedCopyIsSaidUntilItIsDone() {
        val store = File(dir, "copies.json")
        val a = File(dir, "a.mkv").apply { writeText("a") }
        val b = File(dir, "b.mkv").apply { writeText("b") }
        FailedCopies(store).apply {
            failed(FailedCopies.One(a.path, "Films", "dossier absent"))
            failed(FailedCopies.One(b.path))
        }
        val again = FailedCopies(store)
        assertEquals("dossier absent", again.list.value[a.path]?.reason)
        assertEquals("Films", again.list.value[a.path]?.folder)
        again.done(a.path)
        b.delete()
        assertTrue(FailedCopies(store).list.value.isEmpty())
    }

    /** PN-14 : un dossier devenu inaccessible est dit une fois, le dossier de l'appli sert en attendant, puis il revient seul. */
    @Test fun aFolderOutOfReachIsToldOnceAndComesBack() {
        val memory = object : FolderChoice.Memory {
            override var good = emptySet<String>()
            override var told = emptySet<String>()
        }
        val told = ArrayList<FolderChoice.Problem>()
        val back = ArrayList<String>()
        var clock = 0L
        fun start() = FolderChoice(memory, { told += it }, { back += it }) { clock }
        val card = File(dir, "carte")
        val own = File(dir, "appli")
        // premier démarrage, l'autorisation n'est pas encore donnée : dit dans le Centre de santé, sans notification
        card.writeText("pas un dossier")
        val choice = start()
        assertEquals(own, choice.pick("eMule", card, own))
        clock += FolderChoice.PATIENCE_MS
        assertEquals(own, choice.pick("eMule", card, own))
        assertEquals(setOf("eMule"), choice.problems.value.keys)
        assertTrue(told.isEmpty())
        card.delete()
        assertEquals(card, choice.pick("eMule", card, own))
        assertTrue(choice.problems.value.isEmpty())
        // la carte est retirée : dit si cela dure, une seule fois, même après un redémarrage
        card.deleteTree()
        card.writeText("pas un dossier")
        assertEquals(own, choice.pick("eMule", card, own))
        assertTrue("la carte est peut-être en cours de lecture", told.isEmpty())
        clock += FolderChoice.PATIENCE_MS
        repeat(3) { choice.pick("eMule", card, own) }
        val again = start()
        again.pick("eMule", card, own)
        clock += FolderChoice.PATIENCE_MS
        again.pick("eMule", card, own)
        assertEquals(card.path, told.single().wanted)
        assertTrue(back.isEmpty())
        card.delete()
        assertEquals(card, again.pick("eMule", card, own))
        assertEquals("la notification s'en va", listOf("eMule"), back)
    }

    /** PN-13 : la carte retirée ne fait pas oublier une copie ratée ; un fichier n'est copié qu'une fois à la fois. */
    @Test fun aFailedCopyOnARemovedCardIsNotForgotten() {
        val card = File(dir, "carte").apply { mkdirs() }
        val f = File(card, "a.mkv").apply { writeText("a") }
        val store = File(dir, "copies.json")
        FailedCopies(store).failed(FailedCopies.One(f.path))
        card.deleteTree()
        val copies = FailedCopies(store)
        assertEquals(setOf(f.path), copies.list.value.keys)
        assertTrue(copies.begin(f.path))
        assertFalse(copies.begin(f.path))
        copies.end(f.path)
        assertTrue(copies.begin(f.path))
    }

    /** PN-6, PN-8 : ce qui a été mis de côté ne part pas dans une sauvegarde. */
    @Test fun whatWasPutAsideIsNotSaved() {
        for (n in listOf("flux.db.abimee", "flux.db.abimee-2-wal", "dht-index.db.a-reparer", "flux.db.a-vider", "stats.json.illisible-12")) {
            assertTrue(n, Backups.DAMAGED.containsMatchIn(n))
        }
        assertFalse(Backups.DAMAGED.containsMatchIn("stats.json"))
    }

    /** PN-10 : la boucle du service compte le temps depuis l'allumage : un changement de date ne l'arrête plus. */
    @Test fun theServiceLoopIgnoresTheDate() {
        val loop = SourcesDuDepot.fichiers().first { it.name == "TransferService.kt" }.readText()
            .substringAfter("var lastRetry").substringBefore("override fun onStartCommand")
        assertTrue("elapsedRealtime" in loop)
        assertFalse("currentTimeMillis" in loop)
    }

    /** PN-21: one crash counts once, even when its report could not be written and Android lists it again. */
    @Test fun oneCrashCountsOnce() {
        val day = fr.lillite.partage.core.CrashStreak.FORGOTTEN_MS
        assertTrue(CrashReports.isNew(at = 5_000, counted = 4_000, now = 6_000))
        assertFalse(CrashReports.isNew(at = 5_000, counted = 5_000, now = 6_000))
        assertFalse("une vieille sortie", CrashReports.isNew(at = 5_000, counted = 0, now = 5_000 + day))
    }

    /** PN-21: the app lock asks its question only from a FragmentActivity; elsewhere its page never opens. */
    @Test fun theRescuePageCanBeUnlocked() {
        assertTrue(androidx.fragment.app.FragmentActivity::class.java.isAssignableFrom(fr.lillite.partage.RescueActivity::class.java))
    }

    /** PN-21: « Redémarrer sans les réseaux » keeps them stopped, whatever the settings say. */
    @Test fun withoutTheNetworksMeansNoStartOnOpen() {
        val s = freshSettings().copy(startOnOpen = true, onboardingDone = true, bittorrent = true)
        assertTrue(startsOnOpen(s, StartMode.NORMAL))
        assertTrue(startsOnOpen(s, StartMode.CAREFUL))
        assertFalse(startsOnOpen(s, StartMode.OFFLINE))
        assertFalse(startsOnOpen(s.copy(onboardingDone = false), StartMode.NORMAL))
    }

    @Test fun whatABackupLacksIsSaidShortly() {
        assertEquals("a.json, b.bin", fr.lillite.partage.automation.Backups.lacks(listOf("x/a.json", "b.bin")))
        assertEquals("1, 2, 3, 4… (6)", fr.lillite.partage.automation.Backups.lacks((1..6).map { "$it" }))
    }

    /** PN-21: the engines opened for the rescue backup do no work of their own. */
    @Test fun theRescueEnginesStayQuiet() {
        var ran = false
        val job = fr.lillite.partage.engineScope(rescue = true).launch { ran = true }
        kotlinx.coroutines.runBlocking { job.join() }
        assertFalse(ran)
        kotlinx.coroutines.runBlocking { fr.lillite.partage.engineScope(rescue = false).launch { ran = true }.join() }
        assertTrue(ran)
    }

    /** CM-3: a rule that shares a folder never shares the personal documents it already held. */
    @Test fun aRuleKeepsPersonalDocumentsPrivate() {
        val e = fr.lillite.partage.EmuleSettings()
        assertEquals(listOf("d"), fr.lillite.partage.automation.sharedByRule(e, "d", personal = true).shareHeld)
        assertEquals(emptyList<String>(), fr.lillite.partage.automation.sharedByRule(e, "d", personal = false).shareHeld)
        assertEquals(emptyList<String>(), fr.lillite.partage.automation.sharedByRule(e.copy(shareWhole = listOf("d")), "d", personal = true).shareHeld)
    }

    /** PN-21: what counts in the crashes in a row; the phone or the user stopping the app never does. */
    @Test fun runsThatEndedBadly() {
        assertTrue(CrashReports.isFailure(ApplicationExitInfo.REASON_CRASH, 0, null))
        assertTrue(CrashReports.isFailure(ApplicationExitInfo.REASON_CRASH_NATIVE, 0, null))
        assertTrue(CrashReports.isFailure(ApplicationExitInfo.REASON_ANR, 0, null))
        assertTrue(CrashReports.isFailure(ApplicationExitInfo.REASON_OTHER, 0, "MemoryLimiter:AnonSwap"))
        listOf(ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXIT_SELF, ApplicationExitInfo.REASON_OTHER)
            .forEach { assertFalse(CrashReports.isFailure(it, 0, null)) }
        assertFalse(CrashReports.isFailure(ApplicationExitInfo.REASON_SIGNALED, 9, null))
    }

    /** Android refusing a start from the background (after an update) is no crash, which would count for the rescue page. */
    @Test fun aStartRefusedInTheBackgroundIsNoCrash() {
        assertFalse(TransferService.allowed { throw IllegalStateException("startForegroundService() not allowed") })
        assertTrue(TransferService.allowed { })
        val source = SourcesDuDepot.fichiers().first { it.name == "TransferService.kt" }.readText()
        // every start of the service goes through it
        Regex("startForeground(Service)?\\(").findAll(source).forEach { m ->
            val before = source.substring(maxOf(0, m.range.first - 260), m.range.first)
            assertTrue(before.takeLast(80), "allowed {" in before)
        }
    }
}
