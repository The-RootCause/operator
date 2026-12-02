package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.SkillEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SkillRepository extends JpaRepository<SkillEntity, UUID> {

    List<SkillEntity> findByEnvironmentIdOrderBySlugAsc(UUID environmentId);

    Optional<SkillEntity> findByEnvironmentIdAndSlug(UUID environmentId, String slug);

    Optional<SkillEntity> findByEnvironmentIdAndFilePath(UUID environmentId, String filePath);
}
