package com.anadcurukovic.berylux.api

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.OffsetDateTime
import java.util.UUID
import javax.sql.DataSource
import kotlin.test.assertEquals

/** A migration run on rows made before it, in a schema of its own beside the tests' database. */
@SpringBootTest
@Import(TestDatabase::class)
class MigrationTest(
    @Autowired private val dataSource: DataSource,
    @Autowired private val jdbc: JdbcClient,
) {
    private val schema = "before_v8"

    private fun flyway(target: String) = Flyway.configure()
        .dataSource(dataSource)
        .schemas(schema)
        .locations("classpath:db/migration")
        .target(target)
        .load()

    @AfterEach
    fun dropSchema() {
        jdbc.sql("drop schema if exists $schema cascade").update()
    }

    @Test
    fun `an account from before V8 starts its file when it was made`() {
        flyway("7").migrate()
        val id = UUID.randomUUID()
        val made = OffsetDateTime.parse("2026-01-02T03:04:05.123456Z")
        jdbc.sql(
            "insert into $schema.users (id, email, password_hash, created_at) " +
                "values (:id, 'old@example.com', 'x', :made)",
        )
            .param("id", id)
            .param("made", made)
            .update()

        flyway("8").migrate()

        val started = jdbc.sql("select file_started_at from $schema.users where id = :id")
            .param("id", id)
            .query { rs, _ -> rs.getObject(1, OffsetDateTime::class.java).toInstant() }
            .single()
        assertEquals(made.toInstant(), started)
    }
}
