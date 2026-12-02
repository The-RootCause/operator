package com.platform.application.connections;

import java.util.UUID;

/**
 * One chip of the catalog's "Environments" column: {@code problem} is the short red reason
 * ({@code "no key"}, {@code "test failed"}) or null when healthy.
 */
public record EnvironmentAvailability(UUID environmentId, String envName, boolean enabled,
                                      CredentialStatus credentialStatus, String problem) {
}
