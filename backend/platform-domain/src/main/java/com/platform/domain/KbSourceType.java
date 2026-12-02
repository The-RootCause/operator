package com.platform.domain;

/**
 * How a {@link KnowledgeBase}'s source content is actually located, per the original architecture
 * plan's "a git file ref, a URL, or an uploaded-object pointer" source-ref shape (see
 * {@code backend/CLAUDE.md}'s domain-model section). Stored as plain text in the Postgres-only
 * {@code kb_sources.source_type} column (not git-tracked — see {@code KnowledgeBaseQueryService}'s
 * javadoc for why {@code kb_sources}/{@code kb_documents} are deliberately Postgres-only).
 */
public enum KbSourceType {
    /** {@code uri} is a file path inside the same environment's git repo/branch, e.g. {@code "docs/handbook.md"}. */
    GIT_FILE,
    /** {@code uri} is a fully-qualified {@code http(s)://} URL fetched directly at reindex time. */
    URL,
    /**
     * {@code uri} is an absolute local-disk path to the uploaded file (see
     * {@code KbUploadStorageService}'s javadoc for the storage convention — this self-hosted stack
     * has no S3/object-store service, so uploads live on local disk under a dedicated data
     * directory rather than a real object store; a deliberate, documented scope choice). Populated
     * via {@code POST /api/v1/knowledge-bases/{kbId}/sources/upload} (multipart file upload,
     * {@code .pdf}/{@code .txt}/{@code .md} only); {@code KnowledgeIngestionService.fetchContent}
     * reads the file back off disk and runs it through the extractor matching its extension
     * (Apache PDFBox's {@code PDFTextStripper} for PDF, a plain UTF-8 read for txt/md).
     */
    UPLOADED_OBJECT
}
