package com.platform;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Exports the live springdoc spec ({@code GET /v3/api-docs}) to a file, so frontend-next's
 * {@code openapi/platform.json} snapshot can be regenerated without running the stack. Driven by
 * {@code bun run api:sync} / {@code bun run api:check} in frontend-next (scripts/api-sync.mjs),
 * which set {@code OPENAPI_SNAPSHOT_OUT}, normalise the file and run the type codegen. Skipped
 * unless {@code OPENAPI_SNAPSHOT_OUT} is set.
 */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "OPENAPI_SNAPSHOT_OUT", matches = ".+")
class OpenApiSnapshotExportIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    @Autowired MockMvc mvc;

    @Test
    void exportSpec() throws Exception {
        String spec = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
        Files.writeString(Path.of(System.getenv("OPENAPI_SNAPSHOT_OUT")), spec, StandardCharsets.UTF_8);
    }
}
