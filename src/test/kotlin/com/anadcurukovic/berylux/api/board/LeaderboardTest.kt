package com.anadcurukovic.berylux.api.board

import com.anadcurukovic.berylux.api.TestAddresses
import com.anadcurukovic.berylux.api.TestDatabase
import com.anadcurukovic.berylux.api.stats.PlayerStatsCounter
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
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Each test plays in a week of its own, years ahead. No other test's players earn Lux in it.
 * Players at 0 from other tests can still sit at the bottom: the tests look at the players they made.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase::class)
class LeaderboardTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val board: Leaderboard,
    @Autowired private val stats: PlayerStatsCounter,
) {
    private fun player(name: String, onBoard: Boolean = true, zone: String = "Europe/Sarajevo"): UUID {
        val id = UUID.randomUUID()
        jdbc.sql("insert into users (id, email, password_hash) values (:id, :email, 'hash')")
            .param("id", id).param("email", "$id@example.com").update()
        jdbc.sql(
            """
            insert into profiles (user_id, name, sigil_seed, pick_seed, time_zone, day_start_hour, on_leaderboard)
            values (:id, :name, 7, 11, :zone, 4, :board)
            """,
        ).param("id", id).param("name", name).param("zone", zone).param("board", onBoard).update()
        return id
    }

    private fun builtIn(difficulty: String): Long =
        jdbc.sql("select min(id) from challenges where difficulty = :d").param("d", difficulty)
            .query(Long::class.java).single()

    /** A case on [day], closed at [at] and stored by the server then, unless it's [status] something else. */
    private fun UUID.case(
        day: String,
        at: String,
        difficulty: String? = "EASY",
        daily: Boolean = false,
        status: String = "CLOSED",
    ) {
        val own = if (difficulty == null) ownChallenge(this) else null
        val closed = status == "CLOSED"
        jdbc.sql(
            """
            insert into cases (id, user_id, challenge_id, custom_challenge_id, status, is_daily, accepted_at,
                accepted_on, closed_at, closed_on, updated_at, closed_stored_at)
            values (:id, :user, :challenge, :own, :status, :daily, :at::timestamptz, :day::date,
                :closedAt::timestamptz, :closedOn::date, :at::timestamptz, :closedAt::timestamptz)
            """,
        )
            .param("id", UUID.randomUUID())
            .param("user", this)
            .param("challenge", difficulty?.let(::builtIn))
            .param("own", own)
            .param("status", status)
            .param("daily", daily)
            .param("at", at)
            .param("day", day)
            .param("closedAt", at.takeIf { closed })
            .param("closedOn", day.takeIf { closed })
            .update()
    }

    private fun ownChallenge(user: UUID): UUID {
        val id = UUID.randomUUID()
        jdbc.sql("insert into custom_challenges (id, user_id, title, updated_at) values (:id, :user, 'Own', now())")
            .param("id", id).param("user", user).update()
        return id
    }

    private fun read(viewer: UUID, now: String) = assertNotNull(board.board(viewer, Instant.parse(now)))

    /** The viewer's players' rows, by name, as places and Lux. */
    private fun BoardAnswer.of(vararg names: String) = rows.filter { it.name in names }.map { it.name to it.lux }

    @Test
    fun `the board counts the Lux players on it earned in the viewer's week`() {
        // The cases of DatabaseTest's board test from #2, in the week of Monday 10 March 2031.
        val sam = player("Sam #22a")
        val kit = player("Kit #22a", onBoard = false)
        // A Medium daily (38) on Thursday and an Easy (10) on Sunday: 48. An own challenge pays nothing.
        sam.case("2031-03-13", "2031-03-13T10:00:00Z", "MEDIUM", daily = true)
        sam.case("2031-03-16", "2031-03-16T10:00:00Z", "EASY")
        sam.case("2031-03-14", "2031-03-14T10:00:00Z", difficulty = null)
        // Monday the 17th starts the next week: a Hard, 50. Dropped and open cases count for nothing.
        sam.case("2031-03-17", "2031-03-17T10:00:00Z", "HARD")
        sam.case("2031-03-12", "2031-03-12T10:00:00Z", "HARD", status = "DROPPED")
        sam.case("2031-03-12", "2031-03-12T11:00:00Z", "HARD", status = "OPEN")
        // Kit isn't on the board.
        kit.case("2031-03-13", "2031-03-13T10:00:00Z", "HARD")

        val thisWeek = read(sam, "2031-03-12T12:00:00Z")
        val nextWeek = read(sam, "2031-03-18T12:00:00Z")

        assertEquals(LocalDate.of(2031, 3, 10), thisWeek.weekStart)
        assertEquals(listOf("Sam #22a" to 48), thisWeek.of("Sam #22a", "Kit #22a"))
        assertEquals(listOf("Sam #22a" to 50), nextWeek.of("Sam #22a", "Kit #22a"))
        assertEquals(BoardRow(1, "Sam #22a", 7, 48, you = true), thisWeek.yours)
    }

    @Test
    fun `the board believes the first 5 closes of a day, while the player's own Lux counts them all`() {
        val ace = player("Ace #22b")
        // Two Hard daily cases, then five Hard, on Wednesday 9 April 2031.
        ace.case("2031-04-09", "2031-04-09T10:00:00Z", "HARD", daily = true)
        ace.case("2031-04-09", "2031-04-09T10:01:00Z", "HARD", daily = true)
        for (minute in 2..6) ace.case("2031-04-09", "2031-04-09T10:0$minute:00Z", "HARD")

        // 75 + 50 + 50 + 50 + 50 on the board. All seven for the player: 75 + 75 + 5 x 50.
        assertEquals(listOf("Ace #22b" to 275), read(ace, "2031-04-09T12:00:00Z").of("Ace #22b"))
        assertEquals(400, stats.of(ace, Instant.parse("2031-04-09T12:00:00Z"))?.lux)
    }

    @Test
    fun `a tie goes to whoever got there first, and players at 0 sit below`() {
        val later = player("Later #22c")
        val earlier = player("Earlier #22c")
        val idle = player("Idle #22c")
        val ownOnly = player("Own #22c")
        later.case("2031-05-14", "2031-05-14T10:00:00Z")
        later.case("2031-05-14", "2031-05-14T11:00:00Z")
        earlier.case("2031-05-14", "2031-05-14T09:00:00Z")
        earlier.case("2031-05-14", "2031-05-14T10:30:00Z")
        ownOnly.case("2031-05-14", "2031-05-14T08:00:00Z", difficulty = null)

        val answer = read(idle, "2031-05-14T12:00:00Z")

        val earned = answer.rows.filter { it.lux > 0 }
        assertEquals(listOf(1 to "Earlier #22c", 2 to "Later #22c"), earned.map { it.place to it.name })
        // Players at 0 from other tests may sit between them: each of these two sees their own row below.
        for (zero in listOf(idle, ownOnly)) {
            val row = checkNotNull(read(zero, "2031-05-14T12:00:00Z").yours)
            assertEquals(0, row.lux)
            assertTrue(row.place > 2)
        }
    }

    @Test
    fun `the 51st player sees their own row below the top 50, and one inside it isn't listed twice`() {
        // 51 players, one Easy each on Wednesday 11 June 2031, a minute apart: the earliest is first.
        val players = (1..51).map { n ->
            player("P$n #22d").also { it.case("2031-06-11", "2031-06-11T10:%02d:00Z".format(n)) }
        }

        val last = read(players[50], "2031-06-11T12:00:00Z")
        val third = read(players[2], "2031-06-11T12:00:00Z")

        assertEquals(50, last.rows.size)
        assertEquals((1..50).map { "P$it #22d" }, last.rows.map { it.name })
        assertTrue(last.rows.none { it.you })
        assertEquals(BoardRow(51, "P51 #22d", 7, 10, you = true), last.yours)
        assertEquals(listOf(3), third.rows.filter { it.you }.map { it.place })
        assertEquals(third.rows[2], third.yours)
    }

    @Test
    fun `the week is the viewer's, from the Monday of their game day`() {
        val night = player("Night #22e")
        // Sunday 13 July 2031 in Sarajevo, and a close at 03:30 on Monday the 14th, still Sunday's game day.
        night.case("2031-07-13", "2031-07-14T01:30:00Z")

        // 03:30 on Monday in Sarajevo (UTC+2): still Sunday's game day, the week of 7 July.
        val before = read(night, "2031-07-14T01:30:00Z")
        // 04:00 on Monday: the new week.
        val after = read(night, "2031-07-14T02:00:00Z")

        assertEquals(LocalDate.of(2031, 7, 7), before.weekStart)
        assertEquals(10, before.yours?.lux)
        assertEquals(LocalDate.of(2031, 7, 14), after.weekStart)
        assertEquals(0, after.yours?.lux)
    }

    @Test
    fun `a close stored without its times counts at its last change`() {
        // A closed case written before V6 has no closed_stored_at, and the schema allows no closed_at.
        val quiet = player("Quiet #22i")
        jdbc.sql(
            """
            insert into cases (id, user_id, challenge_id, status, is_daily, accepted_at, accepted_on, closed_on,
                updated_at)
            values (:id, :user, :challenge, 'CLOSED', false, '2031-11-12T09:00:00Z', '2031-11-12', '2031-11-12',
                '2031-11-12T10:00:00Z')
            """,
        ).param("id", UUID.randomUUID()).param("user", quiet).param("challenge", builtIn("HARD")).update()

        assertEquals(50, read(quiet, "2031-11-12T12:00:00Z").yours?.lux)
        assertEquals(50, stats.of(quiet, Instant.parse("2031-11-12T12:00:00Z"))?.lux)
    }

    @Test
    fun `a tie goes by when the server stored the closes, not the time the phone sent`() {
        val honest = player("Honest #22j")
        val backdated = player("Backdated #22j")
        honest.case("2031-12-10", "2031-12-10T10:00:00Z", "HARD")
        // Sent with a close at the start of 2001, stored an hour after the honest one.
        jdbc.sql(
            """
            insert into cases (id, user_id, challenge_id, status, is_daily, accepted_at, accepted_on, closed_at,
                closed_on, updated_at, closed_stored_at)
            values (:id, :user, :challenge, 'CLOSED', false, '2001-01-01T00:00:00Z', '2031-12-10',
                '2001-01-01T00:00:00Z', '2031-12-10', '2001-01-01T00:00:00Z', '2031-12-10T11:00:00Z')
            """,
        ).param("id", UUID.randomUUID()).param("user", backdated).param("challenge", builtIn("HARD")).update()

        val rows = read(honest, "2031-12-10T12:00:00Z").rows.filter { it.name.endsWith("#22j") }

        assertEquals(listOf("Honest #22j" to 50, "Backdated #22j" to 50), rows.map { it.name to it.lux })
        assertEquals(listOf(1, 2), rows.map { it.place })
    }

    @Test
    fun `a drop doesn't lower the board`() {
        val dropper = player("Drop #22f")
        dropper.case("2031-08-13", "2031-08-13T10:00:00Z", "HARD")
        dropper.case("2031-08-13", "2031-08-13T11:00:00Z", "HARD", status = "DROPPED")

        assertEquals(50, read(dropper, "2031-08-13T12:00:00Z").yours?.lux)
    }

    @Test
    fun `leaving the board or deleting the account takes the row off at once`() {
        val viewer = player("View #22g")
        val leaver = player("Leave #22g")
        val gone = player("Gone #22g")
        leaver.case("2031-09-10", "2031-09-10T10:00:00Z")
        gone.case("2031-09-10", "2031-09-10T10:00:00Z")
        assertEquals(2, read(viewer, "2031-09-10T12:00:00Z").of("Leave #22g", "Gone #22g").size)

        jdbc.sql("update profiles set on_leaderboard = false where user_id = :id").param("id", leaver).update()
        jdbc.sql("delete from users where id = :id").param("id", gone).update()

        assertEquals(emptyList(), read(viewer, "2031-09-10T12:00:00Z").of("Leave #22g", "Gone #22g"))
        assertNull(read(leaver, "2031-09-10T12:00:00Z").yours)
    }

    @Test
    fun `a player not on the board can read it, without a row of their own`() {
        val onBoard = player("On #22h")
        val reader = player("Reader #22h", onBoard = false)
        onBoard.case("2031-10-15", "2031-10-15T10:00:00Z")

        val answer = read(reader, "2031-10-15T12:00:00Z")

        assertEquals(listOf("On #22h" to 10), answer.of("On #22h", "Reader #22h"))
        assertNull(answer.yours)
        assertTrue(answer.rows.none { it.you })
    }

    /** A registered player's access token and id. */
    private fun registered(): Pair<String, UUID> {
        val email = "player-${UUID.randomUUID()}@example.com"
        val json = """
            {"email":"$email","password":"correct horse battery",
            "profile":{"name":"Marlowe","sigilSeed":7,"pickSeed":11,"timeZone":"Europe/Sarajevo","dayStartHour":4}}
        """.trimIndent()
        val body = mvc.post("/auth/register") {
            contentType = MediaType.APPLICATION_JSON
            content = json
            with(TestAddresses.from())
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        val id = jdbc.sql("select id from users where email = :email").param("email", email).query(UUID::class.java)
            .single()
        return JsonPath.read<String>(body, "$.accessToken") to id
    }

    @Test
    fun `a row carries the place, name, sigil, Lux and whether it's you, and nothing else`() {
        val (token, id) = registered()
        // Put the new player on the board: their own row is then in the answer.
        jdbc.sql("update profiles set on_leaderboard = true where user_id = :id").param("id", id).update()

        val body = mvc.get("/leaderboard") { header("Authorization", "Bearer $token") }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString

        assertEquals(setOf("weekStart", "rows", "yours"), JsonPath.read<Map<String, Any>>(body, "$").keys)
        val rowKeys = setOf("place", "name", "sigilSeed", "lux", "you")
        assertEquals(rowKeys, JsonPath.read<Map<String, Any>>(body, "$.yours").keys)
        for (row in JsonPath.read<List<Map<String, Any>>>(body, "$.rows")) assertEquals(rowKeys, row.keys)
    }

    @Test
    fun `the board needs an access token`() {
        mvc.get("/leaderboard").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `an account reads the board 30 times a minute`() {
        val (token) = registered()
        repeat(30) {
            mvc.get("/leaderboard") { header("Authorization", "Bearer $token") }.andExpect { status { isOk() } }
        }

        mvc.get("/leaderboard") { header("Authorization", "Bearer $token") }.andExpect {
            status { isTooManyRequests() }
            header { exists("Retry-After") }
        }
    }
}
