package com.platform.application.connections;

/**
 * Per-environment state of a connection's {@code credentialRef}: {@code OK} (the referenced secret
 * exists in that environment), {@code MISSING} (no such variable there) or {@code INVALID} (the
 * reference is malformed, or names a variable that isn't marked secret).
 */
public enum CredentialStatus {
    OK,
    MISSING,
    INVALID
}
