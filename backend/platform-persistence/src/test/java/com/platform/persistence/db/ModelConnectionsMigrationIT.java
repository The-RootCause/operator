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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code V4__model_connections.sql} against a real Postgres: migrate to V3, seed pre-existing
 * {@code model_configs} the way the dev DB has them, migrate to V4, then check the wrap.
 * <ul>
 *   <li>One connection per (project, provider, api key, base URL, api-version).</li>
 *   <li>Every wrapped config points at its connection.</li>
 *   <li>Connections stay on the legacy key path ({@code credential_ref} NULL, {@code legacy_api_key_id} set).</li>
 *   <li>Every environment of the project gets an enabled availability row.</li>
 *   <li>Platform-wide configs aren't wrapped.</li>
 *   <li>Ollama becomes its own provider.</li>
 * </ul>
 */
@Testcontainers
class ModelConnectionsMigrationIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("pgvector/pgvector:pg16").withDatabaseName("platform_test")
                    .withUsername("platform").withPassword("platform");

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID ENV_MAIN = UUID.randomUUID();
    private static final UUID ENV_STAGING = UUID.randomUUID();
    private static final UUID KEY_A = UUID.randomUUID();
    private static final UUID KEY_B = UUID.randomUUID();
    private static final UUID GPT_41 = UUID.randomUUID();
    private static final UUID GPT_MINI = UUID.randomUUID();
    private static final UUID EMBED = UUID.randomUUID();
    private static final UUID GPT_OTHER_KEY = UUID.randomUUID();
    private static final UUID CLAUDE = UUID.randomUUID();
    private static final UUID LLAMA = UUID.randomUUID();
    private static final UUID PLATFORM_WIDE = UUID.randomUUID();

    @BeforeAll
    static void migrate() throws SQLException {
        flyway("3").migrate();
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("INSERT INTO organizations (id, name, slug) VALUES ('" + ORG + "', 'Acme', 'acme-" + ORG.toString().substring(0, 8) + "')");
            s.execute("INSERT INTO projects (id, organization_id, name, slug) VALUES ('" + PROJECT + "', '" + ORG + "', 'Support', 'support')");
            s.execute("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES ('" + ENV_MAIN + "', '" + PROJECT
                    + "', 'main', 'main', true), ('" + ENV_STAGING + "', '" + PROJECT + "', 'staging', 'staging', false)");
            s.execute("INSERT INTO api_keys (id, organization_id, scope, provider, name, encrypted_value, created_by_principal) VALUES "
                    + "('" + KEY_A + "', '" + ORG + "', 'PROVIDER', 'OPENAI', 'a', '\\x00'::bytea, 'x'), "
                    + "('" + KEY_B + "', '" + ORG + "', 'PROVIDER', 'OPENAI', 'b', '\\x00'::bytea, 'x')");
            s.execute("INSERT INTO model_configs (id, project_id, provider, model_name, params, api_key_id, max_retries) VALUES "
                    + "('" + GPT_41 + "', '" + PROJECT + "', 'OPENAI', 'gpt-4.1', '{\"maxTokens\": 2048}', '" + KEY_A + "', 3), "
                    + "('" + GPT_MINI + "', '" + PROJECT + "', 'OPENAI', 'gpt-4.1-mini', '{\"maxTokens\": 1024, \"temperature\": 0.2}', '" + KEY_A + "', 2), "
                    + "('" + EMBED + "', '" + PROJECT + "', 'OPENAI', 'text-embedding-3-large', NULL, '" + KEY_A + "', 3), "
                    + "('" + GPT_OTHER_KEY + "', '" + PROJECT + "', 'OPENAI', 'gpt-4o', NULL, '" + KEY_B + "', 3), "
                    + "('" + CLAUDE + "', '" + PROJECT + "', 'ANTHROPIC', 'claude-sonnet-4-5', '{\"maxTokens\": \"lots\"}', NULL, 3), "
                    + "('" + LLAMA + "', '" + PROJECT + "', 'OLLAMA', 'llama3.3', NULL, NULL, 3), "
                    + "('" + PLATFORM_WIDE + "', NULL, 'OPENAI', 'gpt-4o-mini', NULL, NULL, 3)");
            s.execute("UPDATE model_configs SET fallback_model_config_id = '" + CLAUDE + "' WHERE id = '" + GPT_41 + "'");
        }
        flyway(null).migrate();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @Test
    void wrapsConfigsOnePerProviderKeyAndEndpoint() throws SQLException {
        Map<UUID, UUID> connectionOf = new HashMap<>();
        Map<UUID, String> kindOf = new HashMap<>();
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT id, model_connection_id, kind FROM model_configs")) {
            while (rs.next()) {
                connectionOf.put(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class));
                kindOf.put(rs.getObject(1, UUID.class), rs.getString(3));
            }
        }
        // Same provider + same key → one connection; a different key → its own connection.
        assertThat(connectionOf.get(GPT_41)).isNotNull().isEqualTo(connectionOf.get(GPT_MINI)).isEqualTo(connectionOf.get(EMBED));
        assertThat(connectionOf.get(GPT_OTHER_KEY)).isNotNull().isNotEqualTo(connectionOf.get(GPT_41));
        assertThat(connectionOf.get(CLAUDE)).isNotNull().isNotEqualTo(connectionOf.get(GPT_41));
        assertThat(connectionOf.get(LLAMA)).isNotNull();
        assertThat(connectionOf.get(PLATFORM_WIDE)).isNull();
        assertThat(kindOf.get(EMBED)).isEqualTo("EMBEDDING");
        assertThat(kindOf.get(GPT_41)).isEqualTo("CHAT");
    }

    @Test
    void connectionsKeepTheLegacyKeyPathAndCarryLimits() throws SQLException {
        List<Map<String, Object>> rows = query("SELECT c.name, c.provider, c.credential_ref, c.legacy_api_key_id, c.max_output_tokens, "
                + "c.retries, c.fallback_model_config_id FROM model_connections c JOIN model_configs m ON m.model_connection_id = c.id "
                + "WHERE m.id = '" + GPT_41 + "'");
        assertThat(rows).hasSize(1);
        Map<String, Object> openai = rows.get(0);
        assertThat(openai.get("provider")).isEqualTo("OPENAI");
        assertThat(openai.get("credential_ref")).isNull();
        assertThat(openai.get("legacy_api_key_id")).isEqualTo(KEY_A);
        assertThat(openai.get("max_output_tokens")).isEqualTo(2048);
        assertThat(openai.get("retries")).isEqualTo(2);
        assertThat(openai.get("fallback_model_config_id")).isEqualTo(CLAUDE);

        List<Map<String, Object>> names = query("SELECT name, provider FROM model_connections WHERE project_id = '" + PROJECT + "' ORDER BY name");
        assertThat(names).extracting(r -> r.get("name")).containsExactly("Anthropic", "Ollama", "OpenAI", "OpenAI 2");
        assertThat(names).extracting(r -> r.get("provider")).contains("OLLAMA");
        // A non-numeric maxTokens param must not break the migration.
        assertThat(query("SELECT max_output_tokens FROM model_connections WHERE provider = 'ANTHROPIC'").get(0).get("max_output_tokens")).isNull();
    }

    @Test
    void everyEnvironmentGetsAnEnabledRow() throws SQLException {
        List<Map<String, Object>> rows = query("SELECT count(*) AS n, bool_and(enabled) AS all_enabled FROM model_connection_environments");
        assertThat(((Number) rows.get(0).get("n")).intValue()).isEqualTo(4 * 2);
        assertThat(rows.get(0).get("all_enabled")).isEqualTo(true);
    }

    private static Flyway flyway(String target) {
        var config = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration");
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static List<Map<String, Object>> query(String sql) throws SQLException {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            while (rs.next()) {
                Map<String, Object> row = new HashMap<>();
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                    row.put(rs.getMetaData().getColumnLabel(i), rs.getObject(i));
                }
                out.add(row);
            }
        }
        return out;
    }
}
