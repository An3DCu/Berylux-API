package com.anadcurukovic.berylux.api.account

import com.anadcurukovic.berylux.api.TestAddresses
import com.anadcurukovic.berylux.api.TestDatabase
import com.jayway.jsonpath.JsonPath
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase::class)
class AccountResetTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val accountReset: AccountReset,
) {
    private val password = "correct horse battery"

    private data class Player(val id: UUID, val email: String, val access: String, val refresh: String)

    private fun post(path: String, json: String, bearer: String? = null): ResultActionsDsl = mvc.post(path) {
        contentType = MediaType.APPLICATION_JSON
        content = json
        with(TestAddresses.from())
        bearer?.let { header("Authorization", "Bearer $it") }
    }

    private fun register(): Player {
        val email = "player-${UUID.randomUUID()}@example.com"
        val json = """
            {"email":"$email","password":"$password","profile":{"name":"Marlowe","sigilSeed":7,"pickSeed":11,
            "timeZone":"Europe/Sarajevo","dayStartHour":4}}
        """.trimIndent()
        val body = post("/auth/register", json)
            .andExpect { status { isCreated() } }
            .andReturn().response.contentAsString
        val id = jdbc.sql("select id from users where email = :email")
            .param("email", email)
            .query(UUID::class.java)
            .single()
        return Player(id, email, JsonPath.read(body, "$.accessToken"), JsonPath.read(body, "$.refreshToken"))
    }

    /** The same account signed in on another phone. */
    private fun anotherPhone(player: Player): Player {
        val body = post("/auth/login", """{"email":"${player.email}","password":"$password"}""")
            .andExpect { status { isOk() } }
            .andReturn().response.contentAsString
        return player.copy(
            access = JsonPath.read(body, "$.accessToken"),
            refresh = JsonPath.read(body, "$.refreshToken"),
        )
    }

    private val phoneProfile =
        """{"name":"Spade","sigilSeed":21,"pickSeed":99,"timeZone":"Europe/Berlin","dayStartHour":6}"""

    private fun reset(player: Player, json: String = """{"password":"$password","profile":$phoneProfile}""") =
        post("/account/reset", json, player.access)

    private fun push(player: Player, vararg changes: String, access: String = player.access): String =
        post("/sync", """{"key":"${UUID.randomUUID()}","changes":[${changes.joinToString(",")}]}""", access)
            .andExpect { status { isOk() } }
            .andReturn().response.contentAsString

    private fun pull(access: String, after: Long = 0): String =
        mvc.get("/sync?after=$after") { header("Authorization", "Bearer $access") }
            .andExpect { status { isOk() } }
            .andReturn().response.contentAsString

    private val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
    private val today = LocalDate.now(ZoneOffset.UTC)
    private fun ago(minutes: Long) = now.minusSeconds(minutes * 60)

    /** An own challenge, an open case on it, a closed Easy daily case and `first_case`, pushed as a phone would. */
    private fun fill(player: Player): Things {
        val things = Things(own = UUID.randomUUID(), ownCase = UUID.randomUUID(), closed = UUID.randomUUID())
        val answer = push(
            player,
            """{"kind":"ownChallenge","ownChallenge":{"id":"${things.own}","title":"Call grandma","description":"",
                "updatedAt":"${ago(30)}"}}""",
            """{"kind":"case","case":{"id":"${things.ownCase}","ownChallengeId":"${things.own}","status":"OPEN",
                "isDaily":false,"acceptedAt":"${ago(20)}","acceptedOn":"$today","updatedAt":"${ago(20)}"}}""",
            """{"kind":"case","case":{"id":"${things.closed}","challengeId":1,"status":"CLOSED","isDaily":true,
                "acceptedAt":"${ago(40)}","acceptedOn":"$today","closedAt":"${ago(10)}","closedOn":"$today",
                "updatedAt":"${ago(10)}"}}""",
            """{"kind":"commendation","commendation":{"key":"first_case","unlockedAt":"${ago(10)}"}}""",
        )
        assertEquals(List(4) { "changed" }, JsonPath.read<List<String>>(answer, "$.results[*].result"))
        return things
    }

    private data class Things(val own: UUID, val ownCase: UUID, val closed: UUID)

    private fun count(sql: String, player: Player) =
        jdbc.sql(sql).param("id", player.id).query(Int::class.java).single()

    /** Every table that holds a player's things, and how many rows each holds for [player]. */
    private fun rowsOf(player: Player): Map<String, Int> =
        OWNED.associateWith { count("select count(*) from $it where user_id = :id", player) }

    @Test
    fun `a reset takes the account's things, logs each as gone, and gives the phone a fresh pair`() {
        val player = register()
        val things = fill(player)
        jdbc.sql(
            "update profiles set next_day_start_hour = 5, next_hour_from = now(), on_leaderboard = true " +
                "where user_id = :id",
        )
            .param("id", player.id)
            .update()

        val body = reset(player).andExpect {
            status { isOk() }
            header { string("Cache-Control", "no-store") }
        }.andReturn().response.contentAsString

        assertEquals(0, count("select count(*) from cases where user_id = :id", player))
        assertEquals(0, count("select count(*) from custom_challenges where user_id = :id", player))
        assertEquals(0, count("select count(*) from achievement_unlocks where user_id = :id", player))
        assertEquals(0, count("select count(*) from sync_batches where user_id = :id", player))
        val profile = jdbc.sql(
            """
            select name, sigil_seed, pick_seed, time_zone, day_start_hour, next_day_start_hour, next_hour_from,
                on_leaderboard from profiles where user_id = :id
            """,
        ).param("id", player.id).query { rs, _ ->
            listOf(
                rs.getString(1),
                rs.getLong(2),
                rs.getLong(3),
                rs.getString(4),
                rs.getInt(5),
                rs.getObject(6),
                rs.getObject(7),
                rs.getBoolean(8),
            )
        }.single()
        assertEquals(listOf<Any?>("Spade", 21L, 99L, "Europe/Berlin", 6, null, null, false), profile)
        // Register's profile, the four pushed things, then a delete for each of the four and the new profile.
        val logged = jdbc.sql("select entity, entity_id, op from sync_changes where user_id = :id order by seq")
            .param("id", player.id)
            .query { rs, _ -> Triple(rs.getString(1), rs.getString(2), rs.getString(3)) }
            .list()
        assertEquals(
            setOf(
                Triple("case", things.ownCase.toString(), "DELETE"),
                Triple("case", things.closed.toString(), "DELETE"),
                Triple("custom_challenge", things.own.toString(), "DELETE"),
                Triple("achievement", "first_case", "DELETE"),
            ),
            logged.drop(5).dropLast(1).toSet(),
        )
        assertEquals(Triple("profile", player.id.toString(), "UPSERT"), logged.last())
        val lastSeq = jdbc.sql("select max(seq) from sync_changes where user_id = :id").param("id", player.id)
            .query(Long::class.java).single()
        assertEquals(lastSeq, JsonPath.read<Number>(body, "$.cursor").toLong())
        assertEquals("Bearer", JsonPath.read(body, "$.tokenType"))
    }

    @Test
    fun `another player's things are untouched`() {
        val resetting = register()
        fill(resetting)
        val other = register()
        fill(other)
        val otherPhone = anotherPhone(other)
        val before = rowsOf(other)
        val otherFileStart = pull(other.access).let { JsonPath.read<String>(it, "$.fileStartedAt") }

        reset(resetting).andExpect { status { isOk() } }

        assertEquals(before, rowsOf(other))
        assertEquals(otherFileStart, JsonPath.read<String>(pull(other.access), "$.fileStartedAt"))
        val tokensFrom = jdbc.sql("select tokens_from from users where id = :id")
            .param("id", other.id)
            .query { rs, _ -> Optional.ofNullable(rs.getObject(1)) }
            .single()
        assertTrue(tokensFrom.isEmpty)
        assertEquals("Marlowe", JsonPath.read(pull(other.access), "$.changes[0].profile.name"))
        assertEquals(15, JsonPath.read<Int>(pull(otherPhone.access), "$.stats.lux"))
        post("/auth/refresh", """{"refreshToken":"${otherPhone.refresh}"}""").andExpect { status { isOk() } }
    }

    @Test
    fun `every other phone is signed out at once, and the fresh pair works`() {
        val player = register()
        val otherPhone = anotherPhone(player)
        val body = reset(player).andExpect { status { isOk() } }.andReturn().response.contentAsString

        // Both old access tokens have most of their 15 minutes left. Issued before the reset, both are refused.
        mvc.get("/sync?after=0") { header("Authorization", "Bearer ${otherPhone.access}") }
            .andExpect { status { isUnauthorized() } }
        mvc.get("/sync?after=0") { header("Authorization", "Bearer ${player.access}") }
            .andExpect { status { isUnauthorized() } }
        post("/auth/refresh", """{"refreshToken":"${otherPhone.refresh}"}""").andExpect { status { isUnauthorized() } }
        post("/auth/refresh", """{"refreshToken":"${player.refresh}"}""").andExpect { status { isUnauthorized() } }

        pull(JsonPath.read(body, "$.accessToken"))
        post("/auth/refresh", """{"refreshToken":"${JsonPath.read<String>(body, "$.refreshToken")}"}""")
            .andExpect { status { isOk() } }
        // Signing in again works as before: the other phone comes back through log in.
        anotherPhone(player)
    }

    @Test
    fun `a reset that fails part way leaves everything as it was`() {
        val player = register()
        fill(player)
        val before = rowsOf(player)

        // An hour of 99 breaks the profile's check after the deletes have run: the transaction takes them back.
        assertFailsWith<DataIntegrityViolationException> {
            accountReset.reset(player.id, PhoneProfile("Spade", 21, 99, "Europe/Berlin", dayStartHour = 99))
        }

        assertEquals(before, rowsOf(player))
        assertEquals(15, JsonPath.read<Int>(pull(player.access), "$.stats.lux"))
        post("/auth/refresh", """{"refreshToken":"${player.refresh}"}""").andExpect { status { isOk() } }
    }

    @Test
    fun `a refresh token made before the reset is refused, even one the revoke missed`() {
        val player = register()
        // As if a refresh running during the reset stored its new token after the revoke.
        jdbc.sql("update users set tokens_from = now() + interval '1 second' where id = :id")
            .param("id", player.id)
            .update()

        post("/auth/refresh", """{"refreshToken":"${player.refresh}"}""").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `a pull from before the reset sees each thing gone, and one from its cursor starts clean`() {
        val player = register()
        val things = fill(player)
        val body = reset(player).andReturn().response.contentAsString
        val access = JsonPath.read<String>(body, "$.accessToken")

        val all = pull(access)
        assertEquals(
            setOf(things.own.toString(), things.ownCase.toString(), things.closed.toString(), "first_case"),
            JsonPath.read<List<String>>(all, "$.changes[?(@.deleted == true)].id").toSet(),
        )
        // Register's profile row and the reset's both read as the profile is now.
        assertEquals(
            listOf("Spade", "Spade"),
            JsonPath.read<List<String>>(all, "$.changes[?(@.kind == 'profile')].profile.name"),
        )
        assertEquals(0, JsonPath.read<Int>(all, "$.stats.lux"))
        assertEquals(0, JsonPath.read<Int>(all, "$.stats.streak.current"))

        val fromCursor = pull(access, after = JsonPath.read<Number>(body, "$.cursor").toLong())
        assertEquals(0, JsonPath.read<List<Any>>(fromCursor, "$.changes").size)
    }

    @Test
    fun `the phone's file goes up after a reset, its commendation key too`() {
        val player = register()
        fill(player)
        val access = JsonPath.read<String>(reset(player).andReturn().response.contentAsString, "$.accessToken")

        // Fresh ids for the cases and own challenge, the same commendation key.
        fill(player.copy(access = access))

        assertEquals(15, JsonPath.read<Int>(pull(access), "$.stats.lux"))
        assertEquals(1, count("select count(*) from achievement_unlocks where user_id = :id", player))
    }

    @Test
    fun `a wrong password changes nothing`() {
        val player = register()
        fill(player)
        val before = rowsOf(player)

        reset(player, """{"password":"not the password","profile":$phoneProfile}""").andExpect {
            status { isUnauthorized() }
            jsonPath("$.title") { value("Wrong password") }
        }

        assertEquals(before, rowsOf(player))
        assertEquals("Marlowe", JsonPath.read(pull(player.access), "$.changes[0].profile.name"))
    }

    @Test
    fun `the password and the profile are asked for, each field by name`() {
        val player = register()
        reset(player, "{}").andExpect {
            status { isBadRequest() }
            jsonPath("$.problems.password") { value("missing") }
            jsonPath("$.problems.profile") { value("missing") }
        }
        val wrong = """{"name":"Spade","sigilSeed":21,"timeZone":"Mars/Base","dayStartHour":24}"""
        reset(player, """{"password":"$password","profile":$wrong}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.problems['profile.pickSeed']") { value("missing") }
            jsonPath("$.problems['profile.timeZone']") { exists() }
            jsonPath("$.problems['profile.dayStartHour']") { exists() }
        }
        assertEquals("Marlowe", JsonPath.read(pull(player.access), "$.changes[0].profile.name"))
    }

    @Test
    fun `a reset needs an access token`() {
        post("/account/reset", """{"password":"$password","profile":$phoneProfile}""").andExpect {
            status { isUnauthorized() }
        }
    }

    @Test
    fun `delete and reset share 5 password guesses in 15 minutes`() {
        val player = register()
        repeat(3) {
            mvc.delete("/account") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"password":"guess number $it"}"""
                header("Authorization", "Bearer ${player.access}")
            }.andExpect { status { isUnauthorized() } }
        }
        repeat(2) {
            reset(player, """{"password":"another guess $it","profile":$phoneProfile}""")
                .andExpect { status { isUnauthorized() } }
        }
        // The sixth try waits, even with the right password.
        reset(player).andExpect {
            status { isTooManyRequests() }
            header { exists("Retry-After") }
        }
        assertTrue(JsonPath.read<List<Any>>(pull(player.access), "$.changes").isNotEmpty())
        assertEquals("Marlowe", JsonPath.read(pull(player.access), "$.changes[0].profile.name"))
    }

    private companion object {
        val OWNED = listOf(
            "profiles",
            "custom_challenges",
            "cases",
            "refresh_tokens",
            "achievement_unlocks",
            "sync_changes",
            "sync_batches",
        )
    }
}
