package fr.lillite.partage.search.notify

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** LE-46, LE-50, LE-51: chosen events, gathered for 60 s, never private, sent without blocking, 3 tries at most. */
@OptIn(ExperimentalCoroutinesApi::class)
class NotifyRulesTest {
    private val sched = StandardTestDispatcher()
    private val scope = TestScope(sched)

    @Test fun le46OneMessagePerMinuteOnlyTheChosenKinds() {
        val got = ArrayList<String>()
        val hub = NotifyHub(scope, { NotifyRules(setOf(NotifyKind.FINISHED, NotifyKind.WEB_LOGIN), names = true) }, { listOf("t" to NotifyChannel { m -> got += m }) })
        hub.post(NotifyEvent(NotifyKind.FINISHED, "Ubuntu"))
        hub.post(NotifyEvent(NotifyKind.ADDED, "pas choisi"))
        repeat(3) { hub.post(NotifyEvent(NotifyKind.FINISHED, "Debian")) }
        hub.post(NotifyEvent(NotifyKind.WEB_LOGIN, detail = "192.168.1.20"))
        scope.advanceTimeBy(59_000)
        scope.runCurrent()
        assertTrue("rien avant la minute", got.isEmpty())
        scope.advanceTimeBy(2_000)
        scope.runCurrent()
        assertEquals(1, got.size)
        val m = got.single()
        assertTrue(m, m.contains("Ubuntu") && m.contains("Debian") && m.contains("×3") && m.contains("192.168.1.20"))
        assertFalse(m.contains("pas choisi"))
    }

    @Test fun le51NamesOnlyWhenTickedNeverATrackerNorAPasskey() {
        val e = NotifyEvent(NotifyKind.TRACKER_DOWN, "Film udp://tracker.prive.example:80/a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4/announce", "passkey=0123456789abcdef0123456789abcdef")
        val without = NotifyText.line(e, NotifyRules(names = false))
        assertFalse(without, without.contains("Film"))
        val with = NotifyText.line(e, NotifyRules(names = true))
        assertTrue(with, with.contains("Film"))
        assertFalse(with, with.contains("tracker.prive") || with.contains("0123456789abcdef") || with.contains("a1b2c3d4e5f6"))
    }

    @Test fun le50NeverBlocksThreeTriesAtMostEachSaid() {
        var tries = 0
        val failures = ArrayList<Int>()
        val hub = NotifyHub(
            scope,
            { NotifyRules() },
            {
                listOf(
                    "mail" to NotifyChannel {
                        tries++
                        throw IOException("serveur absent")
                    },
                )
            },
            onFailure = { _, attempt, _ -> failures += attempt },
        )
        // post() returns at once, whatever the channel does
        hub.post(NotifyEvent(NotifyKind.ADDED))
        assertEquals(0, tries)
        scope.advanceTimeBy(61_000)
        scope.runCurrent()
        assertEquals(1, tries)
        scope.advanceTimeBy(60_000 + 300_000 + 1_000)
        scope.runCurrent()
        assertEquals(3, tries)
        assertEquals(listOf(1, 2, 3), failures)
        scope.advanceTimeBy(3_600_000)
        scope.runCurrent()
        assertEquals("pas de quatrième essai", 3, tries)
    }

    @Test fun nothingGatheredWithoutAChannel() {
        var asked = 0
        val hub = NotifyHub(scope, { NotifyRules() }, { emptyList<Pair<String, NotifyChannel>>().also { asked++ } })
        hub.post(NotifyEvent(NotifyKind.ADDED))
        scope.advanceTimeBy(120_000)
        scope.runCurrent()
        assertEquals(1, asked)
    }
}

/** LE-46: added, finished and error each said once; nothing at the first look. */
class TransferWatchTest {
    private fun t(k: String, done: Boolean = false, error: Boolean = false) = TransferWatch.Seen(k, "nom $k", done, error)

    @Test fun eachChangeOnceNothingAtStart() {
        val w = TransferWatch()
        assertTrue(w.update(listOf(t("a"), t("b", done = true))).isEmpty())
        assertEquals(listOf(NotifyKind.ADDED), w.update(listOf(t("a"), t("b", done = true), t("c"))).map { it.kind })
        assertEquals(listOf(NotifyKind.FINISHED), w.update(listOf(t("a", done = true), t("b", done = true), t("c"))).map { it.kind })
        assertTrue(w.update(listOf(t("a", done = true), t("b", done = true), t("c"))).isEmpty())
        assertEquals(listOf(NotifyKind.ERROR), w.update(listOf(t("a", done = true), t("c", error = true))).map { it.kind })
        assertTrue(w.update(listOf(t("a", done = true), t("c", error = true))).isEmpty())
    }

    @Test fun badStatesOnceUntilBack() {
        val o = OnceUntilBack<String>()
        assertTrue(o.bad("disque", true))
        assertFalse(o.bad("disque", true))
        assertFalse(o.bad("disque", false))
        assertTrue(o.bad("disque", true))
    }
}
