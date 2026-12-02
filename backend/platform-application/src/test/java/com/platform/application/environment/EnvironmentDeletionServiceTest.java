package com.platform.application.environment;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.audit.AuditService;
import com.platform.application.integration.ConflictException;
import com.platform.application.knowledge.KbUploadStorageService;
import com.platform.application.knowledge.KnowledgeRetrievalService;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.WriteMode;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@link EnvironmentDeletionService}. */
class EnvironmentDeletionServiceTest {

    private static final UUID ORG_ID = UUID.randomUUID();
    private static final UUID PROJECT_ID = UUID.randomUUID();

    private EnvironmentRepository environmentRepository;
    private KnowledgeBaseRepository knowledgeBaseRepository;
    private KbUploadStorageService kbUploadStorageService;
    private AuditService auditService;
    private JdbcTemplate jdbcTemplate;
    private EnvironmentDeletionService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        environmentRepository = mock(EnvironmentRepository.class);
        ProjectRepository projectRepository = mock(ProjectRepository.class);
        AgentRepository agentRepository = mock(AgentRepository.class);
        ToolRepository toolRepository = mock(ToolRepository.class);
        knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
        KnowledgeRetrievalService knowledgeRetrievalService = mock(KnowledgeRetrievalService.class);
        kbUploadStorageService = mock(KbUploadStorageService.class);
        auditService = mock(AuditService.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
        doAnswer(inv -> {
            ((Consumer<TransactionStatus>) inv.getArgument(0)).accept(mock(TransactionStatus.class));
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());

        ProjectEntity project = new ProjectEntity();
        project.setId(PROJECT_ID);
        project.setOrganizationId(ORG_ID);
        when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(project));
        when(agentRepository.findByEnvironmentId(any())).thenReturn(List.of());
        when(toolRepository.findByEnvironmentId(any())).thenReturn(List.of());
        when(knowledgeBaseRepository.findByEnvironmentId(any())).thenReturn(List.of());
        when(environmentRepository.findByForkedFromEnvironmentId(any())).thenReturn(List.of());

        service = new EnvironmentDeletionService(environmentRepository, projectRepository, agentRepository, toolRepository,
                knowledgeBaseRepository, knowledgeRetrievalService, kbUploadStorageService, auditService, jdbcTemplate,
                transactionTemplate);
    }

    private EnvironmentEntity env(String name, boolean isDefault) {
        EnvironmentEntity e = EnvironmentEntity.builder()
                .id(UUID.randomUUID()).projectId(PROJECT_ID).name(name).branchName(name).isDefault(isDefault)
                .writeMode(WriteMode.DIRECT).protectionLevel("open").createdAt(Instant.now()).build();
        when(environmentRepository.findById(e.getId())).thenReturn(Optional.of(e));
        return e;
    }

    @Test
    void theDefaultEnvironmentIsRefused() {
        EnvironmentEntity main = env("main", true);

        ConflictException e = assertThrows(ConflictException.class, () -> service.delete(main.getId(), true, "u"));

        assertEquals("DEFAULT_ENVIRONMENT", e.errorCode());
        verify(environmentRepository, never()).delete(any());
    }

    @Test
    void anEnvironmentWithForksIsRefusedUntilConfirmed() {
        EnvironmentEntity parent = env("feature", false);
        EnvironmentEntity fork = env("feature-child", false);
        when(environmentRepository.findByForkedFromEnvironmentId(parent.getId())).thenReturn(List.of(fork));

        ConflictException e = assertThrows(ConflictException.class, () -> service.delete(parent.getId(), false, "u"));
        assertEquals("HAS_FORKS", e.errorCode());
        assertEquals(1, e.usedBy().size());
        verify(environmentRepository, never()).delete(any());

        service.delete(parent.getId(), true, "u");
        verify(environmentRepository).delete(parent);
    }

    @Test
    void deleteRemovesTheRowAuditsWithTheOrgAndDropsTheBuiltInVectorTable() {
        EnvironmentEntity feature = env("feature", false);
        UUID kbId = UUID.randomUUID();
        String table = "kb_vectors_" + kbId.toString().replace("-", "");
        when(knowledgeBaseRepository.findByEnvironmentId(feature.getId())).thenReturn(List.of(
                KnowledgeBaseEntity.builder().id(kbId).environmentId(feature.getId()).slug("kb").vectorStoreRef(table).build()));

        service.delete(feature.getId(), false, "user-1");

        verify(environmentRepository).delete(feature);
        ArgumentCaptor<JsonNode> before = ArgumentCaptor.forClass(JsonNode.class);
        // organization_id is NOT NULL: it must come from the project, never null.
        verify(auditService).record(eq(ActorType.USER), eq("user-1"), eq("DELETE"), eq("ENVIRONMENT"), eq(feature.getId()),
                before.capture(), isNull(), isNull(), isNull(), eq(ORG_ID), eq(PROJECT_ID), eq(feature.getId()));
        assertEquals("feature", before.getValue().get("name").asText());
        verify(jdbcTemplate).execute("DROP TABLE IF EXISTS " + table);
        verify(kbUploadStorageService).deleteKnowledgeBaseFiles(kbId);
    }

    @Test
    void anUnexpectedVectorTableNameIsNeverInterpolatedIntoSql() {
        EnvironmentEntity feature = env("feature", false);
        when(knowledgeBaseRepository.findByEnvironmentId(feature.getId())).thenReturn(List.of(
                KnowledgeBaseEntity.builder().id(UUID.randomUUID()).environmentId(feature.getId()).slug("kb")
                        .vectorStoreRef("users; DROP TABLE users").build()));

        service.delete(feature.getId(), false, "user-1");

        verify(jdbcTemplate, never()).execute(anyString());
    }

    @Test
    void anUnknownEnvironmentIs404() {
        assertThrows(NoSuchElementException.class, () -> service.delete(UUID.randomUUID(), false, "u"));
    }
}
