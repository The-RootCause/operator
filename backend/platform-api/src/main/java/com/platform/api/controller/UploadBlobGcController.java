package com.platform.api.controller;

import com.platform.application.knowledge.UploadBlobGarbageCollector;
import com.platform.application.knowledge.UploadBlobGarbageCollector.ProjectBlobReport;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Dry run of the knowledge base upload blob garbage collector for one project (ADMIN). Nothing is
 * deleted here; the scheduled collector ({@code kb.uploads.blob-gc.*}) does the deleting.
 */
@RestController
public class UploadBlobGcController {

    private final UploadBlobGarbageCollector collector;

    public UploadBlobGcController(UploadBlobGarbageCollector collector) {
        this.collector = collector;
    }

    @Operation(summary = "Upload blob GC dry run",
            description = "Which content-addressed upload blobs of the project the garbage collector would delete: "
                    + "unreferenced by every environment's knowledge base sources, fork snapshots and (repo-backed) "
                    + "kb.yaml files, and older than the grace period. `skippedReason` is set when references can't "
                    + "be determined (the collector then deletes nothing in the project).")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @GetMapping("/api/v1/projects/{projectId}/upload-blobs/gc-report")
    public ProjectBlobReport report(@PathVariable UUID projectId) {
        return collector.collect(projectId, true);
    }
}
