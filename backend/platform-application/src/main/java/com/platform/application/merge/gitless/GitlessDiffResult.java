package com.platform.application.merge.gitless;

import java.util.List;
import java.util.UUID;

public record GitlessDiffResult(UUID sourceEnvironmentId, UUID targetEnvironmentId, List<GitlessEntityDiff> entries) {

    public boolean hasConflicts() {
        return entries.stream().anyMatch(e -> e.action() == GitlessDiffAction.CONFLICT);
    }
}
