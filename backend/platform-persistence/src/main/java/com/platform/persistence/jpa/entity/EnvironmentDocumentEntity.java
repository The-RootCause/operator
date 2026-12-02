package com.platform.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/**
 * One file of a gitless environment's virtual repository ({@code environment_documents}, V13_2):
 * exactly what the same path would hold on a git branch. {@code blobSha} is the git blob sha-1 of
 * {@code content}, the compare-and-swap token of every write.
 */
@Entity
@Table(name = "environment_documents")
@IdClass(EnvironmentDocumentEntity.Key.class)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EnvironmentDocumentEntity {

    @Id
    @Column(name = "environment_id", nullable = false)
    private UUID environmentId;

    @Id
    @Column(nullable = false)
    private String path;

    @Column(nullable = false)
    private String content;

    @Column(name = "blob_sha", nullable = false)
    private String blobSha;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private UUID environmentId;
        private String path;
    }
}
