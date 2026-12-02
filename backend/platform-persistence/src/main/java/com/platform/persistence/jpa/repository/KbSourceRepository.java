package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.KbSourceEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface KbSourceRepository extends JpaRepository<KbSourceEntity, UUID> {

    List<KbSourceEntity> findByKnowledgeBaseId(UUID knowledgeBaseId);
}
