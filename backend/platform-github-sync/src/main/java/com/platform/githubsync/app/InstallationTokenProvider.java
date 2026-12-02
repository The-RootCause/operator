package com.platform.githubsync.app;

import org.kohsuke.github.GHApp;
import org.kohsuke.github.GHAppInstallation;
import org.kohsuke.github.GHAppInstallationToken;
import org.kohsuke.github.GitHub;
import org.kohsuke.github.GitHubBuilder;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Exchanges the App JWT for per-installation access tokens ({@code POST
 * /app/installations/{id}/access_tokens}, via {@code github-api}'s {@link GHAppInstallation#createToken()})
 * and caches them in memory, keyed by installation id, until they approach expiry.
 *
 * <p>This is an in-memory, single-process cache (a {@link ConcurrentHashMap} with a TTL margin) —
 * adequate for this pass; a multi-replica deployment would want a shared cache (e.g. Redis)
 * instead, which is out of scope here. Unlike {@link GitHubAppAuthenticator#appClient}, this cache
 * is safe to keep even now that credentials can change at runtime: a minted installation token is
 * a real, short-lived (~1 hour) credential from GitHub's own API, decoupled from whatever App
 * config produced it — at worst a credential update leaves a still-valid cached token usable until
 * its natural GitHub-imposed expiry, the same staleness window that already existed before per-org
 * Apps did.
 */
public class InstallationTokenProvider {

    private static final Duration EXPIRY_MARGIN = Duration.ofMinutes(2);

    private final GitHubAppAuthenticator authenticator;
    private final Map<Long, CachedInstallationToken> cache = new ConcurrentHashMap<>();

    public InstallationTokenProvider(GitHubAppAuthenticator authenticator) {
        this.authenticator = authenticator;
    }

    /**
     * Returns a valid installation access token for the given installation, minting a fresh one if
     * needed. {@code organizationId} (nullable) is only consulted on a cache miss, to select which
     * App's JWT to mint the token with — see {@link GitHubAppCredentialsProvider#load}.
     */
    public String token(long installationId, UUID organizationId) throws IOException {
        Instant now = Instant.now();
        CachedInstallationToken cached = cache.get(installationId);
        if (cached != null && cached.isValidUntil(now)) {
            return cached.token();
        }
        synchronized (this) {
            cached = cache.get(installationId);
            if (cached != null && cached.isValidUntil(now)) {
                return cached.token();
            }
            CachedInstallationToken fresh = mintToken(installationId, organizationId);
            cache.put(installationId, fresh);
            return fresh.token();
        }
    }

    /** Returns a {@link GitHub} client authenticated as the given installation. */
    public GitHub installationClient(long installationId, UUID organizationId) throws IOException {
        return new GitHubBuilder().withAppInstallationToken(token(installationId, organizationId)).build();
    }

    private CachedInstallationToken mintToken(long installationId, UUID organizationId) throws IOException {
        GitHub appClient = authenticator.appClient(organizationId);
        GHApp app = appClient.getApp();
        GHAppInstallation installation = app.getInstallationById(installationId);
        GHAppInstallationToken minted = installation.createToken().create();
        Instant expiresAt = minted.getExpiresAt().toInstant();
        return new CachedInstallationToken(minted.getToken(), expiresAt);
    }

    private record CachedInstallationToken(String token, Instant expiresAt) {
        boolean isValidUntil(Instant now) {
            return expiresAt.minus(EXPIRY_MARGIN).isAfter(now);
        }
    }
}
