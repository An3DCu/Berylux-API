package com.anadcurukovic.berylux.api.sync

import com.anadcurukovic.berylux.api.stats.PlayerStats
import com.anadcurukovic.berylux.api.stats.PlayerStatsCounter
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime
import java.util.UUID

/**
 * A page of the player's changes. [cursor] is what to send as `after` next time: the last change's
 * number, or the one sent when nothing changed. [more] says another page is waiting. [stats] are
 * the whole account's Lux, rank and streak as the server counts them, on every page. So are
 * [fileStartedAt], when the account's file started, and [hasFile]. Each is null only if the
 * account went in the middle of the request.
 */
data class PullAnswer(
    val changes: List<Change>,
    val cursor: Long,
    val more: Boolean,
    val stats: PlayerStats?,
    @field:Schema(description = "When the account's file started: at register, then at each reset")
    val fileStartedAt: OffsetDateTime?,
    @field:Schema(description = "Whether the account has a case, an own challenge not deleted, or a commendation")
    val hasFile: Boolean?,
)

/** Reads a page of the change log and fills in each thing as it is now. */
@Service
class SyncPull(private val log: SyncLog, private val states: SyncStates, private val stats: PlayerStatsCounter) {
    @Transactional(readOnly = true)
    fun page(userId: UUID, after: Long): PullAnswer {
        // One more than a page: if it comes back, another page is waiting.
        val logged = log.after(userId, after, PAGE + 1)
        val page = logged.take(PAGE)
        val ids = page.groupBy({ it.kind }, { it.entityId })
        val profile = if (SyncKind.PROFILE in ids) states.profile(userId) else null
        val cases = states.cases(userId, ids[SyncKind.CASE].orEmpty().mapNotNull(::uuidOrNull))
        val own = states.ownChallenges(userId, ids[SyncKind.OWN_CHALLENGE].orEmpty().mapNotNull(::uuidOrNull))
        val commendations = states.commendations(userId, ids[SyncKind.COMMENDATION].orEmpty())
        val changes = page.map { change ->
            val gone = change.op == SyncOp.DELETE
            val base = Change(change.seq, change.kind.json, change.entityId, deleted = true)
            when (change.kind) {
                SyncKind.PROFILE -> profile?.takeUnless { gone }?.let { base.copy(deleted = false, profile = it) }
                SyncKind.CASE -> cases[uuidOrNull(change.entityId)]?.takeUnless { gone }
                    ?.let { base.copy(deleted = false, case = it) }
                SyncKind.OWN_CHALLENGE -> own[uuidOrNull(change.entityId)]?.takeUnless { gone }
                    ?.let { base.copy(deleted = false, ownChallenge = it) }
                SyncKind.COMMENDATION -> commendations[change.entityId]?.takeUnless { gone }
                    ?.let { base.copy(deleted = false, commendation = it) }
            } ?: base
        }
        val file = states.file(userId)
        return PullAnswer(
            changes,
            cursor = page.lastOrNull()?.seq ?: after,
            more = logged.size > PAGE,
            stats = stats.of(userId),
            fileStartedAt = file?.startedAt,
            hasFile = file?.any,
        )
    }

    private fun uuidOrNull(text: String): UUID? = runCatching { UUID.fromString(text) }.getOrNull()

    companion object {
        const val PAGE = 500
    }
}

/** How a kind is named in the pull's answer. */
val SyncKind.json: String
    get() = when (this) {
        SyncKind.PROFILE -> "profile"
        SyncKind.CASE -> "case"
        SyncKind.OWN_CHALLENGE -> "ownChallenge"
        SyncKind.COMMENDATION -> "commendation"
    }
