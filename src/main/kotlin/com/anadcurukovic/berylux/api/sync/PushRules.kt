package com.anadcurukovic.berylux.api.sync

import com.anadcurukovic.berylux.api.account.RegisterRules
import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.databind.JsonNode
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

/**
 * A push: one key for the batch, and its changes. Each change is read on its own, into a
 * [PushChange], whose shapes match what the pull answers. One with a field of the wrong type is
 * refused by itself.
 */
data class PushRequest(
    @field:Schema(description = "Made on the phone, one per batch", format = "uuid")
    val key: String? = null,
    @field:ArraySchema(schema = Schema(implementation = PushChange::class), maxItems = PushRules.MAX_CHANGES)
    val changes: List<JsonNode?>? = null,
)

/** One change. [deleted] is only for an own challenge, named by [id]. */
data class PushChange(
    val kind: String? = null,
    val deleted: Boolean = false,
    val id: String? = null,
    val profile: ProfileInput? = null,
    val case: CaseInput? = null,
    val ownChallenge: OwnChallengeInput? = null,
    val commendation: CommendationInput? = null,
)

/** The pick seed isn't here: it's set at register and never changes. */
data class ProfileInput(
    val name: String? = null,
    val sigilSeed: Long? = null,
    val timeZone: String? = null,
    val dayStartHour: Int? = null,
    val nextDayStartHour: Int? = null,
    val nextHourFrom: OffsetDateTime? = null,
    val onLeaderboard: Boolean? = null,
    val updatedAt: OffsetDateTime? = null,
)

data class CaseInput(
    val id: UUID? = null,
    val challengeId: Long? = null,
    val ownChallengeId: UUID? = null,
    val status: String? = null,
    val isDaily: Boolean? = null,
    val acceptedAt: OffsetDateTime? = null,
    val acceptedOn: LocalDate? = null,
    val closedAt: OffsetDateTime? = null,
    val closedOn: LocalDate? = null,
    val updatedAt: OffsetDateTime? = null,
)

data class OwnChallengeInput(
    val id: UUID? = null,
    val title: String? = null,
    val description: String? = null,
    val updatedAt: OffsetDateTime? = null,
)

data class CommendationInput(val key: String? = null, val unlockedAt: OffsetDateTime? = null)

/** What became of one change: `changed`, `unchanged`, or `refused` with its [problems]. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class PushResult(val index: Int, val result: String, val problems: Map<String, String>? = null) {
    companion object {
        fun changed(index: Int) = PushResult(index, "changed")

        fun unchanged(index: Int) = PushResult(index, "unchanged")

        fun refused(index: Int, problems: Map<String, String>) = PushResult(index, "refused", problems)
    }
}

data class PushAnswer(val results: List<PushResult>)

/**
 * The checks every change gets before anything is stored. Each wrong field is named.
 *
 * Times more than [SKEW] ahead of the server's clock are refused. "The last edit wins" mustn't be
 * won by a clock set to next year. The one time meant to be ahead, the moment a waiting start hour
 * takes effect, may be up to [NEXT_HOUR_AHEAD] ahead. Times before [EARLIEST] are refused too: the
 * database can't hold every year a phone can send.
 */
object PushRules {
    const val MAX_CHANGES = 100
    const val MAX_OWN_CHALLENGES = 500

    /** Every pull counts the player's numbers from all their cases. This keeps that bounded. */
    const val MAX_CASES = 50_000
    const val MAX_TITLE = 40
    const val MAX_DESCRIPTION = 200
    val SKEW: Duration = Duration.ofMinutes(5)
    val NEXT_HOUR_AHEAD: Duration = Duration.ofDays(2)
    val EARLIEST: LocalDate = LocalDate.of(2000, 1, 1)

    /** A case's status only moves forward: a close anywhere wins, and a drop beats going cold. */
    val STATUS_RANK = mapOf("OPEN" to 0, "COLD" to 1, "DROPPED" to 2, "CLOSED" to 3)

    /** The app's 17 commendations, as it stores them. */
    val COMMENDATIONS = setOf(
        "first_case", "closed_10", "closed_50", "closed_100", "full_day", "hard_10", "bonus_5",
        "every_category", "own_case", "streak_7", "streak_30", "freeze_saved", "rank_heliodor",
        "rank_morganite", "rank_aquamarine", "rank_emerald", "rank_red_beryl",
    )

    private val HOURS = 0..23
    private val SPACES = Regex("\\s+")
    private const val MISSING = "missing"
    private const val INVALID = "invalid"
    private const val OUT_OF_RANGE = "out_of_range"
    private const val IN_FUTURE = "in_future"

    /** The title as it's stored, as the app stores it: trimmed, with runs of spaces made single. */
    fun cleanTitle(title: String): String = title.trim().replace(SPACES, " ")

    fun problems(change: PushChange?, now: OffsetDateTime): Map<String, String> = buildMap {
        if (change == null) {
            put("kind", MISSING)
            return@buildMap
        }
        when (change.kind) {
            "profile" -> profile(change, now)
            "case" -> case(change, now)
            "ownChallenge" -> if (change.deleted) ownDelete(change) else own(change, now)
            "commendation" -> commendation(change, now)
            else -> put("kind", if (change.kind == null) MISSING else "unknown")
        }
        if (change.deleted && change.kind != "ownChallenge") put("deleted", "not_allowed")
    }

    private fun MutableMap<String, String>.time(
        field: String,
        value: OffsetDateTime?,
        now: OffsetDateTime,
        ahead: Duration = SKEW,
    ) {
        when {
            value == null -> put(field, MISSING)
            value.isAfter(now.plus(ahead)) -> put(field, IN_FUTURE)
            value.toLocalDate() < EARLIEST -> put(field, OUT_OF_RANGE)
        }
    }

    // A game day is at most one calendar day past UTC's date: the furthest zone is fourteen hours ahead.
    private fun MutableMap<String, String>.day(field: String, value: LocalDate?, now: OffsetDateTime) {
        when {
            value == null -> put(field, MISSING)
            value > now.plus(SKEW).toLocalDate().plusDays(1) -> put(field, IN_FUTURE)
            value < EARLIEST -> put(field, OUT_OF_RANGE)
        }
    }

    private fun MutableMap<String, String>.profile(change: PushChange, now: OffsetDateTime) {
        val p = change.profile ?: return run { put("profile", MISSING) }
        RegisterRules.nameProblem(p.name)?.let { put("profile.name", it) }
        if (p.sigilSeed == null) put("profile.sigilSeed", MISSING)
        RegisterRules.timeZoneProblem(p.timeZone)?.let { put("profile.timeZone", it) }
        RegisterRules.hourProblem(p.dayStartHour)?.let { put("profile.dayStartHour", it) }
        if (p.nextDayStartHour != null && p.nextDayStartHour !in HOURS) put("profile.nextDayStartHour", OUT_OF_RANGE)
        // A waiting hour and the moment it starts come together, or not at all.
        if ((p.nextDayStartHour == null) != (p.nextHourFrom == null)) put("profile.nextHourFrom", INVALID)
        p.nextHourFrom?.let { time("profile.nextHourFrom", it, now, ahead = NEXT_HOUR_AHEAD) }
        if (p.onLeaderboard == null) put("profile.onLeaderboard", MISSING)
        time("profile.updatedAt", p.updatedAt, now)
    }

    private fun MutableMap<String, String>.case(change: PushChange, now: OffsetDateTime) {
        val c = change.case ?: return run { put("case", MISSING) }
        if (c.id == null) put("case.id", MISSING)
        // A case is of one challenge: built-in or own, never both, never neither.
        if ((c.challengeId == null) == (c.ownChallengeId == null)) put("case.challengeId", INVALID)
        if (c.status !in STATUS_RANK) put("case.status", if (c.status == null) MISSING else INVALID)
        if (c.isDaily == null) put("case.isDaily", MISSING)
        time("case.acceptedAt", c.acceptedAt, now)
        day("case.acceptedOn", c.acceptedOn, now)
        if (c.status == "CLOSED") {
            time("case.closedAt", c.closedAt, now)
            day("case.closedOn", c.closedOn, now)
        } else if (c.closedOn != null) {
            put("case.closedOn", INVALID)
        }
        time("case.updatedAt", c.updatedAt, now)
    }

    private fun MutableMap<String, String>.own(change: PushChange, now: OffsetDateTime) {
        val o = change.ownChallenge ?: return run { put("ownChallenge", MISSING) }
        if (o.id == null) put("ownChallenge.id", MISSING)
        val title = o.title?.let(::cleanTitle)
        when {
            title.isNullOrEmpty() -> put("ownChallenge.title", "empty")
            title.length > MAX_TITLE -> put("ownChallenge.title", "too_long")
            RegisterRules.isBroken(title) -> put("ownChallenge.title", INVALID)
        }
        val description = o.description?.trim().orEmpty()
        when {
            description.length > MAX_DESCRIPTION -> put("ownChallenge.description", "too_long")
            // Line breaks are kept, as on the phone.
            RegisterRules.isBroken(description) { it == '\n' || it == '\r' } ->
                put("ownChallenge.description", INVALID)
        }
        time("ownChallenge.updatedAt", o.updatedAt, now)
    }

    private fun MutableMap<String, String>.ownDelete(change: PushChange) {
        if (change.id?.let { runCatching { UUID.fromString(it) }.getOrNull() } == null) {
            put("id", if (change.id == null) MISSING else INVALID)
        }
    }

    private fun MutableMap<String, String>.commendation(change: PushChange, now: OffsetDateTime) {
        val c = change.commendation ?: return run { put("commendation", MISSING) }
        when (c.key) {
            null -> put("commendation.key", MISSING)
            !in COMMENDATIONS -> put("commendation.key", "unknown")
        }
        time("commendation.unlockedAt", c.unlockedAt, now)
    }
}
