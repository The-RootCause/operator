package com.platform.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** Cached translation of one conversation message into one target language ({@code V11_4}). */
@Entity
@Table(name = "message_translations")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MessageTranslationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "message_id", nullable = false)
    private UUID messageId;

    @Column(name = "target_language", nullable = false, length = 16)
    private String targetLanguage;

    @Column(name = "content_sha256", nullable = false, length = 64)
    private String contentSha256;

    @Column(name = "translated_text", nullable = false)
    private String translatedText;

    @Column(name = "source_language", length = 16)
    private String sourceLanguage;

    @Column(nullable = false)
    private boolean unchanged;

    @Column(name = "model_config_id")
    private UUID modelConfigId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
