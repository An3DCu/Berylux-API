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
import tools.jackson.databind.json.JsonMapper
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase::class)
class SyncPushTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val mapper: JsonMapper,
    @Autowired private val cleanup: SyncBatchCleanup,
    @Autowired private val syncPush: SyncPush,
) {
    private data class Player(val id: UUID, val access: String)

    // Every pushed time sits inside the server's 5 minutes, counted back from now.
    private val now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
    private val today = now.toLocalDate().toString()

    private fun at(minutesAgo: Long) = now.minusMinutes(minutesAgo).toString()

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

    private fun send(player: Player, json: String): ResultActionsDsl = mvc.post("/sync") {
        contentType = MediaType.APPLICATION_JSON
        content = json
        header("Authorization", "Bearer ${player.access}")
    }

    private fun push(player: Player, changes: List<Any?>, key: UUID = UUID.randomUUID()): ResultActionsDsl =
        send(player, mapper.writeValueAsString(mapOf("key" to key.toString(), "changes" to changes)))

    private fun pushed(player: Player, changes: List<Any?>, key: UUID = UUID.randomUUID()): String =
        push(player, changes, key).andExpect { status { isOk() } }.andReturn().response.contentAsString

    private fun results(body: String): List<String> = JsonPath.read(body, "$.results[*].result")

    private fun own(id: UUID, title: String, updatedAt: String = at(30), description: String = "") = mapOf(
        "kind" to "ownChallenge",
        "ownChallenge" to mapOf(
            "id" to "$id",
            "title" to title,
            "description" to description,
            "updatedAt" to updatedAt,
        ),
    )

    private fun deleteOwn(id: UUID) = mapOf("kind" to "ownChallenge", "deleted" to true, "id" to "$id")

    private fun case(
        id: UUID,
        status: String = "OPEN",
        challengeId: Long? = 1,
        ownChallengeId: UUID? = null,
        updatedAt: String = at(20),
    ): Map<String, Any?> {
        val closed = status == "CLOSED"
        return mapOf(
            "kind" to "case",
            "case" to mapOf(
                "id" to "$id",
                "challengeId" to challengeId.takeIf { ownChallengeId == null },
                "ownChallengeId" to ownChallengeId?.toString(),
                "status" to status,
                "isDaily" to true,
                "acceptedAt" to at(40),
                "acceptedOn" to today,
                "closedAt" to at(10).takeIf { closed },
                "closedOn" to today.takeIf { closed },
                "updatedAt" to updatedAt,
            ),
        )
    }

    private fun commendation(key: String, unlockedAt: String = at(10)) =
        mapOf("kind" to "commendation", "commendation" to mapOf("key" to key, "unlockedAt" to unlockedAt))

    private fun profile(name: String, updatedAt: String, nextHourFrom: String? = null) = mapOf(
        "kind" to "profile",
        "profile" to mapOf(
            "name" to name,
            "sigilSeed" to 9,
            "timeZone" to "America/New_York",
            "dayStartHour" to 5,
            "nextDayStartHour" to 6.takeIf { nextHourFrom != null },
            "nextHourFrom" to nextHourFrom,
            "onLeaderboard" to true,
            "updatedAt" to updatedAt,
        ),
    )

    private fun logged(player: Player): Int =
        jdbc.sql("select count(*) from sync_changes where user_id = :user").param("user", player.id)
            .query(Int::class.java).single()

    private fun pulled(player: Player): String = mvc.get("/sync") {
        header("Authorization", "Bearer ${player.access}")
    }.andExpect { status { isOk() } }.andReturn().response.contentAsString

    private fun caseStatus(id: UUID): String? = jdbc.sql("select status from cases where id = :id").param("id", id)
        .query(String::class.java).optional().orElse(null)

    @Test
    fun `each kind is stored, logged and pulled, and pushing it back changes nothing`() {
        val player = register()
        val ownId = UUID.randomUUID()
        val changes = listOf(
            profile("Spade", updatedAt = now.plusMinutes(1).toString(), nextHourFrom = now.plusDays(1).toString()),
            own(ownId, "Call grandma", description = "Sunday\nafter lunch"),
            // A case on an own challenge sent in the same batch, after it.
            case(UUID.randomUUID(), ownChallengeId = ownId),
            case(UUID.randomUUID(), status = "CLOSED"),
            commendation("first_case"),
        )

        assertEquals(List(5) { "changed" }, results(pushed(player, changes)))

        // Register's profile, then one row for each change.
        assertEquals(6, logged(player))
        val pull = pulled(player)
        assertEquals(
            listOf("profile", "ownChallenge", "case", "case", "commendation"),
            JsonPath.read<List<String>>(pull, "$.changes[*].kind").drop(1),
        )
        assertEquals("Spade", JsonPath.read(pull, "$.changes[1].profile.name"))
        assertEquals(11, JsonPath.read<Int>(pull, "$.changes[1].profile.pickSeed"))
        assertEquals("Sunday\nafter lunch", JsonPath.read(pull, "$.changes[2].ownChallenge.description"))

        // What the pull hands out, pushed back as it is, is already there.
        val pulledChanges = JsonPath.read<List<Map<String, Any?>>>(pull, "$.changes[*]").drop(1).map { change ->
            val kind = change.getValue("kind") as String
            mapOf("kind" to kind, kind to change.getValue(kind))
        }
        assertEquals(List(5) { "unchanged" }, results(pushed(player, pulledChanges)))
        assertEquals(6, logged(player))
    }

    @Test
    fun `a batch sent again changes nothing and gets the same answer`() {
        val player = register()
        val key = UUID.randomUUID()
        val caseId = UUID.randomUUID()
        val changes = listOf(case(caseId), commendation("own_case"), commendation("rank_diamond"))
        val first = pushed(player, changes, key)
        val loggedAfterFirst = logged(player)

        // Moved forward by another batch in between: the replay mustn't undo or redo anything.
        pushed(player, listOf(case(caseId, status = "CLOSED", updatedAt = at(5))))
        val again = pushed(player, changes, key)

        assertEquals(first, again)
        assertEquals(loggedAfterFirst + 1, logged(player))
        assertEquals("CLOSED", caseStatus(caseId))
        // The same changes with other spacing, or their fields in another order, are the same batch.
        val spaced = mapper.writeValueAsString(mapOf("key" to "$key", "changes" to changes)).replace(",", " , ")
        assertEquals(first, send(player, spaced).andReturn().response.contentAsString)
        val reordered = changes.map { change ->
            change.entries.reversed().associate { (field, value) ->
                field to ((value as? Map<*, *>)?.entries?.reversed()?.associate { it.key to it.value } ?: value)
            }
        }
        assertEquals(first, pushed(player, reordered, key))
        assertEquals(loggedAfterFirst + 1, logged(player))
    }

    @Test
    fun `the same batch sent twice at once is applied once`() {
        val player = register()
        val key = UUID.randomUUID()
        val changes = listOf(own(UUID.randomUUID(), "Twice"), commendation("first_case"))
        val start = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)

        val answers = List(2) {
            pool.submit<String> {
                start.await()
                pushed(player, changes, key)
            }
        }
        start.countDown()
        val bodies = answers.map { it.get() }
        pool.shutdown()

        assertEquals(bodies[0], bodies[1])
        assertEquals(List(2) { "changed" }, results(bodies[0]))
        // Register's profile and the two changes, once.
        assertEquals(3, logged(player))
    }

    @Test
    fun `a change with a field of the wrong type is refused by itself`() {
        val player = register()
        val json = """
            {"key":"${UUID.randomUUID()}","changes":[
              {"kind":"commendation","commendation":{"key":"first_case","unlockedAt":"${at(5)}"}},
              {"kind":"case","case":{"id":"x"}},
              {"kind":"ownChallenge","ownChallenge":{"id":"${UUID.randomUUID()}","title":"T","updatedAt":"yesterday"}},
              {"kind":"ownChallenge","deleted":"maybe","id":"${UUID.randomUUID()}"},
              42
            ]}
        """.trimIndent()

        val body = send(player, json).andExpect { status { isOk() } }.andReturn().response.contentAsString

        assertEquals(listOf("changed", "refused", "refused", "refused", "refused"), results(body))
        assertEquals("invalid", JsonPath.read(body, "$.results[1].problems['case.id']"))
        assertEquals("invalid", JsonPath.read(body, "$.results[2].problems['ownChallenge.updatedAt']"))
        assertEquals("invalid", JsonPath.read(body, "$.results[3].problems.deleted"))
        assertEquals("invalid", JsonPath.read(body, "$.results[4].problems.change"))
    }

    @Test
    fun `a title with half a character pair is refused, not stored as a question mark`() {
        val player = register()
        val id = UUID.randomUUID()
        val json = """
            {"key":"${UUID.randomUUID()}","changes":[
              {"kind":"ownChallenge","ownChallenge":{"id":"$id","title":"Call \ud800","updatedAt":"${at(5)}"}},
              {"kind":"commendation","commendation":{"key":"first_case","unlockedAt":"${at(5)}"}}
            ]}
        """.trimIndent()

        val body = send(player, json).andExpect { status { isOk() } }.andReturn().response.contentAsString

        assertEquals(listOf("refused", "changed"), results(body))
        assertEquals("invalid", JsonPath.read(body, "$.results[0].problems['ownChallenge.title']"))
    }

    @Test
    fun `a push from an account deleted after its token was checked is turned away`() {
        assertEquals(Pushed.AccountGone, syncPush.push(UUID.randomUUID(), UUID.randomUUID(), emptyList()))
    }

    @Test
    fun `the same key with other changes is turned away`() {
        val player = register()
        val key = UUID.randomUUID()
        pushed(player, listOf(commendation("first_case")), key)

        push(player, listOf(commendation("closed_10")), key).andExpect {
            status { isBadRequest() }
            jsonPath("$.problems.key") { value("used_for_other_changes") }
        }

        val stored = jdbc.sql("select key from achievement_unlocks where user_id = :user").param("user", player.id)
            .query(String::class.java).list()
        assertEquals(listOf("first_case"), stored)
    }

    @Test
    fun `a case's status only moves forward`() {
        val player = register()
        val id = UUID.randomUUID()
        val order = listOf("OPEN", "COLD", "OPEN", "DROPPED", "COLD", "CLOSED", "DROPPED", "OPEN")

        val body = pushed(player, order.map { case(id, status = it) })

        assertEquals(
            listOf("changed", "changed", "unchanged", "changed", "unchanged", "changed", "unchanged", "unchanged"),
            results(body),
        )
        assertEquals("CLOSED", caseStatus(id))
    }

    @Test
    fun `the last edit wins for an own challenge, and a deleted one stays deleted`() {
        val player = register()
        val id = UUID.randomUUID()
        val caseId = UUID.randomUUID()
        val title = {
            jdbc.sql("select title from custom_challenges where id = :id").param("id", id)
                .query(String::class.java).single()
        }

        pushed(player, listOf(own(id, "First", updatedAt = at(30)), case(caseId, ownChallengeId = id)))
        assertEquals(listOf("unchanged"), results(pushed(player, listOf(own(id, "Older", updatedAt = at(40))))))
        assertEquals(listOf("changed"), results(pushed(player, listOf(own(id, "Newer", updatedAt = at(20))))))
        assertEquals("Newer", title())
        val before = logged(player)

        assertEquals(listOf("changed"), results(pushed(player, listOf(deleteOwn(id)))))

        // Its case went with it, and both deletes are in the log.
        assertNull(caseStatus(caseId))
        assertEquals(before + 2, logged(player))
        val ops = jdbc
            .sql("select entity || ':' || op from sync_changes where user_id = :user order by seq desc limit 2")
            .param("user", player.id).query(String::class.java).list()
        assertEquals(listOf("custom_challenge:DELETE", "case:DELETE"), ops)
        // A later edit from another phone, a second delete and a new case on it change nothing.
        val later = listOf(
            own(id, "Revived", updatedAt = at(1)),
            deleteOwn(id),
            case(UUID.randomUUID(), ownChallengeId = id),
        )
        val after = pushed(player, later)
        assertEquals(listOf("unchanged", "unchanged", "refused"), results(after))
        assertEquals("unknown", JsonPath.read(after, "$.results[2].problems['case.ownChallengeId']"))
        assertEquals("Newer", title())
        // Deleting one the server never had is left alone.
        assertEquals(listOf("unchanged"), results(pushed(player, listOf(deleteOwn(UUID.randomUUID())))))
    }

    @Test
    fun `the profile's last edit wins and the pick seed never changes`() {
        val player = register()

        // Older than register's own time.
        assertEquals(listOf("unchanged"), results(pushed(player, listOf(profile("Older", updatedAt = at(30))))))
        val newer = profile("Spade", updatedAt = now.plusMinutes(1).toString())
        assertEquals(listOf("changed"), results(pushed(player, listOf(newer))))

        val stored = jdbc.sql("select name || ':' || pick_seed || ':' || time_zone from profiles where user_id = :user")
            .param("user", player.id).query(String::class.java).single()
        assertEquals("Spade:11:America/New_York", stored)
    }

    @Test
    fun `the first unlock of a commendation wins`() {
        val player = register()

        pushed(player, listOf(commendation("streak_7", unlockedAt = at(10))))
        val earlier = commendation("streak_7", unlockedAt = at(50))
        assertEquals(listOf("unchanged"), results(pushed(player, listOf(earlier))))

        val unlocked = jdbc.sql("select unlocked_at from achievement_unlocks where user_id = :user")
            .param("user", player.id).query(OffsetDateTime::class.java).single()
        assertEquals(now.minusMinutes(10).toInstant(), unlocked.toInstant())
    }

    @Test
    fun `a bad change is refused by name and the good ones are kept`() {
        val player = register()
        val changes = listOf(
            case(UUID.randomUUID(), status = "SOLVED"),
            commendation("first_case"),
            null,
            own(UUID.randomUUID(), "Tomorrow", updatedAt = now.plusMinutes(10).toString()),
            case(UUID.randomUUID(), challengeId = 999_999),
            mapOf("kind" to "case", "deleted" to true, "id" to "${UUID.randomUUID()}"),
        )

        val body = pushed(player, changes)

        assertEquals(listOf("refused", "changed", "refused", "refused", "refused", "refused"), results(body))
        assertEquals("invalid", JsonPath.read(body, "$.results[0].problems['case.status']"))
        assertEquals("missing", JsonPath.read(body, "$.results[2].problems.kind"))
        assertEquals("in_future", JsonPath.read(body, "$.results[3].problems['ownChallenge.updatedAt']"))
        assertEquals("unknown", JsonPath.read(body, "$.results[4].problems['case.challengeId']"))
        assertEquals("not_allowed", JsonPath.read(body, "$.results[5].problems.deleted"))
        // Register's profile and the commendation, nothing else.
        assertEquals(2, logged(player))
    }

    @Test
    fun `one player can't change another's data`() {
        val theirs = register("Spade")
        val mine = register("Marlowe")
        val theirOwn = UUID.randomUUID()
        val theirCase = UUID.randomUUID()
        val theirKey = UUID.randomUUID()
        val theirBatch = listOf(
            own(theirOwn, "Theirs"),
            case(theirCase, ownChallengeId = theirOwn),
            commendation("hard_10"),
        )
        val theirAnswer = pushed(theirs, theirBatch, theirKey)
        val theirLog = logged(theirs)
        val myLog = logged(mine)

        val body = pushed(
            mine,
            listOf(
                case(theirCase, status = "CLOSED", ownChallengeId = theirOwn),
                own(theirOwn, "Mine now", updatedAt = at(1)),
                deleteOwn(theirOwn),
                case(UUID.randomUUID(), ownChallengeId = theirOwn),
            ),
        )

        assertEquals(List(4) { "refused" }, results(body))
        assertEquals("unknown", JsonPath.read(body, "$.results[0].problems['case.id']"))
        assertEquals("unknown", JsonPath.read(body, "$.results[1].problems['ownChallenge.id']"))
        assertEquals("unknown", JsonPath.read(body, "$.results[2].problems.id"))
        assertEquals("unknown", JsonPath.read(body, "$.results[3].problems['case.ownChallengeId']"))
        assertEquals("OPEN", caseStatus(theirCase))
        val theirTitle = jdbc.sql("select title || ':' || (deleted_at is null) from custom_challenges where id = :id")
            .param("id", theirOwn).query(String::class.java).single()
        assertEquals("Theirs:true", theirTitle)
        assertEquals(theirLog, logged(theirs))
        assertEquals(myLog, logged(mine))

        // Their key and batch sent by me is a batch of my own: their ids are refused, my unlock is stored.
        val mineWithTheirKey = pushed(mine, theirBatch, theirKey)
        assertEquals(listOf("refused", "refused", "changed"), results(mineWithTheirKey))
        assertEquals(theirAnswer, pushed(theirs, theirBatch, theirKey))
    }

    @Test
    fun `a player keeps at most 500 own challenges`() {
        val player = register()
        jdbc.sql(
            """
            insert into custom_challenges (id, user_id, title, updated_at)
            select gen_random_uuid(), :user, 'Own ' || n, now() from generate_series(1, 499) n
            """,
        ).param("user", player.id).update()
        val last = UUID.randomUUID()

        val body = pushed(player, listOf(own(last, "The 500th"), own(UUID.randomUUID(), "The 501st")))

        assertEquals(listOf("changed", "refused"), results(body))
        assertEquals("too_many", JsonPath.read(body, "$.results[1].problems.ownChallenge"))
        // A deleted one no longer counts.
        val freed = pushed(player, listOf(deleteOwn(last), own(UUID.randomUUID(), "The 501st")))
        assertEquals(listOf("changed", "changed"), results(freed))
    }

    @Test
    fun `a closed case gets the server's time, whatever time the phone sent`() {
        val player = register()
        val sentClosed = UUID.randomUUID()
        val closedLater = UUID.randomUUID()
        val sent = case(sentClosed, status = "CLOSED").getValue("case") as Map<*, *>
        val fields = sent.entries.associate { (field, value) -> field.toString() to value } +
            ("closedAt" to "2001-01-01T00:00:00Z")
        val stored = { id: UUID ->
            jdbc.sql("select closed_stored_at from cases where id = :id").param("id", id)
                .query(OffsetDateTime::class.java).optional().orElse(null)
        }

        pushed(player, listOf(mapOf("kind" to "case", "case" to fields), case(closedLater)))
        assertNull(stored(closedLater))
        pushed(player, listOf(case(closedLater, status = "CLOSED", updatedAt = at(5))))

        for (id in listOf(sentClosed, closedLater)) {
            val at = checkNotNull(stored(id)).toInstant()
            assertTrue(at.isAfter(now.toInstant().minusSeconds(60)), "$at")
        }
    }

    @Test
    fun `a player keeps at most 50,000 cases`() {
        val player = register()
        val known = UUID.randomUUID()
        pushed(player, listOf(case(known)))
        jdbc.sql(
            """
            insert into cases (id, user_id, challenge_id, status, is_daily, accepted_at, accepted_on, updated_at)
            select gen_random_uuid(), :user, 1, 'COLD', false, now(), current_date, now()
            from generate_series(1, 49998) n
            """,
        ).param("user", player.id).update()

        // 49,999 stored: the 50,000th goes in, the next doesn't.
        val body = pushed(player, listOf(case(UUID.randomUUID()), case(UUID.randomUUID())))
        assertEquals(listOf("changed", "refused"), results(body))
        assertEquals("too_many", JsonPath.read(body, "$.results[1].problems.case"))
        // A case already stored still moves forward.
        val moved = pushed(player, listOf(case(known, status = "CLOSED", updatedAt = at(5))))
        assertEquals(listOf("changed"), results(moved))
    }

    @Test
    fun `a push of 100 changes over 8 KiB goes through, and one over 64 KiB doesn't`() {
        val player = register()
        val changes = List(100) { own(UUID.randomUUID(), "Own $it", description = "d".repeat(150)) }
        val json = mapper.writeValueAsString(mapOf("key" to "${UUID.randomUUID()}", "changes" to changes))
        assertTrue(json.length in 8 * 1024 + 1..64 * 1024, "${json.length} bytes")

        assertEquals(List(100) { "changed" }, results(send(player, json).andReturn().response.contentAsString))

        send(player, " ".repeat(64 * 1024 + 1)).andExpect { status { isEqualTo(413) } }
    }

    @Test
    fun `a push without a key or changes, or with too many, is turned away whole`() {
        val player = register()
        send(player, "{}").andExpect {
            status { isBadRequest() }
            jsonPath("$.problems.key") { value("missing") }
            jsonPath("$.problems.changes") { value("empty") }
        }
        send(player, """{"key":"x","changes":[]}""").andExpect {
            jsonPath("$.problems.key") { value("invalid") }
        }
        push(player, List(101) { commendation("first_case") }).andExpect {
            status { isBadRequest() }
            jsonPath("$.problems.changes") { value("too_many") }
        }
        val keys = jdbc.sql("select count(*) from sync_batches where user_id = :user").param("user", player.id)
            .query(Int::class.java).single()
        assertEquals(0, keys)
        assertEquals(1, logged(player))
    }

    @Test
    fun `the push needs an access token, even with a body under 64 KiB`() {
        for (body in listOf("{}", " ".repeat(60 * 1024))) {
            mvc.post("/sync") {
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.andExpect { status { isUnauthorized() } }
        }
    }

    @Test
    fun `an account gets 30 pushes a minute`() {
        val player = register()
        repeat(30) { push(player, listOf(commendation("first_case"))).andExpect { status { isOk() } } }

        push(player, listOf(commendation("first_case"))).andExpect {
            status { isTooManyRequests() }
            header { exists("Retry-After") }
        }
    }

    @Test
    fun `batch keys go after 30 days`() {
        val player = register()
        val keys = listOf("00000000-0000-0000-0000-000000000031" to 31, "00000000-0000-0000-0000-000000000029" to 29)
        for ((key, days) in keys) {
            jdbc.sql(
                """
                insert into sync_batches (user_id, key, fingerprint, answer, created_at)
                values (:user, :key::uuid, 'f', '{}', now() - make_interval(days => :days))
                """,
            ).param("user", player.id).param("key", key).param("days", days).update()
        }

        cleanup.deleteOld()

        val left = jdbc.sql("select key::text from sync_batches where user_id = :user").param("user", player.id)
            .query(String::class.java).list()
        assertEquals(listOf("00000000-0000-0000-0000-000000000029"), left)
    }
}
