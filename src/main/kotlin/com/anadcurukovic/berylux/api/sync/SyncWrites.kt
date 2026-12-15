package com.anadcurukovic.berylux.api.sync

import com.anadcurukovic.berylux.api.account.RegisterRules
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.UUID

/** What a write came to: stored, left as it was, or refused with the fields that were wrong. */
sealed interface Written {
    data object Changed : Written

    data object Unchanged : Written

    data class Refused(val problems: Map<String, String>) : Written
}

/** What a write answers for an id that's another player's: nothing changes. */
internal const val UNKNOWN = "unknown"

/** Logs a stored change for the pull, and says whether anything was stored. */
internal fun SyncLog.written(stored: Boolean, userId: UUID, kind: SyncKind, id: String): Written {
    if (stored) record(userId, kind, id)
    return if (stored) Written.Changed else Written.Unchanged
}

/**
 * The push's writes for the profile and commendations, after [PushRules] passed them. Cases and
 * own challenges have their own: [CaseWrites], [OwnChallengeWrites]. Every statement names the
 * pushing player, and each stored change goes in the change log for the pull.
 */
@Repository
class SyncWrites(private val jdbc: JdbcClient, private val log: SyncLog) {
    /** The profile's last edit wins. The pick seed stays as register set it. */
    fun profile(userId: UUID, p: ProfileInput): Written {
        val updated = jdbc.sql(
            """
            update profiles set name = :name, sigil_seed = :sigil, time_zone = :zone, day_start_hour = :hour,
                next_day_start_hour = :nextHour, next_hour_from = :nextFrom, on_leaderboard = :board,
                updated_at = :updatedAt
            where user_id = :user and updated_at < :updatedAt
            """,
        )
            .param("name", RegisterRules.cleanName(checkNotNull(p.name)))
            .param("sigil", p.sigilSeed)
            .param("zone", p.timeZone)
            .param("hour", p.dayStartHour)
            .param("nextHour", p.nextDayStartHour)
            .param("nextFrom", p.nextHourFrom)
            .param("board", p.onLeaderboard)
            .param("updatedAt", p.updatedAt)
            .param("user", userId)
            .update()
        return log.written(updated == 1, userId, SyncKind.PROFILE, userId.toString())
    }

    /** The first unlock wins: an unlock already stored is left as it is. */
    fun commendation(userId: UUID, c: CommendationInput): Written {
        val key = checkNotNull(c.key)
        val inserted = jdbc.sql(
            """
            insert into achievement_unlocks (user_id, key, unlocked_at) values (:user, :key, :at)
            on conflict do nothing
            """,
        )
            .param("user", userId)
            .param("key", key)
            .param("at", c.unlockedAt)
            .update()
        return log.written(inserted == 1, userId, SyncKind.COMMENDATION, key)
    }

    /**
     * Holds the player's profile row until the push ends: two pushes from two phones apply one after
     * the other. False when the account is gone, deleted after its token was checked.
     */
    fun lockPlayer(userId: UUID): Boolean =
        jdbc.sql("select 1 from profiles where user_id = :user for update")
            .param("user", userId)
            .query(Int::class.java)
            .optional()
            .isPresent
}
