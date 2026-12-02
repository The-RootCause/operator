package com.platform.application.org;

import java.util.UUID;

/**
 * Lightweight read DTO for {@code organizations} — {@code platform-api} depends on
 * {@code platform-application} but never on {@code platform-persistence} directly, so controllers
 * can't reference {@code OrganizationEntity}; there's also no {@code Organization} record in
 * {@code platform-domain} (that module only models git-tracked entities), so this fills the gap.
 */
public record OrganizationSummary(UUID id, String name, String slug, String domain) {
}
