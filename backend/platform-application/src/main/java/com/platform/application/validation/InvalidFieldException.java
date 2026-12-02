package com.platform.application.validation;

/**
 * A user-facing 400 tied to one request field: platform-api's {@code GlobalExceptionHandler} maps it
 * to {@code {errorCode: "BAD_REQUEST", message, field}} so a form can show the message inline under
 * {@code field} instead of a generic toast. {@code field} is the request-body property name the
 * client sent (e.g. {@code url}, {@code percentage}, {@code slug}).
 *
 * <p>Extends {@link IllegalArgumentException} so any existing caller that catches the broader type
 * (or the handler's plain {@code IllegalArgumentException} mapping) keeps working.
 */
public class InvalidFieldException extends IllegalArgumentException {

    private final String field;

    public InvalidFieldException(String field, String message) {
        super(message);
        this.field = field;
    }

    public String field() {
        return field;
    }
}
