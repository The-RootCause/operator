package com.platform.githubsync.app;

import com.platform.githubsync.GitHubSyncException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Reads {@link GitHubAppCredentials} from environment variables:
 * <ul>
 *   <li>{@code GITHUB_APP_ID} — the App's numeric id</li>
 *   <li>{@code GITHUB_APP_PRIVATE_KEY_PATH} — filesystem path to the App's PEM private key</li>
 *   <li>{@code GITHUB_WEBHOOK_SECRET} — the webhook shared secret</li>
 * </ul>
 * The private key file's contents and the webhook secret are never logged; only the (non-secret)
 * configured file path may appear in error messages.
 *
 * <p>This is the platform-wide, org-agnostic default — the single shared App every self-hosted
 * instance used before per-org GitHub Apps existed. It deliberately ignores the {@code
 * organizationId} argument entirely (there is exactly one env-var-configured App, not one per
 * org); {@code OrgAwareGitHubAppCredentialsProvider} (platform-application) wraps this as the
 * fallback for an org that hasn't configured its own App.
 *
 * <p>The App is optional. Nothing here runs at startup; when the env vars are missing, still hold
 * the {@code .env.example} placeholders, or the key file doesn't exist, {@link #load} throws a
 * {@link GitHubSyncException} saying the App isn't configured, and only the GitHub-backed call
 * that needed it fails.
 */
public class EnvGitHubAppCredentialsProvider implements GitHubAppCredentialsProvider {

    private static final String APP_ID_VAR = "GITHUB_APP_ID";
    private static final String PRIVATE_KEY_PATH_VAR = "GITHUB_APP_PRIVATE_KEY_PATH";
    private static final String WEBHOOK_SECRET_VAR = "GITHUB_WEBHOOK_SECRET";
    private static final String NOT_CONFIGURED = "No platform-wide GitHub App is configured";

    @Override
    public GitHubAppCredentials load(UUID organizationId) {
        String appId = requireEnv(APP_ID_VAR);
        String privateKeyPath = requireEnv(PRIVATE_KEY_PATH_VAR);
        String webhookSecret = requireEnv(WEBHOOK_SECRET_VAR);

        Path keyFile = Path.of(privateKeyPath);
        if (!Files.isRegularFile(keyFile)) {
            // The GitHub App is optional: a self-hosted instance without one runs gitless projects
            // (and Gitea-backed ones) just fine. Fail only the GitHub call that needed it, clearly.
            throw new GitHubSyncException(NOT_CONFIGURED + " (no private key file at the path configured by "
                    + PRIVATE_KEY_PATH_VAR + ")");
        }

        String privateKeyPem;
        try {
            privateKeyPem = Files.readString(keyFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            // safe to include the configured path; the file's contents are never included
            throw new GitHubSyncException(
                    "Failed to read GitHub App private key file at path configured by " + PRIVATE_KEY_PATH_VAR, e);
        }

        return new GitHubAppCredentials(appId, privateKeyPem, webhookSecret);
    }

    /**
     * Whether a platform-wide App is configured at all: real (non-placeholder) env values and an
     * existing private key file. Never throws; used to report "not configured" in the settings UI.
     */
    public static boolean isConfigured() {
        if (isPlaceholder(System.getenv(APP_ID_VAR)) || isPlaceholder(System.getenv(WEBHOOK_SECRET_VAR))) {
            return false;
        }
        String keyPath = System.getenv(PRIVATE_KEY_PATH_VAR);
        if (isPlaceholder(keyPath)) {
            return false;
        }
        try {
            return Files.isRegularFile(Path.of(keyPath));
        } catch (RuntimeException invalidPath) {
            return false;
        }
    }

    private static boolean isPlaceholder(String value) {
        return value == null || value.isBlank() || value.chars().allMatch(c -> c == '0')
                || value.toUpperCase().startsWith("CHANGE");
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (isPlaceholder(value)) {
            throw new GitHubSyncException(NOT_CONFIGURED + " (" + name + " is not set)");
        }
        return value;
    }
}
