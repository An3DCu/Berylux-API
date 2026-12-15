package com.anadcurukovic.berylux.api.stats

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID

/** A player's game day, from their profile's zone and the start hour in force. */
@Repository
class PlayerDays(private val jdbc: JdbcClient) {
    /** The game day at [now]. Null when the player has no profile: the account was deleted while the request ran. */
    fun today(userId: UUID, now: Instant): LocalDate? =
        jdbc.sql(
            """
            select time_zone, day_start_hour, next_day_start_hour, next_hour_from
            from profiles where user_id = :user
            """,
        )
            .param("user", userId)
            .query { rs, _ ->
                val hour = GameDay.startHourAt(
                    now,
                    startHour = rs.getInt("day_start_hour"),
                    nextStartHour = rs.getInt("next_day_start_hour").takeUnless { rs.wasNull() },
                    nextHourFrom = rs.getObject("next_hour_from", OffsetDateTime::class.java)?.toInstant(),
                )
                GameDay.of(now, ZoneId.of(rs.getString("time_zone")), hour)
            }
            .optional()
            .orElse(null)
}
