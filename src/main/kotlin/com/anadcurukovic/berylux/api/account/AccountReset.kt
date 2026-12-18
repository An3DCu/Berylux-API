package com.anadcurukovic.berylux.api.account

import com.anadcurukovic.berylux.api.sync.SyncKind
import com.anadcurukovic.berylux.api.sync.SyncLog
import com.anadcurukovic.berylux.api.sync.SyncWrites
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Where the phone's next pull starts, and the times it keeps from the reset. */
data class ResetDone(val cursor: Long, val fileStartedAt: OffsetDateTime, val profileUpdatedAt: OffsetDateTime)

/**
 * Starts an account's file over from a phone. A push can't. It never deletes a case or a
 * commendation. A case's status only moves forward. Everything happens in one transaction, under
 * the same lock as a push. Only [userId]'s rows are touched.
 */
@Repository
class AccountReset(
    private val jdbc: JdbcClient,
    private val writes: SyncWrites,
    private val log: SyncLog,
    private val clock: Clock,
) {
    /**
     * Deletes the account's cases, own challenges and commendations. Each delete is logged for the
     * account's other phones. Own challenges go outright. A phone sends its file again with new
     * ids. The profile becomes the phone's, off the board. Stored push answers go. Every sign-in
     * ends. Refresh tokens are revoked. An access token issued before now is refused.
     * Returns the change log's position after all this, the file's new start and the profile's new
     * time, or null if the account is gone.
     */
    @Transactional
    fun reset(userId: UUID, profile: PhoneProfile): ResetDone? {
        if (!writes.lockPlayer(userId)) return null
        // Cases first: deleting an own challenge would take its cases by the foreign key, unlogged.
        deleteLogged(userId, SyncKind.CASE, DELETE_CASES)
        deleteLogged(userId, SyncKind.OWN_CHALLENGE, DELETE_OWN_CHALLENGES)
        deleteLogged(userId, SyncKind.COMMENDATION, DELETE_COMMENDATIONS)
        // Microseconds, as PostgreSQL keeps them: the answer equals what a pull reads back later.
        val now = OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        jdbc.sql(
            """
            update profiles set name = :name, sigil_seed = :sigilSeed, pick_seed = :pickSeed,
                time_zone = :timeZone, day_start_hour = :dayStartHour, next_day_start_hour = null,
                next_hour_from = null, on_leaderboard = false, updated_at = :now
            where user_id = :user
            """,
        )
            .param("name", profile.name)
            .param("sigilSeed", profile.sigilSeed)
            .param("pickSeed", profile.pickSeed)
            .param("timeZone", profile.timeZone)
            .param("dayStartHour", profile.dayStartHour)
            .param("now", now)
            .param("user", userId)
            .update()
        log.record(userId, SyncKind.PROFILE, userId.toString())
        jdbc.sql("delete from sync_batches where user_id = :user").param("user", userId).update()
        jdbc.sql("update refresh_tokens set revoked_at = :now where user_id = :user and revoked_at is null")
            .param("now", now)
            .param("user", userId)
            .update()
        jdbc.sql("update users set tokens_from = :now, file_started_at = :now where id = :user")
            .param("now", now)
            .param("user", userId)
            .update()
        val cursor = jdbc.sql("select coalesce(max(seq), 0) from sync_changes where user_id = :user")
            .param("user", userId)
            .query(Long::class.java)
            .single()
        return ResetDone(cursor = cursor, fileStartedAt = now, profileUpdatedAt = now)
    }

    /** Runs [deleteReturningIds], one of the statements below, and logs a delete of [kind] for each id. */
    private fun deleteLogged(userId: UUID, kind: SyncKind, deleteReturningIds: String) {
        jdbc.sql(
            """
            with gone as ($deleteReturningIds)
            insert into sync_changes (user_id, entity, entity_id, op)
            select :user, :entity, gone.id, 'DELETE' from gone
            """,
        )
            .param("user", userId)
            .param("entity", kind.stored)
            .update()
    }

    private companion object {
        const val DELETE_CASES = "delete from cases where user_id = :user returning id::text"
        const val DELETE_OWN_CHALLENGES = "delete from custom_challenges where user_id = :user returning id::text"
        const val DELETE_COMMENDATIONS = "delete from achievement_unlocks where user_id = :user returning key as id"
    }
}
