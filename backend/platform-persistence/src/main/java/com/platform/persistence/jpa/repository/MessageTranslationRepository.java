package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.MessageTranslationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface MessageTranslationRepository extends JpaRepository<MessageTranslationEntity, UUID> {

    List<MessageTranslationEntity> findByMessageIdInAndTargetLanguage(Collection<UUID> messageIds, String targetLanguage);
}
