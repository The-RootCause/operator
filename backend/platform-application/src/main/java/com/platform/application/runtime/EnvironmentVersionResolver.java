package com.platform.application.runtime;

import com.platform.application.definition.DefinitionTypeRegistry;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The V4 {@code versionID}: a stable identifier of an environment's current <em>content</em>.
 *
 * <p><b>Choice</b>: {@code "v_"} + the first 24 hex chars of SHA-256 over the sorted lines
 * {@code <kind>:<entityId>:<blobSha or updatedAt-millis>} of every definition of every registered
 * type ({@code DefinitionType#versionLines}), plus {@code main:<mainAgentId>}. It works the same
 * for git-backed and gitless projects: a git-backed entity contributes its {@code source_blob_sha}
 * (which changes exactly when its file changes), a gitless one its {@code updated_at}. The value is
 * deterministic (same content → same id across calls, instances and restarts), changes on any
 * definition edit, sync or merge, and is not tied to unrelated commits on the branch. It is
 * recorded on the session at creation.
 */
@Component
public class EnvironmentVersionResolver {

    private final EnvironmentRepository environmentRepository;
    private final DefinitionTypeRegistry definitionTypes;

    public EnvironmentVersionResolver(EnvironmentRepository environmentRepository, DefinitionTypeRegistry definitionTypes) {
        this.environmentRepository = environmentRepository;
        this.definitionTypes = definitionTypes;
    }

    public String versionId(UUID environmentId) {
        List<String> lines = new ArrayList<>();
        EnvironmentEntity environment = environmentRepository.findById(environmentId).orElse(null);
        if (environment != null && environment.getMainAgentId() != null) {
            lines.add("main:" + environment.getMainAgentId());
        }
        definitionTypes.all().forEach(type -> lines.addAll(type.versionLines(environmentId)));
        lines.sort(String::compareTo);
        return "v_" + RuntimeSessionKeys.sha256Hex(environmentId + "\n" + String.join("\n", lines)).substring(0, 24);
    }
}
