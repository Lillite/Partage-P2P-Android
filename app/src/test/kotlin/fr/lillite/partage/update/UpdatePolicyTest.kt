package fr.lillite.partage.update

import fr.lillite.partage.update.Updater.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UpdatePolicyTest {
    private val r = Updater.Release(tag = "v0.1.0-build.300")
    private val a = Updater.Asset(name = "Partage-arm64-v8a.apk", url = "https://example.invalid/a.apk")
    private val available = State.Available(r, a, emptyList())
    private val all: (String) -> Boolean = { true }
    private val ignored: (String) -> Boolean = { it != r.tag }

    private fun shown(
        st: State, closed: Boolean = false, hidden: Boolean = false, fromWindow: Boolean = false,
        offered: (String) -> Boolean = all, last: String? = null, canInstall: Boolean = true,
    ) = UpdatePolicy.windowShown(st, closed, hidden, fromWindow, offered, last, canInstall)

    @Test fun windowOpensForANewVersion() = assertTrue(shown(available))

    @Test fun laterClosesIt() = assertFalse(shown(available, closed = true))

    @Test fun ignoredVersionStaysClosedButTheNextOpensIt() {
        assertFalse(shown(available, offered = ignored))
        val next = State.Available(r.copy(tag = "v0.1.0-build.301"), a, emptyList())
        assertTrue(shown(next, offered = ignored))
    }

    @Test fun progressShowsWhenStartedFromTheWindowOrForTheOfferedVersion() {
        val dl = State.Downloading(r, 1, 2)
        assertTrue(shown(dl, fromWindow = true, offered = ignored))
        // The automatic Wi-Fi download: shown from its own release, even if the window never saw « Available ».
        assertTrue(shown(dl))
        assertTrue(shown(State.Ready(r, File("x"))))
        assertTrue(shown(State.Installing, last = r.tag))
        assertFalse(shown(dl, offered = ignored))
        assertFalse(shown(State.Installing))
    }

    @Test fun hiddenDuringProgressButBackWhenItNeedsTheUser() {
        assertFalse(shown(State.Downloading(r, 1, 2), hidden = true, fromWindow = true))
        assertFalse(shown(State.Installing, hidden = true, fromWindow = true))
        assertFalse(shown(State.Ready(r, File("x")), hidden = true, fromWindow = true, canInstall = true))
        assertTrue(shown(State.Ready(r, File("x")), hidden = true, fromWindow = true, canInstall = false))
        assertTrue(shown(State.Failed("x"), hidden = true, fromWindow = true))
    }

    @Test fun withoutAPublishedChecksumTheUserDecides() {
        val unchecked = State.Ready(r, File("x"), checked = false)
        assertFalse(UpdatePolicy.installNow(unchecked, canInstall = true))
        assertTrue(UpdatePolicy.installNow(State.Ready(r, File("x")), canInstall = true))
        // the window comes back to say so, even hidden during the download
        assertTrue(shown(unchecked, hidden = true, fromWindow = true, canInstall = true))
    }

    @Test fun anUnreadableChecksumIsNeverTakenForAMissingOne() {
        val sha = "0123456789abcdef".repeat(4)
        assertEquals(sha, UpdatePolicy.sha256("sha256:" + sha.uppercase()))
        listOf(null, "", " ").forEach { assertNull(it, UpdatePolicy.sha256(it)) }
        listOf("sha256:", "sha256:abc", "sha512:$sha").forEach {
            assertNotEquals(it, null, UpdatePolicy.sha256(it))
            assertNotEquals(it, sha, UpdatePolicy.sha256(it))
        }
    }

    @Test fun failuresOnlyWhenStartedFromTheWindow() {
        assertTrue(shown(State.Failed("x"), fromWindow = true))
        assertFalse(shown(State.Failed("x")))
    }

    @Test fun nothingToShowWhenUpToDateOrChecking() {
        listOf(State.Idle, State.Checking, State.UpToDate("1")).forEach { assertFalse(shown(it, fromWindow = true, last = r.tag)) }
    }

    @Test fun checkOnOpeningOnlyWhenAllowedAndUseful() {
        assertTrue(UpdatePolicy.checkOnOpen(enabled = true, dailyCheck = true, idle = true, due = true, announced = false))
        assertTrue(UpdatePolicy.checkOnOpen(enabled = true, dailyCheck = true, idle = true, due = false, announced = true))
        assertFalse(UpdatePolicy.checkOnOpen(enabled = true, dailyCheck = true, idle = true, due = false, announced = false))
        assertFalse(UpdatePolicy.checkOnOpen(enabled = false, dailyCheck = true, idle = true, due = true, announced = true))
        assertFalse(UpdatePolicy.checkOnOpen(enabled = true, dailyCheck = false, idle = true, due = true, announced = true))
        assertFalse(UpdatePolicy.checkOnOpen(enabled = true, dailyCheck = true, idle = false, due = true, announced = true))
    }

    @Test fun announcedVersionNoLongerCountsOnceInstalled() {
        assertTrue(UpdatePolicy.announcedNewer("v0.1.0-build.300", 1299))
        assertFalse(UpdatePolicy.announcedNewer("v0.1.0-build.300", 1300))
        assertFalse(UpdatePolicy.announcedNewer(null, 1000))
        assertFalse(UpdatePolicy.announcedNewer("v1.0.0", 1000))
    }

    @Test fun versionCodeFromTag() {
        assertEquals(1300L, UpdatePolicy.versionCode("v0.1.0-build.300"))
        assertNull(UpdatePolicy.versionCode("v1.0.0"))
    }

    /** RL-2 : étiquettes sur 5 chiffres (build.00460) et anciennes étiquettes (build.94) : même nombre, comparaison numérique. */
    @Test fun versionCodeFromPaddedTag() {
        assertEquals(1094L, UpdatePolicy.versionCode("v1.0.0-alpha1-build.00094"))
        assertEquals(1094L, UpdatePolicy.versionCode("v1.0.0-alpha1-build.94"))
        assertEquals(1460L, UpdatePolicy.versionCode("v1.0.0-alpha1-build.00460"))
        assertEquals(100_999L, UpdatePolicy.versionCode("v1.0.0-alpha1-build.99999"))
        // Un APK installé depuis l'ancienne build 452 voit la build 00460 comme plus récente, et pas la 00094.
        assertTrue(UpdatePolicy.announcedNewer("v1.0.0-alpha1-build.00460", 1452))
        assertFalse(UpdatePolicy.announcedNewer("v1.0.0-alpha1-build.00094", 1452))
        assertTrue(UpdatePolicy.versionCode("v1.0.0-alpha1-build.00452")!! > UpdatePolicy.versionCode("v1.0.0-alpha1-build.94")!!)
    }

    private fun rel(tag: String, pre: Boolean = true) = Updater.Release(tag = tag, prerelease = pre)

    /** RL-33: the final version keeps its build number, so every phone already equipped is offered it. */
    @Test fun theFinalVersionIsOfferedToThePhonesAlreadyEquipped() {
        val stable = rel("v1.0.0-build.02400", pre = false)
        val recent = listOf(rel("v1.0.0-alpha1-build.02399"), stable, rel("v1.0.0-alpha1-build.02301"))
        assertEquals(stable, UpdatePolicy.newest(recent, null, testVersions = true))
        assertEquals(stable, UpdatePolicy.newest(recent, stable, testVersions = false))
        assertTrue(UpdatePolicy.announcedNewer(stable.tag, 3301))
    }

    /** RL-35: many test versions later, the stable one is out of the recent page and still offered. */
    @Test fun stableVersionFoundBehindManyTestVersions() {
        val stable = rel("v1.0.1-build.02500", pre = false)
        val recent = (2501..2520).map { rel("v1.1.0-alpha1-build.0$it") }
        assertEquals(stable, UpdatePolicy.newest(recent, stable, testVersions = false))
        assertEquals("v1.1.0-alpha1-build.02520", UpdatePolicy.newest(recent, null, testVersions = true)?.tag)
        assertNull(UpdatePolicy.newest(recent, null, testVersions = false))
        assertNull(UpdatePolicy.newest(listOf(rel("v0.3.3", pre = false)), null, testVersions = false))
    }

    /** RL-36: stable versions only for a new installation of a final version; nothing changes for the others. */
    @Test fun newInstallationsOfAFinalVersionGetStableOnes() {
        val final = fr.lillite.partage.freshSettings(finalVersion = true)
        assertFalse(final.preReleases)
        assertTrue(final.testVersionsUntilStable)
        val test = fr.lillite.partage.freshSettings(finalVersion = false)
        assertTrue(test.preReleases)
        assertFalse(test.testVersionsUntilStable)
        // Settings saved by an earlier version, with nothing written about it: test versions as before.
        val before = kotlinx.serialization.json.Json.decodeFromString(fr.lillite.partage.UserSettings.serializer(), "{}")
        assertTrue(before.preReleases)
        assertFalse(before.testVersionsUntilStable)
    }

    /** RL-36: before 1.0.0 is published, whoever installs its candidate keeps getting the next ones. */
    @Test fun aCandidateWaitsForItsStableVersion() {
        assertTrue(UpdatePolicy.waitsForStable(null))
        assertTrue(UpdatePolicy.waitsForStable(rel("v0.3.3", pre = false)))
        assertFalse(UpdatePolicy.waitsForStable(rel("v1.0.0-build.02400", pre = false)))
    }

    /** Only what this update brings: neither a newer test version, nor what is already installed. */
    @Test fun fixesReadFromTheVersionsBrought() {
        val stable = rel("v1.0.1-build.02500", pre = false)
        val recent = listOf(rel("v1.1.0-alpha1-build.02510"), rel("v1.0.1-build.02499"), rel("v1.0.0-build.02400"))
        assertEquals(listOf("v1.0.1-build.02499", stable.tag), UpdatePolicy.brought(recent, stable, 3400).map { it.tag })
        assertEquals(1, UpdatePolicy.brought(listOf(stable), stable, 3400).size)
    }

    @Test fun extensionTakenFromTheVersionsTheUserAcceptsFirst() {
        val stable = rel("v1.0.0-build.02400", pre = false)
        val recent = listOf(rel("v1.1.0-alpha1-build.02410"), rel("v1.0.0-alpha1-build.02300"), stable)
        assertEquals(stable, UpdatePolicy.forExtension(recent, stable, testVersions = false).first())
        assertEquals("v1.1.0-alpha1-build.02410", UpdatePolicy.forExtension(recent, null, testVersions = true).first().tag)
        // Never left without one: the test versions come after.
        assertEquals(3, UpdatePolicy.forExtension(recent, stable, testVersions = false).size)
        // An extension newer than the stable version is never replaced by an older one: Android would refuse it.
        assertEquals(listOf("v1.1.0-alpha1-build.02410"), UpdatePolicy.forExtension(recent, stable, testVersions = false, installed = 3410).map { it.tag })
    }

    @Test fun installOnlyWhenReadyAndAllowed() {
        val ready = State.Ready(r, File("x"))
        assertTrue(UpdatePolicy.installNow(ready, true))
        assertFalse(UpdatePolicy.installNow(ready, false))
        assertFalse(UpdatePolicy.installNow(State.Failed("x"), true))
    }

    /** PF-A15: the optimized APK is the one taken; the debug one next to it never is. */
    @Test fun theUpdateTakesTheOptimizedApkNeverTheDebugOne() {
        fun asset(n: String) = Updater.Asset(name = n, url = "https://example.invalid/$n")
        val rel = Updater.Release(
            tag = "v1",
            assets = listOf(
                asset("PartageP2P-00500-arm64-v8a-debug.apk"), asset("PartageP2P-00500-universal-debug.apk"),
                asset("ExtensionRAR-00500.apk"), asset("PartageP2P-00500-arm64-v8a.apk"), asset("PartageP2P-00500-universal.apk"),
            ),
        )
        assertEquals("PartageP2P-00500-arm64-v8a.apk", Updater.chooseApk(rel, listOf("arm64-v8a", "armeabi-v7a"))?.name)
        assertEquals("PartageP2P-00500-universal.apk", Updater.chooseApk(rel, listOf("x86_64"))?.name)
        val debugOnly = rel.copy(assets = rel.assets.filter { it.name.endsWith("-debug.apk") })
        assertNull(Updater.chooseApk(debugOnly, listOf("arm64-v8a")))
    }
}
