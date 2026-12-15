package com.anadcurukovic.berylux.api.board

import com.anadcurukovic.berylux.api.stats.LuxRules
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * A close in the week, as the board reads it. [storedAt] is when the server stored it: the phone
 * can't set it. [difficulty] is null for an own challenge.
 */
data class BoardClose(val closedOn: LocalDate, val storedAt: Instant, val difficulty: String?, val isDaily: Boolean)

/**
 * A player's week on the board: the Lux, and when the server had it all. Null at 0: it was there
 * when the week began.
 */
data class WeekScore(val lux: Int, val reachedAt: Instant?)

/** A player on the board. The id only orders players at 0 and finds the viewer. It's never shown. */
data class Contender(val userId: UUID, val name: String, val sigilSeed: Long, val score: WeekScore)

/**
 * How the weekly board counts. A push is stored as sent and the player's own Lux counts every
 * close. The board, which other players see, believes at most what the app allows: the first
 * [CLOSES_A_DAY] closes of each game day, with one daily case among them. Drops don't lower it.
 * The order is the server's: when it stored each close, never a time the phone sent.
 */
object BoardRules {
    const val CLOSES_A_DAY = 5
    const val TOP = 50

    /** [closes] are one player's, in the week, in the order the server stored them. Equal times keep that order. */
    fun score(closes: List<BoardClose>): WeekScore {
        var lux = 0
        var reachedAt: Instant? = null
        for (day in closes.groupBy { it.closedOn }.values) {
            var dailyCounted = false
            for (close in day.sortedBy { it.storedAt }.take(CLOSES_A_DAY)) {
                // A second daily case on one day counts at its base.
                val asDaily = close.isDaily && !dailyCounted
                if (close.isDaily) dailyCounted = true
                val amount = LuxRules.forCase(close.difficulty, asDaily)
                if (amount > 0) {
                    lux += amount
                    reachedAt = maxOf(reachedAt ?: close.storedAt, close.storedAt)
                }
            }
        }
        return WeekScore(lux, reachedAt)
    }

    /**
     * Most Lux first. A tie goes to whoever reached that Lux first. Everyone at 0 got there when
     * the week began. Among them the order is stable, by an id nobody sees.
     */
    fun rank(contenders: List<Contender>): List<Contender> = contenders.sortedWith(
        compareByDescending<Contender> { it.score.lux }
            .thenBy(nullsLast()) { it.score.reachedAt }
            .thenBy { it.userId },
    )
}
