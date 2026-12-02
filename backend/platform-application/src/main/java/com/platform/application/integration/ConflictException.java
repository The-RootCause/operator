package com.platform.application.integration;

import java.util.List;

/**
 * A user-facing 409 (mapped by platform-api's {@code GlobalExceptionHandler}): e.g. deleting a vector
 * store / re-ranker that's still in use ({@code errorCode = IN_USE}, {@code usedBy} filled) or a slug
 * that's already taken in the project ({@code SLUG_TAKEN}).
 */
public class ConflictException extends RuntimeException {

    private final String errorCode;
    private final List<?> usedBy;

    public ConflictException(String errorCode, String message, List<?> usedBy) {
        super(message);
        this.errorCode = errorCode;
        this.usedBy = usedBy == null ? List.of() : usedBy;
    }

    public String errorCode() {
        return errorCode;
    }

    public List<?> usedBy() {
        return usedBy;
    }
}
