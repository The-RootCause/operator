package com.platform.application.modelconnection;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.net.ConnectException;

import static org.assertj.core.api.Assertions.assertThat;

/** R3 group 3: the FALLBACK check shows the provider's real failure, in plain words. */
class ProviderErrorsTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void aRejectedKeyReads401() {
        var error = new java.util.concurrent.CompletionException(new RuntimeException(
                "dev.langchain4j.exception.AuthenticationException: 401 Incorrect API key provided"));
        assertThat(ProviderErrors.humanReadable(error, objectMapper)).contains("401").doesNotContain("Exception");
    }

    @Test
    void aRefusedConnectionNeverShowsAClassName() {
        var error = new RuntimeException(new ConnectException());
        assertThat(ProviderErrors.humanReadable(error, objectMapper))
                .doesNotContain("ConnectException").doesNotContain("RuntimeException");
    }
}
