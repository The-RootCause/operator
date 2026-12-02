package com.platform.api.controller;

import com.platform.api.security.OrgAccess;
import com.platform.application.environment.EnvironmentDeletionService;
import com.platform.application.environment.EnvironmentProtectionService;
import com.platform.application.environment.EnvironmentService;
import com.platform.application.environment.EnvironmentSummary;
import com.platform.application.sync.EnvironmentResyncService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@code PATCH /api/v1/environments/{envId}}: {@code isProtected} is ADMIN-only; {@code mainAgentId} keeps its contract. */
class EnvironmentControllerTest {

    private static final UUID ENV = UUID.randomUUID();

    private EnvironmentService queries;
    private EnvironmentProtectionService protection;
    private OrgAccess orgAccess;
    private EnvironmentController controller;

    @BeforeEach
    void setUp() {
        queries = mock(EnvironmentService.class);
        protection = mock(EnvironmentProtectionService.class);
        orgAccess = mock(OrgAccess.class);
        controller = new EnvironmentController(queries, mock(EnvironmentResyncService.class),
                mock(EnvironmentDeletionService.class), protection, orgAccess);
    }

    private static EnvironmentSummary summary(boolean isProtected) {
        return new EnvironmentSummary(ENV, UUID.randomUUID(), "main", "main", true, isProtected, "DIRECT", null, null, null);
    }

    @Test
    void memberCannotChangeProtection() {
        when(orgAccess.atLeast("ADMIN")).thenReturn(false);

        assertThrows(AccessDeniedException.class, () ->
                controller.update(ENV, new EnvironmentController.UpdateEnvironmentRequest(null, true), null));
        verify(protection, never()).setProtected(any(), anyBoolean(), anyString());
        verify(queries, never()).setMainAgent(any(), any());
    }

    @Test
    void adminChangesProtectionWithoutTouchingTheMainAgent() {
        when(orgAccess.atLeast("ADMIN")).thenReturn(true);
        when(protection.setProtected(eq(ENV), eq(true), anyString())).thenReturn(summary(true));

        var response = controller.update(ENV, new EnvironmentController.UpdateEnvironmentRequest(null, true), null);

        assertEquals(true, response.getBody().isProtected());
        verify(queries, never()).setMainAgent(any(), any());
    }

    @Test
    void mainAgentOnlyBodyKeepsItsContractAndNeedsNoAdmin() {
        UUID agent = UUID.randomUUID();
        when(queries.setMainAgent(ENV, agent)).thenReturn(summary(false));

        controller.update(ENV, new EnvironmentController.UpdateEnvironmentRequest(agent, null), null);

        verify(queries).setMainAgent(ENV, agent);
        verify(orgAccess, never()).atLeast(any());
        verify(protection, never()).setProtected(any(), anyBoolean(), anyString());
    }
}
