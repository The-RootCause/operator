package com.platform.githubsync.app;

/**
 * Credentials for this platform's GitHub App. Never log an instance of this record directly —
 * {@link #toString()} is deliberately overridden to redact the private key and webhook secret.
 *
 * @param appId          the GitHub App's numeric id, as a string (as GitHub's API returns/expects it)
 * @param privateKeyPem  the App's PKCS#8/PKCS#1 PEM-encoded private key content
 * @param webhookSecret  the shared secret configured on the App used to sign webhook deliveries
 */
public record GitHubAppCredentials(String appId, String privateKeyPem, String webhookSecret) {

    @Override
    public String toString() {
        return "GitHubAppCredentials[appId=" + appId + ", privateKeyPem=REDACTED, webhookSecret=REDACTED]";
    }
}
