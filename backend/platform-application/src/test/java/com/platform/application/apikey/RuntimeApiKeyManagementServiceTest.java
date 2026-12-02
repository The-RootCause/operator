package com.platform.application.apikey;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.persistence.jpa.entity.RuntimeApiKeyEntity;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.RuntimeApiKeyRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The list DTO carries {@code lastUsedAt} (null = never used) and never the key hash. */
class RuntimeApiKeyManagementServiceTest {

    private final RuntimeApiKeyRepository repository = mock(RuntimeApiKeyRepository.class);
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final RuntimeApiKeyManagementService service = new RuntimeApiKeyManagementService(
            repository, mock(RuntimeApiKeyService.class), mock(ProjectRepository.class),
            mock(AuditService.class), objectMapper);

    @Test
    void listByProject_includesLastUsedAt() {
        UUID projectId = UUID.randomUUID();
        Instant lastUsed = Instant.parse("2026-11-30T08:15:00Z");
        RuntimeApiKeyEntity used = entity(projectId, "used", lastUsed);
        RuntimeApiKeyEntity unused = entity(projectId, "unused", null);
        when(repository.findByProjectId(projectId)).thenReturn(List.of(used, unused));

        List<RuntimeApiKeySummary> summaries = service.listByProject(projectId);

        assertEquals(lastUsed, summaries.get(0).lastUsedAt());
        assertNull(summaries.get(1).lastUsedAt());

        JsonNode json = objectMapper.valueToTree(summaries.get(0));
        assertTrue(json.has("lastUsedAt"));
        assertFalse(json.has("keyHash"));
        assertTrue(objectMapper.valueToTree(summaries.get(1)).has("lastUsedAt"));
    }

    private static RuntimeApiKeyEntity entity(UUID projectId, String name, Instant lastUsedAt) {
        return RuntimeApiKeyEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .name(name)
                .keyPrefix("rtk_live_xyz")
                .keyHash("not-a-real-hash")
                .createdAt(Instant.parse("2026-11-01T00:00:00Z"))
                .lastUsedAt(lastUsedAt)
                .build();
    }
}
