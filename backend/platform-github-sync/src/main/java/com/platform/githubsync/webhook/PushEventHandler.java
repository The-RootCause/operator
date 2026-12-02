package com.platform.githubsync.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.GitProvider;
import com.platform.githubsync.GitHubSyncException;
import com.platform.sync.webhook.BranchSyncCoordinator;
import com.platform.sync.webhook.PushEvent;

/**
 * Parses a raw GitHub {@code push} webhook JSON payload and routes it to {@link BranchSyncCoordinator}.
 * The changed-file set is left to the coordinator's compare call (GitHub payloads cap their commit
 * list), but the head commit's message is taken from {@code head_commit.message}.
 */
public class PushEventHandler {

    private final ObjectMapper objectMapper;
    private final BranchSyncCoordinator branchSyncCoordinator;

    public PushEventHandler(ObjectMapper objectMapper, BranchSyncCoordinator branchSyncCoordinator) {
        this.objectMapper = objectMapper;
        this.branchSyncCoordinator = branchSyncCoordinator;
    }

    public void handle(String rawPayload) {
        JsonNode root = readTree(rawPayload);
        String ref = text(root, "ref");
        if (ref == null || !ref.startsWith(PushEvent.REF_PREFIX)) {
            return; // a tag push or other non-branch ref; not an environment update
        }

        JsonNode repository = root.path("repository");
        PushEvent event = new PushEvent(
                GitProvider.GITHUB,
                text(repository.path("owner"), "login"),
                text(repository, "name"),
                ref,
                ref.substring(PushEvent.REF_PREFIX.length()),
                text(root, "before"),
                text(root, "after"),
                root.path("deleted").asBoolean(false),
                root.path("created").asBoolean(false),
                text(root.path("head_commit"), "message"),
                null
        );

        branchSyncCoordinator.handlePush(event);
    }

    private JsonNode readTree(String rawPayload) {
        try {
            return objectMapper.readTree(rawPayload);
        } catch (Exception e) {
            throw new GitHubSyncException("Failed to parse push webhook payload", e);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
