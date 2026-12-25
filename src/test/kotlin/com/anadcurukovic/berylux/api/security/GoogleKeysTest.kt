package com.anadcurukovic.berylux.api.security

import com.anadcurukovic.berylux.api.TestGoogle
import com.nimbusds.jose.RemoteKeySourceException
import com.nimbusds.jose.jwk.source.JWKSource
import com.nimbusds.jose.proc.SecurityContext
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The Google check on its own, without the API around it. */
class GoogleKeysTest {
    private val client = GoogleClient(TestGoogle.CLIENT_ID)
    private val keys = TestGoogle().testKeys()

    @Test
    fun `keys that can't be fetched are the server's trouble, not a bad token`() {
        val down = JWKSource<SecurityContext> { _, _ ->
            throw RemoteKeySourceException("Google can't be reached", null)
        }
        val tokens = GoogleIdTokens(client, GoogleKeys(down), Clock.systemUTC())
        assertFailsWith<ServerBusyException> { tokens.check(TestGoogle.token("someone", "someone@example.com")) }
    }

    @Test
    fun `a token is good up to a minute past its hour, and kept as used for longer than that`() {
        val token = TestGoogle.token("someone", "someone@example.com")
        fun at(minutes: Long) =
            GoogleIdTokens(client, keys, Clock.offset(Clock.systemUTC(), Duration.ofMinutes(minutes))).check(token)

        val good = assertNotNull(at(minutes = 60))
        assertNull(at(minutes = 62))
        // An hour of life, and twice the minute the clocks may disagree.
        val kept = Duration.between(Clock.systemUTC().instant(), good.keepUntil)
        assert(kept > Duration.ofMinutes(61) && kept <= Duration.ofMinutes(62)) { "kept for $kept" }
    }
}
