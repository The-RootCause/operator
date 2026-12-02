package com.platform.application.gitwrite;

import java.util.UUID;

/**
 * A direct definition write (a UI edit of an agent, tool, knowledge base, function, skill or
 * declaration) into a protected environment of a gitless project. The virtual repository has no
 * pull requests, so such an environment only changes by merging another environment into it
 * (docs/gitless.md). Mapped to 409 {@code ENVIRONMENT_PROTECTED}.
 */
public class ProtectedEnvironmentException extends RuntimeException {

    private final UUID environmentId;

    public ProtectedEnvironmentException(UUID environmentId, String environmentName) {
        super("Environment '" + environmentName + "' is protected: changes arrive only by merging another environment into it.");
        this.environmentId = environmentId;
    }

    public UUID environmentId() {
        return environmentId;
    }
}
