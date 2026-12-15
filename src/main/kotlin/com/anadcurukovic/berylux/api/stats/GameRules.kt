package com.anadcurukovic.berylux.api.stats

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// The app's rules from `core:domain`, ported with the same numbers and the same test cases. The
// phone shows what the server counts after each sync. The two must never disagree.

/** How much Lux a case gives or costs. */
object LuxRules {
    const val EASY = 10
    const val MEDIUM = 25
    const val HARD = 50

    /** What dropping a case costs, own challenges included. Lux never goes below 0. */
    const val DROP_PENALTY = 5

    // The daily case pays 1.5 times as much, kept as 3 halves to stay in whole numbers.
    private const val DAILY_HALVES = 3

    /** A built-in challenge's base, by its difficulty as the `challenges` table stores it. */
    fun base(difficulty: String): Int = when (difficulty) {
        "EASY" -> EASY
        "MEDIUM" -> MEDIUM
        "HARD" -> HARD
        else -> error("unknown difficulty $difficulty")
    }

    /**
     * Own challenges give nothing: they only count for streaks. The daily case gives 1.5 times the
     * base, with a half rounded up: a Medium daily case gives 38, not 37.5. [difficulty] is null for
     * an own challenge.
     */
    fun forCase(difficulty: String?, isDaily: Boolean): Int {
        if (difficulty == null) return 0
        val base = base(difficulty)
        return if (isDaily) (base * DAILY_HALVES + 1) / 2 else base
    }

    /**
     * The Lux after [amounts], in the order they happened, floored at 0 after each one, as the
     * phone does it. A drop at 0 Lux costs nothing. The floored balance is the total less the
     * lowest running total, when that went below 0.
     */
    fun balance(amounts: List<Int>): Int {
        var total = 0
        var lowest = 0
        for (amount in amounts) {
            total += amount
            lowest = minOf(lowest, total)
        }
        return total - lowest
    }
}

/** The six ranks, by the Lux each starts at. */
enum class GemRank(val minLux: Int) {
    GOSHENITE(minLux = 0),
    HELIODOR(minLux = 500),
    MORGANITE(minLux = 2_000),
    AQUAMARINE(minLux = 5_000),
    EMERALD(minLux = 11_000),
    RED_BERYL(minLux = 22_000),
}

object RankRules {
    fun rankFor(lux: Int): GemRank {
        require(lux >= 0) { "lux can't be negative, was $lux" }
        return GemRank.entries.last { lux >= it.minLux }
    }
}

/**
 * @property current days in the running streak. Days saved by a freeze don't add to it.
 * @property longest the longest streak so far, the running one included.
 * @property freezesBanked freezes ready to save the next missed day.
 * @property frozenDays the missed days a freeze saved in the running streak.
 * @property doneToday whether today already counts. Until today is over, a streak isn't broken.
 * @property freezesUsed every freeze ever used, in earlier streaks too.
 * @property savedDays every missed day a freeze saved, in earlier streaks too.
 */
data class StreakState(
    val current: Int,
    val longest: Int,
    val freezesBanked: Int,
    val frozenDays: List<LocalDate>,
    val doneToday: Boolean,
    val freezesUsed: Int = 0,
    val savedDays: List<LocalDate> = emptyList(),
)

/**
 * A game day counts when at least one case was closed on it. Every [FREEZE_EVERY] counted days in
 * a row earn a freeze, with at most [MAX_FREEZES] banked. A freeze saves one missed day. A missed
 * day without one ends the streak.
 */
object Streaks {
    const val FREEZE_EVERY = 7
    const val MAX_FREEZES = 1

    fun calculate(countedDays: Collection<LocalDate>, today: LocalDate): StreakState {
        val days = countedDays.filter { !it.isAfter(today) }.toSortedSet()
        if (days.isEmpty()) {
            return StreakState(current = 0, longest = 0, freezesBanked = 0, frozenDays = emptyList(), doneToday = false)
        }

        var current = 0
        var longest = 0
        var banked = 0
        val frozen = mutableListOf<LocalDate>()
        val saved = mutableListOf<LocalDate>()

        var day = days.first()
        while (!day.isAfter(today)) {
            when {
                day in days -> {
                    current++
                    longest = maxOf(longest, current)
                    if (current % FREEZE_EVERY == 0) banked = minOf(banked + 1, MAX_FREEZES)
                }
                // Today isn't over yet. Not having closed a case today breaks nothing.
                day == today -> Unit
                current > 0 && banked > 0 -> {
                    banked--
                    frozen += day
                    saved += day
                }
                else -> {
                    current = 0
                    banked = 0
                    frozen.clear()
                }
            }
            day = day.plusDays(1)
        }

        return StreakState(
            current = current,
            longest = longest,
            freezesBanked = banked,
            frozenDays = frozen.toList(),
            doneToday = today in days,
            freezesUsed = saved.size,
            savedDays = saved.toList(),
        )
    }
}

/**
 * A game day starts at a chosen hour on the player's clock. A case closed at 1 AM still counts for
 * the evening before. The hour is read on the local clock, not as a fixed offset from UTC. On the
 * nights the clocks change, that game day is 23 or 25 hours long.
 */
object GameDay {
    private val START_HOURS = 0..23

    fun of(instant: Instant, zone: ZoneId, startHour: Int): LocalDate {
        require(startHour in START_HOURS) { "startHour must be 0 to 23, was $startHour" }
        return instant.atZone(zone).toLocalDateTime().minusHours(startHour.toLong()).toLocalDate()
    }

    /** The hour the game day starts at [instant]: a waiting hour once its moment has come. */
    fun startHourAt(instant: Instant, startHour: Int, nextStartHour: Int?, nextHourFrom: Instant?): Int =
        if (nextStartHour != null && nextHourFrom != null && !instant.isBefore(nextHourFrom)) {
            nextStartHour
        } else {
            startHour
        }
}
