package com.anadcurukovic.berylux.api.stats

import com.anadcurukovic.berylux.api.TestAddresses
import com.anadcurukovic.berylux.api.TestDatabase
import com.jayway.jsonpath.JsonPath
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Every number here is worked out by hand from the cases each test writes. Players are in
 * Sarajevo, with game days from 4 AM.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase::class)
class PlayerStatsTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val counter: PlayerStatsCounter,
) {
    private data class Player(val id: UUID, val access: String)

    private val sarajevo = ZoneId.of("Europe/Sarajevo")

    private fun register(): Player {
        val email = "player-${UUID.randomUUID()}@example.com"
        val json = """
            {"email":"$email","password":"correct horse battery","profile":{"name":"Marlowe","sigilSeed":7,
            "pickSeed":11,"timeZone":"Europe/Sarajevo","dayStartHour":4}}
        """.trimIndent()
        val body = mvc.post("/auth/register") {
            contentType = MediaType.APPLICATION_JSON
            content = json
            with(TestAddresses.from())
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        val id = jdbc.sql("select id from users where email = :email").param("email", email).query(UUID::class.java)
            .single()
        return Player(id, JsonPath.read(body, "$.accessToken"))
    }

    private fun builtIn(difficulty: String): Long =
        jdbc.sql("select min(id) from challenges where difficulty = :d").param("d", difficulty)
            .query(Long::class.java).single()

    private fun ownChallenge(player: Player): UUID {
        val id = UUID.randomUUID()
        jdbc.sql("insert into custom_challenges (id, user_id, title, updated_at) values (:id, :user, 'Own', now())")
            .param("id", id).param("user", player.id).update()
        return id
    }

    /** A case at [at]: closed then, or dropped then, or left in [status] with no close. */
    private fun Player.case(
        status: String,
        at: String,
        challenge: Long? = null,
        own: UUID? = null,
        daily: Boolean = false,
    ) {
        val instant = Instant.parse(at)
        val closed = status == "CLOSED"
        jdbc.sql(
            """
            insert into cases (id, user_id, challenge_id, custom_challenge_id, status, is_daily, accepted_at,
                accepted_on, closed_at, closed_on, updated_at)
            values (:id, :user, :challenge, :own, :status, :daily, :at::timestamptz - interval '1 hour', :day,
                :closedAt::timestamptz, :closedOn, :at::timestamptz)
            """,
        )
            .param("id", UUID.randomUUID())
            .param("user", id)
            .param("challenge", challenge)
            .param("own", own)
            .param("status", status)
            .param("daily", daily)
            .param("at", at)
            .param("day", GameDay.of(instant, sarajevo, 4))
            .param("closedAt", at.takeIf { closed })
            .param("closedOn", GameDay.of(instant, sarajevo, 4).takeIf { closed })
            .update()
    }

    private fun stats(player: Player, now: String) = assertNotNull(counter.of(player.id, Instant.parse(now)))

    private fun nov(day: Int) = LocalDate.of(2026, 11, day)

    @Test
    fun `a new player has nothing yet`() {
        val stats = stats(register(), "2026-11-10T12:00:00Z")
        assertEquals(PlayerStats(0, GemRank.GOSHENITE, StreakNumbers(0, 0, 0, false, emptyList())), stats)
    }

    @Test
    fun `Lux comes from closes and drops in order, floored at 0, and own cases count for the streak`() {
        val player = register()
        val own = ownChallenge(player)
        // 0: a drop with nothing to lose costs nothing.
        player.case("DROPPED", "2026-11-07T09:00:00Z", own = own)
        // 10: an Easy close.
        player.case("CLOSED", "2026-11-07T10:00:00Z", challenge = builtIn("EASY"))
        // 85: a Hard daily close, 75.
        player.case("CLOSED", "2026-11-08T10:00:00Z", challenge = builtIn("HARD"), daily = true)
        // 80: a drop.
        player.case("DROPPED", "2026-11-08T11:00:00Z", challenge = builtIn("MEDIUM"))
        // Nothing: a cold case, an open one, and a close on an own challenge (a streak day all the same).
        player.case("COLD", "2026-11-08T12:00:00Z", challenge = builtIn("MEDIUM"))
        player.case("OPEN", "2026-11-10T09:00:00Z", challenge = builtIn("MEDIUM"))
        player.case("CLOSED", "2026-11-09T10:00:00Z", own = own)

        // 13:00 in Sarajevo on 10 November: closes on the 7th, 8th and 9th, nothing yet today.
        val stats = stats(player, "2026-11-10T12:00:00Z")

        assertEquals(80, stats.lux)
        assertEquals(GemRank.GOSHENITE, stats.rank)
        assertEquals(StreakNumbers(3, 3, 0, false, emptyList()), stats.streak)
    }

    @Test
    fun `a close and a drop at the same moment count the close first`() {
        val player = register()
        player.case("DROPPED", "2026-11-07T10:00:00Z", challenge = builtIn("MEDIUM"))
        player.case("CLOSED", "2026-11-07T10:00:00Z", challenge = builtIn("EASY"))

        // Close first: 10, then 5. A drop first would have cost nothing and left 10.
        assertEquals(5, stats(player, "2026-11-10T12:00:00Z").lux)
    }

    @Test
    fun `the rank follows the Lux`() {
        val player = register()
        // Ten Hard daily closes on ten days: 750 Lux, heliodor from 500.
        for (day in 1..10) {
            player.case("CLOSED", "2026-11-%02dT10:00:00Z".format(day), challenge = builtIn("HARD"), daily = true)
        }

        val stats = stats(player, "2026-11-10T12:00:00Z")

        assertEquals(750, stats.lux)
        assertEquals(GemRank.HELIODOR, stats.rank)
        // Ten days in a row today: a freeze at seven.
        assertEquals(StreakNumbers(10, 10, 1, true, emptyList()), stats.streak)
    }

    @Test
    fun `a freeze saves a missed day on the player's own game days`() {
        val player = register()
        for (day in 1..7) player.case("CLOSED", "2026-11-%02dT10:00:00Z".format(day), challenge = builtIn("EASY"))
        // 02:30 UTC on the 10th is 03:30 in Sarajevo: still the 9th's game day.
        player.case("CLOSED", "2026-11-10T02:30:00Z", challenge = builtIn("EASY"))

        val stats = stats(player, "2026-11-10T02:45:00Z")

        assertEquals(StreakNumbers(8, 8, 0, true, listOf(nov(8))), stats.streak)
    }

    @Test
    fun `a waiting start hour counts from its moment`() {
        val player = register()
        // 11:00 in Sarajevo on the 9th.
        player.case("CLOSED", "2026-11-09T10:00:00Z", challenge = builtIn("EASY"))
        jdbc.sql(
            """
            update profiles set next_day_start_hour = 6, next_hour_from = '2026-11-10T03:00:00Z'
            where user_id = :user
            """,
        ).param("user", player.id).update()

        // 05:00 in Sarajevo on the 10th, after 6 AM took over at 04:00: still the 9th's game day.
        assertEquals(true, stats(player, "2026-11-10T04:00:00Z").streak.doneToday)

        // With 4 AM still in force, 05:00 is the 10th, and the 9th's close was yesterday.
        jdbc.sql("update profiles set next_day_start_hour = null, next_hour_from = null where user_id = :user")
            .param("user", player.id).update()
        assertEquals(StreakNumbers(1, 1, 0, false, emptyList()), stats(player, "2026-11-10T04:00:00Z").streak)
    }

    @Test
    fun `another player's cases never move your numbers`() {
        val mine = register()
        val theirs = register()
        theirs.case("CLOSED", "2026-11-09T10:00:00Z", challenge = builtIn("HARD"))
        theirs.case("DROPPED", "2026-11-09T11:00:00Z", challenge = builtIn("HARD"))

        val nothing = PlayerStats(0, GemRank.GOSHENITE, StreakNumbers(0, 0, 0, false, emptyList()))
        assertEquals(nothing, stats(mine, "2026-11-10T12:00:00Z"))
        // Theirs: 50, then 45.
        assertEquals(45, stats(theirs, "2026-11-10T12:00:00Z").lux)
    }

    @Test
    fun `every pull carries the whole account's numbers`() {
        val player = register()
        // A Hard close a minute ago. Right after 4 AM it may be yesterday's game day: the streak is 1 either way.
        player.case("CLOSED", Instant.now().minusSeconds(60).toString(), challenge = builtIn("HARD"))

        val first = mvc.get("/sync") { header("Authorization", "Bearer ${player.access}") }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        val cursor = JsonPath.read<Number>(first, "$.cursor").toString()
        // Nothing new after the cursor: the numbers still come.
        val empty = mvc.get("/sync") {
            param("after", cursor)
            header("Authorization", "Bearer ${player.access}")
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString

        for (body in listOf(first, empty)) {
            assertEquals(50, JsonPath.read<Int>(body, "$.stats.lux"))
            assertEquals("GOSHENITE", JsonPath.read(body, "$.stats.rank"))
            assertEquals(1, JsonPath.read<Int>(body, "$.stats.streak.current"))
        }
    }

    @Test
    fun `the weekly board counts a close as the rules do`() {
        val player = register()
        jdbc.sql("update profiles set on_leaderboard = true where user_id = :user").param("user", player.id).update()
        // One close a week, from Monday 2 November: Easy, Medium, Hard, then the three as daily cases.
        val kinds = listOf(false, true).flatMap { daily ->
            listOf("EASY", "MEDIUM", "HARD").map { it to daily }
        }
        kinds.forEachIndexed { week, (difficulty, daily) ->
            val monday = LocalDate.of(2026, 11, 2).plusWeeks(week.toLong())
            player.case("CLOSED", "${monday}T10:00:00Z", challenge = builtIn(difficulty), daily = daily)
        }

        val board = jdbc.sql("select lux from weekly_leaderboard where user_id = :user order by week_start")
            .param("user", player.id).query(Int::class.java).list()

        assertEquals(kinds.map { (difficulty, daily) -> LuxRules.forCase(difficulty, daily) }, board)
        assertEquals(listOf(10, 25, 50, 15, 38, 75), board)
    }
}
