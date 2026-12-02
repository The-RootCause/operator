package com.platform.githubsync.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.githubsync.GitHubSyncException;

import java.util.function.Consumer;

/**
 * Parses a raw {@code pull_request_review} webhook JSON payload into a
 * {@link PullRequestReviewEvent} and hands it to an injected sink (e.g. to drive the
 * {@code environment_approver} role's PR-review gate — left to the caller to wire up).
 */
public class PullRequestReviewEventHandler {

    private final ObjectMapper objectMapper;
    private final Consumer<PullRequestReviewEvent> sink;

    public PullRequestReviewEventHandler(ObjectMapper objectMapper, Consumer<PullRequestReviewEvent> sink) {
        this.objectMapper = objectMapper;
        this.sink = sink;
    }

    public void handle(String rawPayload) {
        JsonNode root = readTree(rawPayload);
        JsonNode repository = root.path("repository");
        JsonNode pr = root.path("pull_request");
        JsonNode review = root.path("review");

        PullRequestReviewEvent event = new PullRequestReviewEvent(
                text(repository.path("owner"), "login"),
                text(repository, "name"),
                pr.path("number").asInt(),
                text(root, "action"),
                text(review, "state")
        );

        sink.accept(event);
    }

    private JsonNode readTree(String rawPayload) {
        try {
            return objectMapper.readTree(rawPayload);
        } catch (Exception e) {
            throw new GitHubSyncException("Failed to parse pull_request_review webhook payload", e);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
