package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.WebhookSubscriptionDeliveryEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface WebhookSubscriptionDeliveryRepository extends JpaRepository<WebhookSubscriptionDeliveryEntity, UUID> {

    List<WebhookSubscriptionDeliveryEntity> findByWebhookSubscriptionId(UUID webhookSubscriptionId);
}
