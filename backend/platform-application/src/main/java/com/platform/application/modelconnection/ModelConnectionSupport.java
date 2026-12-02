package com.platform.application.modelconnection;

import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionPayload;
import com.platform.application.modelconnection.ModelConnectionDtos.ModelSelection;
import com.platform.domain.Provider;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEntity;

import java.util.List;
import java.util.Objects;

/** Stateless helpers shared by the model-connection beans ({@link ModelConnectionService} and its collaborators). */
final class ModelConnectionSupport {

    static final String DEFAULT_OLLAMA_BASE_URL = "http://localhost:11434/v1";

    private ModelConnectionSupport() {
    }

    static List<ModelSelection> enabledModels(ConnectionPayload payload) {
        if (payload.models() == null) {
            return List.of();
        }
        return payload.models().stream().filter(Objects::nonNull).filter(ModelSelection::isEnabled).toList();
    }

    static boolean requiresKey(String provider) {
        return LanguageModelProviders.find(provider).map(LanguageModelProviders.Spec::requiresKey).orElse(true);
    }

    /** The {@link Provider} model rows get: OLLAMA for migration-wrapped Ollama connections, else the connection's own. */
    static Provider configProviderOf(ModelConnectionEntity c, List<ModelConfigEntity> configs) {
        if (configs.stream().anyMatch(mc -> mc.getProvider() == Provider.OLLAMA)) {
            return Provider.OLLAMA;
        }
        return c == null || c.getProvider() == null ? null
                : LanguageModelProviders.find(c.getProvider()).map(LanguageModelProviders.Spec::configProvider)
                        .orElse(Provider.OPENAI_COMPATIBLE);
    }

    /** A connection still on the legacy {@code api_keys} key (no {@code credentialRef} yet). */
    static boolean isLegacy(ModelConnectionEntity c) {
        return (c.getCredentialRef() == null || c.getCredentialRef().isBlank()) && c.getLegacyApiKeyId() != null;
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    static String stripSlash(String s) {
        return s != null && s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
