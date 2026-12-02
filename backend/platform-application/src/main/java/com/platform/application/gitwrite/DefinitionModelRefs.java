package com.platform.application.gitwrite;

import com.platform.application.modelconfig.ModelConfigRefs;
import com.platform.application.validation.InvalidFieldException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Model config references at the git boundary of the definition writers: written to a file as the
 * project-unique slug (portable across environments and instances — audit #3), read from the API
 * as a slug or an id. Without {@link ModelConfigRefs} (plain unit tests) ids are used as is.
 */
@Component
class DefinitionModelRefs {

    private final ObjectProvider<ModelConfigRefs> modelConfigRefs;

    DefinitionModelRefs(ObjectProvider<ModelConfigRefs> modelConfigRefs) {
        this.modelConfigRefs = modelConfigRefs;
    }

    /** The reference written to a git-tracked file for a stored id: its slug, or the id when unknown. */
    String yamlRef(UUID modelConfigId) {
        if (modelConfigId == null) {
            return null;
        }
        ModelConfigRefs refs = modelConfigRefs.getIfAvailable();
        return refs == null ? modelConfigId.toString() : refs.refFor(modelConfigId);
    }

    /** The same for a reference held as text (runtime options, function steps). */
    String yamlRef(String ref) {
        ModelConfigRefs refs = modelConfigRefs.getIfAvailable();
        return refs == null ? ref : refs.refFor(ref);
    }

    /**
     * An API/YAML model config reference → id: a UUID as-is (validated elsewhere, as before), or a
     * slug of a model config usable in the project (400 on {@code field} when it names none).
     */
    UUID id(UUID projectId, String ref, String field) {
        if (ref == null || ref.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(ref.trim());
        } catch (IllegalArgumentException notAUuid) {
            ModelConfigRefs refs = modelConfigRefs.getIfAvailable();
            if (refs == null) {
                throw new IllegalArgumentException(field + " must be a valid UUID: " + ref);
            }
            return refs.resolveId(projectId, ref).orElseThrow(() ->
                    new InvalidFieldException(field, "No model config '" + ref + "' in this project"));
        }
    }
}
