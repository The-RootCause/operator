package com.platform.application.function;

import java.util.List;

/** 400 {@code {errorCode: "INVALID_FUNCTION", message, errors: [{path, message}]}} (create/change/test). */
public class FunctionDefinitionInvalidException extends IllegalArgumentException {

    private final List<FunctionViews.ValidationError> errors;

    public FunctionDefinitionInvalidException(List<FunctionViews.ValidationError> errors) {
        super(errors.isEmpty() ? "The function definition is invalid"
                : "The function definition is invalid: " + errors.get(0).path() + ": " + errors.get(0).message()
                + (errors.size() > 1 ? " (+" + (errors.size() - 1) + " more)" : ""));
        this.errors = List.copyOf(errors);
    }

    public List<FunctionViews.ValidationError> errors() {
        return errors;
    }
}
