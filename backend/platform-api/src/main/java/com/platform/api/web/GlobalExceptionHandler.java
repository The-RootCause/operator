package com.platform.api.web;

import com.platform.application.connections.TestRequiredException;
import com.platform.application.function.FunctionDefinitionInvalidException;
import com.platform.application.gitwrite.ProtectedEnvironmentException;
import com.platform.application.gitwrite.StaleBaseException;
import com.platform.application.integration.ConflictException;
import com.platform.application.runtime.HandoffPort;
import com.platform.application.runtime.RuntimeApiException;
import com.platform.application.skill.SkillInvalidException;
import com.platform.application.validation.FieldConflictException;
import com.platform.application.validation.InvalidFieldException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * Ensures every unhandled exception reaches the client as a small JSON body ({@code errorCode} +
 * {@code message}), never Spring Boot's default stack-trace-shaped error page. Service-layer
 * exceptions thrown with an intentionally user-facing message (e.g. {@code IllegalArgumentException}
 * for "an agent with this name already exists") pass their message through; anything unexpected is
 * logged server-side with its message hidden from the response — the caller only ever needs to know
 * something went wrong, not leak internals like a wrapped GitHub API failure.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleBadRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("errorCode", "BAD_REQUEST", "message", e.getMessage()));
    }

    /**
     * A 400 tied to one request field ({@code field} = the request-body property name), so a form
     * can render the message inline under that input instead of a generic toast.
     */
    /** Functions: an invalid definition on create/change/test → 400 with every {@code {path, message}}. */
    @ExceptionHandler(FunctionDefinitionInvalidException.class)
    public ResponseEntity<Map<String, Object>> handleInvalidFunction(
            FunctionDefinitionInvalidException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("errorCode", "INVALID_FUNCTION");
        body.put("message", e.getMessage());
        body.put("errors", e.errors());
        return ResponseEntity.badRequest().body(body);
    }

    /** Skills: an invalid skill on create/change → 400 with every {@code {path, message}}. */
    @ExceptionHandler(SkillInvalidException.class)
    public ResponseEntity<Map<String, Object>> handleInvalidSkill(SkillInvalidException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("errorCode", "INVALID_SKILL");
        body.put("message", e.getMessage());
        body.put("errors", e.errors());
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(InvalidFieldException.class)
    public ResponseEntity<Map<String, Object>> handleInvalidField(
            InvalidFieldException e) {
        return ResponseEntity.badRequest().body(fieldError("BAD_REQUEST", e.getMessage(), e.field()));
    }

    /** A relation write (grants, KB links, edges) whose agent.yaml changed underneath: same 409 as PUT .../changes. */
    @ExceptionHandler(StaleBaseException.class)
    public ResponseEntity<Map<String, Object>> handleStaleBase(StaleBaseException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("errorCode", "STALE_BASE");
        body.put("message", e.getMessage());
        body.put("currentHeadSha", e.currentHeadSha() == null ? "" : e.currentHeadSha());
        body.put("yourBaseSha", e.yourBaseSha() == null ? "" : e.yourBaseSha());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    /** A UI definition write into a protected gitless environment: it only changes by a merge (docs/gitless.md). */
    @ExceptionHandler(ProtectedEnvironmentException.class)
    public ResponseEntity<Map<String, Object>> handleProtectedEnvironment(
            ProtectedEnvironmentException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("errorCode", "ENVIRONMENT_PROTECTED");
        body.put("message", e.getMessage());
        body.put("environmentId", e.environmentId().toString());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    /** A 409 tied to one request field - e.g. a project slug that's already taken in the org. */
    @ExceptionHandler(FieldConflictException.class)
    public ResponseEntity<Map<String, Object>> handleFieldConflict(
            FieldConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(fieldError("CONFLICT", e.getMessage(), e.field()));
    }

    private static Map<String, Object> fieldError(String errorCode, String message, String field) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("errorCode", errorCode);
        body.put("message", message);
        if (field != null) {
            body.put("field", field);
        }
        return body;
    }

    /**
     * The single source of every resource-level 404 body. Controllers throw {@link NotFound#of}
     * (a {@code NoSuchElementException}) rather than returning a bodiless
     * {@code ResponseEntity.notFound().build()}. A message-less exception (a bare
     * {@code iterator.next()}) gets a generic message: {@code Map.of} rejects nulls, so passing
     * {@code e.getMessage()} straight through would turn a 404 into a 500.
     */
    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, Object>> handleNotFound(NoSuchElementException e) {
        String message = e.getMessage() == null || e.getMessage().isBlank()
                ? "The requested resource was not found."
                : e.getMessage();
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("errorCode", "NOT_FOUND", "message", message));
    }

    /** {@code @PreAuthorize} role checks (e.g. a MEMBER calling an ADMIN-only route) - never a 500. */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> handleForbidden(AccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("errorCode", "FORBIDDEN", "message", "You don't have the role required for this action."));
    }

    /** Integrations: delete of an in-use connection ({@code IN_USE} + {@code usedBy}) / duplicate slug ({@code SLUG_TAKEN}). */
    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<Map<String, Object>> handleConflict(ConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("errorCode", e.errorCode(), "message", e.getMessage(), "usedBy", e.usedBy()));
    }

    /** V4 runtime errors carry their own status (401/404/409/413/400) and Voiceflow-style code. */
    @ExceptionHandler(RuntimeApiException.class)
    public ResponseEntity<Map<String, Object>> handleRuntime(RuntimeApiException e) {
        return ResponseEntity.status(e.status()).body(fieldError(e.errorCode(), e.getMessage(), e.field()));
    }

    /** Multipart upload over {@code spring.servlet.multipart.max-file-size}. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> handleUploadTooLarge(
            MaxUploadSizeExceededException e) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(fieldError("file_too_large", "The uploaded file is too large.", "file"));
    }

    /**
     * The client of a streaming response (V4 SSE, native chat SSE) disconnected: nothing to send
     * and not a server error, so it's logged at debug instead of reaching the catch-all ERROR.
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleClientGone(AsyncRequestNotUsableException e) {
        log.debug("Client disconnected from a streaming response: {}", e.getMessage());
    }

    /** V4 {@code live-agent-handoff} (or a handoff start) on a project without a handoff integration. */
    @ExceptionHandler(HandoffPort.HandoffNotConfiguredException.class)
    public ResponseEntity<Map<String, Object>> handleHandoffNotConfigured(
            HandoffPort.HandoffNotConfiguredException e) {
        return ResponseEntity.badRequest().body(Map.of("errorCode", "handoff_not_configured",
                "message", e.getMessage() == null ? "No handoff integration is configured." : e.getMessage()));
    }

    /** Connection save without a passing draft test (contract v2 §0). */
    @ExceptionHandler(TestRequiredException.class)
    public ResponseEntity<Map<String, Object>> handleTestRequired(TestRequiredException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("errorCode", "test_required", "message", e.getMessage()));
    }

    /**
     * Spring MVC's own framework exceptions ({@code NoResourceFoundException} for an unknown route,
     * {@code HttpRequestMethodNotSupportedException}, {@code MissingServletRequestParameterException},
     * {@code HttpMediaTypeNotSupportedException}, {@code ResponseStatusException}, ...) all implement
     * {@link ErrorResponse} and carry their real status. Without this, the catch-all below would
     * swallow them: an unknown {@code /api/v1/...} path would come back as a 500
     * {@code INTERNAL_ERROR} instead of a 404. {@code @ExceptionHandler} can't
     * target an interface, so {@link #handleUnexpected} dispatches here via {@code instanceof}.
     */
    ResponseEntity<Map<String, Object>> handleFrameworkError(ErrorResponse e) {
        HttpStatusCode status = e.getStatusCode();
        String errorCode = switch (status.value()) {
            case 400 -> "BAD_REQUEST";
            case 404 -> "NOT_FOUND";
            case 405 -> "METHOD_NOT_ALLOWED";
            case 406 -> "NOT_ACCEPTABLE";
            case 409 -> "CONFLICT";
            case 413 -> "PAYLOAD_TOO_LARGE";
            case 415 -> "UNSUPPORTED_MEDIA_TYPE";
            default -> status.is5xxServerError() ? "INTERNAL_ERROR" : "HTTP_" + status.value();
        };
        String message = status.value() == 404 ? "No such endpoint or resource."
                : status.is5xxServerError() ? "Something went wrong processing this request."
                : String.valueOf(e.getBody().getDetail());
        if (status.is5xxServerError()) {
            log.error("Framework exception reaching the API boundary", (Throwable) e);
        }
        return ResponseEntity.status(status).body(Map.of("errorCode", errorCode, "message", message));
    }

    /** A path/query value of the wrong type (e.g. {@code /agents/not-a-uuid}) is the caller's mistake, not a 500. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.badRequest().body(Map.of("errorCode", "BAD_REQUEST",
                "message", "Invalid value for '" + e.getName() + "'."));
    }

    /** Malformed or missing JSON body. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleUnreadableBody(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("errorCode", "BAD_REQUEST",
                "message", "Request body is missing or is not valid JSON for this endpoint."));
    }

    /**
     * Last line of defence for a unique/foreign-key violation a service didn't pre-check: a 409, never
     * a 500. The constraint text is logged, not returned (it names tables and columns). For a unique
     * violation, the offending request field is derived from Postgres' own {@code Key (col, ...)=}
     * detail (see {@link UniqueViolationFields}) and returned as {@code field} with a readable
     * message, so the UI can still show it inline even when a service lost a race to its pre-check.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, Object>> handleDataIntegrity(DataIntegrityViolationException e) {
        String detail = e.getMostSpecificCause().getMessage();
        log.warn("Data integrity violation reaching the API boundary: {}", detail);
        UniqueViolationFields.Match match = UniqueViolationFields.match(detail);
        if (match != null) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(fieldError("CONFLICT", match.message(), match.field()));
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("errorCode", "CONFLICT",
                "message", "This change conflicts with existing data (for example, a duplicate name or slug)."));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnexpected(Exception e) {
        if (e instanceof ErrorResponse frameworkError) {
            return handleFrameworkError(frameworkError);
        }
        log.error("Unhandled exception reaching the API boundary", e);
        return ResponseEntity.internalServerError().body(Map.of(
                "errorCode", "INTERNAL_ERROR",
                "message", "Something went wrong processing this request."));
    }
}
