package com.anadcurukovic.berylux.api.board

import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals

/** Every number worked out by hand: Easy 10, Medium 25, Hard 50, the daily case 1.5 times, half up. */
class BoardRulesTest {
    private val monday = LocalDate.of(2031, 3, 10)

    private fun close(minute: Int, difficulty: String? = "HARD", daily: Boolean = false, day: LocalDate = monday) =
        BoardClose(day, Instant.parse("2031-03-10T10:00:00Z").plusSeconds(60L * minute), difficulty, daily)

    @Test
    fun `the first 5 closes of a game day count, with one daily case among them`() {
        // Two Hard daily cases, then five Hard: 75, 50 (the second daily at its base), 50, 50, 50.
        val closes = listOf(close(0, daily = true), close(1, daily = true)) + (2..6).map { close(it) }

        val score = BoardRules.score(closes)

        assertEquals(275, score.lux)
        // The fifth close, at minute 4, was the last to count.
        assertEquals(Instant.parse("2031-03-10T10:04:00Z"), score.reachedAt)
    }

    @Test
    fun `own challenges take a day's places and give nothing`() {
        val closes = (0..4).map { close(it, difficulty = null) } + close(5)

        assertEquals(WeekScore(0, null), BoardRules.score(closes))
    }

    @Test
    fun `each game day has its own 5`() {
        val tuesday = monday.plusDays(1)
        val closes = (0..5).map { close(it, difficulty = "EASY") } + (0..5).map { close(it, "EASY", day = tuesday) }

        // 5 Easy a day, twice.
        assertEquals(100, BoardRules.score(closes).lux)
    }

    @Test
    fun `most Lux first, a tie to whoever got there first, and everyone at 0 below`() {
        val reachedLater = Contender(UUID(0, 1), "Later", 1, WeekScore(20, Instant.parse("2031-03-10T11:00:00Z")))
        val reachedEarlier = Contender(UUID(0, 2), "Earlier", 2, WeekScore(20, Instant.parse("2031-03-10T10:30:00Z")))
        val most = Contender(UUID(0, 3), "Most", 3, WeekScore(50, Instant.parse("2031-03-12T10:00:00Z")))
        val zeroB = Contender(UUID(0, 5), "Zero B", 5, WeekScore(0, null))
        val zeroA = Contender(UUID(0, 4), "Zero A", 4, WeekScore(0, null))

        val ranked = BoardRules.rank(listOf(zeroB, reachedLater, zeroA, most, reachedEarlier))

        assertEquals(listOf("Most", "Earlier", "Later", "Zero A", "Zero B"), ranked.map { it.name })
    }
}
