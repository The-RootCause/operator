package com.platform.application.validation;

/**
 * A user-facing 409 tied to one request field - typically a value that must be unique and already
 * is taken (a project slug within its organization, an environment branch within its project).
 * platform-api's {@code GlobalExceptionHandler} maps it to
 * {@code {errorCode: "CONFLICT", message, field}}.
 *
 * <p>Services pre-check uniqueness and throw this with a precise message; the handler's
 * {@code DataIntegrityViolationException} mapping is the race-condition backstop that derives the
 * same {@code field} from the violated constraint.
 */
public class FieldConflictException extends RuntimeException {

    private final String field;

    public FieldConflictException(String field, String message) {
        super(message);
        this.field = field;
    }

    public String field() {
        return field;
    }
}
