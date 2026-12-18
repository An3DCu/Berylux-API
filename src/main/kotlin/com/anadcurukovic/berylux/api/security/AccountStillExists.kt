package com.anadcurukovic.berylux.api.security

import com.anadcurukovic.berylux.api.account.Accounts
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/**
 * An access token is good only while its account exists. It also has to be issued after the
 * account's last reset. A deleted account's token, or another phone's from before a reset, would
 * otherwise keep working for up to 15 minutes. One lookup by primary key on each signed-in request.
 */
@Component
class AccountStillExists(private val accounts: Accounts) : OAuth2TokenValidator<Jwt> {
    override fun validate(token: Jwt): OAuth2TokenValidatorResult {
        val userId = runCatching { UUID.fromString(token.subject) }.getOrNull()
        // A token from before issued_ms existed has whole seconds: rounded down, it counts as earlier.
        val issued = token.getClaimAsString(AccessTokens.ISSUED_MS)?.toLongOrNull()?.let(Instant::ofEpochMilli)
            ?: token.issuedAt
        return if (userId != null && accounts.acceptsTokenIssuedAt(userId, issued)) {
            OAuth2TokenValidatorResult.success()
        } else {
            OAuth2TokenValidatorResult.failure(OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN, "No such account", null))
        }
    }
}
