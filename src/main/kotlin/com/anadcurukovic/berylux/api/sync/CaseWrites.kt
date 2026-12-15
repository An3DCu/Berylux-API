package com.anadcurukovic.berylux.api.sync

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.UUID

/**
 * The push's writes for cases. A new case is stored, up to [PushRules.MAX_CASES] a player. A known
 * one only moves its status forward, by [PushRules.STATUS_RANK]. An id that's another player's is
 * refused as unknown: nothing changes. A case stored as closed gets the server's own time in
 * `closed_stored_at`, which the board orders by.
 */
@Repository
class CaseWrites(private val jdbc: JdbcClient, private val log: SyncLog, private val own: OwnChallengeWrites) {
    fun save(userId: UUID, c: CaseInput): Written {
        val id = checkNotNull(c.id)
        val existing = jdbc.sql("select user_id, status from cases where id = :id")
            .param("id", id)
            .query { rs, _ -> rs.getObject("user_id", UUID::class.java) to rs.getString("status") }
            .optional()
            .orElse(null)
        return when {
            existing == null -> insert(userId, id, c)
            existing.first != userId -> Written.Refused(mapOf("case.id" to UNKNOWN))
            rank(c.status) > rank(existing.second) ->
                log.written(moveForward(userId, id, c), userId, SyncKind.CASE, id.toString())
            else -> Written.Unchanged
        }
    }

    private fun insert(userId: UUID, id: UUID, c: CaseInput): Written {
        val refusal = when {
            c.challengeId != null && !builtInExists(c.challengeId) -> "case.challengeId" to UNKNOWN
            c.ownChallengeId != null && !own.alive(userId, c.ownChallengeId) -> "case.ownChallengeId" to UNKNOWN
            full(userId) -> "case" to "too_many"
            else -> null
        }
        if (refusal != null) return Written.Refused(mapOf(refusal))
        val inserted = jdbc.sql(
            """
            insert into cases (id, user_id, challenge_id, custom_challenge_id, status, is_daily, accepted_at,
                accepted_on, closed_at, closed_on, updated_at, closed_stored_at)
            values (:id, :user, :challenge, :own, :status, :daily, :acceptedAt, :acceptedOn, :closedAt,
                :closedOn, :updatedAt, case when :closed then now() end)
            on conflict do nothing
            """,
        )
            .param("id", id)
            .param("user", userId)
            .param("challenge", c.challengeId)
            .param("own", c.ownChallengeId)
            .param("status", c.status)
            .param("closed", c.status == "CLOSED")
            .param("daily", c.isDaily)
            .param("acceptedAt", c.acceptedAt)
            .param("acceptedOn", c.acceptedOn)
            .param("closedAt", c.closedAt.takeIf { c.status == "CLOSED" })
            .param("closedOn", c.closedOn)
            .param("updatedAt", c.updatedAt)
            .update()
        // Nothing stored means another player made the same id in the same moment.
        return if (inserted == 1) {
            log.written(true, userId, SyncKind.CASE, id.toString())
        } else {
            Written.Refused(mapOf("case.id" to UNKNOWN))
        }
    }

    private fun moveForward(userId: UUID, id: UUID, c: CaseInput): Boolean = jdbc.sql(
        """
        update cases set status = :status, closed_at = :closedAt, closed_on = :closedOn, updated_at = :updatedAt,
            closed_stored_at = case when :closed then now() end
        where id = :id and user_id = :user
        """,
    )
        .param("status", c.status)
        .param("closed", c.status == "CLOSED")
        .param("closedAt", c.closedAt.takeIf { c.status == "CLOSED" })
        .param("closedOn", c.closedOn)
        .param("updatedAt", c.updatedAt)
        .param("id", id)
        .param("user", userId)
        .update() == 1

    // Counts no further than the cap: a full account costs the same to check as one at the cap.
    private fun full(userId: UUID): Boolean =
        jdbc.sql("select count(*) from (select 1 from cases where user_id = :user limit :max) mine")
            .param("user", userId)
            .param("max", PushRules.MAX_CASES)
            .query(Int::class.java)
            .single() >= PushRules.MAX_CASES

    private fun builtInExists(id: Long): Boolean =
        jdbc.sql("select exists (select 1 from challenges where id = :id)")
            .param("id", id)
            .query(Boolean::class.java)
            .single()

    private fun rank(status: String?): Int = PushRules.STATUS_RANK[status] ?: -1
}
