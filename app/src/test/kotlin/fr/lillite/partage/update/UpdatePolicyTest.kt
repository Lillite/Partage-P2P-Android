package fr.lillite.partage.update

import fr.lillite.partage.update.Updater.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun windowOpensForANewVersion() = assertTrue(UpdatePolicy.windowShown(available, false, false, all, null))

    @Test fun laterClosesIt() = assertFalse(UpdatePolicy.windowShown(available, true, false, all, null))

    @Test fun ignoredVersionStaysClosedButTheNextOpensIt() {
        assertFalse(UpdatePolicy.windowShown(available, false, false, ignored, null))
        val next = State.Available(r.copy(tag = "v0.1.0-build.301"), a, emptyList())
        assertTrue(UpdatePolicy.windowShown(next, false, false, ignored, null))
    }

    @Test fun progressShowsWhenStartedFromTheWindowOrForTheOfferedVersion() {
        val dl = State.Downloading(r, 1, 2)
        assertTrue(UpdatePolicy.windowShown(dl, false, true, ignored, null))
        assertTrue(UpdatePolicy.windowShown(State.Ready(r, File("x")), false, false, all, r.tag))
        assertTrue(UpdatePolicy.windowShown(State.Installing, false, false, all, r.tag))
        assertFalse(UpdatePolicy.windowShown(dl, false, false, ignored, r.tag))
        assertFalse(UpdatePolicy.windowShown(dl, false, false, all, null))
    }

    @Test fun failuresOnlyWhenStartedFromTheWindow() {
        assertTrue(UpdatePolicy.windowShown(State.Failed("x"), false, true, all, r.tag))
        assertFalse(UpdatePolicy.windowShown(State.Failed("x"), false, false, all, r.tag))
    }

    @Test fun nothingToShowWhenUpToDateOrChecking() {
        listOf(State.Idle, State.Checking, State.UpToDate("1")).forEach { assertFalse(UpdatePolicy.windowShown(it, false, true, all, r.tag)) }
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

    @Test fun installOnlyWhenReadyAndAllowed() {
        val ready = State.Ready(r, File("x"))
        assertTrue(UpdatePolicy.installNow(ready, true))
        assertFalse(UpdatePolicy.installNow(ready, false))
        assertFalse(UpdatePolicy.installNow(State.Failed("x"), true))
    }
}
