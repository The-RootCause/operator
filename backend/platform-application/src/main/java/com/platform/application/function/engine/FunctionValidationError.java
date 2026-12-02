package com.platform.application.function.engine;

/** One problem found in a function definition; {@code path} is e.g. {@code steps[2].next}. */
public record FunctionValidationError(String path, String message) {

    @Override
    public String toString() {
        return path + ": " + message;
    }
}
