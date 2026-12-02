package com.platform.sync;

import java.util.UUID;

/**
 * A single conflict finding, destined for the {@code sync_conflicts} table and, on the PR path,
 * a GitHub Check annotation.
 */
public record ConflictNotification(
        UUID environmentId,
        String entityType,
        UUID entityId,
        ConflictKind kind,
        String baseSha,
        String oursSha,
        String theirsSha
) {
}
