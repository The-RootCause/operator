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

import java.util.UUID;

@Entity
@Table(name = "kb_sources")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KbSourceEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "knowledge_base_id", nullable = false)
    private UUID knowledgeBaseId;

    @Column(name = "source_type", nullable = false, length = 30)
    private String sourceType;

    private String uri;

    private String checksum;

    @Column(name = "last_ingested_commit_sha")
    private String lastIngestedCommitSha;
}
