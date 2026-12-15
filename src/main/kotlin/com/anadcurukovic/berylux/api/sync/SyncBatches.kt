package com.anadcurukovic.berylux.api.sync

import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import java.util.UUID

/** A key already used: its fingerprint, and the answer the first batch got. */
data class UsedKey(val fingerprint: String, val answer: String)

/**
 * The push's idempotency keys, per player. [claim] runs in the push's own transaction, after the
 * player's profile row is locked. A second push from the same player waits for the first to end,
 * then finds its key and replays its answer. A push that fails rolls back its key with it.
 */
@Repository
class SyncBatches(private val jdbc: JdbcClient) {
    /** Null when the key was free and is now this batch's. Otherwise, what the key was used for. */
    fun claim(userId: UUID, key: UUID, fingerprint: String): UsedKey? {
        val claimed = jdbc.sql(
            """
            insert into sync_batches (user_id, key, fingerprint, answer) values (:user, :key, :fingerprint, '')
            on conflict do nothing
            """,
        )
            .param("user", userId)
            .param("key", key)
            .param("fingerprint", fingerprint)
            .update()
        if (claimed == 1) return null
        return jdbc.sql("select fingerprint, answer from sync_batches where user_id = :user and key = :key")
            .param("user", userId)
            .param("key", key)
            .query { rs, _ -> UsedKey(rs.getString("fingerprint"), rs.getString("answer")) }
            .single()
    }

    fun answer(userId: UUID, key: UUID, answer: String) {
        jdbc.sql("update sync_batches set answer = :answer where user_id = :user and key = :key")
            .param("answer", answer)
            .param("user", userId)
            .param("key", key)
            .update()
    }

    /** Keys older than [KEEP_DAYS] days. A phone resends a batch within minutes, not a month. */
    fun deleteOld(): Int = jdbc.sql("delete from sync_batches where created_at < now() - make_interval(days => :days)")
        .param("days", KEEP_DAYS)
        .update()

    companion object {
        const val KEEP_DAYS = 30
    }
}

/** Every six hours, batch keys past 30 days go. */
@Component
class SyncBatchCleanup(private val batches: SyncBatches) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "PT6H", initialDelayString = "PT15M")
    fun deleteOld() {
        val deleted = batches.deleteOld()
        if (deleted > 0) log.info("Deleted {} old sync batch keys", deleted)
    }
}
