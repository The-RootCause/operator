package com.platform.application.environment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.WriteMode;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EnvironmentProtectionServiceTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID ENV = UUID.randomUUID();

    private EnvironmentRepository environments;
    private AuditService audit;
    private EnvironmentProtectionService service;
    private EnvironmentEntity environment;

    @BeforeEach
    void setUp() {
        environments = mock(EnvironmentRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        audit = mock(AuditService.class);
        service = new EnvironmentProtectionService(environments, projects, audit, new ObjectMapper());
        environment = EnvironmentEntity.builder().id(ENV).projectId(PROJECT).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(WriteMode.DIRECT).protectionLevel("open")
                .createdAt(Instant.now()).build();
        when(environments.findById(ENV)).thenReturn(Optional.of(environment));
        when(environments.save(any(EnvironmentEntity.class))).thenAnswer(i -> i.getArgument(0));
        when(projects.findById(PROJECT)).thenReturn(Optional.of(ProjectEntity.builder().id(PROJECT).organizationId(ORG)
                .name("Bot").slug("bot").createdAt(Instant.now()).build()));
    }

    @Test
    void protectsTheEnvironmentAndAuditsWithTheOrganizationOfItsProject() {
        EnvironmentSummary summary = service.setProtected(ENV, true, "user-1");

        assertTrue(summary.isProtected());
        assertTrue(environment.isProtected());
        verify(audit).record(eq(ActorType.USER), eq("user-1"), eq("environment.protection.changed"), eq("Environment"), eq(ENV),
                any(), any(), isNull(), isNull(), eq(ORG), eq(PROJECT), eq(ENV));
    }

    @Test
    void unchangedValueIsANoOp() {
        EnvironmentSummary summary = service.setProtected(ENV, false, "user-1");

        assertFalse(summary.isProtected());
        verify(environments, never()).save(any());
        verify(audit, never()).record(any(), anyString(), anyString(), anyString(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void unknownEnvironmentIsNotFound() {
        UUID unknown = UUID.randomUUID();
        when(environments.findById(unknown)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class, () -> service.setProtected(unknown, true, "user-1"));
    }
}
