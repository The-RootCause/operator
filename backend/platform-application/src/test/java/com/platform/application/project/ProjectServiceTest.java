package com.platform.application.project;

import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.validation.FieldConflictException;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A duplicate project slug is a 409 field error on {@code slug}, never a 500. */
class ProjectServiceTest {

    private static final UUID ORG = UUID.randomUUID();

    private ProjectRepository projectRepository;
    private EnvironmentRepository environmentRepository;
    private ProjectService service;

    @BeforeEach
    void setUp() {
        projectRepository = mock(ProjectRepository.class);
        environmentRepository = mock(EnvironmentRepository.class);
        service = new ProjectService(projectRepository, environmentRepository, mock(GitChangeProposalService.class),
                com.platform.application.TestProviders.empty(), com.platform.application.TestProviders.empty());
        when(projectRepository.save(any())).thenAnswer(inv -> {
            ProjectEntity p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });
        when(environmentRepository.save(any())).thenAnswer(inv -> {
            EnvironmentEntity e = inv.getArgument(0);
            e.setId(UUID.randomUUID());
            return e;
        });
    }

    @Test
    void duplicateSlugIsAFieldConflictAndNothingIsSaved() {
        when(projectRepository.findByOrganizationIdAndSlug(ORG, "qa-project-one"))
                .thenReturn(Optional.of(ProjectEntity.builder().id(UUID.randomUUID()).build()));

        FieldConflictException e = assertThrows(FieldConflictException.class,
                () -> service.create(ORG, "QA Dup", "qa-project-one", null, null, null, "user"));
        assertEquals("slug", e.field());
        verify(projectRepository, never()).save(any());
    }

    @Test
    void invalidSlugAndBlankNameAreFieldErrors() {
        assertEquals("slug", assertThrows(InvalidFieldException.class,
                () -> service.create(ORG, "X", "Not Valid", null, null, null, "user")).field());
        assertEquals("slug", assertThrows(InvalidFieldException.class,
                () -> service.create(ORG, "X", "-lead", null, null, null, "user")).field());
        assertEquals("slug", assertThrows(InvalidFieldException.class,
                () -> service.create(ORG, "X", " ", null, null, null, "user")).field());
        assertEquals("name", assertThrows(InvalidFieldException.class,
                () -> service.create(ORG, "  ", "ok", null, null, null, "user")).field());
    }

    @Test
    void validProjectIsCreatedWithTrimmedValues() {
        ProjectSummary created = service.create(ORG, " Support Bot ", "support-bot", null, null, null, "user");
        assertEquals("Support Bot", created.name());
        assertEquals("support-bot", created.slug());
    }
}
