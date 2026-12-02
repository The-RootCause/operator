package com.platform.application.runtime;

/**
 * A V4 runtime error with an explicit HTTP status and Voiceflow-style error code, mapped by
 * {@code platform-api}'s {@code GlobalExceptionHandler} to {@code status {errorCode, message}}:
 * 401 bad/missing session key, 404 unknown/expired/ended session, 409 double launch, 400 bad action.
 * 402 is never produced (self-hosted: no credits).
 */
public class RuntimeApiException extends RuntimeException {

    private final int status;
    private final String errorCode;
    private final String field;

    public RuntimeApiException(int status, String errorCode, String message) {
        this(status, errorCode, message, null);
    }

    public RuntimeApiException(int status, String errorCode, String message, String field) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
        this.field = field;
    }

    public int status() {
        return status;
    }

    public String errorCode() {
        return errorCode;
    }

    public String field() {
        return field;
    }

    public static RuntimeApiException sessionNotFound() {
        return new RuntimeApiException(404, "session_not_found", "Session not found, expired or ended.");
    }

    public static RuntimeApiException badRequest(String field, String message) {
        return new RuntimeApiException(400, "BAD_REQUEST", message, field);
    }
}
