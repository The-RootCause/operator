package com.platform.application.connections;

import com.platform.persistence.jpa.repository.ProjectRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Aggregation behind {@code GET /projects/{projectId}/connections} (every
 * {@link ConnectionSummaryProvider}'s rows merged: language models, rerankers, vector databases) and
 * {@code GET /projects/{projectId}/connections/catalog} (the static {@link ConnectionsCatalog} plus
 * {@code connectedConnectionId} = the first saved connection of the same type + provider).
 */
@Service
public class ConnectionsService {

    public record CatalogEntryView(ConnectionType type, String provider, String name, String tagline,
                                   ConnectionsCatalog.Status status, UUID connectedConnectionId, String docsUrl) {
    }

    private static final List<ConnectionType> ORDER =
            List.of(ConnectionType.LANGUAGE_MODEL, ConnectionType.VECTOR_DATABASE, ConnectionType.RERANKER);

    private final List<ConnectionSummaryProvider> providers;
    private final ConnectionsCatalog catalog;
    private final ProjectRepository projectRepository;

    public ConnectionsService(List<ConnectionSummaryProvider> providers, ConnectionsCatalog catalog, ProjectRepository projectRepository) {
        this.providers = providers;
        this.catalog = catalog;
        this.projectRepository = projectRepository;
    }

    public List<ConnectionSummary> list(UUID projectId, ConnectionType typeFilter) {
        requireProject(projectId);
        List<ConnectionSummary> out = new ArrayList<>();
        for (ConnectionType type : ORDER) {
            if (typeFilter != null && typeFilter != type) {
                continue;
            }
            providers.stream().filter(p -> p.type() == type).forEach(p -> out.addAll(p.summaries(projectId)));
        }
        return out;
    }

    public List<CatalogEntryView> catalog(UUID projectId, ConnectionType typeFilter) {
        List<ConnectionSummary> connected = list(projectId, typeFilter);
        return catalog.entries().stream()
                .filter(e -> typeFilter == null || e.type() == typeFilter)
                .map(e -> new CatalogEntryView(e.type(), e.provider(), e.name(), e.tagline(), e.status(),
                        connected.stream()
                                .filter(c -> c.type() == e.type() && e.provider().equals(c.provider()) && c.id() != null)
                                .map(ConnectionSummary::id).findFirst().orElse(null),
                        e.docsUrl()))
                .toList();
    }

    private void requireProject(UUID projectId) {
        if (!projectRepository.existsById(projectId)) {
            throw new NoSuchElementException("Project not found: " + projectId);
        }
    }
}
