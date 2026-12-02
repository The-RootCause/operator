package com.platform.domain;

import java.util.UUID;

/**
 * The org/project/environment triple used throughout authorization checks to scope a request to
 * exactly one environment (and, transitively, its project and organization).
 */
public record EnvironmentScope(
        UUID orgId,
        UUID projectId,
        UUID environmentId
) {
}
