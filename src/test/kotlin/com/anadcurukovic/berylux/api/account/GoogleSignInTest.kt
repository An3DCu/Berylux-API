package com.anadcurukovic.berylux.api.account

import com.anadcurukovic.berylux.api.TestAddresses
import com.anadcurukovic.berylux.api.TestDatabase
import com.anadcurukovic.berylux.api.TestGoogle
import com.jayway.jsonpath.JsonPath
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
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
import java.util.Date
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase::class)
class GoogleSignInTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val cleanup: GoogleTokenCleanup,
) {
    private val password = "correct horse battery"
    private val profile =
        """{"name":"Marlowe","sigilSeed":7,"pickSeed":11,"timeZone":"Europe/Sarajevo","dayStartHour":4}"""
    private val otherProfile =
        """{"name":"Spade","sigilSeed":21,"pickSeed":99,"timeZone":"Europe/Berlin","dayStartHour":6}"""

    /** Someone with a Google account: Google's id for them, and their email. */
    private data class Person(
        val sub: String = UUID.randomUUID().toString(),
        val email: String = "player-${UUID.randomUUID()}@example.com",
    ) {
        fun token() = TestGoogle.token(sub, email)
    }

    private fun post(path: String, json: String, bearer: String? = null): ResultActionsDsl = mvc.post(path) {
        contentType = MediaType.APPLICATION_JSON
        content = json
        with(TestAddresses.from())
        bearer?.let { header("Authorization", "Bearer $it") }
    }

    private fun google(token: String, phone: String = profile) =
        post("/auth/google", """{"idToken":"$token","profile":$phone}""")

    private fun ResultActionsDsl.body(): String = andReturn().response.contentAsString

    private fun signedUp(person: Person): String =
        JsonPath.read(google(person.token()).andExpect { status { isCreated() } }.body(), "$.accessToken")

    private fun register(email: String): String = JsonPath.read(
        post("/auth/register", """{"email":"$email","password":"$password","profile":$profile}""")
            .andExpect { status { isCreated() } }
            .body(),
        "$.accessToken",
    )

    private fun login(email: String, password: String = this.password) =
        post("/auth/login", """{"email":"$email","password":"$password"}""")

    private fun delete(access: String, json: String) = mvc.delete("/account") {
        contentType = MediaType.APPLICATION_JSON
        content = json
        header("Authorization", "Bearer $access")
    }

    private fun users(person: Person): Int =
        jdbc.sql("select count(*) from users where email = :email or google_sub = :sub")
            .param("email", person.email)
            .param("sub", person.sub)
            .query(Int::class.java)
            .single()

    private fun pull(access: String): String =
        mvc.get("/sync?after=0") { header("Authorization", "Bearer $access") }.andExpect { status { isOk() } }.body()

    private fun ResultActionsDsl.isTurnedAway() = andExpect {
        status { isUnauthorized() }
        jsonPath("$.title") { value("Sign in with Google again") }
    }

    @Test
    fun `a first sign-in makes the account from the phone's profile, and says so`() {
        val person = Person()

        val body = google(person.token()).andExpect {
            status { isCreated() }
            header { string("Cache-Control", "no-store") }
            jsonPath("$.newAccount") { value(true) }
            jsonPath("$.tokenType") { value("Bearer") }
            jsonPath("$.expiresIn") { value(900) }
            jsonPath("$.refreshExpiresIn") { value(2_592_000) }
        }.body()

        val pulled = pull(JsonPath.read(body, "$.accessToken"))
        assertEquals("Marlowe", JsonPath.read(pulled, "$.changes[0].profile.name"))
        assertEquals(11, JsonPath.read<Int>(pulled, "$.changes[0].profile.pickSeed"))
        assertEquals(false, JsonPath.read(pulled, "$.hasFile"))
        post("/auth/refresh", """{"refreshToken":"${JsonPath.read<String>(body, "$.refreshToken")}"}""")
            .andExpect { status { isOk() } }
        val stored = jdbc.sql("select email, google_sub from users where google_sub = :sub")
            .param("sub", person.sub)
            .query { rs, _ -> rs.getString(1) to rs.getString(2) }
            .single()
        assertEquals(person.email to person.sub, stored)
    }

    @Test
    fun `signing in again finds the same account, and leaves its profile alone`() {
        val person = Person()
        val first = signedUp(person)

        val again = google(person.token(), otherProfile).andExpect {
            status { isOk() }
            jsonPath("$.newAccount") { value(false) }
        }.body()

        val changes = JsonPath.read<List<Any>>(pull(JsonPath.read(again, "$.accessToken")), "$.changes[*]")
        assertEquals(JsonPath.read<List<Any>>(pull(first), "$.changes[*]"), changes)
        assertEquals("Marlowe", JsonPath.read(pull(first), "$.changes[0].profile.name"))
        assertEquals(1, users(person))
    }

    @Test
    fun `the account follows Google's id, not the email`() {
        val person = Person()
        signedUp(person)

        // The same person with a new address at Google, then someone else with the old one.
        google(person.copy(email = Person().email).token()).andExpect { status { isOk() } }
        google(Person(email = person.email).token()).andExpect {
            status { isConflict() }
            jsonPath("$.title") { value("This email can't be used") }
            jsonPath("$.problems.email") { value("taken") }
        }

        assertEquals(1, users(person))
    }

    @Test
    fun `an email with a password account is refused, and that account is left as it was`() {
        // Google may write the address in capitals. Register stored it in small letters.
        val person = Person()
        register(person.email)

        google(Person(person.sub, person.email.uppercase()).token()).andExpect {
            status { isConflict() }
            jsonPath("$.title") { value("This email signs in with a password") }
            jsonPath("$.problems.email") { value("has_password") }
        }

        assertEquals(1, users(person))
        login(person.email).andExpect { status { isOk() } }
    }

    @Test
    fun `register can't take a Google account's email`() {
        val person = Person()
        signedUp(person)
        post("/auth/register", """{"email":"${person.email}","password":"$password","profile":$profile}""")
            .andExpect { status { isConflict() } }
        assertEquals(1, users(person))
    }

    @Test
    fun `password log in answers a Google account as it answers an unknown email`() {
        val person = Person()
        signedUp(person)
        val answers = listOf(person.email, Person().email)
            .map { login(it).andExpect { status { isUnauthorized() } }.body() }
        assertEquals(answers[0], answers[1])
        assertEquals("Wrong email or password", JsonPath.read(answers[0], "$.title"))
    }

    @Test
    fun `a token works once, however it's written, and only once at the same moment`() {
        val person = Person()
        val token = person.token()
        google(token).andExpect { status { isCreated() } }
        google(token).isTurnedAway()
        google(" $token ").isTurnedAway()

        val raced = person.token()
        val pool = Executors.newFixedThreadPool(4)
        val statuses = try {
            pool.invokeAll(List(4) { Callable { google(raced).andReturn().response.status } }).map { it.get() }
        } finally {
            pool.shutdown()
        }
        assertEquals(listOf(200, 401, 401, 401), statuses.sorted())
    }

    @Test
    fun `two first sign-ins at once make one account`() {
        val person = Person()
        val tokens = List(4) { person.token() }
        val pool = Executors.newFixedThreadPool(tokens.size)
        val statuses = try {
            pool.invokeAll(tokens.map { Callable { google(it).andReturn().response.status } }).map { it.get() }
        } finally {
            pool.shutdown()
        }
        assertEquals(listOf(200, 200, 200, 201), statuses.sorted())
        assertEquals(1, users(person))
    }

    @Test
    fun `a token that fails any check makes no account`() {
        val person = Person()
        fun claims() = TestGoogle.claims(person.sub, person.email)
        fun changed(change: JWTClaimsSet.Builder.() -> Unit) = TestGoogle.sign(claims().apply(change))
        val anotherKey = RSAKeyGenerator(2048).keyID("test-key").generate()
        val hmac = JWSHeader.Builder(JWSAlgorithm.HS256).keyID("test-key").build()
        val rs512 = JWSHeader.Builder(JWSAlgorithm.RS512).keyID("test-key").build()
        val bad = mapOf(
            "signed by another key" to TestGoogle.sign(claims(), RSASSASigner(anotherKey)),
            "names a key Google doesn't have" to TestGoogle.sign(
                claims(),
                header = JWSHeader.Builder(JWSAlgorithm.RS256).keyID("unknown").build(),
            ),
            "not signed" to PlainJWT(claims().build()).serialize(),
            "signed with the public key as a secret" to
                TestGoogle.sign(claims(), MACSigner(TestGoogle.KEY.toRSAPublicKey().encoded), hmac),
            "another algorithm" to TestGoogle.sign(claims(), header = rs512),
            "another issuer" to changed { issuer("https://accounts.example.com") },
            "no issuer" to changed { issuer(null) },
            "made for another app" to changed { audience("other.apps.googleusercontent.com") },
            "made for this app and another" to
                changed { audience(listOf(TestGoogle.CLIENT_ID, "other.apps.googleusercontent.com")) },
            "no audience" to changed { audience(null as String?) },
            "run out" to changed { expirationTime(Date.from(Instant.now().minusSeconds(120))) },
            "never runs out" to changed { expirationTime(null) },
            "email not verified" to changed { claim("email_verified", false) },
            "nothing about the email being verified" to changed { claim("email_verified", null) },
            "no email" to changed { claim("email", null) },
            "no subject" to changed { subject(null) },
            "not a token" to "abc.def.ghi",
            "empty" to "",
        )

        val answers = bad.mapValues { (_, token) -> google(token).andReturn().response.status }

        assertEquals(bad.mapValues { 401 }, answers)
        assertEquals(0, users(person))
    }

    @Test
    fun `both ways Google writes its issuer are taken`() {
        val person = Person()
        val short = TestGoogle.sign(TestGoogle.claims(person.sub, person.email).issuer("accounts.google.com"))
        google(short).andExpect { status { isCreated() } }
    }

    @Test
    fun `a request turned away for its body doesn't spend the token`() {
        val person = Person()
        val token = person.token()
        post("/auth/google", "{}").andExpect {
            status { isBadRequest() }
            jsonPath("$.problems.idToken") { value("missing") }
            jsonPath("$.problems.profile") { value("missing") }
        }
        google(token, profile.replace("Europe/Sarajevo", "Mars/Base")).andExpect {
            status { isBadRequest() }
            jsonPath("$.problems['profile.timeZone']") { value("unknown") }
        }
        google(token).andExpect { status { isCreated() } }
    }

    @Test
    fun `a Google token is no access token`() {
        val person = Person()
        signedUp(person)
        mvc.get("/sync?after=0") { header("Authorization", "Bearer ${person.token()}") }
            .andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `a fresh Google token deletes a Google account, and a used one doesn't`() {
        val person = Person()
        val signIn = person.token()
        val access: String = JsonPath.read(google(signIn).body(), "$.accessToken")

        delete(access, """{"googleIdToken":"$signIn"}""").isTurnedAway()
        assertEquals(1, users(person))
        delete(access, """{"googleIdToken":"${person.token()}"}""").andExpect { status { isNoContent() } }
        assertEquals(0, users(person))
    }

    @Test
    fun `a fresh Google token starts a Google account over`() {
        val person = Person()
        val access = signedUp(person)

        val body = post(
            "/account/reset",
            """{"googleIdToken":"${person.token()}","profile":$otherProfile}""",
            access,
        ).andExpect { status { isOk() } }.body()

        val pulled = pull(JsonPath.read(body, "$.accessToken"))
        assertEquals("Spade", JsonPath.read(pulled, "$.changes[0].profile.name"))
        google(person.token()).andExpect { status { isOk() } }
    }

    @Test
    fun `nobody else's proof opens an account`() {
        val person = Person()
        val access = signedUp(person)
        // Another Google account. Then one with this account's email, but another id at Google.
        delete(access, """{"googleIdToken":"${Person().token()}"}""").isTurnedAway()
        delete(access, """{"googleIdToken":"${Person(email = person.email).token()}"}""").isTurnedAway()
        delete(access, """{"password":"$password"}""").andExpect { status { isUnauthorized() } }

        // A password account never takes a Google token, not even one for its own email.
        val other = Person()
        val otherAccess = register(other.email)
        delete(otherAccess, """{"googleIdToken":"${other.token()}"}""").isTurnedAway()
        delete(otherAccess, """{"password":"$password","googleIdToken":"${other.token()}"}""").isTurnedAway()

        assertEquals(listOf(1, 1), listOf(users(person), users(other)))
    }

    @Test
    fun `Google tokens and passwords share 5 tries in 15 minutes, over delete and reset`() {
        val person = Person()
        val access = signedUp(person)
        repeat(2) { delete(access, """{"googleIdToken":"not a token"}""").isTurnedAway() }
        delete(access, """{"password":"$password"}""").andExpect { status { isUnauthorized() } }
        repeat(2) {
            post("/account/reset", """{"googleIdToken":"not a token","profile":$otherProfile}""", access).isTurnedAway()
        }

        // The sixth waits, even with a good token. The token isn't spent on it.
        val good = person.token()
        delete(access, """{"googleIdToken":"$good"}""").andExpect {
            status { isTooManyRequests() }
            header { exists("Retry-After") }
        }
        google(good).andExpect { status { isOk() } }
    }

    @Test
    fun `the database keeps each account to one way in`() {
        fun insert(hash: String?, sub: String?) =
            jdbc.sql("insert into users (id, email, password_hash, google_sub) values (:id, :email, :hash, :sub)")
                .param("id", UUID.randomUUID())
                .param("email", Person().email)
                .param("hash", hash, java.sql.Types.VARCHAR)
                .param("sub", sub, java.sql.Types.VARCHAR)
                .update()
        assertFailsWith<DataIntegrityViolationException> { insert("hash", "sub-${UUID.randomUUID()}") }
        assertFailsWith<DataIntegrityViolationException> { insert(null, null) }
    }

    @Test
    fun `the cleanup takes only the tokens that have run out`() {
        val live = Person()
        val token = live.token()
        google(token).andExpect { status { isCreated() } }
        val old = "expired-${UUID.randomUUID()}"
        jdbc.sql("insert into used_google_tokens (token_hash, keep_until) values (:hash, now() - interval '1 second')")
            .param("hash", old)
            .update()

        cleanup.deleteExpired()

        val left = jdbc.sql("select token_hash from used_google_tokens").query(String::class.java).list()
        assertTrue(old !in left)
        assertNotEquals(0, left.size)
        google(token).isTurnedAway()
    }
}
