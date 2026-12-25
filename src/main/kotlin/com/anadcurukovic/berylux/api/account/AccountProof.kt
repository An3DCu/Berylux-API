package com.anadcurukovic.berylux.api.account

import com.anadcurukovic.berylux.api.security.PasswordHasher
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Proof that whoever holds an access token is still the player: the account's password, or a fresh
 * Google sign-in for a Google account. Delete and the reset ask for it.
 */
@Component
class AccountProof(
    private val accounts: Accounts,
    private val hasher: PasswordHasher,
    private val tokens: GoogleTokens,
) {
    /** Whether [password] is the account's. A Google account has none, and refuses every one. */
    fun byPassword(userId: UUID, password: String): Boolean {
        val hash = accounts.passwordHash(userId) ?: return false
        val possible = password.codePointCount(0, password.length) <= RegisterRules.MAX_PASSWORD
        return possible && hasher.matches(password, hash)
    }

    /**
     * Whether [idToken] is a fresh sign-in by this account's own Google account, known by Google's
     * id for the person, never the email. A password account refuses every one.
     */
    fun byGoogle(userId: UUID, idToken: String): Boolean {
        val subject = tokens.spend(idToken)?.subject
        return subject != null && subject == accounts.googleSubject(userId)
    }
}
