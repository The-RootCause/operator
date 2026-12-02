package com.platform.application.identity;

import java.util.UUID;

/** Read-only view of a {@code users} row for platform-api (which can't see persistence entities). */
public record PlatformUser(UUID id, String username, String email, String displayName,
                           boolean enabled, boolean emailVerified) {
}
