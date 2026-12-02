package com.platform.application.traffic;

import com.platform.application.org.OrganizationSummary;
import java.time.Instant;
import java.util.UUID;

/** Read DTO for {@code environment_traffic_splits} — see {@link OrganizationSummary}'s javadoc for why. */
public record TrafficSplitSummary(
        UUID id,
        UUID sourceEnvironmentId,
        UUID targetEnvironmentId,
        int percentage,
        boolean enabled,
        Instant createdAt,
        Instant updatedAt) {
}
