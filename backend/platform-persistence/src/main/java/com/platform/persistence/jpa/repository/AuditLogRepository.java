package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.AuditLogEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.UUID;

public interface AuditLogRepository extends JpaRepository<AuditLogEntity, Long>, JpaSpecificationExecutor<AuditLogEntity> {

    List<AuditLogEntity> findByCorrelationId(UUID correlationId);

    List<AuditLogEntity> findByOrganizationId(UUID organizationId);

    List<AuditLogEntity> findByEnvironmentId(UUID environmentId);

    List<AuditLogEntity> findByOrganizationIdOrderByOccurredAtDesc(UUID organizationId);

    List<AuditLogEntity> findByEnvironmentIdOrderByOccurredAtDesc(UUID environmentId);
}
