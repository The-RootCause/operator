package com.platform.sync.webhook;

/**
 * Dedupes webhook deliveries by {@code X-GitHub-Delivery} id. Implemented later by
 * {@code platform-application}, backed by the
 * {@code webhook_deliveries} table — this module has no persistence dependency of its own.
 */
public interface DeliveryDeduplicationPort {

    /**
     * Returns {@code true} if this delivery id has already been processed (and should be
     * skipped), recording it as seen as a side effect if it hasn't.
     */
    boolean isDuplicateDelivery(String deliveryId);
}
