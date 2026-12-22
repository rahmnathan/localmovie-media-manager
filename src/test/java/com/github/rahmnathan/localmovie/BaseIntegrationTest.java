package com.github.rahmnathan.localmovie;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Base class for integration tests that require a database.
 * Uses a shared PostgreSQL container across all test classes to avoid
 * container startup overhead on each test class.
 */
@SpringBootTest
@Testcontainers
public abstract class BaseIntegrationTest {

    /** Set to use a running database (user and password "test") instead of a container, e.g. where Docker can't publish ports. */
    private static final String EXTERNAL_DATABASE_URL = System.getenv("TEST_DATABASE_URL");

    static final PostgreSQLContainer postgres;

    static {
        postgres = new PostgreSQLContainer("postgres:18-alpine")
                .withReuse(true);
        if (EXTERNAL_DATABASE_URL == null) {
            postgres.start();
        }
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> EXTERNAL_DATABASE_URL != null ? EXTERNAL_DATABASE_URL : postgres.getJdbcUrl());
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }
}
