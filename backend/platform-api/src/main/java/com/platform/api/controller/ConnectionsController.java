package com.platform.api.controller;

import com.platform.application.connections.ConnectionSummary;
import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.ConnectionsService;
import com.platform.application.connections.ConnectionsService.CatalogEntryView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * The "Models & data" page (contract v2 §0): the merged list of connected language
 * models / rerankers / vector databases, and the provider catalog. MEMBER can read (membership via
 * the {@code projectId} path variable). Optional {@code ?type=} filter for the page's tabs.
 */
@RestController
public class ConnectionsController {

    private final ConnectionsService connectionsService;

    public ConnectionsController(ConnectionsService connectionsService) {
        this.connectionsService = connectionsService;
    }

    @GetMapping("/api/v1/projects/{projectId}/connections")
    public List<ConnectionSummary> list(@PathVariable UUID projectId, @RequestParam(required = false) ConnectionType type) {
        return connectionsService.list(projectId, type);
    }

    @GetMapping("/api/v1/projects/{projectId}/connections/catalog")
    public List<CatalogEntryView> catalog(@PathVariable UUID projectId, @RequestParam(required = false) ConnectionType type) {
        return connectionsService.catalog(projectId, type);
    }
}
