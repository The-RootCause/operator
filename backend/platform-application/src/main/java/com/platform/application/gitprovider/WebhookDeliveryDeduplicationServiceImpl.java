package com.platform.application.gitprovider;

import com.platform.persistence.jpa.entity.WebhookDeliveryEntity;
import com.platform.persistence.jpa.repository.WebhookDeliveryRepository;
import com.platform.sync.webhook.DeliveryDeduplicationPort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Implements {@code platform-syncintegration}'s {@link DeliveryDeduplicationPort} against the
 * {@code webhook_deliveries} table (keyed by GitHub's {@code X-GitHub-Delivery} id).
 *
 * <p><b>Adaptation</b>: the port's method only receives {@code deliveryId} — no event type or
 * project id — so the recorded row's {@code event_type} is a placeholder ({@code "unknown"}) and
 * {@code project_id} is left null. {@code GitHubWebhookController} calls this before it has
 * resolved a project, so there's nothing more to record at this call site; a future pass could
 * widen the port to carry the event type through.
 */
@Service
public class WebhookDeliveryDeduplicationServiceImpl implements DeliveryDeduplicationPort {

    private static final String UNKNOWN_EVENT_TYPE = "unknown";
    private static final String STATUS_RECEIVED = "RECEIVED";

    private final WebhookDeliveryRepository webhookDeliveryRepository;

    public WebhookDeliveryDeduplicationServiceImpl(WebhookDeliveryRepository webhookDeliveryRepository) {
        this.webhookDeliveryRepository = webhookDeliveryRepository;
    }

    @Override
    @Transactional
    public synchronized boolean isDuplicateDelivery(String deliveryId) {
        if (webhookDeliveryRepository.existsById(deliveryId)) {
            return true;
        }
        WebhookDeliveryEntity entity = WebhookDeliveryEntity.builder()
                .deliveryId(deliveryId)
                .eventType(UNKNOWN_EVENT_TYPE)
                .receivedAt(Instant.now())
                .status(STATUS_RECEIVED)
                .build();
        webhookDeliveryRepository.save(entity);
        return false;
    }
}
