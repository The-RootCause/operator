package com.platform.api.web;

import java.util.NoSuchElementException;

/**
 * The one way a controller says "404": throw {@code NotFound.of("Agent", agentId)} instead of
 * returning {@code ResponseEntity.notFound().build()}. The latter writes a 404 with an EMPTY body,
 * which bypasses {@link GlobalExceptionHandler} and breaks clients that expect every error to carry
 * the standard {@code {errorCode, message}} JSON (found by QA: {@code GET /environments/{env}/agents/{unknown}}
 * answered a bodiless 404 while every service-thrown 404 had a JSON body). Throwing routes every
 * not-found through {@link GlobalExceptionHandler#handleNotFound}, so the shape is defined once.
 * {@code ControllerNotFoundBodyTest} guards against the empty-body form creeping back in.
 */
public final class NotFound {

    private NotFound() {
    }

    /** {@code what} is a human-readable resource name, e.g. {@code "Model config"}. */
    public static NoSuchElementException of(String what, Object id) {
        return new NoSuchElementException(what + " not found: " + id);
    }
}
