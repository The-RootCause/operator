package com.platform.persistence.db;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Real end-to-end verification of the {@code organizations.domain} {@code UNIQUE} constraint added
 * for the auto-join-by-email-domain feature (see {@code OrganizationService.autoJoinByEmailDomain}
 * / root {@code CLAUDE.md}'s "Add a `domain` field to organizations" section) — runs the actual
 * {@code V1__init.sql} migration against a real, throwaway Postgres (Testcontainers, same
 * {@code pgvector/pgvector:pg16} image {@code infra/docker-compose.yml} runs, so {@code CREATE
 * EXTENSION vector}/{@code pgcrypto} succeed exactly like the real dev DB), then exercises the
 * constraint with raw JDBC (no JPA/Hibernate needed — this is a schema-level guarantee, not an
 * entity-mapping one): two orgs sharing a domain must be rejected, but any number of orgs with a
 * {@code NULL} domain must coexist (Postgres's standard "NULLs are not equal to each other under
 * UNIQUE" behavior, which is exactly why nullable + UNIQUE was chosen over a partial index).
 *
 * <p>{@code testImplementation("org.testcontainers:postgresql")}/{@code "org.testcontainers:junit-jupiter"}
 * were already declared in this module's {@code build.gradle.kts} before this test existed
 * (prepped, unused) — this is the first test to actually use them.
 */
@Testcontainers
class OrganizationDomainUniqueConstraintIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("pgvector/pgvector:pg16")
                    .withDatabaseName("platform_test")
                    .withUsername("platform")
                    .withPassword("platform");

    @BeforeAll
    static void migrate() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @Test
    void duplicateDomain_violatesUniqueConstraint() throws SQLException {
        try (Connection conn = connect()) {
            insertOrganization(conn, "org-one", "org-one", "acme.com");

            SQLException violation = assertThrows(SQLException.class,
                    () -> insertOrganization(conn, "org-two", "org-two", "acme.com"));
            assertUniqueViolation(violation);
        }
    }

    @Test
    void multipleNullDomains_areAllowed() throws SQLException {
        try (Connection conn = connect()) {
            assertDoesNotThrow(() -> {
                insertOrganization(conn, "org-three", "org-three", null);
                insertOrganization(conn, "org-four", "org-four", null);
            });
        }
    }

    private static void assertUniqueViolation(SQLException e) {
        // Postgres's SQLSTATE for "unique_violation" is 23505 — checking this (not just "it threw
        // some exception") makes sure the failure is actually the UNIQUE constraint biting, not an
        // unrelated setup error.
        org.junit.jupiter.api.Assertions.assertEquals("23505", e.getSQLState(),
                "expected a unique_violation, got: " + e.getMessage());
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void insertOrganization(Connection conn, String name, String slug, String domain) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO organizations (name, slug, domain) VALUES (?, ?, ?)")) {
            ps.setString(1, name);
            ps.setString(2, slug);
            ps.setString(3, domain);
            ps.executeUpdate();
        }
    }
}
