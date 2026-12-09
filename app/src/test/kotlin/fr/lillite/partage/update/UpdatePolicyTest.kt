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

    @Test fun installOnlyWhenReadyAndAllowed() {
        val ready = State.Ready(r, File("x"))
        assertTrue(UpdatePolicy.installNow(ready, true))
        assertFalse(UpdatePolicy.installNow(ready, false))
        assertFalse(UpdatePolicy.installNow(State.Failed("x"), true))
    }
}
