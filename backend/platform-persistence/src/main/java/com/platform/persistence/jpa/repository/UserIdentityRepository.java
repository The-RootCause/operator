package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.UserIdentityEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface UserIdentityRepository extends JpaRepository<UserIdentityEntity, UUID> {

    Optional<UserIdentityEntity> findByProviderRegistrationIdAndSubject(String providerRegistrationId, String subject);

    boolean existsByUserId(UUID userId);
}
