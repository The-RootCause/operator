package com.platform.application.connections;

import com.platform.application.environment.EnvironmentVariableService;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.EnvironmentVariableEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.EnvironmentVariableRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Credentials are <b>environment secret references</b> (docs/integrations-contract.md v2 §0): a
 * connection stores {@code credentialRef: "secrets.OPENAI_KEY"} = the {@code environment_variables}
 * row {@code OPENAI_KEY} with {@code is_secret = true}, resolved <em>per environment</em> through the
 * same {@link EnvironmentVariableService} the tool {@code {{vars.*}}} namespace uses (secret rows
 * are AES-GCM encrypted at rest and decrypted only here, server-side). The same connection can
 * therefore be {@code OK} on {@code main} and {@code MISSING} on {@code staging}.
 *
 * <p>Shared by every connection type (language models, rerankers, vector databases). Never return
 * {@link Resolution#value()} to a client — only {@link Resolution#keyHint()} ({@code ••••9f2a}).
 */
@Service
public class CredentialRefResolver {

    private static final Pattern REF = Pattern.compile("^secrets\\.([A-Za-z_][A-Za-z0-9_]{0,127})$");

    private final EnvironmentVariableRepository environmentVariableRepository;
    private final EnvironmentVariableService environmentVariableService;
    private final EnvironmentRepository environmentRepository;

    public CredentialRefResolver(EnvironmentVariableRepository environmentVariableRepository,
                                 EnvironmentVariableService environmentVariableService,
                                 EnvironmentRepository environmentRepository) {
        this.environmentVariableRepository = environmentVariableRepository;
        this.environmentVariableService = environmentVariableService;
        this.environmentRepository = environmentRepository;
    }

    /**
     * @param status  OK / MISSING / INVALID ({@code OK} with a null value when {@code credentialRef} is null — "no credential needed")
     * @param value   decrypted secret — server-side use only
     * @param keyHint {@code ••••} + last 4 characters, or null
     * @param problem short UI reason ({@code "no key"}, {@code "not a secret"}, {@code "bad reference"}) or null
     */
    public record Resolution(CredentialStatus status, String value, String keyHint, String problem) {

        public boolean ok() {
            return status == CredentialStatus.OK;
        }
    }

    /** {@code "secrets.OPENAI_KEY"} → {@code OPENAI_KEY}; empty when malformed. */
    public static Optional<String> variableKey(String credentialRef) {
        if (credentialRef == null) {
            return Optional.empty();
        }
        Matcher m = REF.matcher(credentialRef.trim());
        return m.matches() ? Optional.of(m.group(1)) : Optional.empty();
    }

    /** 400 unless {@code credentialRef} is null or {@code secrets.<KEY>}. */
    public static void validate(String credentialRef) {
        if (credentialRef != null && !credentialRef.isBlank() && variableKey(credentialRef).isEmpty()) {
            throw new IllegalArgumentException("credentialRef must look like \"secrets.MY_KEY\" (letters, digits, underscores)");
        }
    }

    public static String keyHint(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        String tail = value.length() <= 4 ? value : value.substring(value.length() - 4);
        return "••••" + tail;
    }

    public Resolution resolve(String credentialRef, UUID environmentId) {
        if (credentialRef == null || credentialRef.isBlank()) {
            return new Resolution(CredentialStatus.OK, null, null, null);
        }
        Optional<String> key = variableKey(credentialRef);
        if (key.isEmpty()) {
            return new Resolution(CredentialStatus.INVALID, null, null, "bad reference");
        }
        Optional<EnvironmentVariableEntity> row = environmentVariableRepository.findByEnvironmentIdAndKey(environmentId, key.get());
        if (row.isEmpty() || row.get().getValue() == null) {
            return new Resolution(CredentialStatus.MISSING, null, null, "no key");
        }
        if (!row.get().isSecret()) {
            return new Resolution(CredentialStatus.INVALID, null, null, "not a secret");
        }
        String value = environmentVariableService.resolveDecryptedValues(environmentId).get(key.get());
        if (value == null || value.isEmpty()) {
            return new Resolution(CredentialStatus.MISSING, null, null, "no key");
        }
        return new Resolution(CredentialStatus.OK, value, keyHint(value), null);
    }

    /** Same as {@link #resolve(String, UUID)}, argument order used by the language-model connection code. */
    public Resolution resolve(UUID environmentId, String credentialRef) {
        return resolve(credentialRef, environmentId);
    }

    /**
     * Draft-test helper: a pasted, not-yet-saved {@code secretValue} wins over the reference in every
     * environment (it is what will be stored there on save).
     */
    public Resolution resolve(String credentialRef, String secretValueOverride, UUID environmentId) {
        if (secretValueOverride != null && !secretValueOverride.isBlank()) {
            return new Resolution(CredentialStatus.OK, secretValueOverride, keyHint(secretValueOverride), null);
        }
        return resolve(credentialRef, environmentId);
    }

    /** Resolution for every environment of the project, in environment creation order. */
    public Map<UUID, Resolution> resolveAll(UUID projectId, String credentialRef) {
        Map<UUID, Resolution> out = new LinkedHashMap<>();
        for (EnvironmentEntity env : environments(projectId)) {
            out.put(env.getId(), resolve(credentialRef, env.getId()));
        }
        return out;
    }

    public List<EnvironmentEntity> environments(UUID projectId) {
        return environmentRepository.findByProjectId(projectId).stream()
                .sorted(Comparator.comparing((EnvironmentEntity e) -> !e.isDefault())
                        .thenComparing(e -> e.getCreatedAt() == null ? Instant.EPOCH : e.getCreatedAt()))
                .toList();
    }

    /**
     * Saves a pasted value as the environment secret {@code credentialRef} names, in each of
     * {@code environmentIds} (create, or overwrite an existing row of that key — always secret).
     * Call inside the connection save's transaction so both land together. The value is never logged
     * or audited (EnvironmentVariableService masks secret rows).
     */
    public void storeSecret(UUID projectId, String credentialRef, String value, Collection<UUID> environmentIds, String actor) {
        String key = variableKey(credentialRef).orElseThrow(() ->
                new IllegalArgumentException("credentialRef must look like \"secrets.MY_KEY\" to save a pasted value"));
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("secretValue must not be empty");
        }
        if (environmentIds == null || environmentIds.isEmpty()) {
            throw new IllegalArgumentException("Pick at least one environment to save the secret into");
        }
        for (UUID envId : environmentIds) {
            EnvironmentEntity env = environmentRepository.findById(envId)
                    .filter(e -> e.getProjectId().equals(projectId))
                    .orElseThrow(() -> new NoSuchElementException("Environment not found in this project: " + envId));
            Optional<EnvironmentVariableEntity> existing = environmentVariableRepository.findByEnvironmentIdAndKey(env.getId(), key);
            if (existing.isPresent()) {
                environmentVariableService.update(env.getId(), existing.get().getId(), key, value, true, actor);
            } else {
                environmentVariableService.create(env.getId(), key, value, true, actor);
            }
        }
    }
}
