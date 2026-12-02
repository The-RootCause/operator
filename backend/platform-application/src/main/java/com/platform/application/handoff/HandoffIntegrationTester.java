package com.platform.application.handoff;

import com.platform.application.handoff.CustomHandoffClient.CallResult;
import com.platform.application.handoff.CustomHandoffClient.HandoffCallException;
import com.platform.persistence.jpa.entity.HandoffIntegrationEntity;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * "Test" button for a saved integration: a real round trip against the service —
 * {@code POST /conversations} with a clearly marked test body ({@code metadata.test = true},
 * {@code endUser.externalId = "platform-handoff-test"}, empty transcript), then
 * {@code POST /conversations/{id}/end} so nothing stays open. Always returns a result object (the
 * HTTP status of the test endpoint itself is 200); success/failure is in {@code ok}.
 */
@Service
public class HandoffIntegrationTester {

    public record TestResult(boolean ok, String step, Integer status, long latencyMs, int attempts,
                             String conversationId, String message, String error) {
    }

    private final HandoffIntegrationService integrations;
    private final CustomHandoffClient client;

    public HandoffIntegrationTester(HandoffIntegrationService integrations, CustomHandoffClient client) {
        this.integrations = integrations;
        this.client = client;
    }

    public TestResult test(UUID projectId, UUID integrationId) {
        HandoffIntegrationEntity integration = integrations.require(projectId, integrationId);
        String testId = UUID.randomUUID().toString();
        Map<String, Object> endUser = new LinkedHashMap<>();
        endUser.put("externalId", "platform-handoff-test");
        endUser.put("name", "Handoff test");
        endUser.put("email", null);
        endUser.put("phone", null);
        endUser.put("locale", "en");
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("type", "custom");
        context.put("summary", "Connection test from the platform. You can close this conversation.");
        context.put("transcript", List.of());
        Map<String, Object> voiceflow = new LinkedHashMap<>();
        voiceflow.put("projectId", projectId.toString());
        voiceflow.put("environmentId", null);
        voiceflow.put("sessionId", "test-" + testId);
        voiceflow.put("transcriptId", null);
        voiceflow.put("channel", "test");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("endUser", endUser);
        body.put("queueId", integration.getDefaultQueueId());
        body.put("context", context);
        body.put("metadata", Map.of("test", true));
        body.put("voiceflow", voiceflow);

        long started = System.nanoTime();
        String token = integrations.bearerToken(integration);
        String conversationId;
        String message;
        int attempts;
        try {
            CallResult created = client.post(integration.getBaseUrl(), "/conversations", token,
                    HandoffOutboundDispatcher.idempotencyKey(new UUID(0, 0), "test-create", testId, ""), body);
            attempts = created.attempts();
            conversationId = created.body() == null ? null : HandoffSupport.textOrNull(created.body().get("conversationId"));
            message = created.body() == null ? null : HandoffSupport.textOrNull(created.body().get("message"));
            if (conversationId == null) {
                return new TestResult(false, "create", created.status(), elapsed(started), attempts, null, message,
                        "The response had no conversationId.");
            }
        } catch (HandoffCallException e) {
            return new TestResult(false, "create", e.status(), elapsed(started), e.attempts(), null, null, e.getMessage());
        }
        try {
            CallResult ended = client.post(integration.getBaseUrl(),
                    "/conversations/" + URLEncoder.encode(conversationId, StandardCharsets.UTF_8) + "/end",
                    token, HandoffOutboundDispatcher.idempotencyKey(new UUID(0, 0), "test-end", testId, ""),
                    Map.of("timestamp", Instant.now().toString()));
            return new TestResult(true, "end", ended.status(), elapsed(started), attempts + ended.attempts(),
                    conversationId, message, null);
        } catch (HandoffCallException e) {
            return new TestResult(false, "end", e.status(), elapsed(started), attempts + e.attempts(), conversationId,
                    message, e.getMessage());
        }
    }

    private static long elapsed(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }
}
