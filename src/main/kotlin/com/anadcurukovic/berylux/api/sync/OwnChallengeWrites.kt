package com.anadcurukovic.berylux.api.sync

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.OffsetDateTime
import java.util.UUID

/**
 * The push's writes for own challenges. The last edit wins, and a deleted one stays deleted. An id
 * that's another player's is refused as unknown: nothing changes.
 */
@Repository
class OwnChallengeWrites(private val jdbc: JdbcClient, private val log: SyncLog) {
    private data class Owned(val userId: UUID, val updatedAt: OffsetDateTime, val deleted: Boolean)

    /** Past [PushRules.MAX_OWN_CHALLENGES] not deleted, a new one is refused. */
    fun save(userId: UUID, o: OwnChallengeInput): Written {
        val id = checkNotNull(o.id)
        val existing = owned(id)
        return when {
            existing == null -> insert(userId, id, o)
            existing.userId != userId -> Written.Refused(mapOf("ownChallenge.id" to UNKNOWN))
            existing.deleted || !checkNotNull(o.updatedAt).isAfter(existing.updatedAt) -> Written.Unchanged
            else -> log.written(update(userId, id, o), userId, SyncKind.OWN_CHALLENGE, id.toString())
        }
    }

    /**
     * Deletes an own challenge and its cases, as the phone does. The challenge is marked deleted,
     * not removed: a later edit from another phone can't bring it back. One the server never had
     * is left alone.
     */
    fun delete(userId: UUID, id: UUID): Written {
        val existing = owned(id)
        return when {
            existing == null || existing.deleted && existing.userId == userId -> Written.Unchanged
            existing.userId != userId -> Written.Refused(mapOf("id" to UNKNOWN))
            else -> {
                val cases = jdbc
                    .sql("delete from cases where user_id = :user and custom_challenge_id = :id returning id")
                    .param("user", userId)
                    .param("id", id)
                    .query(UUID::class.java)
                    .list()
                jdbc.sql("update custom_challenges set deleted_at = now() where user_id = :user and id = :id")
                    .param("user", userId)
                    .param("id", id)
                    .update()
                cases.forEach { log.record(userId, SyncKind.CASE, it.toString(), SyncOp.DELETE) }
                log.record(userId, SyncKind.OWN_CHALLENGE, id.toString(), SyncOp.DELETE)
                Written.Changed
            }
        }
    }

    /** Whether the player has this own challenge, not deleted: only then can a case name it. */
    fun alive(userId: UUID, id: UUID): Boolean = jdbc.sql(
        "select exists (select 1 from custom_challenges where id = :id and user_id = :user and deleted_at is null)",
    ).param("id", id).param("user", userId).query(Boolean::class.java).single()

    private fun insert(userId: UUID, id: UUID, o: OwnChallengeInput): Written {
        if (aliveCount(userId) >= PushRules.MAX_OWN_CHALLENGES) {
            return Written.Refused(mapOf("ownChallenge" to "too_many"))
        }
        val inserted = jdbc.sql(
            """
            insert into custom_challenges (id, user_id, title, description, updated_at)
            values (:id, :user, :title, :description, :updatedAt)
            on conflict do nothing
            """,
        )
            .param("id", id)
            .param("user", userId)
            .param("title", PushRules.cleanTitle(checkNotNull(o.title)))
            .param("description", o.description?.trim().orEmpty())
            .param("updatedAt", o.updatedAt)
            .update()
        // Nothing stored means another player made the same id in the same moment.
        return if (inserted == 1) {
            log.written(true, userId, SyncKind.OWN_CHALLENGE, id.toString())
        } else {
            Written.Refused(mapOf("ownChallenge.id" to UNKNOWN))
        }
    }

    private fun update(userId: UUID, id: UUID, o: OwnChallengeInput): Boolean = jdbc.sql(
        """
        update custom_challenges set title = :title, description = :description, updated_at = :updatedAt
        where id = :id and user_id = :user and deleted_at is null
        """,
    )
        .param("title", PushRules.cleanTitle(checkNotNull(o.title)))
        .param("description", o.description?.trim().orEmpty())
        .param("updatedAt", o.updatedAt)
        .param("id", id)
        .param("user", userId)
        .update() == 1

    private fun owned(id: UUID): Owned? =
        jdbc.sql("select user_id, updated_at, deleted_at from custom_challenges where id = :id")
            .param("id", id)
            .query { rs, _ ->
                Owned(
                    rs.getObject("user_id", UUID::class.java),
                    rs.getObject("updated_at", OffsetDateTime::class.java),
                    rs.getObject("deleted_at", OffsetDateTime::class.java) != null,
                )
            }
            .optional()
            .orElse(null)

    private fun aliveCount(userId: UUID): Int =
        jdbc.sql("select count(*) from custom_challenges where user_id = :user and deleted_at is null")
            .param("user", userId)
            .query(Int::class.java)
            .single()
}
