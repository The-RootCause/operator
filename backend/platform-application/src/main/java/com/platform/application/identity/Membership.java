package com.platform.application.identity;

import java.util.UUID;

/** One of a user's org memberships. */
public record Membership(UUID orgId, String orgSlug, String orgName, OrgRole role) {
}
