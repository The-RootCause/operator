package com.platform.application.function.engine;

/** A JSONata expression or template failed to compile or evaluate. The message is user-safe. */
public class FunctionExpressionException extends RuntimeException {

    public FunctionExpressionException(String message) {
        super(message);
    }

    public FunctionExpressionException(String message, Throwable cause) {
        super(message, cause);
    }
}
