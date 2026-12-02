package com.platform.application.connections;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Row of {@code GET /api/v1/projects/{projectId}/connections} (contract v2 §0).
 * {@code subtitle} is server-built design copy ("3 models · default for agents",
 * "support-help-center · 412 docs"). {@code action} is {@code FIX} when any enabled environment has a
 * problem or the last test failed, else {@code MANAGE}.
 */
public record ConnectionSummary(UUID id, ConnectionType type, String provider, String name, String subtitle,
                                List<EnvironmentAvailability> environments, LastTest lastTest, String action) {

    /** {@code status}: PASSED | FAILED; {@code failedEnvironment}: env name of the first failure, or null. */
    public record LastTest(String status, Instant at, String failedEnvironment) {
    }

    public static String actionFor(List<EnvironmentAvailability> environments, LastTest lastTest) {
        boolean problem = environments.stream().anyMatch(e -> e.enabled() && e.problem() != null)
                || (lastTest != null && "FAILED".equals(lastTest.status()));
        return problem ? "FIX" : "MANAGE";
    }
}
