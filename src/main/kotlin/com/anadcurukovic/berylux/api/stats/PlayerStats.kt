package com.anadcurukovic.berylux.api.stats

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID

/** The streak as the pull carries it. */
data class StreakNumbers(
    val current: Int,
    val longest: Int,
    val freezesBanked: Int,
    val doneToday: Boolean,
    val frozenDays: List<LocalDate>,
)

/** A player's Lux, rank and streak, counted from their cases. Never stored, never taken from a phone. */
data class PlayerStats(val lux: Int, val rank: GemRank, val streak: StreakNumbers)

/**
 * Counts a player's numbers from their own cases, by the rules the app uses. Lux is replayed in
 * the order things happened: a close at its `closed_at`, a drop at its case's `updated_at`. A
 * close and a drop at the same moment count the close first.
 */
@Service
class PlayerStatsCounter(private val jdbc: JdbcClient, private val clock: Clock) {
    private data class Event(val at: OffsetDateTime, val isDrop: Boolean, val amount: Int)

    private data class DayStart(val zone: ZoneId, val hour: Int, val nextHour: Int?, val nextFrom: Instant?)

    /** Null when the player has no profile: the account was deleted while the request ran. */
    fun of(userId: UUID, now: Instant = clock.instant()): PlayerStats? {
        val start = dayStart(userId) ?: return null
        val events = mutableListOf<Event>()
        val closedDays = mutableSetOf<LocalDate>()
        jdbc.sql(
            """
            select c.status, c.is_daily, ch.difficulty, c.closed_at, c.closed_on, c.updated_at
            from cases c left join challenges ch on ch.id = c.challenge_id
            where c.user_id = :user and c.status in ('CLOSED', 'DROPPED')
            """,
        )
            .param("user", userId)
            .query { rs ->
                if (rs.getString("status") == "CLOSED") {
                    val lux = LuxRules.forCase(rs.getString("difficulty"), rs.getBoolean("is_daily"))
                    events += Event(rs.getObject("closed_at", OffsetDateTime::class.java), isDrop = false, lux)
                    closedDays += rs.getObject("closed_on", LocalDate::class.java)
                } else {
                    val at = rs.getObject("updated_at", OffsetDateTime::class.java)
                    events += Event(at, isDrop = true, -LuxRules.DROP_PENALTY)
                }
            }
        val lux = LuxRules.balance(events.sortedWith(compareBy({ it.at.toInstant() }, { it.isDrop })).map { it.amount })
        val hour = GameDay.startHourAt(now, start.hour, start.nextHour, start.nextFrom)
        val streak = Streaks.calculate(closedDays, GameDay.of(now, start.zone, hour))
        return PlayerStats(
            lux = lux,
            rank = RankRules.rankFor(lux),
            streak = StreakNumbers(
                current = streak.current,
                longest = streak.longest,
                freezesBanked = streak.freezesBanked,
                doneToday = streak.doneToday,
                frozenDays = streak.frozenDays,
            ),
        )
    }

    private fun dayStart(userId: UUID): DayStart? =
        jdbc.sql(
            """
            select time_zone, day_start_hour, next_day_start_hour, next_hour_from
            from profiles where user_id = :user
            """,
        )
            .param("user", userId)
            .query { rs, _ ->
                DayStart(
                    zone = ZoneId.of(rs.getString("time_zone")),
                    hour = rs.getInt("day_start_hour"),
                    nextHour = rs.getInt("next_day_start_hour").takeUnless { rs.wasNull() },
                    nextFrom = rs.getObject("next_hour_from", OffsetDateTime::class.java)?.toInstant(),
                )
            }
            .optional()
            .orElse(null)
}
