package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.KbDocumentEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface KbDocumentRepository extends JpaRepository<KbDocumentEntity, UUID> {

    List<KbDocumentEntity> findByKbSourceId(UUID kbSourceId);
}
