package com.platform.application.environment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.persistence.jpa.entity.EnvironmentVariableEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.EnvironmentVariableRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Audit 0d: a secret declared without a value (a fork's copy) is listed as {@code needsValue}, never with a value. */
class EnvironmentVariableNeedsValueTest {

    @Test
    void secretsWithoutAValueNeedOne() {
        UUID env = UUID.randomUUID();
        EnvironmentVariableRepository repository = mock(EnvironmentVariableRepository.class);
        when(repository.findByEnvironmentId(env)).thenReturn(List.of(
                row(env, "API_URL", "https://api.example.test", false),
                row(env, "API_TOKEN", null, true),
                row(env, "SET_TOKEN", "ciphertext", true)));
        EnvironmentVariableService service = new EnvironmentVariableService(repository, mock(EnvironmentRepository.class),
                mock(ProjectRepository.class), mock(AesGcmCipher.class), mock(AuditService.class), new ObjectMapper(), null, null);

        List<EnvironmentVariableSummary> list = service.listByEnvironment(env);

        assertThat(list).extracting(EnvironmentVariableSummary::key, EnvironmentVariableSummary::needsValue)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("API_URL", false),
                        org.assertj.core.groups.Tuple.tuple("API_TOKEN", true),
                        org.assertj.core.groups.Tuple.tuple("SET_TOKEN", false));
        assertThat(list).filteredOn(EnvironmentVariableSummary::isSecret).allMatch(v -> v.value() == null);
    }

    private static EnvironmentVariableEntity row(UUID env, String key, String value, boolean secret) {
        return EnvironmentVariableEntity.builder().id(UUID.randomUUID()).environmentId(env).key(key).value(value)
                .secret(secret).createdAt(Instant.now()).updatedAt(Instant.now()).build();
    }
}
