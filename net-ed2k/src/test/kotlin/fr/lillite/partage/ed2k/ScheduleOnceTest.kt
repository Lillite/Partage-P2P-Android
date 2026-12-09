package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class ScheduleOnceTest {
    @Test fun oneTimeRuleOnlyOnItsDateAndPastMidnight() {
        val r = ScheduleRule(name = "Match", startMinute = 22 * 60, endMinute = 2 * 60, pause = true, date = LocalDate.of(2026, 12, 24))
        assertTrue(r.matches(LocalDateTime.of(2026, 12, 24, 23, 0)))
        assertTrue(r.matches(LocalDateTime.of(2026, 12, 25, 1, 0)))
        assertFalse(r.matches(LocalDateTime.of(2026, 12, 25, 23, 0)))
        assertFalse(r.matches(LocalDateTime.of(2026, 12, 31, 23, 0)))
        assertEquals(r, Schedule.decode(Schedule.encode(r)))
        // old lines (10 fields) still read, as weekly rules
        assertEquals(null, Schedule.decode("Nuit|1|127|1380|420|||||0")?.date)
    }
}
