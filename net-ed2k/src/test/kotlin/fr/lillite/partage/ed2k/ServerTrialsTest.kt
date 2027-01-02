package fr.lillite.partage.ed2k

import org.dkf.jed2k.exception.ErrorCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SV-37: what counts as a refusal, and for which server. */
class ServerTrialsTest {
    private var t = 1_800_000_000_000L
    private val rests = ServerRests(null)
    private val trials = ServerTrials(rests, { t }) { if (it == "nom:1") "9.9.9.9:1" else it }
    private val minute = 60_000L

    private fun slot(id: String, loggedIn: Boolean = true) =
        ServerSlot(ServerEntry(id, id.substringBefore(':'), id.substringAfter(':').toInt()), primary = false, since = t - 5_000, loggedIn = loggedIn)

    /** The link of [id] ends with [code], while another server still answers. */
    private fun close(id: String, code: ErrorCode, loggedIn: Boolean = true) {
        trials.failed(id)
        trials.closed(slot(id, loggedIn), code)
        t += 10_000
        trials.heardFrom("autre:1")
        trials.judge(emptyMap(), online = true)
    }

    @Test fun aServerThatResetsEachLoginIsLeftAloneLongerAndLonger() {
        var logins = 0
        repeat(8 * 24 * 60) {
            if (!trials.recentlyFailed("a:1") && trials.welcome("a:1")) {
                logins++
                close("a:1", ErrorCode.IO_EXCEPTION)
            }
            t += minute
        }
        assertTrue("$logins connexions en huit jours", logins == 7)
        assertTrue(rests["a:1"]!!.stopped)
    }

    @Test fun oneResetIsNotHeldAgainstTheServer() {
        close("a:1", ErrorCode.IO_EXCEPTION)
        assertEquals(0, rests["a:1"]!!.sure)
        trials.networkChanged()
        assertTrue(trials.welcome("a:1") || trials.recentlyFailed("a:1"))
        assertEquals(null, rests["a:1"])
    }

    @Test fun aRefusalIsSharedByTheNameAndTheAddress() {
        trials.message(slot("nom:1"), "You are banned")
        assertFalse(trials.welcome("9.9.9.9:1"))
        assertTrue(trials.welcome("8.8.8.8:1"))
        trials.forgive("9.9.9.9:1")
        assertTrue(trials.welcome("nom:1"))
        // five refusals in all, not five for each
        repeat(5) { close(if (it % 2 == 0) "nom:1" else "9.9.9.9:1", ErrorCode.END_OF_STREAM, loggedIn = false) }
        assertTrue(rests.all().single().stopped)
    }

    @Test fun aServerThatRefusedThenKeepsSilentStaysAtRest() {
        repeat(4) { rests.refused("a:1", RefusalKind.REFUSED, t) }
        val rest = rests.refused("a:1", RefusalKind.SILENT, t)
        assertFalse("plus un simple silence", rest.silent)
        // and a doubtful refusal does not shorten what was proven
        repeat(3) { rests.refused("b:2", RefusalKind.REFUSED, t) }
        assertTrue(rests.refused("b:2", RefusalKind.REFUSED, t, sure = false).resting(t + 23 * 60 * minute))
    }
}
