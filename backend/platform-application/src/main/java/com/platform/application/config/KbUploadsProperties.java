package com.platform.application.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * {@code kb.uploads.*}: local-disk store of uploaded knowledge base files ({@code KbUploadStorageService})
 * and its blob garbage collector ({@code UploadBlobGarbageCollector}). The collector's schedule,
 * {@code kb.uploads.blob-gc.cron} / {@code KB_UPLOAD_BLOB_GC_CRON} (default {@code 0 30 3 * * *}),
 * stays a {@code @Scheduled} placeholder on the collector.
 *
 * @param dir    {@code dir} / {@code KB_UPLOADS_DIR}: storage root (relative = against the working directory)
 * @param blobGc {@code blob-gc.*}
 */
@Validated
@ConfigurationProperties(prefix = "kb.uploads")
public record KbUploadsProperties(
        @NotNull @DefaultValue("./data/kb-uploads") String dir,
        @Valid @DefaultValue BlobGc blobGc) {

    /**
     * @param enabled     {@code enabled} / {@code KB_UPLOAD_BLOB_GC_ENABLED}: run the scheduled sweep
     * @param gracePeriod {@code grace-period} / {@code KB_UPLOAD_BLOB_GC_GRACE_PERIOD}: minimum age of
     *                    an unreferenced blob before it is deleted (must not be negative; the collector
     *                    rejects a negative value at startup)
     */
    public record BlobGc(@DefaultValue("true") boolean enabled, @NotNull @DefaultValue("P7D") Duration gracePeriod) {
    }
}
