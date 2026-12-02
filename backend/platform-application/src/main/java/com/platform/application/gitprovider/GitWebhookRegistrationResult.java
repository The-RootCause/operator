package com.platform.application.gitprovider;

/**
 * Result of re-registering a project's push webhook ({@code POST /api/v1/projects/{projectId}/git-webhook}).
 *
 * @param registered true when the git host now has the hook (created, or updated in place)
 * @param url        the callback URL the hook points at; null when registration is disabled
 * @param message    human-readable outcome (including the provider's error on failure)
 */
public record GitWebhookRegistrationResult(boolean registered, String url, String message) {
}
