package com.anadcurukovic.berylux.api.sync

import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.test.assertEquals

/** The push's checks on a fixed clock: 15 December 2026, 12:00 UTC. Every edge worked out by hand. */
class PushRulesTest {
    private val now = OffsetDateTime.parse("2026-12-15T12:00:00Z")
    private val updated = OffsetDateTime.parse("2026-12-15T11:00:00Z")

    private val profile = ProfileInput(
        name = "Marlowe",
        sigilSeed = 7,
        timeZone = "Europe/Sarajevo",
        dayStartHour = 4,
        onLeaderboard = false,
        updatedAt = updated,
    )
    private val case = CaseInput(
        id = UUID.randomUUID(),
        challengeId = 1,
        status = "OPEN",
        isDaily = false,
        acceptedAt = updated,
        acceptedOn = LocalDate.parse("2026-12-15"),
        updatedAt = updated,
    )
    private val own = OwnChallengeInput(id = UUID.randomUUID(), title = "Call grandma", updatedAt = updated)

    private fun problems(change: PushChange?) = PushRules.problems(change, now)

    private fun ofProfile(p: ProfileInput) = problems(PushChange(kind = "profile", profile = p))

    private fun ofCase(c: CaseInput) = problems(PushChange(kind = "case", case = c))

    private fun ofOwn(o: OwnChallengeInput) = problems(PushChange(kind = "ownChallenge", ownChallenge = o))

    private fun ofCommendation(c: CommendationInput) = problems(PushChange(kind = "commendation", commendation = c))

    @Test
    fun `a good change of each kind passes`() {
        assertEquals(emptyMap(), ofProfile(profile))
        assertEquals(emptyMap(), ofCase(case))
        assertEquals(emptyMap(), ofOwn(own))
        assertEquals(emptyMap(), ofCommendation(CommendationInput("first_case", updated)))
        val delete = PushChange(kind = "ownChallenge", deleted = true, id = "${UUID.randomUUID()}")
        assertEquals(emptyMap(), problems(delete))
    }

    @Test
    fun `a time up to 5 minutes ahead passes and one second more doesn't`() {
        assertEquals(emptyMap(), ofOwn(own.copy(updatedAt = OffsetDateTime.parse("2026-12-15T12:05:00Z"))))
        assertEquals(
            mapOf("ownChallenge.updatedAt" to "in_future"),
            ofOwn(own.copy(updatedAt = OffsetDateTime.parse("2026-12-15T12:05:01Z"))),
        )
        // The same instant written in another zone is the same instant.
        assertEquals(emptyMap(), ofOwn(own.copy(updatedAt = OffsetDateTime.parse("2026-12-15T13:05:00+01:00"))))
    }

    @Test
    fun `a waiting start hour may begin up to 2 days ahead`() {
        val waiting = profile.copy(nextDayStartHour = 6)
        assertEquals(emptyMap(), ofProfile(waiting.copy(nextHourFrom = OffsetDateTime.parse("2026-12-17T12:00:00Z"))))
        assertEquals(
            mapOf("profile.nextHourFrom" to "in_future"),
            ofProfile(waiting.copy(nextHourFrom = OffsetDateTime.parse("2026-12-17T12:00:01Z"))),
        )
        // The hour and its moment come together.
        assertEquals(mapOf("profile.nextHourFrom" to "invalid"), ofProfile(waiting))
        // Every other time keeps the 5 minutes.
        assertEquals(
            mapOf("profile.updatedAt" to "in_future"),
            ofProfile(profile.copy(updatedAt = OffsetDateTime.parse("2026-12-15T13:00:00Z"))),
        )
    }

    @Test
    fun `nothing before 2000 passes`() {
        assertEquals(emptyMap(), ofOwn(own.copy(updatedAt = OffsetDateTime.parse("2000-01-01T00:00:00Z"))))
        assertEquals(
            mapOf("ownChallenge.updatedAt" to "out_of_range"),
            ofOwn(own.copy(updatedAt = OffsetDateTime.parse("1999-12-31T23:59:59Z"))),
        )
        assertEquals(
            mapOf("case.acceptedOn" to "out_of_range"),
            ofCase(case.copy(acceptedOn = LocalDate.parse("1999-12-31"))),
        )
    }

    @Test
    fun `a game day is at most one day past UTC's date`() {
        // 12:00 UTC plus 5 minutes is still the 15th. The 16th passes, the 17th doesn't.
        assertEquals(emptyMap(), ofCase(case.copy(acceptedOn = LocalDate.parse("2026-12-16"))))
        assertEquals(
            mapOf("case.acceptedOn" to "in_future"),
            ofCase(case.copy(acceptedOn = LocalDate.parse("2026-12-17"))),
        )
    }

    @Test
    fun `a case names one challenge and has a close only when closed`() {
        assertEquals(mapOf("case.challengeId" to "invalid"), ofCase(case.copy(ownChallengeId = UUID.randomUUID())))
        assertEquals(mapOf("case.challengeId" to "invalid"), ofCase(case.copy(challengeId = null)))
        assertEquals(
            mapOf("case.closedAt" to "missing", "case.closedOn" to "missing"),
            ofCase(case.copy(status = "CLOSED")),
        )
        assertEquals(mapOf("case.closedOn" to "invalid"), ofCase(case.copy(closedOn = LocalDate.parse("2026-12-15"))))
        assertEquals(mapOf("case.status" to "invalid"), ofCase(case.copy(status = "SOLVED")))
    }

    @Test
    fun `a title is cleaned as the app cleans it before it's measured`() {
        assertEquals("Call grandma", PushRules.cleanTitle("  Call \t  grandma "))
        // 40 letters with a run of spaces in the middle is 41 once cleaned: one too many.
        assertEquals(emptyMap(), ofOwn(own.copy(title = "a".repeat(20) + "     " + "b".repeat(19))))
        assertEquals(
            mapOf("ownChallenge.title" to "too_long"),
            ofOwn(own.copy(title = "a".repeat(20) + "     " + "b".repeat(20))),
        )
        assertEquals(mapOf("ownChallenge.title" to "empty"), ofOwn(own.copy(title = "   ")))
        assertEquals(mapOf("ownChallenge.description" to "too_long"), ofOwn(own.copy(description = "d".repeat(201))))
        assertEquals(emptyMap(), ofOwn(own.copy(description = "  " + "d".repeat(200) + "  ")))
    }

    @Test
    fun `control characters are turned away, line breaks in a description kept`() {
        assertEquals(mapOf("ownChallenge.title" to "invalid"), ofOwn(own.copy(title = "Call\u0000grandma")))
        assertEquals(mapOf("ownChallenge.description" to "invalid"), ofOwn(own.copy(description = "a\u0000b")))
        assertEquals(emptyMap(), ofOwn(own.copy(description = "First line\nSecond line")))
        assertEquals(mapOf("profile.name" to "invalid"), ofProfile(profile.copy(name = "Mar\u0000lowe")))
        // Half of a character pair, alone or at the end, can't be stored. A whole pair can.
        assertEquals(mapOf("ownChallenge.title" to "invalid"), ofOwn(own.copy(title = "Call \uD800 grandma")))
        assertEquals(mapOf("ownChallenge.title" to "invalid"), ofOwn(own.copy(title = "Call grandma\uD83D")))
        assertEquals(mapOf("ownChallenge.title" to "invalid"), ofOwn(own.copy(title = "Call \uDE00grandma")))
        assertEquals(emptyMap(), ofOwn(own.copy(title = "Call grandma \uD83D\uDE00")))
    }

    @Test
    fun `only the app's own commendation keys pass`() {
        assertEquals(17, PushRules.COMMENDATIONS.size)
        assertEquals(emptyMap(), ofCommendation(CommendationInput("rank_red_beryl", updated)))
        assertEquals(mapOf("commendation.key" to "unknown"), ofCommendation(CommendationInput("rank_diamond", updated)))
        assertEquals(mapOf("commendation.key" to "missing"), ofCommendation(CommendationInput(null, updated)))
    }

    @Test
    fun `only an own challenge can be deleted`() {
        assertEquals(
            mapOf("deleted" to "not_allowed"),
            problems(PushChange(kind = "case", deleted = true, case = case)),
        )
        val unlock = CommendationInput("first_case", updated)
        assertEquals(
            mapOf("deleted" to "not_allowed"),
            problems(PushChange(kind = "commendation", deleted = true, commendation = unlock)),
        )
        assertEquals(
            mapOf("deleted" to "not_allowed"),
            problems(PushChange(kind = "profile", deleted = true, profile = profile)),
        )
        assertEquals(mapOf("id" to "invalid"), problems(PushChange(kind = "ownChallenge", deleted = true, id = "x")))
    }

    @Test
    fun `an empty or unknown change names its kind`() {
        assertEquals(mapOf("kind" to "missing"), problems(null))
        assertEquals(mapOf("kind" to "missing"), problems(PushChange()))
        assertEquals(mapOf("kind" to "unknown"), problems(PushChange(kind = "settings")))
        assertEquals(mapOf("profile" to "missing"), problems(PushChange(kind = "profile")))
    }
}
