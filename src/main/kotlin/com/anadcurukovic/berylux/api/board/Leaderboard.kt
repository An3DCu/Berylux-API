package com.anadcurukovic.berylux.api.board

import com.anadcurukovic.berylux.api.stats.PlayerDays
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/** One row of the board: what other players see. No id, email, zone or anything else. */
data class BoardRow(val place: Int, val name: String, val sigilSeed: Long, val lux: Int, val you: Boolean)

/**
 * The week from [weekStart], its top [BoardRules.TOP], and the viewer's own row wherever it is.
 * [yours] is null when the viewer isn't on the board.
 */
data class BoardAnswer(val weekStart: LocalDate, val rows: List<BoardRow>, val yours: BoardRow?)

/**
 * The weekly board. The week is the viewer's: from the Monday of their game day. Each player's
 * closes count on their own game days. Only players on the board are read.
 */
@Service
class Leaderboard(private val jdbc: JdbcClient, private val days: PlayerDays, private val clock: Clock) {
    /** The board now. An overload, not a default: a default would run on the transaction's proxy. */
    @Transactional(readOnly = true)
    fun board(viewerId: UUID): BoardAnswer? = board(viewerId, clock.instant())

    /** Null when the viewer has no profile: the account was deleted while the request ran. */
    @Transactional(readOnly = true)
    fun board(viewerId: UUID, now: Instant): BoardAnswer? {
        val today = days.today(viewerId, now) ?: return null
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val closes = weekCloses(monday)
        val ranked = BoardRules.rank(
            players().map { (id, name, sigil) -> Contender(id, name, sigil, BoardRules.score(closes[id].orEmpty())) },
        )
        val rows = ranked.mapIndexed { index, c ->
            BoardRow(index + 1, c.name, c.sigilSeed, c.score.lux, you = c.userId == viewerId)
        }
        return BoardAnswer(monday, rows.take(BoardRules.TOP), rows.firstOrNull { it.you })
    }

    private fun players(): List<Triple<UUID, String, Long>> =
        jdbc.sql("select user_id, name, sigil_seed from profiles where on_leaderboard")
            .query { rs, _ ->
                Triple(rs.getObject("user_id", UUID::class.java), rs.getString("name"), rs.getLong("sigil_seed"))
            }
            .list()

    // Only the first few closes of each player's day can count: the database stops there. A close
    // the server has no time for (one written before V6) counts at its case's last change.
    private fun weekCloses(monday: LocalDate): Map<UUID, List<BoardClose>> =
        jdbc.sql(
            """
            select user_id, closed_on, stored_at, difficulty, is_daily from (
                select c.user_id, c.closed_on, coalesce(c.closed_stored_at, c.updated_at) as stored_at,
                       ch.difficulty, c.is_daily,
                       row_number() over (
                           partition by c.user_id, c.closed_on order by coalesce(c.closed_stored_at, c.updated_at), c.id
                       ) as nth
                from cases c
                join profiles p on p.user_id = c.user_id and p.on_leaderboard
                left join challenges ch on ch.id = c.challenge_id
                where c.status = 'CLOSED' and c.closed_on >= :monday and c.closed_on < :nextMonday
            ) week
            where nth <= :perDay
            order by user_id, closed_on, nth
            """,
        )
            .param("monday", monday)
            .param("nextMonday", monday.plusWeeks(1))
            .param("perDay", BoardRules.CLOSES_A_DAY)
            .query { rs, _ ->
                rs.getObject("user_id", UUID::class.java) to BoardClose(
                    closedOn = rs.getObject("closed_on", LocalDate::class.java),
                    storedAt = rs.getObject("stored_at", OffsetDateTime::class.java).toInstant(),
                    difficulty = rs.getString("difficulty"),
                    isDaily = rs.getBoolean("is_daily"),
                )
            }
            .list()
            .groupBy({ it.first }, { it.second })
}
