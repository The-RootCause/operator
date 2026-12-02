package com.platform.application.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.webhook.WebhookSubscriptionQueryService.WebhookSubscriberForDelivery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Fire-and-forget outbound webhook delivery, called directly from
 * the chat runtime ({@code com.platform.application.chat.ConversationStarter}, {@code TurnPersistence},
 * {@code TurnStreamObserver}) at each conversation-lifecycle event.
 * Looks up enabled subscriptions for the given environment+event type, builds the payload
 * envelope, and dispatches one async HTTP POST per subscription via {@link WebhookAsyncDispatcher}
 * - the actual delivery is {@code @Async}, so this method itself never blocks or adds meaningful
 * latency to a chat turn, and a lookup that finds no subscriptions (the common case) is a fast
 * no-op.
 */
@Service
public class WebhookDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(WebhookDeliveryService.class);

    private final WebhookSubscriptionQueryService webhookSubscriptionQueryService;
    private final WebhookAsyncDispatcher webhookAsyncDispatcher;
    private final ObjectMapper objectMapper;

    public WebhookDeliveryService(
            WebhookSubscriptionQueryService webhookSubscriptionQueryService,
            WebhookAsyncDispatcher webhookAsyncDispatcher,
            ObjectMapper objectMapper) {
        this.webhookSubscriptionQueryService = webhookSubscriptionQueryService;
        this.webhookAsyncDispatcher = webhookAsyncDispatcher;
        this.objectMapper = objectMapper;
    }

    /**
     * Notifies every enabled {@code environmentId} subscription subscribed to {@code eventType}.
     * {@code environmentAlias} is the environment's {@code branch_name}, resolved by the caller
     * (which already has the {@code EnvironmentEntity} in scope) rather than re-fetched here.
     * {@code conversationId}/{@code agentId} may be null-safe callers pass whatever is available;
     * {@code data} is the event-specific payload nested under the envelope's {@code data} key.
     *
     * <p>Never throws - a serialization failure or lookup error is logged and swallowed, since
     * this must never block or fail a chat turn.
     */
    public void deliver(
            UUID environmentId, String environmentAlias, WebhookEventType eventType,
            Map<String, Object> data, UUID conversationId, UUID agentId) {
        if (environmentId == null || eventType == null) {
            return;
        }
        try {
            List<WebhookSubscriberForDelivery> subscribers =
                    webhookSubscriptionQueryService.findEnabledSubscribers(environmentId, eventType);
            if (subscribers.isEmpty()) {
                return;
            }

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("event", eventType.wireValue());
            payload.put("timestamp", Instant.now().toString());
            payload.put("environmentId", environmentId.toString());
            payload.put("environmentAlias", environmentAlias);
            payload.put("conversationId", conversationId != null ? conversationId.toString() : null);
            payload.put("agentId", agentId != null ? agentId.toString() : null);
            payload.put("data", data != null ? data : Map.of());

            String body = objectMapper.writeValueAsString(payload);

            for (WebhookSubscriberForDelivery subscriber : subscribers) {
                webhookAsyncDispatcher.dispatch(
                        subscriber.id(), subscriber.url(), subscriber.decryptedSecret(), eventType, body);
            }
        } catch (Exception e) {
            log.error("Failed to prepare webhook delivery for event {} in environment {}",
                    eventType.wireValue(), environmentId, e);
        }
    }

    /**
     * Voiceflow V4 lifecycle events ({@code runtime.session.start}/{@code .end}): same subscription
     * lookup and signed async dispatch as {@link #deliver}, but the body is Voiceflow's own shape
     * {@code {"type": "<event>", "data": {...}}} (no platform envelope), so a receiver written for
     * Voiceflow parses it unchanged. Never throws.
     */
    public void deliverRuntimeEvent(UUID environmentId, WebhookEventType eventType, Map<String, Object> data) {
        if (environmentId == null || eventType == null) {
            return;
        }
        try {
            List<WebhookSubscriberForDelivery> subscribers =
                    webhookSubscriptionQueryService.findEnabledSubscribers(environmentId, eventType);
            if (subscribers.isEmpty()) {
                return;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", eventType.wireValue());
            payload.put("data", data != null ? data : Map.of());
            String body = objectMapper.writeValueAsString(payload);
            for (WebhookSubscriberForDelivery subscriber : subscribers) {
                webhookAsyncDispatcher.dispatch(
                        subscriber.id(), subscriber.url(), subscriber.decryptedSecret(), eventType, body);
            }
        } catch (Exception e) {
            log.error("Failed to prepare webhook delivery for event {} in environment {}",
                    eventType.wireValue(), environmentId, e);
        }
    }
}
