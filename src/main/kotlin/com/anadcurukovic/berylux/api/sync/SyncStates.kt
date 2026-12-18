package com.anadcurukovic.berylux.api.sync

import com.fasterxml.jackson.annotation.JsonInclude
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

data class ProfileState(
    val name: String,
    val sigilSeed: Long,
    val pickSeed: Long,
    val timeZone: String,
    val dayStartHour: Int,
    val nextDayStartHour: Int?,
    val nextHourFrom: OffsetDateTime?,
    val onLeaderboard: Boolean,
    val updatedAt: OffsetDateTime,
)

data class CaseState(
    val id: UUID,
    val challengeId: Long?,
    val ownChallengeId: UUID?,
    val status: String,
    val isDaily: Boolean,
    val acceptedAt: OffsetDateTime,
    val acceptedOn: LocalDate,
    val closedAt: OffsetDateTime?,
    val closedOn: LocalDate?,
    val updatedAt: OffsetDateTime,
)

data class OwnChallengeState(val id: UUID, val title: String, val description: String, val updatedAt: OffsetDateTime)

data class CommendationState(val key: String, val unlockedAt: OffsetDateTime)

/**
 * One change, with the thing as it is now. [deleted] is true when the thing is gone: deleted, or
 * an own challenge marked deleted. Only the one state that matches [kind] is filled in.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class Change(
    val seq: Long,
    val kind: String,
    val id: String,
    val deleted: Boolean,
    val profile: ProfileState? = null,
    val case: CaseState? = null,
    val ownChallenge: OwnChallengeState? = null,
    val commendation: CommendationState? = null,
)

/** When the account's file started, and whether it holds anything. */
data class FileState(val startedAt: OffsetDateTime, val any: Boolean)

/** The things the change log points at, as they are now. Every query is the player's own. */
@Repository
class SyncStates(private val jdbc: JdbcClient) {
    /** Null if the account is gone. A deleted own challenge isn't a file: its cases went with it. */
    fun file(userId: UUID): FileState? =
        jdbc.sql(
            """
            select u.file_started_at,
                exists (select 1 from cases where user_id = u.id)
                    or exists (select 1 from custom_challenges where user_id = u.id and deleted_at is null)
                    or exists (select 1 from achievement_unlocks where user_id = u.id) as any_thing
            from users u where u.id = :user
            """,
        )
            .param("user", userId)
            .query { rs, _ ->
                FileState(rs.getObject("file_started_at", OffsetDateTime::class.java), rs.getBoolean("any_thing"))
            }
            .optional()
            .orElse(null)

    fun profile(userId: UUID): ProfileState? =
        jdbc.sql("select * from profiles where user_id = :user")
            .param("user", userId)
            .query { rs, _ -> profileOf(rs) }
            .optional()
            .orElse(null)

    fun cases(userId: UUID, ids: Collection<UUID>): Map<UUID, CaseState> = if (ids.isEmpty()) {
        emptyMap()
    } else {
        jdbc.sql("select * from cases where user_id = :user and id in (:ids)")
            .param("user", userId)
            .param("ids", ids)
            .query { rs, _ -> caseOf(rs) }
            .list()
            .associateBy { it.id }
    }

    /** Own challenges marked deleted are left out: to a phone they're gone. */
    fun ownChallenges(userId: UUID, ids: Collection<UUID>): Map<UUID, OwnChallengeState> = if (ids.isEmpty()) {
        emptyMap()
    } else {
        jdbc.sql("select * from custom_challenges where user_id = :user and id in (:ids) and deleted_at is null")
            .param("user", userId)
            .param("ids", ids)
            .query { rs, _ ->
                OwnChallengeState(
                    id = rs.getObject("id", UUID::class.java),
                    title = rs.getString("title"),
                    description = rs.getString("description"),
                    updatedAt = rs.getObject("updated_at", OffsetDateTime::class.java),
                )
            }
            .list()
            .associateBy { it.id }
    }

    fun commendations(userId: UUID, keys: Collection<String>): Map<String, CommendationState> = if (keys.isEmpty()) {
        emptyMap()
    } else {
        jdbc.sql("select key, unlocked_at from achievement_unlocks where user_id = :user and key in (:keys)")
            .param("user", userId)
            .param("keys", keys)
            .query { rs, _ ->
                CommendationState(rs.getString("key"), rs.getObject("unlocked_at", OffsetDateTime::class.java))
            }
            .list()
            .associateBy { it.key }
    }

    private fun profileOf(rs: ResultSet) = ProfileState(
        name = rs.getString("name"),
        sigilSeed = rs.getLong("sigil_seed"),
        pickSeed = rs.getLong("pick_seed"),
        timeZone = rs.getString("time_zone"),
        dayStartHour = rs.getInt("day_start_hour"),
        nextDayStartHour = rs.getObject("next_day_start_hour", Integer::class.java)?.toInt(),
        nextHourFrom = rs.getObject("next_hour_from", OffsetDateTime::class.java),
        onLeaderboard = rs.getBoolean("on_leaderboard"),
        updatedAt = rs.getObject("updated_at", OffsetDateTime::class.java),
    )

    private fun caseOf(rs: ResultSet) = CaseState(
        id = rs.getObject("id", UUID::class.java),
        challengeId = rs.getObject("challenge_id", java.lang.Long::class.java)?.toLong(),
        ownChallengeId = rs.getObject("custom_challenge_id", UUID::class.java),
        status = rs.getString("status"),
        isDaily = rs.getBoolean("is_daily"),
        acceptedAt = rs.getObject("accepted_at", OffsetDateTime::class.java),
        acceptedOn = rs.getObject("accepted_on", LocalDate::class.java),
        closedAt = rs.getObject("closed_at", OffsetDateTime::class.java),
        closedOn = rs.getObject("closed_on", LocalDate::class.java),
        updatedAt = rs.getObject("updated_at", OffsetDateTime::class.java),
    )
}
