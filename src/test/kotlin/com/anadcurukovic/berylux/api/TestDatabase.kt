package com.anadcurukovic.berylux.api

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * A PostgreSQL in Docker for the tests, the same major version Docker Compose runs. Every test that
 * starts the API imports this, and with it the keys that stand in for Google's.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(TestGoogle::class)
class TestDatabase {
    @Bean
    @ServiceConnection
    fun postgres() = PostgreSQLContainer(DockerImageName.parse("postgres:18-alpine"))
}
