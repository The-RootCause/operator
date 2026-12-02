package com.platform.githubsync.app;

import com.platform.githubsync.GitHubSyncException;
import org.kohsuke.github.GitHub;
import org.kohsuke.github.GitHubBuilder;
import org.kohsuke.github.extras.authorization.JWTTokenProvider;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.UUID;

/**
 * Mints an App-level (JWT-authenticated) {@link GitHub} client for a given organization.
 *
 * <p>Rather than hand-rolling RS256 JWT signing, this delegates to {@code github-api}'s own
 * {@link JWTTokenProvider}, which signs a short-lived (GitHub's max, ~10 minutes) {@code iss=appId}
 * JWT from the App's PEM private key and transparently mints a fresh one as the previous one
 * approaches expiry — so a returned client stays valid indefinitely across calls without any extra
 * bookkeeping here.
 *
 * <p>An App-level client can only do App-level things (read the App's own metadata, list/inspect
 * installations); it cannot read or write repository content — for that, exchange an installation
 * id for an installation token via {@link InstallationTokenProvider}.
 *
 * <p><b>Deliberately not cached.</b> Before per-org GitHub Apps existed, this class cached a
 * single {@code GitHub} client for the process lifetime because credentials were static env vars
 * that could only change via a restart. Now {@link GitHubAppCredentialsProvider#load} can return
 * different credentials on every call (an org's App config can be updated at runtime via {@code
 * PUT /api/v1/orgs/{orgId}/github-app-config}), so caching per-org clients indefinitely would mean
 * a self-hoster's credential update silently never takes effect until a restart — exactly the
 * friction this feature exists to remove. Building a {@link JWTTokenProvider} from a PEM string is
 * a cheap, in-memory, no-I/O operation (unlike minting an installation token, which is a real
 * network call — see {@link InstallationTokenProvider}'s own cache), so always building fresh here
 * is the correct tradeoff, not a missed optimization.
 */
public class GitHubAppAuthenticator {

    private final GitHubAppCredentialsProvider credentialsProvider;

    public GitHubAppAuthenticator(GitHubAppCredentialsProvider credentialsProvider) {
        this.credentialsProvider = credentialsProvider;
    }

    /**
     * Builds a fresh App-JWT-authenticated {@link GitHub} client for the given organization
     * (nullable — see {@link GitHubAppCredentialsProvider#load}'s javadoc for what a {@code null}
     * organizationId means).
     */
    public GitHub appClient(UUID organizationId) throws IOException {
        GitHubAppCredentials credentials = credentialsProvider.load(organizationId);
        try {
            JWTTokenProvider jwtTokenProvider = new JWTTokenProvider(credentials.appId(), credentials.privateKeyPem());
            return new GitHubBuilder().withAuthorizationProvider(jwtTokenProvider).build();
        } catch (GeneralSecurityException e) {
            throw new GitHubSyncException("Failed to initialize GitHub App JWT authenticator from configured private key", e);
        }
    }
}
