package fr.lillite.partage.diag

import fr.lillite.partage.TransferService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PF-G3: time the locks are held; PF-G1: widgets drawn only for a screen that is on; PF-G2, PF-G5. */
class LocksTest {
    @Test
    fun heldTimeAddsEachHoldAndTheCurrentOne() {
        var t = 0L
        val h = HeldTime { t }
        h.held(false)
        assertEquals(0L, h.totalMs())
        h.held(true)
        t = 90_000
        h.held(true) // told again while held: one hold
        t = 120_000
        h.held(false)
        t = 200_000
        h.held(true)
        t = 230_000
        assertEquals(150_000L, h.totalMs())
        assertEquals("2 min en 2 fois, tenu en ce moment depuis 30 s", h.describe())
        assertEquals("1 h 5 min", HeldTime.minutes(3_900_000))
    }

    @Test
    fun widgetsOnlyForAScreenThatIsOn() {
        val p = TransferService.WidgetPace
        assertFalse(p.due(100_000, 0, 10_000, screenOn = false, wasOn = false))
        assertFalse(p.due(100_000, 0, 10_000, screenOn = false, wasOn = true))
        // the screen just came on: at once, even 1 s after the last drawing
        assertTrue(p.due(1_000, 0, 10_000, screenOn = true, wasOn = false))
        assertFalse(p.due(5_000, 0, 10_000, screenOn = true, wasOn = true))
        assertTrue(p.due(10_000, 0, 10_000, screenOn = true, wasOn = true))
    }

    @Test
    fun notificationPostedAgainOnlyWhenWhatItShowsChanges() {
        val p = TransferService.WidgetPace
        assertEquals(p.notificationKey("2 en cours", true, false, 50), p.notificationKey("2 en cours", true, false, 50))
        // switching eMule's rates relabels the button even when the text stays the same
        assertTrue(p.notificationKey("2 en cours", true, false, 50) != p.notificationKey("2 en cours", true, true, 50))
        assertTrue(p.notificationKey("2 en cours", true, true, 50) != p.notificationKey("2 en cours", true, true, 30))
        assertEquals("2 en cours", p.notificationKey("2 en cours", false, true, 30))
    }

    @Test
    fun serviceLoopKeepsItsPace() {
        val p = TransferService.WidgetPace
        assertEquals(2_000L, p.loopPause(busy = true, screenOn = false))
        assertEquals(2_000L, p.loopPause(busy = false, screenOn = true))
        assertEquals(60_000L, p.loopPause(busy = false, screenOn = false))
    }
}
