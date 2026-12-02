package com.platform.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.modelconfig.ModelCapabilityService;
import com.platform.application.modelconfig.ModelConfigQueryService;
import com.platform.application.modelconfig.ModelConnectionTestService;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the ownership check {@link ModelConfigController#delete} mirrors from {@link
 * ModelConfigController#get}: {@code projectId} in the path must match the model config's actual
 * {@code projectId} before the delete is allowed to proceed, otherwise a caller could delete a
 * model config belonging to a different project by pairing any {@code projectId} with the right
 * {@code id}.
 */
class ModelConfigControllerTest {

    private ModelConfigQueryService modelConfigQueryService;
    private ModelConfigController controller;

    @BeforeEach
    void setUp() {
        modelConfigQueryService = mock(ModelConfigQueryService.class);
        ModelConnectionTestService modelConnectionTestService = mock(ModelConnectionTestService.class);
        ModelCapabilityService modelCapabilityService = mock(ModelCapabilityService.class);
        controller = new ModelConfigController(
                modelConfigQueryService, modelConnectionTestService, modelCapabilityService, new ObjectMapper(),
                mock(com.platform.api.security.OrgAccess.class));
    }

    private ModelConfig configIn(UUID id, UUID projectId) {
        return new ModelConfig(id, projectId, Provider.OPENAI, "gpt-4o", null, null, null,
                ModelConfig.DEFAULT_MAX_RETRIES, ModelConfig.DEFAULT_RETRY_INITIAL_DELAY_MS,
                ModelConfig.DEFAULT_RETRY_BACKOFF_MULTIPLIER);
    }

    @Test
    void deleteWithMatchingProjectIdSucceeds() {
        UUID projectId = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        when(modelConfigQueryService.get(id)).thenReturn(Optional.of(configIn(id, projectId)));

        ResponseEntity<Void> response = controller.delete(projectId, id, null);

        assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode());
        verify(modelConfigQueryService).delete(eq(id), any());
    }

    @Test
    void deleteWithMismatchedProjectIdIsRejectedAndDoesNotDelete() {
        UUID actualProjectId = UUID.randomUUID();
        UUID otherProjectId = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        when(modelConfigQueryService.get(id)).thenReturn(Optional.of(configIn(id, actualProjectId)));

        // A 404 is thrown (GlobalExceptionHandler renders the standard JSON body), never a bodiless entity.
        assertThrows(java.util.NoSuchElementException.class, () -> controller.delete(otherProjectId, id, null));
        verify(modelConfigQueryService, never()).delete(any(), any());
    }

    @Test
    void deleteOfNonExistentModelConfigIs404() {
        UUID projectId = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        when(modelConfigQueryService.get(id)).thenReturn(Optional.empty());

        // A 404 is thrown (GlobalExceptionHandler renders the standard JSON body), never a bodiless entity.
        assertThrows(java.util.NoSuchElementException.class, () -> controller.delete(projectId, id, null));
        verify(modelConfigQueryService, never()).delete(any(), any());
    }
}
