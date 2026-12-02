package com.platform.githubsync.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.githubsync.GitHubSyncException;

import java.util.function.Consumer;

/**
 * Parses a raw {@code pull_request} webhook JSON payload into a {@link PullRequestEvent} and
 * hands it to an injected sink. Phase 1 does not automatically drive the merge/semantic-diff
 * engine off this event (that wiring — e.g. re-running {@code SemanticDiffService} on
 * {@code synchronize}, updating a Check Run — is a documented follow-up); the default sink simply
 * makes the parsed event available to whatever the caller wants to do with it.
 */
public class PullRequestEventHandler {

    private final ObjectMapper objectMapper;
    private final Consumer<PullRequestEvent> sink;

    public PullRequestEventHandler(ObjectMapper objectMapper, Consumer<PullRequestEvent> sink) {
        this.objectMapper = objectMapper;
        this.sink = sink;
    }

    public void handle(String rawPayload) {
        JsonNode root = readTree(rawPayload);
        JsonNode repository = root.path("repository");
        JsonNode pr = root.path("pull_request");

        PullRequestEvent event = new PullRequestEvent(
                text(repository.path("owner"), "login"),
                text(repository, "name"),
                root.path("number").asInt(pr.path("number").asInt()),
                text(root, "action"),
                pr.path("merged").asBoolean(false),
                pr.hasNonNull("mergeable") ? pr.path("mergeable").asBoolean() : null,
                text(pr.path("base"), "ref"),
                text(pr.path("head"), "ref"),
                text(pr.path("head"), "sha")
        );

        sink.accept(event);
    }

    private JsonNode readTree(String rawPayload) {
        try {
            return objectMapper.readTree(rawPayload);
        } catch (Exception e) {
            throw new GitHubSyncException("Failed to parse pull_request webhook payload", e);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
