package com.platform.application.connections;

/**
 * 409 {@code {"errorCode": "test_required", ...}} (mapped by platform-api's GlobalExceptionHandler):
 * a connection save without a passing draft-test {@code testRunId} for the same payload from the
 * last 15 minutes (contract v2 §0).
 */
public class TestRequiredException extends RuntimeException {

    public TestRequiredException(String message) {
        super(message);
    }
}
