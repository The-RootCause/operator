package com.platform.langchain4j.observability.export;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Implemented by {@code platform-application} (Postgres-backed {@code observability_destinations},
 * header values decrypted with {@code AesGcmCipher}). Lets this module route each span to the
 * tenant's own destinations without depending on persistence. Both methods are called from span
 * start/end paths and are cached by {@link ProjectDestinationRouter}; implementations must not throw
 * for an unknown id (return empty).
 */
public interface ProjectObservabilityPort {

    /** The project owning {@code environmentId}. */
    Optional<UUID> projectIdForEnvironment(UUID environmentId);

    /**
     * The project's <b>enabled</b> destinations with decrypted headers. Endpoints must already have
     * passed the outbound URL policy (re-checked here, not only at save time); rows that no longer
     * pass are omitted.
     */
    List<ObservabilityDestination> enabledDestinations(UUID projectId);

    /** Cheap global check: does any project have at least one enabled destination? */
    boolean anyEnabledDestinations();
}
