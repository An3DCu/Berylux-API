package com.anadcurukovic.berylux.api.sync

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.UUID

/** The kinds of things that sync, as the change log names them. */
enum class SyncKind(val stored: String) {
    PROFILE("profile"),
    CASE("case"),
    OWN_CHALLENGE("custom_challenge"),
    COMMENDATION("achievement"),
    ;

    companion object {
        fun of(stored: String): SyncKind? = entries.firstOrNull { it.stored == stored }
    }
}

enum class SyncOp { UPSERT, DELETE }

/** One row of the change log: what changed, and its running number. */
data class LoggedChange(val seq: Long, val kind: SyncKind, val entityId: String, val op: SyncOp)

/**
 * The change log a phone pulls from. Every change to a player's things adds a row. Its running
 * number is the cursor: it only grows, and no phone's clock can move it.
 */
@Repository
class SyncLog(private val jdbc: JdbcClient) {
    fun record(userId: UUID, kind: SyncKind, entityId: String, op: SyncOp = SyncOp.UPSERT) {
        jdbc.sql("insert into sync_changes (user_id, entity, entity_id, op) values (:user, :entity, :id, :op)")
            .param("user", userId)
            .param("entity", kind.stored)
            .param("id", entityId)
            .param("op", op.name)
            .update()
    }

    /** The player's changes after [after], oldest first, at most [limit]. Never another player's. */
    fun after(userId: UUID, after: Long, limit: Int): List<LoggedChange> =
        jdbc.sql(
            """
            select seq, entity, entity_id, op from sync_changes
            where user_id = :user and seq > :after
            order by seq
            limit :limit
            """,
        )
            .param("user", userId)
            .param("after", after)
            .param("limit", limit)
            .query { rs, _ ->
                // Only [record] writes the log, and only with a known kind.
                val kind = checkNotNull(SyncKind.of(rs.getString("entity"))) { "unknown kind in the change log" }
                LoggedChange(rs.getLong("seq"), kind, rs.getString("entity_id"), SyncOp.valueOf(rs.getString("op")))
            }
            .list()
}
