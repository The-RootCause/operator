package com.platform.application.connections;

import java.util.List;
import java.util.UUID;

/**
 * Implemented once per connection type (language models, rerankers, vector databases) and
 * aggregated by {@link ConnectionsService} into the merged catalog-page list. Any Spring bean
 * implementing this is picked up automatically.
 */
public interface ConnectionSummaryProvider {

    ConnectionType type();

    /** Saved connections of this type in the project (most useful first). */
    List<ConnectionSummary> summaries(UUID projectId);
}
