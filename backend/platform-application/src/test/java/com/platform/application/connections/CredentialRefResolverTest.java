package com.platform.application.connections;

import com.platform.application.environment.EnvironmentVariableService;
import com.platform.persistence.jpa.entity.EnvironmentVariableEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.EnvironmentVariableRepository;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CredentialRefResolverTest {

    private final EnvironmentVariableRepository vars = mock(EnvironmentVariableRepository.class);
    private final EnvironmentVariableService decrypting = mock(EnvironmentVariableService.class);
    private final CredentialRefResolver resolver = new CredentialRefResolver(vars, decrypting, mock(EnvironmentRepository.class));
    private final UUID main = UUID.randomUUID();

    @Test
    void okMissingInvalid_perEnvironment_withKeyHintOnly() {
        EnvironmentVariableEntity secret = EnvironmentVariableEntity.builder().key("QDRANT_KEY").value("enc").secret(true).build();
        when(vars.findByEnvironmentIdAndKey(main, "QDRANT_KEY")).thenReturn(Optional.of(secret));
        when(decrypting.resolveDecryptedValues(main)).thenReturn(Map.of("QDRANT_KEY", "qd-live-9f2a"));
        CredentialRefResolver.Resolution ok = resolver.resolve(main, "secrets.QDRANT_KEY");
        assertThat(ok.status()).isEqualTo(CredentialStatus.OK);
        assertThat(ok.keyHint()).isEqualTo("••••9f2a");

        UUID staging = UUID.randomUUID();
        when(vars.findByEnvironmentIdAndKey(staging, "QDRANT_KEY")).thenReturn(Optional.empty());
        assertThat(resolver.resolve(staging, "secrets.QDRANT_KEY").problem()).isEqualTo("no key");

        EnvironmentVariableEntity plain = EnvironmentVariableEntity.builder().key("PLAIN").value("x").secret(false).build();
        when(vars.findByEnvironmentIdAndKey(main, "PLAIN")).thenReturn(Optional.of(plain));
        assertThat(resolver.resolve(main, "secrets.PLAIN").status()).isEqualTo(CredentialStatus.INVALID);
        assertThat(resolver.resolve(main, "vars.NOPE").status()).isEqualTo(CredentialStatus.INVALID);
        assertThat(resolver.resolve(main, (String) null).status()).isEqualTo(CredentialStatus.OK);
        assertThat(resolver.resolve("secrets.X", "pasted-abcd", main).keyHint()).isEqualTo("••••abcd");
        assertThatThrownBy(() -> CredentialRefResolver.validate("OPENAI_KEY")).isInstanceOf(IllegalArgumentException.class);
    }
}
