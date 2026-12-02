package com.platform.application.modelconnection;

import com.platform.application.apikey.ApiKeyService;
import com.platform.application.connections.CredentialRefResolver;
import com.platform.domain.ModelConfig;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEnvironmentId;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ModelConnectionEnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConnectionRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.Optional;
import java.util.UUID;

/**
 * The ONE place the runtime turns "this model config, in this environment" into a provider key.
 * Every former {@code apiKeyService.decrypt(modelConfig.apiKeyId())} call site (chat turn, fallback
 * attempts, KB embedding at chat / ingest / test-query time) goes through here.
 *
 * <p>Resolution order:
 * <ol>
 *   <li>The model config belongs to a language-model connection
 *       ({@code model_configs.model_connection_id}):
 *       <ul>
 *         <li>If that connection is explicitly disabled for the environment
 *             ({@code model_connection_environments.enabled = false}), this throws
 *             {@link ModelUnavailableException}. Inside a chat turn,
 *             {@code ModelFallbackRetryExecutor} treats that like any other pre-stream failure and
 *             moves on to the fallback model.</li>
 *         <li>If the connection has a {@code credentialRef}, it resolves per environment through the
 *             shared {@link CredentialRefResolver}. A MISSING or INVALID secret also throws
 *             {@link ModelUnavailableException} with the short reason ("no key").</li>
 *         <li>Otherwise this is a migration-wrapped connection still on the <b>legacy key path</b>:
 *             {@code legacy_api_key_id} is the org-scoped {@code api_keys} row, used until the
 *             connection is edited in the wizard.</li>
 *       </ul></li>
 *   <li>No connection (platform-wide config, or a draft that was never saved): the config's own
 *       {@code apiKeyId}, exactly as before this feature.</li>
 * </ol>
 * {@code environmentId == null} means the project's default environment (callers that have no
 * environment in scope).
 */
@Service
public class ModelCredentialResolver {

    private final ModelConfigRepository modelConfigRepository;
    private final ModelConnectionRepository modelConnectionRepository;
    private final ModelConnectionEnvironmentRepository modelConnectionEnvironmentRepository;
    private final EnvironmentRepository environmentRepository;
    private final CredentialRefResolver credentialRefResolver;
    private final ApiKeyService apiKeyService;

    public ModelCredentialResolver(ModelConfigRepository modelConfigRepository,
                                   ModelConnectionRepository modelConnectionRepository,
                                   ModelConnectionEnvironmentRepository modelConnectionEnvironmentRepository,
                                   EnvironmentRepository environmentRepository,
                                   CredentialRefResolver credentialRefResolver,
                                   ApiKeyService apiKeyService) {
        this.modelConfigRepository = modelConfigRepository;
        this.modelConnectionRepository = modelConnectionRepository;
        this.modelConnectionEnvironmentRepository = modelConnectionEnvironmentRepository;
        this.environmentRepository = environmentRepository;
        this.credentialRefResolver = credentialRefResolver;
        this.apiKeyService = apiKeyService;
    }

    /** Thrown when a connection-backed model can't be used in an environment (disabled / no key). */
    public static class ModelUnavailableException extends IllegalStateException {
        public ModelUnavailableException(String message) {
            super(message);
        }
    }

    public String resolveApiKey(ModelConfig modelConfig, UUID environmentId) {
        if (modelConfig == null) {
            return "";
        }
        Optional<ModelConfigEntity> entity = modelConfig.id() == null ? Optional.empty() : modelConfigRepository.findById(modelConfig.id());
        UUID connectionId = entity.map(ModelConfigEntity::getModelConnectionId).orElse(null);
        if (connectionId != null) {
            Optional<ModelConnectionEntity> connection = modelConnectionRepository.findById(connectionId);
            if (connection.isPresent()) {
                return resolveForConnection(connection.get(), environmentId, modelConfig.apiKeyId());
            }
        }
        return decryptOrEmpty(modelConfig.apiKeyId());
    }

    /** Entity overload for the call sites that hold a {@link ModelConfigEntity} rather than the domain record. */
    public String resolveApiKey(ModelConfigEntity entity, UUID environmentId) {
        if (entity == null) {
            return "";
        }
        if (entity.getModelConnectionId() != null) {
            Optional<ModelConnectionEntity> connection = modelConnectionRepository.findById(entity.getModelConnectionId());
            if (connection.isPresent()) {
                return resolveForConnection(connection.get(), environmentId, entity.getApiKeyId());
            }
        }
        return decryptOrEmpty(entity.getApiKeyId());
    }

    String resolveForConnection(ModelConnectionEntity connection, UUID environmentId, UUID configApiKeyId) {
        UUID envId = environmentId != null ? environmentId : defaultEnvironmentId(connection.getProjectId());
        if (envId != null) {
            modelConnectionEnvironmentRepository.findById(new ModelConnectionEnvironmentId(connection.getId(), envId))
                    .filter(row -> !row.isEnabled())
                    .ifPresent(row -> {
                        throw new ModelUnavailableException("Model connection '" + connection.getName()
                                + "' is not enabled in this environment");
                    });
        }
        if (connection.getCredentialRef() != null && !connection.getCredentialRef().isBlank()) {
            if (envId == null) {
                throw new ModelUnavailableException("Model connection '" + connection.getName() + "' has no environment to resolve "
                        + connection.getCredentialRef() + " in");
            }
            CredentialRefResolver.Resolution resolution = credentialRefResolver.resolve(connection.getCredentialRef(), envId);
            if (!resolution.ok()) {
                throw new ModelUnavailableException("Model connection '" + connection.getName() + "': "
                        + connection.getCredentialRef() + " (" + resolution.problem() + ")");
            }
            return resolution.value() == null ? "" : resolution.value();
        }
        // Legacy key path (migration-wrapped connection not yet edited in the wizard).
        UUID legacy = connection.getLegacyApiKeyId() != null ? connection.getLegacyApiKeyId() : configApiKeyId;
        return decryptOrEmpty(legacy);
    }

    private String decryptOrEmpty(UUID apiKeyId) {
        return apiKeyId != null ? apiKeyService.decrypt(apiKeyId) : "";
    }

    private UUID defaultEnvironmentId(UUID projectId) {
        return environmentRepository.findByProjectId(projectId).stream()
                .min(Comparator.comparing((EnvironmentEntity e) -> !e.isDefault())
                        .thenComparing(e -> e.getCreatedAt() == null ? Instant.EPOCH : e.getCreatedAt()))
                .map(EnvironmentEntity::getId)
                .orElse(null);
    }
}
