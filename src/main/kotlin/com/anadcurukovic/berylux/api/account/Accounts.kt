package com.anadcurukovic.berylux.api.account

import com.anadcurukovic.berylux.api.sync.SyncKind
import com.anadcurukovic.berylux.api.sync.SyncLog
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Types
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/** Accounts and their profiles in PostgreSQL. */
@Repository
class Accounts(private val jdbc: JdbcClient, private val sync: SyncLog) {
    /**
     * Stores the account and its profile together, or neither. The profile goes in the change log
     * too, for the account's next phone to pull. A taken email throws Spring's DuplicateKeyException
     * from the unique key on `users.email`.
     */
    @Transactional
    fun create(account: NewAccount, passwordHash: String): UUID =
        add(account.email, passwordHash, googleSubject = null, account.profile)

    /**
     * The same for a Google account, which has no password. [subject] is Google's id for the person.
     * A taken email or a [subject] that has an account throws DuplicateKeyException.
     */
    @Transactional
    fun createWithGoogle(email: String, subject: String, profile: PhoneProfile): UUID =
        add(email, passwordHash = null, subject, profile)

    private fun add(email: String, passwordHash: String?, googleSubject: String?, profile: PhoneProfile): UUID {
        val id = UUID.randomUUID()
        jdbc.sql("insert into users (id, email, password_hash, google_sub) values (:id, :email, :hash, :google)")
            .param("id", id)
            .param("email", email)
            .param("hash", passwordHash, Types.VARCHAR)
            .param("google", googleSubject, Types.VARCHAR)
            .update()
        jdbc.sql(
            """
            insert into profiles (user_id, name, sigil_seed, pick_seed, time_zone, day_start_hour)
            values (:id, :name, :sigilSeed, :pickSeed, :timeZone, :dayStartHour)
            """,
        )
            .param("id", id)
            .param("name", profile.name)
            .param("sigilSeed", profile.sigilSeed)
            .param("pickSeed", profile.pickSeed)
            .param("timeZone", profile.timeZone)
            .param("dayStartHour", profile.dayStartHour)
            .update()
        sync.record(id, SyncKind.PROFILE, id.toString())
        return id
    }

    /** The account of the person Google knows as [subject], if they have one. */
    fun withGoogle(subject: String): UUID? =
        jdbc.sql("select id from users where google_sub = :google")
            .param("google", subject)
            .query(UUID::class.java)
            .optional()
            .orElse(null)

    /** Google's id for the person with this account, or null for a password account. */
    fun googleSubject(userId: UUID): String? =
        jdbc.sql("select google_sub from users where id = :id")
            .param("id", userId)
            .query(String::class.java)
            .optional()
            .orElse(null)

    /** The password hash of the account with this id. Null for a Google account, or one that's gone. */
    fun passwordHash(userId: UUID): String? =
        jdbc.sql("select password_hash from users where id = :id")
            .param("id", userId)
            .query(String::class.java)
            .optional()
            .orElse(null)

    /**
     * Whether a token issued at [issuedAt] still speaks for the account: the account exists, and no
     * reset came after the token.
     */
    fun acceptsTokenIssuedAt(userId: UUID, issuedAt: Instant?): Boolean {
        val from = jdbc.sql("select tokens_from from users where id = :id")
            .param("id", userId)
            .query { rs, _ -> TokensFrom(rs.getObject("tokens_from", OffsetDateTime::class.java)?.toInstant()) }
            .optional()
            .orElse(null)
            ?: return false
        return from.at == null || issuedAt != null && !issuedAt.isBefore(from.at)
    }

    private data class TokensFrom(val at: Instant?)

    /**
     * Deletes the account and everything that was theirs. One statement, in one transaction: the
     * profile, own challenges, cases, refresh tokens, commendations and sync changes all go by the
     * foreign keys' `on delete cascade`.
     */
    @Transactional
    fun delete(userId: UUID) {
        jdbc.sql("delete from users where id = :id").param("id", userId).update()
    }

    /** The account's id and password hash, for log in. A Google account has no hash. */
    fun credentials(email: String): Credentials? =
        jdbc.sql("select id, password_hash from users where email = :email")
            .param("email", email)
            .query { rs, _ -> Credentials(rs.getObject("id", UUID::class.java), rs.getString("password_hash")) }
            .optional()
            .orElse(null)
}

data class Credentials(val userId: UUID, val passwordHash: String?)
