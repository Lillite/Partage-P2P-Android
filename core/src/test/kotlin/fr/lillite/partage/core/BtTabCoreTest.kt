package fr.lillite.partage.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** Lot 1a of the BitTorrent tab: graphs (LA-8), volumes (LA-10) and units (LA-21). */
class BtTabCoreTest {
    @After
    fun reset() { Format.sizeUnits = Format.Units.CLASSIC; Format.bitRates = false }

    @Test
    fun la8PointsAreAveragesPerStep() {
        val h = MetricHistory(listOf("a", "b"))
        val t0 = 1_000_000_000L * 10 // aligned on 10 s
        h.add(t0, listOf(10, 100))
        h.add(t0 + 5_000, listOf(30, 300))
        h.add(t0 + 10_000, listOf(50, 500)) // next 10 s point
        val hour = h.series(MetricHistory.Period.HOUR, t0 + 10_000)
        assertEquals(2, hour.size)
        assertEquals(listOf(20L, 200L), hour[0].v)
        assertEquals(listOf(50L, 500L), hour[1].v) // point being filled
        assertEquals(listOf(20L, 50L), h.values(hour, "a"))
        // the day groups all three samples in one 4-minute point
        assertEquals(1, h.series(MetricHistory.Period.DAY, t0 + 10_000).size)
    }

    @Test
    fun la8OldPointsLeaveAndAStopIsAGap() {
        val h = MetricHistory(listOf("a"))
        val t0 = 3_600_000L * 1000
        repeat(400) { h.add(t0 + it * 10_000L, listOf(it.toLong())) }
        val hour = h.series(MetricHistory.Period.HOUR, t0 + 399 * 10_000L)
        assertTrue(hour.size <= 361)
        assertEquals(399L, hour.last().v[0])
        // two hours without samples: the hour view is empty, no invented value
        assertEquals(0, h.series(MetricHistory.Period.HOUR, t0 + 399 * 10_000L + 7_200_000L).size)
    }

    @Test
    fun la8GraphsSurviveARestart() {
        val h = MetricHistory(listOf("a"))
        val t0 = 1_000_000_000L * 10
        h.add(t0, listOf(7)); h.add(t0 + 10_000, listOf(9))
        val back = MetricHistory(listOf("a")).apply { load(h.toJson()) }
        assertEquals(h.series(MetricHistory.Period.HOUR, t0 + 10_000), back.series(MetricHistory.Period.HOUR, t0 + 10_000))
        // a file written for other measures, or damaged, starts empty instead of mixing values
        assertEquals(0, MetricHistory(listOf("x")).apply { load(h.toJson()) }.series(MetricHistory.Period.HOUR, t0 + 10_000).size)
        assertEquals(0, MetricHistory(listOf("a")).apply { load("{pas du json") }.series(MetricHistory.Period.HOUR, t0).size)
    }

    @Test
    fun la10VolumesPerDayAndMonthWifiAndMobile() {
        val utc = TimeZone.getTimeZone("UTC")
        val book = VolumeBook(days = 2, months = 2) { utc }
        val dec10 = 1_796_904_000_000L // 2026-12-10 12:00 UTC
        assertEquals("2026-12-10" to "2026-12", book.keys(dec10))
        book.add(dec10, 100, 10, mobile = false)
        book.add(dec10, 50, 5, mobile = true)
        book.add(dec10 + 86_400_000L, 1, 1, mobile = false)
        book.add(dec10 + 2 * 86_400_000L, 2, 2, mobile = false)
        book.add(dec10, 0, 0, mobile = false) // nothing exchanged: nothing written
        val days = book.days()
        assertEquals(listOf("2026-12-12", "2026-12-11"), days.map { it.first }) // only the last 2 days kept
        val month = book.months().single { it.first == "2026-12" }.second
        assertEquals(153L, month.totalDown)
        assertEquals(50L, month.downMobile)
        assertEquals(18L, month.totalUp)
        val back = VolumeBook(days = 2, months = 2) { utc }.apply { load(book.toJson()) }
        assertEquals(book.days(), back.days())
        assertEquals(book.months(), back.months())
    }

    /** VT-T15: the mobile data beside the Wi-Fi is written as mobile data, and never makes the Wi-Fi go back. */
    @Test
    fun volumesKeepBothNetworksUsedTogetherApart() {
        val book = VolumeBook()
        book.addBoth(0, 1_000, 100, mobile = false, besideDown = 400, besideUp = 120)
        val day = book.days().single().second
        assertEquals(VolumeBook.Volume(600, 0, 400, 120), day)
        book.addBoth(0, 50, 5, mobile = true, besideDown = 0, besideUp = 0)
        assertEquals(VolumeBook.Volume(600, 0, 450, 125), book.days().single().second)
        // the mobile bytes of the last reading come a moment late: taken back from the Wi-Fi, once
        val late = VolumeBook()
        late.addBoth(0, 500, 0, mobile = false, besideDown = 0, besideUp = 0)
        late.addBoth(0, 0, 0, mobile = false, besideDown = 200, besideUp = 0)
        late.addBoth(0, 1_000, 0, mobile = false, besideDown = 0, besideUp = 0)
        late.addBoth(0, 1_000, 0, mobile = false, besideDown = 0, besideUp = 0)
        assertEquals(VolumeBook.Volume(2_300, 0, 200, 0), late.days().single().second)
    }

    @Test
    fun la21UnitsAndBitRates() {
        assertEquals("1,5 Ko", Format.size(1536))
        assertEquals("1,5 Kio", Format.size(1536, Format.Units.IEC))
        assertEquals("1,5 ko", Format.size(1500, Format.Units.SI))
        assertEquals("512 o", Format.size(512, Format.Units.SI))
        Format.sizeUnits = Format.Units.IEC
        assertEquals("2,0 Mio", Format.size(2L * 1024 * 1024))
        assertEquals("2,0 Mio/s", Format.rate(2L * 1024 * 1024))
        Format.bitRates = true
        assertEquals("8,0 Mbit/s", Format.rate(1_000_000))
        assertEquals("800 bit/s", Format.rate(100))
    }
}
