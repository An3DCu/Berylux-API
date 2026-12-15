package com.anadcurukovic.berylux.api.stats

import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The app's `GameDayTest` for the day itself, then the start hour in force, worked out by hand. */
class GameDayTest {
    private val sarajevo = ZoneId.of("Europe/Sarajevo")
    private val newYork = ZoneId.of("America/New_York")

    private fun day(instant: String, zone: ZoneId = sarajevo, startHour: Int = 4) =
        GameDay.of(Instant.parse(instant), zone, startHour)

    @Test
    fun `a minute before 4 AM still belongs to the day before`() {
        // 02:59 UTC is 03:59 in Sarajevo in November (UTC+1).
        assertEquals(LocalDate.of(2026, 11, 5), day("2026-11-06T02:59:00Z"))
    }

    @Test
    fun `the new day starts at 4 AM`() {
        assertEquals(LocalDate.of(2026, 11, 6), day("2026-11-06T03:00:00Z"))
    }

    @Test
    fun `with a start hour of 0 the day starts at midnight`() {
        // 22:59 UTC is 23:59 local, 23:30 UTC is 00:30 the next local day.
        assertEquals(LocalDate.of(2026, 11, 5), day("2026-11-05T22:59:00Z", startHour = 0))
        assertEquals(LocalDate.of(2026, 11, 6), day("2026-11-05T23:30:00Z", startHour = 0))
    }

    @Test
    fun `the day the clocks go forward is 23 hours long`() {
        // On 29 March 2026 Sarajevo jumps from 02:00 to 03:00 (UTC+1 to UTC+2) at 01:00 UTC.
        // 28 March starts at 04:00 UTC+1 (03:00 UTC) and ends at 04:00 UTC+2 (02:00 UTC on the 29th).
        assertEquals(LocalDate.of(2026, 3, 28), day("2026-03-28T03:00:00Z"))
        assertEquals(LocalDate.of(2026, 3, 28), day("2026-03-29T01:30:00Z")) // 03:30 local
        assertEquals(LocalDate.of(2026, 3, 28), day("2026-03-29T01:59:00Z")) // 03:59 local
        assertEquals(LocalDate.of(2026, 3, 29), day("2026-03-29T02:00:00Z")) // 04:00 local
    }

    @Test
    fun `the day the clocks go back is 25 hours long`() {
        // On 25 October 2026 Sarajevo goes from 03:00 back to 02:00 (UTC+2 to UTC+1) at 01:00 UTC.
        // 24 October starts at 04:00 UTC+2 (02:00 UTC) and ends at 04:00 UTC+1 (03:00 UTC on the 25th).
        assertEquals(LocalDate.of(2026, 10, 24), day("2026-10-24T02:00:00Z"))
        assertEquals(LocalDate.of(2026, 10, 24), day("2026-10-25T00:30:00Z")) // 02:30 summer time
        assertEquals(LocalDate.of(2026, 10, 24), day("2026-10-25T02:30:00Z")) // 03:30 winter time
        assertEquals(LocalDate.of(2026, 10, 25), day("2026-10-25T03:00:00Z")) // 04:00 winter time
    }

    @Test
    fun `the day follows the player's zone`() {
        // 23:00 in Sarajevo on the 5th, then 10:00 in New York (UTC-5) on the 6th.
        assertEquals(LocalDate.of(2026, 11, 5), day("2026-11-05T22:00:00Z", zone = sarajevo))
        assertEquals(LocalDate.of(2026, 11, 6), day("2026-11-06T15:00:00Z", zone = newYork))
    }

    @Test
    fun `a start hour outside 0 to 23 is refused`() {
        assertFailsWith<IllegalArgumentException> { day("2026-11-06T03:00:00Z", startHour = 24) }
        assertFailsWith<IllegalArgumentException> { day("2026-11-06T03:00:00Z", startHour = -1) }
    }

    @Test
    fun `a waiting start hour takes over at its moment, not before`() {
        // 4 AM now, 6 AM from 04:00 Sarajevo on 10 November, 03:00 UTC.
        val from = Instant.parse("2026-11-10T03:00:00Z")
        assertEquals(4, GameDay.startHourAt(Instant.parse("2026-11-10T02:59:59Z"), 4, 6, from))
        assertEquals(6, GameDay.startHourAt(from, 4, 6, from))
        assertEquals(4, GameDay.startHourAt(from, 4, null, null))
        // 05:00 Sarajevo on the 10th: with 6 AM in force it's still the 9th's game day.
        assertEquals(LocalDate.of(2026, 11, 9), day("2026-11-10T04:00:00Z", startHour = 6))
    }
}
