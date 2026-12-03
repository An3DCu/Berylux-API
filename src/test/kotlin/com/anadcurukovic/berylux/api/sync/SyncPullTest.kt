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
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase::class)
class SyncPullTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
) {
    private data class Player(val id: UUID, val access: String)

    private fun register(name: String = "Marlowe"): Player {
        val email = "player-${UUID.randomUUID()}@example.com"
        val json = """
            {"email":"$email","password":"correct horse battery","profile":{"name":"$name","sigilSeed":7,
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

    private fun pull(player: Player, after: String? = null) = mvc.get("/sync") {
        after?.let { param("after", it) }
        header("Authorization", "Bearer ${player.access}")
    }

    private fun pulled(player: Player, after: String? = null): String =
        pull(player, after).andExpect { status { isOk() } }.andReturn().response.contentAsString

    private fun log(player: Player, kind: String, id: String, op: String = "UPSERT") {
        jdbc.sql("insert into sync_changes (user_id, entity, entity_id, op) values (:user, :kind, :id, :op)")
            .param("user", player.id)
            .param("kind", kind)
            .param("id", id)
            .param("op", op)
            .update()
    }

    private fun ownChallenge(player: Player, title: String): UUID {
        val id = UUID.randomUUID()
        jdbc.sql(
            """
            insert into custom_challenges (id, user_id, title, description, updated_at)
            values (:id, :user, :title, 'Mine', '2026-12-01T10:00:00Z')
            """,
        )
            .param("id", id)
            .param("user", player.id)
            .param("title", title)
            .update()
        return id
    }

    private fun closedCase(player: Player, challengeId: Long): UUID {
        val id = UUID.randomUUID()
        jdbc.sql(
            """
            insert into cases (id, user_id, challenge_id, status, is_daily, accepted_at, accepted_on,
                closed_at, closed_on, updated_at)
            values (:id, :user, :challenge, 'CLOSED', true, '2026-12-01T09:00:00Z', '2026-12-01',
                '2026-12-01T18:00:00Z', '2026-12-01', '2026-12-01T18:00:00Z')
            """,
        )
            .param("id", id)
            .param("user", player.id)
            .param("challenge", challengeId)
            .update()
        return id
    }

    @Test
    fun `a new account's first pull brings its profile`() {
        val player = register()

        val body = pulled(player)

        assertEquals(1, JsonPath.read<List<Any>>(body, "$.changes").size)
        assertEquals("profile", JsonPath.read(body, "$.changes[0].kind"))
        assertEquals(player.id.toString(), JsonPath.read(body, "$.changes[0].id"))
        assertEquals(false, JsonPath.read(body, "$.changes[0].deleted"))
        assertEquals("Marlowe", JsonPath.read(body, "$.changes[0].profile.name"))
        assertEquals("Europe/Sarajevo", JsonPath.read(body, "$.changes[0].profile.timeZone"))
        assertEquals(4, JsonPath.read<Int>(body, "$.changes[0].profile.dayStartHour"))
        assertEquals(false, JsonPath.read(body, "$.changes[0].profile.onLeaderboard"))
        assertEquals(false, JsonPath.read(body, "$.more"))
        // The cursor is the profile's own number in the log.
        val seq = JsonPath.read<Number>(body, "$.changes[0].seq").toLong()
        assertEquals(seq, JsonPath.read<Number>(body, "$.cursor").toLong())
    }

    @Test
    fun `changes come oldest first, each as it is now, and the cursor moves past them`() {
        val player = register()
        val first = JsonPath.read<Number>(pulled(player), "$.cursor").toLong()
        val case = closedCase(player, challengeId = 1)
        log(player, "case", case.toString())
        val own = ownChallenge(player, "Call grandma")
        log(player, "custom_challenge", own.toString())
        jdbc.sql("insert into achievement_unlocks (user_id, key, unlocked_at) values (:u, 'first_case', now())")
            .param("u", player.id)
            .update()
        log(player, "achievement", "first_case")

        val body = pulled(player, after = first.toString())

        assertEquals(listOf("case", "ownChallenge", "commendation"), JsonPath.read(body, "$.changes[*].kind"))
        assertEquals("CLOSED", JsonPath.read(body, "$.changes[0].case.status"))
        assertEquals("2026-12-01", JsonPath.read(body, "$.changes[0].case.closedOn"))
        assertEquals(1, JsonPath.read<Int>(body, "$.changes[0].case.challengeId"))
        assertEquals("Call grandma", JsonPath.read(body, "$.changes[1].ownChallenge.title"))
        assertEquals("first_case", JsonPath.read(body, "$.changes[2].commendation.key"))
        val seqs = JsonPath.read<List<Number>>(body, "$.changes[*].seq").map { it.toLong() }
        assertEquals(seqs.sorted(), seqs)
        assertTrue(seqs.first() > first)

        // Nothing new since: the same cursor comes back with no changes.
        val again = pulled(player, after = seqs.last().toString())
        assertEquals(0, JsonPath.read<List<Any>>(again, "$.changes").size)
        assertEquals(seqs.last(), JsonPath.read<Number>(again, "$.cursor").toLong())
    }

    @Test
    fun `a thing that's gone reads as deleted, with nothing else`() {
        val player = register()
        val first = JsonPath.read<Number>(pulled(player), "$.cursor").toLong()
        // Logged, then deleted outright.
        log(player, "case", UUID.randomUUID().toString())
        // Marked deleted: to a phone it's gone.
        val marked = ownChallenge(player, "Gone")
        jdbc.sql("update custom_challenges set deleted_at = now() where id = :id").param("id", marked).update()
        log(player, "custom_challenge", marked.toString())
        // A delete in the log.
        log(player, "achievement", "first_case", op = "DELETE")

        val body = pulled(player, after = first.toString())

        assertEquals(listOf(true, true, true), JsonPath.read(body, "$.changes[*].deleted"))
        assertEquals(0, JsonPath.read<List<Any>>(body, "$.changes[*].case").size)
        assertEquals(0, JsonPath.read<List<Any>>(body, "$.changes[*].ownChallenge").size)
        assertEquals(0, JsonPath.read<List<Any>>(body, "$.changes[*].commendation").size)
    }

    @Test
    fun `a long history comes in pages of 500`() {
        val player = register()
        // The profile from register, then 500 more: 501 in all.
        jdbc.sql(
            """
            insert into sync_changes (user_id, entity, entity_id, op)
            select :user, 'achievement', 'key-' || n, 'DELETE' from generate_series(1, 500) n
            """,
        ).param("user", player.id).update()

        val firstPage = pulled(player)
        assertEquals(500, JsonPath.read<List<Any>>(firstPage, "$.changes").size)
        assertEquals(true, JsonPath.read(firstPage, "$.more"))
        val cursor = JsonPath.read<Number>(firstPage, "$.cursor").toString()

        val secondPage = pulled(player, after = cursor)
        assertEquals(1, JsonPath.read<List<Any>>(secondPage, "$.changes").size)
        assertEquals("key-500", JsonPath.read(secondPage, "$.changes[0].id"))
        assertEquals(false, JsonPath.read(secondPage, "$.more"))
    }

    @Test
    fun `one player never sees another's changes`() {
        val mine = register("Marlowe")
        val theirs = register("Spade")
        val theirCase = closedCase(theirs, challengeId = 2)
        log(theirs, "case", theirCase.toString())
        // Even a row in my log naming their case shows nothing of it.
        log(mine, "case", theirCase.toString())

        val body = pulled(mine)

        assertEquals(listOf("Marlowe"), JsonPath.read(body, "$.changes[*].profile.name"))
        assertEquals(listOf("profile", "case"), JsonPath.read(body, "$.changes[*].kind"))
        assertEquals(true, JsonPath.read(body, "$.changes[1].deleted"))
        assertEquals(0, JsonPath.read<List<Any>>(body, "$.changes[*].case").size)
    }

    @Test
    fun `a cursor that isn't a whole number of 0 or more is turned away`() {
        val player = register()
        for (bad in listOf("-1", "x", "1.5")) {
            pull(player, bad).andExpect {
                status { isBadRequest() }
                jsonPath("$.problems.after") { value("invalid") }
            }
        }
    }

    @Test
    fun `the pull needs an access token`() {
        mvc.get("/sync").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `an account gets 60 pulls a minute`() {
        val player = register()
        repeat(60) { pull(player).andExpect { status { isOk() } } }

        pull(player).andExpect {
            status { isTooManyRequests() }
            header { exists("Retry-After") }
        }
    }
}
