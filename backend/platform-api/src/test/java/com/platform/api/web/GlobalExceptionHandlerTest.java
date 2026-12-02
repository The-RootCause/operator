package com.platform.api.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Framework exceptions must keep their real status instead of falling into the catch-all 500
 * (without this, an unknown {@code /api/v1/projects/{id}/traffic-split} route answered 500
 * {@code INTERNAL_ERROR}).
 */
class GlobalExceptionHandlerTest {

    @RestController
    static class ProbeController {
        @GetMapping("/api/v1/things/{id}")
        Map<String, Object> thing(@PathVariable UUID id) {
            return Map.of("id", id);
        }

        @PostMapping("/api/v1/things")
        Map<String, Object> create(@RequestBody Map<String, Object> body) {
            return body;
        }

        @GetMapping("/api/v1/dup")
        Map<String, Object> dup() {
            throw new DataIntegrityViolationException("duplicate key value violates unique constraint \"agents_environment_id_slug_key\"");
        }

        @GetMapping("/api/v1/dup-project")
        Map<String, Object> dupProject() {
            throw new DataIntegrityViolationException("could not execute statement",
                    new RuntimeException("ERROR: duplicate key value violates unique constraint "
                            + "\"projects_organization_id_slug_key\"\n  Detail: Key (organization_id, slug)="
                            + "(0b7c, qa-project-one) already exists."));
        }

        @GetMapping("/api/v1/dup-unknown")
        Map<String, Object> dupUnknown() {
            throw new DataIntegrityViolationException("ERROR: duplicate key value violates unique constraint "
                    + "\"widgets_project_id_display_name_key\"\n  Detail: Key (project_id, display_name)=(1, x) already exists.");
        }

        @GetMapping("/api/v1/fk")
        Map<String, Object> fk() {
            throw new DataIntegrityViolationException("ERROR: insert or update on table \"agents\" violates foreign key "
                    + "constraint \"agents_environment_id_fkey\"");
        }

        @GetMapping("/api/v1/invalid-field")
        Map<String, Object> invalidField() {
            throw new com.platform.application.validation.InvalidFieldException("url", "The URL must start with http:// or https://.");
        }

        @GetMapping("/api/v1/field-conflict")
        Map<String, Object> fieldConflict() {
            throw new com.platform.application.validation.FieldConflictException("slug", "Slug taken.");
        }

        @GetMapping("/api/v1/missing/{id}")
        ResponseEntity<Map<String, Object>> missing(@PathVariable UUID id) {
            return java.util.Optional.<Map<String, Object>>empty().map(ResponseEntity::ok)
                    .orElseThrow(() -> NotFound.of("Agent", id));
        }

        @GetMapping("/api/v1/missing-no-message")
        Map<String, Object> missingNoMessage() {
            throw new java.util.NoSuchElementException();
        }

        @GetMapping("/api/v1/boom")
        Map<String, Object> boom() {
            throw new IllegalStateException("internal detail that must not leak");
        }
    }

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void noResourceFoundIsA404NotA500() {
        ResponseEntity<Map<String, Object>> response = new GlobalExceptionHandler()
                .handleFrameworkError(new NoResourceFoundException(HttpMethod.GET, "api/v1/projects/x/traffic-split"));
        assertEquals(404, response.getStatusCode().value());
        assertEquals("NOT_FOUND", response.getBody().get("errorCode"));
    }

    @Test
    void protectedGitlessEnvironmentIsA409EnvironmentProtected() {
        java.util.UUID envId = java.util.UUID.randomUUID();
        ResponseEntity<Map<String, Object>> response = new GlobalExceptionHandler().handleProtectedEnvironment(
                new com.platform.application.gitwrite.ProtectedEnvironmentException(envId, "production"));
        assertEquals(409, response.getStatusCode().value());
        assertEquals("ENVIRONMENT_PROTECTED", response.getBody().get("errorCode"));
        assertEquals(envId.toString(), response.getBody().get("environmentId"));
        assertEquals("Environment 'production' is protected: changes arrive only by merging another environment into it.",
                response.getBody().get("message"));
    }

    @Test
    void unknownRouteThroughDispatcherIsA404Json() throws Exception {
        mvc.perform(get("/api/v1/definitely-not-a-route"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
    }

    @Test
    void wrongMethodIsA405() throws Exception {
        mvc.perform(put("/api/v1/things"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.errorCode").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    void malformedUuidPathVariableIsA400() throws Exception {
        mvc.perform(get("/api/v1/things/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("BAD_REQUEST"));
    }

    @Test
    void malformedJsonBodyIsA400() throws Exception {
        mvc.perform(post("/api/v1/things").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("BAD_REQUEST"));
    }

    @Test
    void dataIntegrityViolationIsA409WithoutLeakingTheConstraint() throws Exception {
        mvc.perform(get("/api/v1/dup"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("CONFLICT"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("agents_"))));
    }

    @Test
    void duplicateProjectSlugIsA409WithASlugFieldError() throws Exception {
        mvc.perform(get("/api/v1/dup-project"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("CONFLICT"))
                .andExpect(jsonPath("$.field").value("slug"))
                .andExpect(jsonPath("$.message").value("A project with this slug already exists in this organization."));
    }

    @Test
    void unknownUniqueConstraintFallsBackToItsLastNonIdKeyColumn() throws Exception {
        mvc.perform(get("/api/v1/dup-unknown"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.field").value("displayName"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("widgets"))));
    }

    @Test
    void foreignKeyViolationIsA409WithoutAField() throws Exception {
        mvc.perform(get("/api/v1/fk"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.field").doesNotExist());
    }

    @Test
    void invalidFieldIsA400WithField() throws Exception {
        mvc.perform(get("/api/v1/invalid-field"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("BAD_REQUEST"))
                .andExpect(jsonPath("$.field").value("url"));
    }

    @Test
    void fieldConflictIsA409WithField() throws Exception {
        mvc.perform(get("/api/v1/field-conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.field").value("slug"))
                .andExpect(jsonPath("$.message").value("Slug taken."));
    }

    @Test
    void unexpectedExceptionsStillGetTheGeneric500() throws Exception {
        mvc.perform(get("/api/v1/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.errorCode").value("INTERNAL_ERROR"));
    }

    @Test
    void controllerNotFoundIsA404WithTheStandardJsonBody() throws Exception {
        UUID id = UUID.fromString("00000000-0000-0000-0000-000000000000");
        mvc.perform(get("/api/v1/missing/" + id))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Agent not found: " + id));
    }

    @Test
    void messagelessNoSuchElementIsStillA404NotA500() throws Exception {
        mvc.perform(get("/api/v1/missing-no-message"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }
}
