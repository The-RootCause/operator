package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.WebhookSubscriptionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface WebhookSubscriptionRepository extends JpaRepository<WebhookSubscriptionEntity, UUID> {

    List<WebhookSubscriptionEntity> findByEnvironmentId(UUID environmentId);

    List<WebhookSubscriptionEntity> findByEnvironmentIdAndEnabledTrue(UUID environmentId);
}
