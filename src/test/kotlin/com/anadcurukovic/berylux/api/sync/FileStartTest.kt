package com.anadcurukovic.berylux.api.sync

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
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** The pull says when the account's file started and whether it holds anything. A reset starts a new file. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase::class)
class FileStartTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
) {
    private val password = "correct horse battery"

    private data class Player(val id: UUID, val access: String)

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
        return Player(id, JsonPath.read(body, "$.accessToken"))
    }

    private fun pull(access: String, after: Long = 0): String =
        mvc.get("/sync?after=$after") { header("Authorization", "Bearer $access") }
            .andExpect { status { isOk() } }
            .andReturn().response.contentAsString

    private fun push(player: Player, vararg changes: String) {
        val answer = post(
            "/sync",
            """{"key":"${UUID.randomUUID()}","changes":[${changes.joinToString(",")}]}""",
            player.access,
        ).andExpect { status { isOk() } }.andReturn().response.contentAsString
        assertEquals(List(changes.size) { "changed" }, JsonPath.read<List<String>>(answer, "$.results[*].result"))
    }

    private val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
    private val today = LocalDate.now(ZoneOffset.UTC)

    private fun closedCase() = """{"kind":"case","case":{"id":"${UUID.randomUUID()}","challengeId":1,"status":"CLOSED",
        "isDaily":false,"acceptedAt":"${now.minusSeconds(600)}","acceptedOn":"$today",
        "closedAt":"${now.minusSeconds(60)}","closedOn":"$today","updatedAt":"${now.minusSeconds(60)}"}}"""

    private fun ownChallenge(id: UUID) = """{"kind":"ownChallenge","ownChallenge":{"id":"$id","title":"Call grandma",
        "description":"","updatedAt":"${now.minusSeconds(120)}"}}"""

    private fun instant(text: String): Instant = OffsetDateTime.parse(text).toInstant()

    private fun fileStart(player: Player): Instant =
        jdbc.sql("select file_started_at from users where id = :id")
            .param("id", player.id)
            .query { rs, _ -> rs.getObject(1, OffsetDateTime::class.java).toInstant() }
            .single()

    private fun hasFile(player: Player): Boolean = JsonPath.read(pull(player.access), "$.hasFile")

    @Test
    fun `a new account's file starts when it was made, and holds nothing`() {
        val player = register()
        val made = jdbc.sql("select created_at from users where id = :id")
            .param("id", player.id)
            .query { rs, _ -> rs.getObject(1, OffsetDateTime::class.java).toInstant() }
            .single()

        val body = pull(player.access)

        assertEquals(made, instant(JsonPath.read(body, "$.fileStartedAt")))
        assertEquals(false, JsonPath.read(body, "$.hasFile"))
    }

    @Test
    fun `a case, an own challenge or a commendation each make a file`() {
        val withCase = register()
        push(withCase, closedCase())
        val withOwn = register()
        push(withOwn, ownChallenge(UUID.randomUUID()))
        val withCommendation = register()
        push(withCommendation, """{"kind":"commendation","commendation":{"key":"first_case","unlockedAt":"$now"}}""")

        assertEquals(listOf(true, true, true), listOf(withCase, withOwn, withCommendation).map(::hasFile))
    }

    @Test
    fun `an own challenge deleted isn't a file`() {
        val player = register()
        val own = UUID.randomUUID()
        push(player, ownChallenge(own))
        push(player, """{"kind":"ownChallenge","id":"$own","deleted":true}""")

        assertEquals(false, hasFile(player))
    }

    @Test
    fun `another player's things don't make a file`() {
        val mine = register()
        val theirs = register()
        push(theirs, closedCase())

        assertEquals(false, hasFile(mine))
        assertEquals(true, hasFile(theirs))
    }

    @Test
    fun `a reset starts a new file, and its answer carries the new start and the profile's time`() {
        val player = register()
        push(player, closedCase())
        val before = fileStart(player)
        val profile = """{"name":"Spade","sigilSeed":21,"pickSeed":99,"timeZone":"Europe/Berlin","dayStartHour":6}"""

        val answer = post("/account/reset", """{"password":"$password","profile":$profile}""", player.access)
            .andExpect { status { isOk() } }
            .andReturn().response.contentAsString
        val access = JsonPath.read<String>(answer, "$.accessToken")

        val started = instant(JsonPath.read(answer, "$.fileStartedAt"))
        assertNotEquals(before, started)
        assertEquals(fileStart(player), started)
        // A pull from the reset's cursor brings no rows. It still says when the file started.
        val fromCursor = pull(access, after = JsonPath.read<Number>(answer, "$.cursor").toLong())
        assertEquals(started, instant(JsonPath.read(fromCursor, "$.fileStartedAt")))
        assertEquals(false, JsonPath.read(fromCursor, "$.hasFile"))
        // The profile's time, as a pull from the start shows it.
        val all = pull(access)
        assertEquals(
            instant(JsonPath.read(answer, "$.profileUpdatedAt")),
            instant(JsonPath.read<List<String>>(all, "$.changes[?(@.kind == 'profile')].profile.updatedAt").last()),
        )
    }
}
