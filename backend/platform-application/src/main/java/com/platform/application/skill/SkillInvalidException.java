package com.platform.application.skill;

import java.util.List;

/** A skill that fails validation: 400 {@code {errorCode: "INVALID_SKILL", message, errors: [{path, message}]}}. */
public class SkillInvalidException extends RuntimeException {

    private final List<SkillViews.SkillIssue> errors;

    public SkillInvalidException(List<SkillViews.SkillIssue> errors) {
        super(errors.isEmpty() ? "Invalid skill" : errors.get(0).path() + ": " + errors.get(0).message());
        this.errors = List.copyOf(errors);
    }

    public List<SkillViews.SkillIssue> errors() {
        return errors;
    }
}
