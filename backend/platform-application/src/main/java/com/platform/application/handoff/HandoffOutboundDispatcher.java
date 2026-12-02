package com.platform.application.handoff;

import com.platform.application.handoff.CustomHandoffClient.CallResult;
import com.platform.application.runtime.RuntimeFileRef;
import com.platform.persistence.jpa.entity.HandoffIntegrationEntity;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Outbound calls to a project's custom handoff service ({@link CustomHandoffClient}): create a
 * conversation, send the user's messages/files, end it. Failures surface as
 * {@link CustomHandoffClient.HandoffCallException} (after the client's retries).
 *
 * <p><b>Idempotency</b>: every call carries {@code X-Voiceflow-Idempotency-Key =
 * sha256(conversationId | operation | turnId | part)} (hex, {@link #idempotencyKey}), so our own
 * retries and a client's retried turn with the same turn id are deduplicated by the service. A
 * message body's {@code id} is {@code vf_} + that key (Voiceflow reserves the {@code vf_} prefix
 * for outbound messages).
 *
 * <p><b>Never call this inside a DB transaction</b>: the client retries with backoff and would hold
 * a connection for the whole time. Nothing here is {@code @Transactional}, and neither are its
 * callers ({@link HumanHandoffService}).
 */
@Component
public class HandoffOutboundDispatcher {

    private final CustomHandoffClient client;
    private final HandoffIntegrationService integrations;

    public HandoffOutboundDispatcher(CustomHandoffClient client, HandoffIntegrationService integrations) {
        this.client = client;
        this.integrations = integrations;
    }

    /** {@code POST /conversations}, keyed on the local handoff id. */
    CallResult createConversation(HandoffIntegrationEntity integration, UUID conversationId, UUID handoffId,
                                  Map<String, Object> body) {
        String key = idempotencyKey(conversationId, "create", handoffId.toString(), "");
        return client.post(integration.getBaseUrl(), "/conversations", integrations.bearerToken(integration), key, body);
    }

    /** One user text message of turn {@code turnId}. */
    void sendText(HandoffIntegrationEntity integration, String externalConversationId, UUID conversationId, String turnId,
                  String text) {
        String key = idempotencyKey(conversationId, "message", turnId, "text");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "text");
        body.put("id", "vf_" + key);
        body.put("timestamp", Instant.now().toString());
        body.put("text", text);
        client.post(integration.getBaseUrl(), messagesPath(externalConversationId), integrations.bearerToken(integration),
                key, body);
    }

    /** The {@code index}-th file of turn {@code turnId}, passed through by URL. */
    void sendFile(HandoffIntegrationEntity integration, String externalConversationId, UUID conversationId, String turnId,
                  int index, RuntimeFileRef file) {
        String key = idempotencyKey(conversationId, "message", turnId, "file-" + index);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "file");
        body.put("id", "vf_" + key);
        body.put("timestamp", Instant.now().toString());
        body.put("text", null);
        body.put("file", fileBody(file));
        client.post(integration.getBaseUrl(), messagesPath(externalConversationId), integrations.bearerToken(integration),
                key, body);
    }

    /** {@code POST /conversations/{id}/end}, keyed on the local handoff id. */
    void endConversation(HandoffIntegrationEntity integration, String externalConversationId, UUID conversationId,
                         UUID handoffId) {
        String key = idempotencyKey(conversationId, "end", handoffId.toString(), "");
        client.post(integration.getBaseUrl(), "/conversations/" + urlSegment(externalConversationId) + "/end",
                integrations.bearerToken(integration), key, Map.of("timestamp", Instant.now().toString()));
    }

    private static String messagesPath(String externalConversationId) {
        return "/conversations/" + urlSegment(externalConversationId) + "/messages";
    }

    /**
     * One file in Voiceflow's message shape ({@code url, name, contentType, size, expiresAt,
     * checksumSha256}), plus the {@code filename}/{@code mimeType} aliases of {@link RuntimeFileRef}.
     * URLs are passed through as given (never downloaded or re-hosted).
     */
    static Map<String, Object> fileBody(RuntimeFileRef file) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("url", file.url());
        map.put("name", file.filename());
        map.put("contentType", file.mimeType());
        map.put("size", file.size());
        map.put("expiresAt", null);
        map.put("checksumSha256", null);
        map.put("filename", file.filename());
        map.put("mimeType", file.mimeType());
        return map;
    }

    /** {@code sha256(conversationId | operation | turnId | part)} as hex — stable across retries. */
    public static String idempotencyKey(UUID conversationId, String operation, String turnId, String part) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((conversationId + "|" + operation + "|" + turnId + "|" + part)
                    .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String urlSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
