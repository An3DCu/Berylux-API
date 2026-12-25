package com.anadcurukovic.berylux.api.account

import com.anadcurukovic.berylux.api.security.GoogleIdToken
import com.anadcurukovic.berylux.api.security.GoogleIdTokens
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * Accepts each Google ID token once. A token works for about an hour and anyone holding a copy
 * could send it. The first request to bring it spends it, whatever that request comes to.
 */
@Repository
class GoogleTokens(private val google: GoogleIdTokens, private val jdbc: JdbcClient, private val clock: Clock) {
    /** The token, if it's good and nobody has used it, or null. */
    fun spend(idToken: String): GoogleIdToken? = google.check(idToken)?.takeIf(::firstUse)

    /** Deletes the tokens that have run out. The check on their time refuses those now. Returns how many went. */
    fun deleteExpired(): Int =
        jdbc.sql("delete from used_google_tokens where keep_until <= :now").param("now", utc(clock.instant())).update()

    // One statement: of two requests with the same token, the primary key lets one through.
    private fun firstUse(token: GoogleIdToken): Boolean =
        jdbc.sql(
            """
            insert into used_google_tokens (token_hash, keep_until) values (:hash, :until)
            on conflict (token_hash) do nothing
            """,
        )
            .param("hash", token.fingerprint)
            .param("until", utc(token.keepUntil))
            .update() == 1

    private fun utc(at: Instant): OffsetDateTime = at.atOffset(ZoneOffset.UTC)
}

/** Used tokens that have run out would pile up. Every six hours they go. */
@Component
class GoogleTokenCleanup(private val tokens: GoogleTokens) {
    @Scheduled(fixedDelayString = "PT6H", initialDelayString = "PT10M")
    fun deleteExpired() {
        tokens.deleteExpired()
    }
}

/** What a Google sign-in came to. */
sealed interface GoogleSignIn {
    data class SignedIn(val userId: UUID, val newAccount: Boolean) : GoogleSignIn

    /** The token didn't pass, or it was used before. */
    data object Rejected : GoogleSignIn

    /** The email has a password account. The two are never joined: register doesn't check who owns an email. */
    data object HasPassword : GoogleSignIn

    /** Another Google account has the email. It changed hands at Google. */
    data object EmailUnavailable : GoogleSignIn
}

@Component
class GoogleSignIns(private val tokens: GoogleTokens, private val accounts: Accounts) {
    /** Signs in the Google account the token names. The first time, that makes the account from [profile]. */
    fun signIn(idToken: String, profile: PhoneProfile): GoogleSignIn {
        val token = tokens.spend(idToken) ?: return GoogleSignIn.Rejected
        return existing(token) ?: create(token, profile)
    }

    private fun existing(token: GoogleIdToken): GoogleSignIn.SignedIn? =
        accounts.withGoogle(token.subject)?.let { GoogleSignIn.SignedIn(it, newAccount = false) }

    private fun create(token: GoogleIdToken, profile: PhoneProfile): GoogleSignIn = try {
        GoogleSignIn.SignedIn(accounts.createWithGoogle(token.email, token.subject, profile), newAccount = true)
    } catch (_: DuplicateKeyException) {
        // The same person's other phone got there first, or the email is taken.
        existing(token) ?: if (accounts.credentials(token.email)?.passwordHash != null) {
            GoogleSignIn.HasPassword
        } else {
            GoogleSignIn.EmailUnavailable
        }
    }
}
